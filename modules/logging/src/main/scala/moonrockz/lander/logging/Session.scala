package moonrockz.lander.logging

import kyo.{
  Abort,
  Async,
  Clock,
  Duration,
  Fiber,
  Instant,
  Kyo,
  Local,
  Result,
  Scope,
  Sync,
  Timeout,
  <
}
import kyo.Fiber.Promise
import scala.collection.immutable.Queue
import scala.util.control.NonFatal

enum LimitError:
  case Events, Bytes, Record, Deadline
final case class Limits private (events: Int, bytes: Long, record: Long, deadline: Duration)
object Limits:
  val standard: Limits = new Limits(1024, 8388608, 1048576, Duration.fromNanos(5000000000L))
  def create(
      events: Int,
      bytes: Long,
      record: Long,
      deadline: Duration
  ): Result[LimitError, Limits] =
    if events <= 0 then Result.fail(LimitError.Events)
    else if bytes <= 0 then Result.fail(LimitError.Bytes)
    else if record <= 0 || record > bytes then Result.fail(LimitError.Record)
    else if deadline == Duration.Zero || deadline == Duration.Infinity then
      Result.fail(LimitError.Deadline)
    else Result.succeed(new Limits(events, bytes, record, deadline))

opaque type SinkName = String
object SinkName:
  enum Invalid:
    case Blank, Control
  def parse(s: String): Result[Invalid, SinkName] =
    if s.isBlank then Result.fail(Invalid.Blank)
    else if s.exists(_.isControl) then Result.fail(Invalid.Control)
    else Result.succeed(s)
  val console: SinkName = "console"
  def file(id: SinkName): SinkName = "file." + id.value
  extension (name: SinkName) def value: String = name

/** Render is pure. Write and close run sequentially on the session writer. */
final case class Destination(
    name: SinkName,
    render: LogRecord => String,
    write: (LogRecord, String) => Unit < Async,
    close: () => Unit < Async = () => (),
    rules: Option[FilterRules] = None,
    maintain: () => Unit < Async = () => ()
)
enum Operation:
  case Render, Write, Close, Retention
final case class SinkFailure(target: SinkName, operation: Operation)
final case class Delivery(
    accepted: Long = 0,
    written: Long = 0,
    full: Long = 0,
    oversized: Long = 0,
    failures: Vector[SinkFailure] = Vector.empty,
    rejected: Long = 0,
    undelivered: Map[SinkName, Long] = Map.empty,
    timedOut: Boolean = false,
    reentrant: Long = 0
):
  def totalDropped: Long = full + oversized + rejected + reentrant
  def successful: Boolean = failures.isEmpty && !timedOut && full == 0 && oversized == 0

final case class SinkCounts(confirmed: Long, lost: Long, unsettled: Long)

/** A timeout freezes what was known at the bound, independently of physical closure. */
enum LogClose:
  case NoSession
  case Acknowledged(delivery: Delivery, counts: Map[SinkName, SinkCounts])
  case TimedOut(delivery: Delivery, counts: Map[SinkName, SinkCounts])

  def successful: Boolean = this match
    case NoSession => true
    case Acknowledged(d, _) => d.successful
    case TimedOut(_, _) => false

/** Admission, shutdown and sequence barriers share one short critical section. Only the worker
  * performs destination I/O, always outside that section.
  */
final class Session private (
    outputs: Vector[Destination],
    val filters: FilterSwitch,
    limits: Limits,
    observer: SinkFailure => Unit < Sync,
    finished: Promise[Unit, Any],
    closed: Promise[LogClose, Any]
):
  private type Ack = Promise[Unit, Any]
  final private case class Work(
      record: LogRecord,
      lines: Vector[(Int, String)],
      bytes: Long,
      done: Ack
  )
  private var pending = Queue.empty[Work]
  private var inFlight = Option.empty[Work]
  private var last = Option.empty[Ack]
  private var failed = Set.empty[Int]
  private val activeThreads = scala.collection.mutable.HashSet.empty[Thread]
  private var usedBytes = 0L
  private var count = 0

  /** The life of the session. It only goes forward. */
  private enum Stage:
    /** Events are taken. `idle` is the gate of the worker while it waits for the next one. */
    case Open(idle: Option[Ack])

    /** No event is taken any more, and the worker writes the ones that are left. */
    case Closing

    /** The close gave its report, which a late write cannot change. */
    case Reported
  private var stage: Stage = Stage.Open(None)
  private def open: Boolean = stage match
    case Stage.Open(_) => true
    case Stage.Closing | Stage.Reported => false
  private var report = Delivery()
  private val admitted = Array.fill(outputs.size)(0L)
  private val confirmed = Array.fill(outputs.size)(0L)
  private var worker = Option.empty[Fiber[Unit, Any]]
  private def wake(): Option[Ack] = stage match
    case Stage.Open(idle) =>
      stage = Stage.Open(None)
      idle
    case Stage.Closing | Stage.Reported => None
  private def signal(p: Option[Ack]): Unit < Sync = p match
    case Some(ack) => ack.completeUnitDiscard
    case None => ()
  private def eligible(i: Int, c: Option[String], l: Level, rules: FilterRules): Boolean =
    !failed(i) && outputs(i).rules.getOrElse(rules).allows(c, l)
  private def recordFailure(i: Int, op: Operation): Option[SinkFailure] = synchronized {
    if op != Operation.Retention then failed += i
    val issue = SinkFailure(outputs(i).name, op)
    if !report.failures.contains(issue) then
      report = report.copy(failures = report.failures :+ issue)
      Some(issue)
    else None
  }
  private def notifyObserver(issue: SinkFailure): Unit < Sync =
    Session.activeSessions.get.map { active =>
      if active.contains(this) then ()
      else
        Session.activeSessions.let(active + this) {
          Abort.run[Throwable](Sync.defer(observer(issue))).unit
        }
    }
  private def lost(i: Int): Unit = synchronized {
    val key = outputs(i).name
    report = report.copy(undelivered =
      report.undelivered.updated(key, report.undelivered.getOrElse(key, 0L) + 1)
    )
  }
  private def admit(
      event: LogEvent,
      time: Instant,
      rules: FilterRules,
      ack: Ack
  ): (Option[Ack], Vector[SinkFailure]) =
    val current = Thread.currentThread()
    synchronized {
      if activeThreads.contains(current) then
        report = report.copy(reentrant = report.reentrant + 1)
        (None, Vector.empty)
      else if !open then
        report = report.copy(rejected = report.rejected + 1)
        (None, Vector.empty)
      else
        val _ = activeThreads.add(current)
        try
          val record = LogRecord(report.accepted + 1, time, event)
          val selected = outputs.indices.filter(i =>
            outputs(i).rules.getOrElse(rules).allows(event.category, event.level)
          )
          val newFailures = Vector.newBuilder[SinkFailure]
          val newlyRenderFailed = Vector.newBuilder[Int]
          val lines = selected.iterator
            .filterNot(failed)
            .flatMap { i =>
              try Some(i -> outputs(i).render(record))
              catch
                case NonFatal(_) =>
                  newlyRenderFailed += i
                  recordFailure(i, Operation.Render).foreach(newFailures += _)
                  None
            }
            .toVector
          val renderFailures = newFailures.result()
          val failedRenders = newlyRenderFailed.result()
          if lines.isEmpty then
            if failedRenders.isEmpty then (None, renderFailures)
            else if count >= limits.events then
              report = report.copy(full = report.full + 1)
              (None, renderFailures)
            else
              selected.foreach(i => admitted(i) += 1)
              selected.filter(failed).foreach(lost)
              report = report.copy(accepted = record.sequence)
              (None, renderFailures)
          else
            val bytes = lines.iterator
              .map(_._2.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong)
              .sum
            if bytes > limits.record then
              report = report.copy(oversized = report.oversized + 1)
              (None, renderFailures)
            else if count >= limits.events || bytes > limits.bytes - usedBytes then
              report = report.copy(full = report.full + 1)
              (None, renderFailures)
            else
              selected.foreach(i => admitted(i) += 1)
              selected.filter(failed).foreach(lost)
              report = report.copy(accepted = record.sequence)
              pending = pending.enqueue(Work(record, lines, bytes, ack))
              last = Some(ack)
              count += 1
              usedBytes += bytes
              (wake(), renderFailures)
            end if
          end if
        finally
          val _ = activeThreads.remove(current)
        end try
    }
  end admit

  val logger: Logger = new Logger:
    override private[logging] def isCurrentlyReentrant: Boolean < Sync =
      Session.activeSessions.get.map { active =>
        Sync.defer {
          val current = Thread.currentThread()
          Session.this.synchronized {
            active.contains(Session.this) || activeThreads.contains(current)
          }
        }
      }
    override private[logging] def isReentrant: Boolean < Sync =
      Session.activeSessions.get.map { active =>
        Sync.defer {
          val current = Thread.currentThread()
          Session.this.synchronized {
            if active.contains(Session.this) || activeThreads.contains(current) then
              report = report.copy(reentrant = report.reentrant + 1)
              true
            else false
          }
        }
      }
    override private[logging] def withSyncBindGuard[A](body: => A): A =
      val current = Thread.currentThread()
      val entered = Session.this.synchronized {
        if activeThreads.contains(current) then false
        else
          val _ = activeThreads.add(current)
          true
      }
      if !entered then body
      else
        try body
        finally Session.this.synchronized { val _ = activeThreads.remove(current) }
    override private[logging] def bindGuarded[A](body: => A): Option[A] < Sync =
      Session.activeSessions.get.map { active =>
        Sync.defer {
          val current = Thread.currentThread()
          val entered = Session.this.synchronized {
            if active.contains(Session.this) || activeThreads.contains(current) then
              report = report.copy(reentrant = report.reentrant + 1)
              false
            else
              val _ = activeThreads.add(current)
              true
          }
          if !entered then None
          else
            try Some(body)
            finally Session.this.synchronized { val _ = activeThreads.remove(current) }
        }
      }
    override def enabled(level: Level) = enabledFor(None, level)
    override def enabledFor(category: Option[String], level: Level) = filters.get.map { rules =>
      Session.this.synchronized(
        open && outputs.indices.exists(i => eligible(i, category, level, rules))
      )
    }
    def receive(event: LogEvent): Unit < Sync =
      Session.activeSessions.get.map { active =>
        if active.contains(Session.this) then
          Sync.defer(Session.this.synchronized {
            report = report.copy(reentrant = report.reentrant + 1)
          })
        else
          for
            rules <- filters.get
            now <- Clock.now
            ack <- Promise.init[Unit, Any]
            outcome <- Sync.defer(admit(event, now, rules, ack))
            _ <- signal(outcome._1)
            _ <- Kyo.foreachDiscard(outcome._2)(notifyObserver)
          yield ()
      }

  def status: Delivery < Sync = Sync.defer(synchronized(report))
  private def attempt(i: Int, op: Operation)(body: => Unit < Async): Boolean < Async =
    Abort.run[Throwable](Async.defer(body)).map {
      case Result.Success(_) =>
        Sync.defer {
          synchronized {
            if op == Operation.Write then
              confirmed(i) += 1
              report = report.copy(written = report.written + 1)
          }
          true
        }
      case _ =>
        Sync.defer(recordFailure(i, op)).map {
          case Some(issue) => notifyObserver(issue).map(_ => false)
          case None => false
        }
    }

  private def deliver(work: Work): Unit < Async =
    Kyo
      .foreachDiscard(work.lines) { (i, line) =>
        Sync.defer(synchronized(failed(i))).map { alreadyFailed =>
          if alreadyFailed then Sync.defer(lost(i))
          else
            attempt(i, Operation.Write)(outputs(i).write(work.record, line)).map { wrote =>
              if wrote then attempt(i, Operation.Retention)(outputs(i).maintain()).unit
              else Sync.defer(lost(i))
            }
        }
      }
      .map { _ =>
        Sync
          .defer {
            synchronized {
              inFlight = None
              count -= 1
              usedBytes -= work.bytes
            }
          }
          .andThen(work.done.completeUnitDiscard)
      }

  private def loop: Unit < Async = Promise.init[Unit, Any].map { gate =>
    val next = synchronized {
      pending.dequeueOption match
        case Some((w, q)) =>
          pending = q
          inFlight = Some(w)
          Some(deliverLater(w))
        case None =>
          stage match
            case Stage.Open(_) =>
              stage = Stage.Open(Some(gate))
              Some(gate.get)
            case Stage.Closing | Stage.Reported => None
    }
    next match
      case Some(v) => v.map(_ => loop)
      case None => ()
  }
  private def deliverLater(work: Work): Unit < Async = Async.defer(deliver(work))
  private def start: Unit < Sync =
    Fiber
      .initUnscoped(Scope.run {
        Scope
          .ensure(
            Kyo
              .foreachDiscard(outputs.indices)(i =>
                attempt(i, Operation.Close)(outputs(i).close()).unit
              )
              .map(_ => finished.completeUnitDiscard)
          )
          .map(_ => loop)
      })
      .map(f => synchronized { worker = Some(f) })

  private def await(ack: Ack): Boolean < Async =
    Abort
      .run[Timeout](Async.timeout(limits.deadline)(ack.uninterruptible.map(_.get)))
      .map(_.isSuccess)

  def drain: Delivery < Async = Sync
    .defer(synchronized(stage match
      case Stage.Reported => None
      case Stage.Open(_) | Stage.Closing => last))
    .map {
      case Some(ack) =>
        await(ack).map(ok => status.map(d => if ok then d else d.copy(timedOut = true)))
      case None => status
    }

  private def freeze(acknowledged: Boolean): (LogClose, Vector[Ack]) = synchronized {
    stage = Stage.Reported
    if !acknowledged then report = report.copy(timedOut = true)
    val counts = outputs.indices
      .groupMapReduce(i => outputs(i).name)(i => (admitted(i), confirmed(i))) {
        case ((a, b), (c, d)) => (a + c, b + d)
      }
      .map { case (name, (total, written)) =>
        val lost = report.undelivered.getOrElse(name, 0L)
        name -> SinkCounts(written, lost, total - written - lost)
      }
    val abandoned =
      if acknowledged then Vector.empty
      else
        val collected =
          (inFlight.map(_.done).toVector ++ pending.map(_.done) ++ last.toVector).distinct
        inFlight = None
        pending = Queue.empty
        last = None
        collected
    val snapshot =
      if acknowledged then LogClose.Acknowledged(report, counts)
      else LogClose.TimedOut(report, counts)
    (snapshot, abandoned)
  }

  /** The first closer owns the only deadline. Interrupted waiters cannot strand the rest. */
  def closeSnapshot: LogClose < Async = Async.uninterruptible {
    Sync.defer {
      val leader = synchronized {
        stage match
          case Stage.Open(idle) =>
            stage = Stage.Closing
            Some(idle)
          case Stage.Closing | Stage.Reported => None
      }
      leader match
        case None => closed.get
        case Some(p) =>
          signal(p).andThen(await(finished)).map { ok =>
            Sync.defer(freeze(ok)).map { case (snapshot, abandoned) =>
              val stop: Unit < Sync =
                if ok then ()
                else
                  Sync.defer(synchronized(worker)).map {
                    case Some(f) => f.interrupt.unit
                    case None => ()
                  }
              Kyo
                .foreachDiscard(abandoned)(_.completeUnitDiscard)
                .andThen(stop)
                .andThen(closed.completeDiscard(Result.succeed(snapshot)))
                .map(_ => snapshot)
            }
          }
      end match
    }
  }

  def close: Delivery < Async = closeSnapshot.map {
    case LogClose.Acknowledged(d, _) => d
    case LogClose.TimedOut(d, _) => d
    case LogClose.NoSession => status
  }
end Session

object Session:
  private val activeSessions: Local[Set[Session]] = Local.init(Set.empty)

  def open(
      outputs: Vector[Destination],
      rules: FilterRules = FilterRules(),
      limits: Limits = Limits.standard,
      observer: SinkFailure => Unit < Sync = _ => ()
  ): Session < (Scope & Sync) =
    for
      filters <- FilterSwitch.init(rules)
      done <- Promise.init[Unit, Any]
      closed <- Promise.init[LogClose, Any]
      session = new Session(outputs, filters, limits, observer, done, closed)
      managed <- Scope.acquireRelease(session.start.map(_ => session))(_.close.unit)
    yield managed
end Session
