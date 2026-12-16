package moonrockz.lander.logging

import kyo.{Abort, Async, Clock, Duration, Fiber, Instant, Kyo, Result, Scope, Sync, Timeout, <}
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
  def file(stem: Stem): SinkName = "file." + stem.value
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
    timedOut: Boolean = false
):
  def successful: Boolean = failures.isEmpty && !timedOut && full == 0 && oversized == 0

/** Admission, shutdown and sequence barriers share one short critical section. Only the worker
  * performs destination I/O, always outside that section.
  */
final class Session private (
    outputs: Vector[Destination],
    val filters: FilterSwitch,
    limits: Limits,
    finished: Promise[Unit, Any]
):
  private type Ack = Promise[Unit, Any]
  final private case class Work(
      record: LogRecord,
      lines: Vector[(Int, String)],
      bytes: Long,
      done: Ack
  )
  private var pending = Queue.empty[Work]
  private var waiting = Option.empty[Ack]
  private var last = Option.empty[Ack]
  private var failed = Set.empty[Int]
  private var usedBytes = 0L
  private var count = 0
  private var open = true
  private var report = Delivery()
  private var worker = Option.empty[Fiber[Unit, Any]]
  private def wake(): Option[Ack] =
    val p = waiting
    waiting = None
    p
  private def signal(p: Option[Ack]): Unit < Sync = p match
    case Some(ack) => ack.completeUnitDiscard
    case None => ()
  private def eligible(i: Int, c: Option[String], l: Level, rules: FilterRules): Boolean =
    !failed(i) && outputs(i).rules.getOrElse(rules).allows(c, l)
  private def failure(i: Int, op: Operation): Unit = synchronized {
    if op != Operation.Retention then failed += i
    val issue = SinkFailure(outputs(i).name, op)
    if !report.failures.contains(issue) then
      report = report.copy(failures = report.failures :+ issue)
  }
  private def lost(i: Int): Unit = synchronized {
    val key = outputs(i).name
    report = report.copy(undelivered =
      report.undelivered.updated(key, report.undelivered.getOrElse(key, 0L) + 1)
    )
  }
  private def admit(event: LogEvent, time: Instant, rules: FilterRules, ack: Ack): Option[Ack] =
    synchronized {
      if !open then
        report = report.copy(rejected = report.rejected + 1)
        None
      else
        val record = LogRecord(report.accepted + 1, time, event)
        val selected = outputs.indices.filter(i =>
          outputs(i).rules.getOrElse(rules).allows(event.category, event.level)
        )
        val lines = selected.iterator
          .filterNot(failed)
          .flatMap { i =>
            try Some(i -> outputs(i).render(record))
            catch
              case NonFatal(_) =>
                failure(i, Operation.Render)
                None
          }
          .toVector
        val bytes = lines.iterator
          .map(_._2.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong)
          .sum
        if lines.isEmpty then None
        else if bytes > limits.record then
          report = report.copy(oversized = report.oversized + 1)
          None
        else if count >= limits.events || bytes > limits.bytes - usedBytes then
          report = report.copy(full = report.full + 1)
          None
        else
          selected.filter(failed).foreach(lost)
          report = report.copy(accepted = record.sequence)
          pending = pending.enqueue(Work(record, lines, bytes, ack))
          last = Some(ack)
          count += 1
          usedBytes += bytes
          wake()
        end if
    }

  val logger: Logger = new Logger:
    override def enabled(level: Level) = enabledFor(None, level)
    override def enabledFor(category: Option[String], level: Level) = filters.get.map { rules =>
      Session.this.synchronized(
        open && outputs.indices.exists(i => eligible(i, category, level, rules))
      )
    }
    def receive(event: LogEvent): Unit < Sync =
      for
        rules <- filters.get
        now <- Clock.now
        ack <- Promise.init[Unit, Any]
        _ <- signal(admit(event, now, rules, ack))
      yield ()

  def status: Delivery < Sync = Sync.defer(synchronized(report))
  private def attempt(i: Int, op: Operation)(body: => Unit < Async): Unit < Async =
    Abort.run[Throwable](Async.defer(body)).map {
      case Result.Success(_) =>
        synchronized {
          if op == Operation.Write then report = report.copy(written = report.written + 1)
        }
      case _ => failure(i, op)
    }

  private def deliver(work: Work): Unit < Async =
    Kyo
      .foreachDiscard(work.lines) { (i, line) =>
        if synchronized(failed(i)) then lost(i)
        else
          attempt(i, Operation.Write)(outputs(i).write(work.record, line)).map { _ =>
            if synchronized(failed(i)) then lost(i)
            else attempt(i, Operation.Retention)(outputs(i).maintain())
          }
      }
      .map { _ =>
        synchronized {
          count -= 1
          usedBytes -= work.bytes
        }
        work.done.completeUnitDiscard
      }

  private def loop: Unit < Async = Promise.init[Unit, Any].map { gate =>
    val next = synchronized {
      pending.dequeueOption match
        case Some((w, q)) =>
          pending = q
          Some(deliverLater(w))
        case None if open =>
          waiting = Some(gate)
          Some(gate.get)
        case None => None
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
              .foreachDiscard(outputs.indices)(i => attempt(i, Operation.Close)(outputs(i).close()))
              .map(_ => finished.completeUnitDiscard)
          )
          .map(_ => loop)
      })
      .map(f => synchronized { worker = Some(f) })

  private def await(ack: Ack, closing: Boolean): Delivery < Async =
    Abort.run[Timeout](Async.timeout(limits.deadline)(ack.uninterruptible.map(_.get))).map {
      case Result.Success(_) => status
      case _ if closing =>
        val active = synchronized {
          report = report.copy(timedOut = true)
          worker
        }
        active match
          case Some(f) => f.interrupt.map(_ => status)
          case None => status
      case _ => status.map(_.copy(timedOut = true))
    }
  def drain: Delivery < Async = Sync.defer(synchronized(last)).map {
    case Some(ack) => await(ack, false)
    case None => status
  }
  def close: Delivery < Async = Sync.defer {
    val p = synchronized {
      open = false
      wake()
    }
    signal(p).map(_ => if synchronized(report.timedOut) then status else await(finished, true))
  }
end Session

object Session:
  def open(
      outputs: Vector[Destination],
      rules: FilterRules = FilterRules(),
      limits: Limits = Limits.standard
  ): Session < (Scope & Sync) =
    for
      filters <- FilterSwitch.init(rules)
      done <- Promise.init[Unit, Any]
      session = new Session(outputs, filters, limits, done)
      managed <- Scope.acquireRelease(session.start.map(_ => session))(_.close.unit)
    yield managed
