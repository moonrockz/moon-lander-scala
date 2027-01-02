package moonrockz.lander.logging

import kyo.{
  Abort,
  Async,
  AtomicRef,
  Clock,
  Duration,
  Emit,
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
import moonrockz.lander.core.Quoted
import moonrockz.lander.diagnostics.Diagnostic
import scala.collection.immutable.Queue
import scala.util.control.NonFatal

/** The rule of the session limits that a value breaks, with that value. */
enum LimitError derives CanEqual:
  /** The queue takes no event. */
  case Events(count: Int)

  /** The queue takes no byte. */
  case Bytes(count: Long)

  /** A record can have no byte. */
  case Record(count: Long)

  /** A record at the limit `record` could never enter a queue with the limit `queue`. */
  case RecordAboveQueue(record: Long, queue: Long)

  /** The time limit of a drain is zero or has no end. */
  case Deadline(limit: Duration)

  /** Text for people that names the value and the rule. */
  def message: String = this match
    case Events(count) => s"Invalid queue event limit $count: it must be 1 or more"
    case Bytes(count) => s"Invalid queue byte limit $count: it must be 1 or more"
    case Record(count) => s"Invalid record byte limit $count: it must be 1 or more"
    case RecordAboveQueue(record, queue) =>
      s"Invalid record byte limit $record: it must not be more than the queue byte limit $queue"
    case Deadline(limit) =>
      s"Invalid drain limit ${limit.show}: it must be more than zero and have an end"
end LimitError

final case class Limits private (events: Int, bytes: Long, record: Long, deadline: Duration)
object Limits:
  val standard: Limits = new Limits(1024, 8388608, 1048576, Duration.fromNanos(5000000000L))

  /** The limits of a session, or the first rule that a value breaks. */
  def create(
      events: Int,
      bytes: Long,
      record: Long,
      deadline: Duration
  ): Result[LimitError, Limits] =
    if events <= 0 then Result.fail(LimitError.Events(events))
    else if bytes <= 0 then Result.fail(LimitError.Bytes(bytes))
    else if record <= 0 then Result.fail(LimitError.Record(record))
    else if record > bytes then Result.fail(LimitError.RecordAboveQueue(record, bytes))
    else if deadline == Duration.Zero || deadline == Duration.Infinity then
      Result.fail(LimitError.Deadline(deadline))
    else Result.succeed(new Limits(events, bytes, record, deadline))
end Limits

/** The rule of a sink name that a text breaks, with the rule in words. */
enum SinkNameRule(val text: String) derives CanEqual:
  case Blank extends SinkNameRule("the name must not be empty")
  case Nul extends SinkNameRule("the name has a NUL character")
  case Control extends SinkNameRule("the name has a control character")

/** A text that is no sink name, and the rule that it breaks. */
final case class SinkNameError(input: String, rule: SinkNameRule) derives CanEqual:
  /** Text for people. The input is quoted and escaped. */
  def message: String = s"Invalid sink name ${Quoted.text(input)}: ${rule.text}"

opaque type SinkName = String
object SinkName:
  /** A name with at least one visible character and no control character. */
  def parse(text: String): Result[SinkNameError, SinkName] =
    text.find(_.isControl) match
      case Some('\u0000') => Result.fail(SinkNameError(text, SinkNameRule.Nul))
      case Some(_) => Result.fail(SinkNameError(text, SinkNameRule.Control))
      case None if text.isBlank => Result.fail(SinkNameError(text, SinkNameRule.Blank))
      case None => Result.succeed(text)
  val console: SinkName = "console"
  def file(id: SinkName): SinkName = "file." + id.value
  extension (name: SinkName) def value: String = name

/** One destination of a session. `render` is pure. `write` and `close` run one after the other on
  * the session writer.
  *
  * @param write
  *   Write one record with its rendered text. A failure stops the destination and leaves the other
  *   ones alone: `Abort.fail` with the fault, or any raised exception. `Emit.value` gives a fault
  *   that does not stop it, such as a failed deletion of an old file.
  * @param close
  *   Close the destination, one time. Its faults are as those of `write`, and a `CloseFile` fault
  *   stops the destination also when `Emit.value` gives it. So a later step of the close, such as
  *   the release of the ownership, can still give its fault.
  * @param rules
  *   the filter of this destination, or none for the filter of the session
  */
final case class Destination(
    target: SinkTarget,
    render: LogRecord => String,
    write: (LogRecord, String) => Destination.Step,
    close: () => Destination.Step = () => (),
    rules: Option[FilterRules] = None
)

object Destination:
  /** One step of a destination. A step that only runs effects is one too. */
  type Step = Unit < (Async & Abort[SinkFault] & Emit[SinkFault])

/** The destinations of a session that took one record, by their position in its reports. Two
  * destinations can have the same target. One that took a record can still fail to write it, which
  * only the report of the session shows.
  */
final private[lander] class Receipt private[logging] (takers: Vector[(Int, SinkTarget)]):
  /** The part for the destinations with `target`, or none when none of them took the record. */
  def at(target: SinkTarget): Option[Receipt] =
    Option(takers.filter(_._2 == target)).filter(_.nonEmpty).map(new Receipt(_))

  /** True when one of these destinations wrote each record that it took. `delivery` is the final
    * report of the session that gave this receipt.
    */
  def written(delivery: Delivery): Boolean = takers.exists { (i, _) =>
    val counts = delivery.destinations(i).counts
    counts.lost == 0 && counts.unsettled == 0
  }
private[lander] object Receipt:
  val none: Receipt = new Receipt(Vector.empty)

/** Admission, shutdown and sequence barriers share one short critical section. Only the worker
  * performs destination I/O, always outside that section.
  */
final class Session private (
    outputs: Vector[Destination],
    val filters: FilterSwitch,
    limits: Limits,
    observer: SinkFailure => Unit < Sync,
    finished: Promise[Unit, Any],
    closed: Promise[Delivery, Any]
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
  private val activeThreads = scala.collection.mutable.HashSet.empty[Thread]
  private var usedBytes = 0L
  private var count = 0

  /** The life of the session. It only goes forward. */
  private enum Stage:
    /** Events are taken. `idle` is the gate of the worker while it waits for the next one. */
    case Open(idle: Option[Ack])

    /** No event is taken any more, and the worker writes the ones that are left. */
    case Closing

    /** The close gave its report. Only the count of events that came too late can grow. */
    case Reported(phase: SessionPhase.Closed.type | SessionPhase.TimedOut.type)
  private var stage: Stage = Stage.Open(None)
  private def phase: SessionPhase = stage match
    case Stage.Open(_) => SessionPhase.Open
    case Stage.Closing => SessionPhase.Closing
    case Stage.Reported(end) => end
  private def open: Boolean = phase == SessionPhase.Open

  /** The counts and faults. Its phase is the one of `stage` only in a `snapshot`. */
  private var report =
    Delivery(SessionPhase.Open, outputs.map(output => DestinationReport(output.target)))
  private def snapshot: Delivery = report.copy(phase = phase)
  private def failed(i: Int): Boolean = report.destinations(i).failure.isDefined

  /** Change the report of one destination. A close that timed out interrupts the writer, whose last
    * steps can come after the final report. They do not change it.
    */
  private def update(i: Int)(change: DestinationReport => DestinationReport): Unit = stage match
    case Stage.Open(_) | Stage.Closing =>
      report =
        report.copy(destinations = report.destinations.updated(i, change(report.destinations(i))))
    case Stage.Reported(_) => ()
  private var worker = Option.empty[Fiber[Unit, Any]]
  private def wake(): Option[Ack] = stage match
    case Stage.Open(idle) =>
      stage = Stage.Open(None)
      idle
    case Stage.Closing | Stage.Reported(_) => None
  private def signal(p: Option[Ack]): Unit < Sync = p match
    case Some(ack) => ack.completeUnitDiscard
    case None => ()
  private def eligible(i: Int, c: Option[String], l: Level, rules: FilterRules): Boolean =
    !failed(i) && outputs(i).rules.getOrElse(rules).allows(c, l)
  private def count(i: Int)(change: SinkCounts => SinkCounts): Unit =
    update(i)(sink => sink.copy(counts = change(sink.counts)))
  private def stop(i: Int, fault: SinkFault): SinkFailure = synchronized {
    update(i)(_.stopped(fault))
    SinkFailure(outputs(i).target, fault)
  }
  private def halt(i: Int, fault: SinkFault): Unit < Sync =
    Sync.defer(stop(i, fault)).map(notifyObserver)
  private def warn(i: Int, fault: SinkFault): Unit < Sync =
    Sync
      .defer(synchronized(update(i)(_.copy(warning = Some(fault)))))
      .andThen(notifyObserver(SinkFailure(outputs(i).target, fault)))
  private def notifyObserver(issue: SinkFailure): Unit < Sync =
    Session.activeSessions.get.map { active =>
      if active.contains(this) then ()
      else
        Session.activeSessions.let(active + this) {
          Abort.run[Throwable](Sync.defer(observer(issue))).unit
        }
    }
  private def lost(i: Int): Unit = synchronized(count(i)(_.failed))

  /** Count an accepted record for each destination that its filter selected. */
  private def accept(record: LogRecord, selected: Seq[Int]): Unit =
    report = report.copy(accepted = record.sequence)
    selected.foreach { i =>
      count(i)(_.taken)
      if failed(i) then lost(i)
    }

  /** What came of one event.
    *
    * @param wake
    *   the gate of the worker, when the worker waits
    * @param failures
    *   the destinations that could not render the event
    * @param took
    *   the destinations that the worker gives the event to
    */
  final private case class Admission(
      wake: Option[Ack] = None,
      failures: Vector[SinkFailure] = Vector.empty,
      took: Receipt = Receipt.none
  )
  private def admit(
      event: LogEvent,
      time: Instant,
      rules: FilterRules,
      ack: Ack
  ): Admission =
    val current = Thread.currentThread()
    synchronized {
      if activeThreads.contains(current) then
        report = report.copy(reentrant = report.reentrant + 1)
        Admission()
      else if !open then
        report = report.copy(rejected = report.rejected + 1)
        Admission()
      else
        val _ = activeThreads.add(current)
        try
          val record = LogRecord(report.accepted + 1, time, event)
          val selected = outputs.indices.filter(i =>
            outputs(i).rules.getOrElse(rules).allows(event.category, event.level)
          )
          val newFailures = Vector.newBuilder[SinkFailure]
          val lines = selected.iterator
            .filterNot(failed)
            .flatMap { i =>
              try Some(i -> outputs(i).render(record))
              catch
                case NonFatal(error) =>
                  newFailures += stop(i, SinkFault.raised(SinkOperation.Render, error))
                  None
            }
            .toVector
          val renderFailures = newFailures.result()
          if lines.isEmpty then
            if renderFailures.isEmpty then Admission(failures = renderFailures)
            else if count >= limits.events then
              report = report.copy(full = report.full + 1)
              Admission(failures = renderFailures)
            else
              accept(record, selected)
              Admission(failures = renderFailures)
          else
            val bytes = lines.iterator
              .map(_._2.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong)
              .sum
            if bytes > limits.record then
              report = report.copy(oversized = report.oversized + 1)
              Admission(failures = renderFailures)
            else if count >= limits.events || bytes > limits.bytes - usedBytes then
              report = report.copy(full = report.full + 1)
              Admission(failures = renderFailures)
            else
              accept(record, selected)
              pending = pending.enqueue(Work(record, lines, bytes, ack))
              last = Some(ack)
              count += 1
              usedBytes += bytes
              Admission(
                wake(),
                renderFailures,
                Receipt(lines.map((i, _) => i -> outputs(i).target))
              )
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
    def receive(event: LogEvent): Unit < Sync = take(event).unit

  private def take(event: LogEvent): Receipt < Sync =
    Session.activeSessions.get.map { active =>
      if active.contains(this) then
        Sync.defer(synchronized {
          report = report.copy(reentrant = report.reentrant + 1)
          Receipt.none
        })
      else
        for
          rules <- filters.get
          now <- Clock.now
          ack <- Promise.init[Unit, Any]
          // These two are one step, so an interrupt of this fiber cannot come between them. `admit`
          // takes the gate of the worker. If nobody opened it, the worker would sleep for good.
          admission <- Sync.Unsafe.defer {
            val taken = admit(event, now, rules, ack)
            taken.wake.foreach(_.unsafe.completeUnitDiscard())
            taken
          }
          _ <- Kyo.foreachDiscard(admission.failures)(notifyObserver)
        yield admission.took
    }

  /** Log `record`, and tell which destinations took it. */
  private[lander] def offer(record: Diagnostic): Receipt < Sync =
    AtomicRef.init(Receipt.none).map { took =>
      val receipt: Logger = new Logger:
        override def enabled(level: Level) = logger.enabled(level)
        def receive(event: LogEvent) = take(event).map(took.set)
      receipt.diagnostic(record).andThen(took.get)
    }

  /** The counts and faults now. */
  def status: Delivery < Sync = Sync.defer(synchronized(snapshot))

  /** Run a step of the destination `i`. It gives true when the step had no stopping fault. */
  private def attempt(i: Int, operation: SinkOperation, emitted: SinkFault => Unit < Sync)(
      step: => Destination.Step
  ): Boolean < Async =
    def stopped(fault: SinkFault): Boolean < Sync = halt(i, fault).andThen(false)
    Abort
      .run[SinkFault](Emit.runForeach[SinkFault](Async.defer(step))(emitted))
      .map {
        case Result.Success(_) => true
        case Result.Failure(fault) => stopped(fault)
        case Result.Panic(error) => stopped(SinkFault.raised(operation, error))
      }

  private def deliver(work: Work): Unit < Async =
    Kyo
      .foreachDiscard(work.lines) { (i, line) =>
        Sync.defer(synchronized(failed(i))).map { alreadyFailed =>
          if alreadyFailed then Sync.defer(lost(i))
          else
            attempt(i, SinkOperation.Write, warn(i, _))(outputs(i).write(work.record, line)).map {
              wrote =>
                if wrote then Sync.defer(synchronized(count(i)(_.wrote)))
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
            case Stage.Closing | Stage.Reported(_) => None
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
                attempt(
                  i,
                  SinkOperation.CloseFile,
                  fault =>
                    if fault.operation == SinkOperation.CloseFile then halt(i, fault)
                    else warn(i, fault)
                )(outputs(i).close()).unit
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

  /** Wait until each record that the session accepted before is written or lost, or until the time
    * limit of the session. A close that timed out ends the wait at once.
    */
  def drain: Delivery < Async = Sync
    .defer(synchronized(stage match
      case Stage.Reported(_) => None
      case Stage.Open(_) | Stage.Closing => last))
    .map {
      case Some(ack) =>
        await(ack).map { ok =>
          status
            .map(now => if ok || now.timedOut then now else now.copy(phase = SessionPhase.Overdue))
        }
      case None => status
    }

  private def freeze(acknowledged: Boolean): (Delivery, Vector[Ack]) = synchronized {
    stage = Stage.Reported(if acknowledged then SessionPhase.Closed else SessionPhase.TimedOut)
    val abandoned =
      if acknowledged then Vector.empty
      else
        val collected =
          (inFlight.map(_.done).toVector ++ pending.map(_.done) ++ last.toVector).distinct
        inFlight = None
        pending = Queue.empty
        last = None
        collected
    (snapshot, abandoned)
  }

  /** Take no event any more, write the accepted ones within the time limit, close the destinations
    * and give the final report. Each call gives the same report. The first closer owns the only
    * deadline. Interrupted waiters cannot strand the rest.
    */
  def close: Delivery < Async = Async.uninterruptible {
    Sync.defer {
      val leader = synchronized {
        stage match
          case Stage.Open(idle) =>
            stage = Stage.Closing
            Some(idle)
          case Stage.Closing | Stage.Reported(_) => None
      }
      leader match
        case None => closed.get
        case Some(p) =>
          signal(p).andThen(await(finished)).map { ok =>
            Sync.defer(freeze(ok)).map { case (end, abandoned) =>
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
                .andThen(closed.completeDiscard(Result.succeed(end)))
                .map(_ => end)
            }
          }
      end match
    }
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
      closed <- Promise.init[Delivery, Any]
      session = new Session(outputs, filters, limits, observer, done, closed)
      managed <- Scope.acquireRelease(session.start.map(_ => session))(_.close.unit)
    yield managed
end Session
