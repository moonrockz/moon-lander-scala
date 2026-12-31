package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit
import scala.collection.immutable.Queue

enum TestEnd:
  case Wait, Expire, Close

enum TestOutcome[+A]:
  case Finished(value: A)
  case Waiting, MailboxClosed

final case class TestRun[M, A](outcome: TestOutcome[A], remaining: Vector[M]):
  def result: Maybe[A] = outcome match
    case TestOutcome.Finished(a) => Present(a)
    case _ => Absent

object ReceiveTest:
  def runTest[M, A](
      program: Receive[M, A],
      messages: Vector[M],
      atEnd: TestEnd = TestEnd.Wait
  ): TestRun[M, A] < Receive.Effects =
    Sync.defer {
      val input = new FixedInput(Queue.from(messages), atEnd)
      Receive.run(program, input).map(outcome => TestRun(outcome, input.remaining))
    }

  def runMessages[M, A](program: Receive[M, A], messages: Vector[M]): Maybe[A] < Receive.Effects =
    runTest(program, messages).map(_.result)

  def runScript[M, A](
      program: Receive[M, A],
      steps: Vector[ScriptStep[M]]
  ): TestRun[M, A] < Receive.Effects =
    ActorTestClock.run(clock => runScript(program, steps, clock))

  def runScript[M, A](
      program: Receive[M, A],
      steps: Vector[ScriptStep[M]],
      clock: ActorTestClock
  ): TestRun[M, A] < Receive.Effects =
    script(program, steps, clock, None)

  def runScript[M, A](
      program: Receive[M, A],
      steps: Vector[ScriptStep[M]],
      clock: ActorTestClock,
      barrier: WorkBarrier
  ): TestRun[M, A] < Receive.Effects =
    script(program, steps, clock, Some(barrier))

  private def script[M, A](
      program: Receive[M, A],
      steps: Vector[ScriptStep[M]],
      clock: ActorTestClock,
      barrier: Option[WorkBarrier]
  ): TestRun[M, A] < Receive.Effects =
    Sync.defer {
      val input = new ScriptInput(steps, clock, barrier)
      Receive.run(program, input).map(outcome => TestRun(outcome, input.remaining))
    }
end ReceiveTest

abstract private class Transcript[M](initial: Queue[M], end: TestEnd) extends ReceiveInput[M]:
  protected var queue = initial
  def remaining: Vector[M] = queue.toVector

  protected def waitForInput[A](
      due: Option[WaitBudget],
      resume: => Reading[A] < Receive.Effects
  ): Reading[A] < Receive.Effects

  def read[A](request: Read[M, A], due: Option[WaitBudget]): Reading[A] < Receive.Effects =
    request match
      case Read.First() =>
        queue.dequeueOption match
          case Some((m, rest)) =>
            queue = rest
            Reading.Value(m)
          case None => waitForInput(due, read(request, due))
      case Read.Poll() =>
        queue.dequeueOption match
          case Some((m, rest)) =>
            queue = rest
            Reading.Value(Present(m))
          case None if end == TestEnd.Close => Reading.Closed
          case None => Reading.Value(Absent)
      case Read.Select(choose) =>
        def scan(prefix: Queue[M], tail: Queue[M]): Reading[A] < Receive.Effects =
          tail.dequeueOption match
            case None => waitForInput(due, scan(prefix, queue.drop(prefix.size)))
            case Some((m, rest)) =>
              choose(m).map {
                case Absent => scan(prefix.enqueue(m), rest)
                case Present(value) =>
                  queue = prefix ++ rest
                  Reading.Value(value)
              }
        scan(Queue.empty, queue)
end Transcript

final private class FixedInput[M](initial: Queue[M], end: TestEnd) extends Transcript(initial, end):
  protected def waitForInput[A](
      due: Option[WaitBudget],
      resume: => Reading[A] < Receive.Effects
  ): Reading[A] < Receive.Effects =
    (end, due) match
      case (TestEnd.Close, _) => Reading.Closed
      case (TestEnd.Expire, Some(at)) =>
        charge(at.remaining(spent))
        Reading.Expired
      case _ => Reading.Waiting

enum ScriptStep[+M]:
  case Deliver(message: M)
  case Advance(by: TimeLimit)

/** Coordinate the first asynchronous step with a known operation. Once registered, it must be able
  * to finish within the supplied virtual interval. Observers must not advance time.
  */
final case class WorkBarrier(
    limit: TimeLimit,
    registered: () => Unit < Async,
    afterAdvance: () => Unit < Async = () => ()
)

final private class ScriptInput[M](
    steps: Vector[ScriptStep[M]],
    clock: ActorTestClock,
    barrier: Option[WorkBarrier]
) extends Transcript[M](Queue.empty, TestEnd.Wait):
  import ScriptStep.*
  private var pending = steps.toList
  private var nextWork = barrier

  private def deliver(): Unit =
    val (batch, rest) = pending.span {
      case Deliver(_) => true
      case _ => false
    }
    queue = queue.enqueueAll(batch.collect { case Deliver(m) => m })
    pending = rest

  deliver()

  // Only whole-millisecond script intervals and limits participate in these splits.
  private def advance(maximum: Option[Duration]): Option[Duration] < Async =
    deliver()
    pending match
      case Advance(by) :: tail =>
        val total = by.toKyoDuration
        val delta = maximum.fold(total)(total.min)
        def limit(d: Duration) =
          TimeLimit.fromKyo(d).getOrElse(sys.error("invalid script interval"))
        pending = if delta == total then tail else Advance(limit(total.minusOrZero(delta))) :: tail
        clock.advance(limit(delta)).andThen(Some(delta))
      case _ => None

  override def read[A](request: Read[M, A], due: Option[WaitBudget]): Reading[A] < Receive.Effects =
    deliver()
    super.read(request, due)

  protected def waitForInput[A](
      due: Option[WaitBudget],
      resume: => Reading[A] < Receive.Effects
  ): Reading[A] < Receive.Effects =
    advance(due.map(_.remaining(spent))).map {
      case None => Reading.Waiting
      case Some(elapsed) =>
        charge(elapsed)
        if due.exists(_.remaining(spent) == Duration.Zero) then Reading.Expired
        else
          deliver()
          resume
    }

  override def work[A](body: => A < Receive.Effects): Maybe[A] < Receive.Effects =
    val sync = nextWork
    nextWork = None
    val alarms = new ScriptAlarms(clock)
    // Scope joins the work on exhaustion. External interruption may detach the scope drain,
    // so also withdraw its registrations synchronously before the interrupted driver returns.
    Sync.ensure(Sync.defer(alarms.close())) {
      Scope.run {
        Fiber
          .init[Throwable, A, Any, Any](ScriptAlarms.current.let(Some(alarms))(Async.defer(body)))
          .map { task =>
            def finish = task.get.map(Present(_))
            def drive(maximum: Option[Duration]): Maybe[A] < Receive.Effects =
              task.poll.map {
                case Present(_) => finish
                case Absent =>
                  val boundary = alarms.remaining
                  val left = boundary.fold(maximum)(d => Some(maximum.fold(d)(_.min(d))))
                  advance(left).map {
                    case None => Absent
                    case Some(elapsed) =>
                      sync.fold[Unit < Async](())(_.afterAdvance()).andThen {
                        if maximum.contains(elapsed) then finish
                        else if boundary.contains(elapsed) || left.isEmpty then awaitWork
                        else drive(maximum.map(_.minusOrZero(elapsed)))
                      }
                  }
              }

            def awaitWork: Maybe[A] < Receive.Effects =
              task.uninterruptible.map { observer =>
                Async
                  .raceFirst[Nothing, Unit, Any](
                    observer.getResult.unit,
                    alarms.await,
                    clock.awaitSleeper
                  )
                  .andThen(drive(None))
              }

            sync match
              case None => awaitWork
              case Some(barrier) =>
                task.uninterruptible.map { observer =>
                  Async
                    .raceFirst[Nothing, Unit, Any](observer.getResult.unit, barrier.registered())
                    .andThen(drive(Some(barrier.limit.toKyoDuration)))
                }
          }
      }
    }
  end work
end ScriptInput

/** Observe only this work fiber's actor waits. All transitions use the clock monitor, including
  * closing during registration. A new wait after a wake gets its own notification.
  */
private[actors] object ScriptAlarms:
  val current = Local.init[Option[ScriptAlarms]](None)

final private[actors] class ScriptAlarms(val clock: ActorTestClock):
  private enum State:
    case Open(active: Map[Alarm, Duration])
    case Waiting(gate: Fiber.Promise[Unit, Any])
    case Closed
  private var state = State.Open(Map.empty)

  def add(alarm: Alarm, due: Duration)(using AllowUnsafe): Unit = clock.synchronized {
    state match
      case State.Closed => alarm.release()
      case State.Open(active) => state = State.Open(active.updated(alarm, due))
      case State.Waiting(gate) =>
        state = State.Open(Map(alarm -> due))
        gate.unsafe.completeUnitDiscard()
  }

  def release(alarm: Alarm): Unit = clock.synchronized {
    state match
      case State.Open(active) if active.contains(alarm) =>
        state = State.Open(active.removed(alarm))
        alarm.release()
      case _ => ()
  }

  def remaining: Option[Duration] = clock.synchronized {
    state match
      case State.Open(active) =>
        active.valuesIterator.minByOption(_.toNanos).map(_.minusOrZero(clock.instant))
      case _ => None
  }

  def await: Unit < Async = Sync.Unsafe.defer {
    clock.synchronized {
      state match
        case State.Waiting(_) => install()
        case State.Open(active) if active.isEmpty => install()
        case _ => ()
    }
  }

  private def install()(using AllowUnsafe): Unit < Async =
    val gate = Fiber.Promise.Unsafe.init[Unit, Any]().safe
    state = State.Waiting(gate)
    gate.get

  def close(): Unit = clock.synchronized {
    state match
      case State.Open(active) =>
        state = State.Closed
        active.keysIterator.foreach(_.release())
      case _ => state = State.Closed
  }
end ScriptAlarms
