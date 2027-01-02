package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Snapshot size. A send limit, unlike a size, must be strictly positive. */
opaque type ActorCount = Int
object ActorCount:
  val zero: ActorCount = 0
  given CanEqual[ActorCount, ActorCount] = CanEqual.derived
  given Ordering[ActorCount] = Ordering.Int
  def sizeOf(items: Iterable[?]): ActorCount = items.size
  extension (count: ActorCount)
    def value: Int = count
    def increment: ActorCount = if count == Int.MaxValue then Int.MaxValue else count + 1

final case class InvalidMessageCount(input: Int)
opaque type MessageCount = Int
object MessageCount:
  val one: MessageCount = 1
  def of(n: Int): Result[InvalidMessageCount, MessageCount] =
    if n > 0 then Result.succeed(n) else Result.fail(InvalidMessageCount(n))
  extension (count: MessageCount) def value: Int = count

/** A fresh lazy sequence per consumer. The maximum also caps the first delay. */
final case class ActorSchedule private (
    private val form: ActorSchedule.Form,
    private val limit: Option[MessageCount]
):
  def upTo(count: MessageCount): ActorSchedule =
    new ActorSchedule(form, Some(limit.filter(_.value < count.value).getOrElse(count)))
  def delays: Iterator[TimeLimit] =
    val sequence = form match
      case ActorSchedule.Form.Fixed(delay) => Iterator.continually(delay)
      case ActorSchedule.Form.Exponential(first, maximum) =>
        Iterator.iterate(first) { delay =>
          if delay.millis > maximum.millis - delay.millis then maximum
          else TimeLimit.ofMillis(delay.millis * 2L).getOrElse(maximum)
        }
    limit.fold(sequence)(n => sequence.take(n.value))
end ActorSchedule
object ActorSchedule:
  private enum Form:
    case Fixed(delay: TimeLimit)
    case Exponential(first: TimeLimit, maximum: TimeLimit)
  def fixed(delay: TimeLimit): ActorSchedule = new ActorSchedule(Form.Fixed(delay), None)
  def exponential(first: TimeLimit, maximum: TimeLimit): ActorSchedule =
    val initial = if first.millis > maximum.millis then maximum else first
    new ActorSchedule(Form.Exponential(initial, maximum), None)

enum CancelOutcome:
  case Stopped, AlreadyFired

trait ActorTimer:
  /** Stop further sends. AlreadyFired means the final message was admitted. */
  def cancel: CancelOutcome < Async

  /** Wait for the timer to finish without cancelling it. */
  def join: Unit < Async

enum TimerStart:
  case Started, Closed

trait ActorTimers[K, M]:
  /** Number of running or still queued generations. */
  def keyCount: ActorCount < Sync

  /** Report a closed table when starting from a retained handle. */
  def tryStartRepeated(key: K, schedule: ActorSchedule, message: M): TimerStart < Sync

  /** Replace this key and remove the previous generation’s queued messages. */
  def startRepeated(key: K, schedule: ActorSchedule, message: M): Unit < Sync =
    tryStartRepeated(key, schedule, message).unit

  /** Replace the key with a single delayed send to the owning actor. */
  final def startSingle(key: K, delay: TimeLimit, message: M): Unit < Sync =
    startRepeated(key, ActorSchedule.fixed(delay).upTo(MessageCount.one), message)

  /** Cancel the keyed schedule and invalidate any queued or blocked ticks. */
  def cancel(key: K): Unit < Sync
end ActorTimers

/** One timer admission. Only the scheduler can issue this capability. */
final class TimerAdmission private[actors] (
    private[actors] val marker: Option[AdmissionMarker],
    private[actors] val alarm: Option[Alarm]
):
  def parked: Unit < Sync = Sync.defer(alarm.foreach(_.release()))
  def admitted: Unit < Sync = Sync.defer(marker.foreach(_.record()))

final private[actors] class AdmissionMarker:
  // two-state: the last message was admitted, or it was not. The marker holds nothing else.
  @volatile private var admitted = false
  def record(): Unit = admitted = true
  def outcome: CancelOutcome =
    if admitted then CancelOutcome.AlreadyFired else CancelOutcome.Stopped

private[actors] object Scheduled:
  type Worker = Fiber[Unit, Any]
  type Send = (Option[AdmissionMarker], Option[Alarm]) => Unit < (Async & Abort[ActorError])

  /** Arm inside the same step that installs ownership, before returning the handle. The worker
    * never holds the mailbox monitor while waiting for the clock.
    */
  final class Plan(
      clock: ActorClock,
      delays: Iterator[TimeLimit],
      first: TimeLimit,
      deadline: Clock.Deadline,
      ready: Fiber.Promise[Option[Alarm], Any],
      send: Send,
      failed: ActorError => Unit < Sync
  ):
    private val marker = new AdmissionMarker

    // Completion may race a rearm, even before the worker starts.
    private enum Slot:
      case Dormant, Stopped
      case Armed(alarm: Alarm)
    private var slot = Slot.Dormant
    private def arm(delay: TimeLimit)(using AllowUnsafe): Option[Alarm] = synchronized {
      clock.control.map { c =>
        val alarm = c.register(delay)
        slot match
          case Slot.Stopped => alarm.release()
          case Slot.Armed(previous) =>
            slot = Slot.Armed(alarm)
            previous.release()
          case Slot.Dormant => slot = Slot.Armed(alarm)
        alarm
      }
    }

    def stop(): Unit = synchronized {
      slot match
        case Slot.Armed(alarm) => alarm.release()
        case _ => ()
      slot = Slot.Stopped
    }

    def activate(task: Worker)(using AllowUnsafe): Unit =
      val initial = arm(first)
      task.unsafe.onComplete(_ => stop())
      ready.unsafe.completeDiscard(Result.succeed(initial))

    def run: Unit < Async = Clock.let(clock.underlying) {
      ready.get.map { initial =>
        def loop(current: Option[Alarm], wait: => Unit < Async): Unit < Async =
          wait.andThen {
            val last = Option.when(!delays.hasNext)(marker)
            Abort.run[ActorError](Async.defer(send(last, current))).map {
              case Result.Failure(ActorError.Closed) => ()
              case Result.Failure(error) => failed(error)
              case Result.Panic(cause) => failed(ActorError.Failed(cause))
              case Result.Success(_) if delays.hasNext =>
                val delay = delays.next()
                clock.control match
                  case None => loop(None, Async.sleep(delay.toKyoDuration))
                  case Some(_) =>
                    Sync.Unsafe.defer {
                      val next = arm(delay).get
                      loop(Some(next), next.await)
                    }
              case Result.Success(_) => ()
            }
          }
        loop(initial, initial.fold(deadline.timeLeft.map(Async.sleep(_)))(_.await))
      }
    }

    def handle(task: Worker): ActorTimer = new ActorTimer:
      def cancel = task.interruptAwait.map(_ => marker.outcome)
      def join = task.uninterruptible.map(_.getResult.unit)
  end Plan

  def prepare(
      clock: ActorClock,
      schedule: ActorSchedule,
      failed: ActorError => Unit < Sync = _ => ()
  )(
      send: Send
  ): Plan < Sync =
    Sync.defer {
      val delays = schedule.delays
      val first = delays.next()
      for
        deadline <- clock.underlying.deadline(first.toKyoDuration)
        ready <- Fiber.Promise.init[Option[Alarm], Any]
      yield new Plan(clock, delays, first, deadline, ready, send, failed)
    }

  def scoped[M](
      ref: ActorRef[M],
      schedule: ActorSchedule,
      message: M
  ): ActorTimer < (Sync & Scope) =
    ActorClock.current.map { clock =>
      prepare(clock, schedule)((last, alarm) =>
        ref.sendTick(message, new TimerAdmission(last, alarm))
      ).map { plan =>
        Fiber.init(plan.run).ensureMap { task =>
          import kyo.AllowUnsafe.embrace.danger
          plan.activate(task)
          plan.handle(task)
        }
      }
    }
end Scheduled
