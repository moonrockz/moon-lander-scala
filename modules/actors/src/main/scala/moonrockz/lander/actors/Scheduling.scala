package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

final case class InvalidMessageCount(input: Int)
opaque type MessageCount = Int
object MessageCount:
  val one: MessageCount = 1
  def of(n: Int): Result[InvalidMessageCount, MessageCount] =
    if n > 0 then Result.succeed(n) else Result.fail(InvalidMessageCount(n))
  extension (count: MessageCount) def value: Int = count

/** A fresh lazy sequence per consumer. The maximum also caps the first delay. */
final class ActorSchedule private (
    first: TimeLimit,
    maximum: TimeLimit,
    limit: Option[MessageCount]
):
  def upTo(count: MessageCount): ActorSchedule =
    new ActorSchedule(first, maximum, Some(limit.filter(_.value < count.value).getOrElse(count)))
  def delays: Iterator[TimeLimit] =
    val sequence = Iterator.iterate(first) { delay =>
      if delay.millis > maximum.millis - delay.millis then maximum
      else TimeLimit.ofMillis(delay.millis * 2L).getOrElse(maximum)
    }
    limit.fold(sequence)(n => sequence.take(n.value))
object ActorSchedule:
  def fixed(delay: TimeLimit): ActorSchedule = new ActorSchedule(delay, delay, None)
  def exponential(first: TimeLimit, maximum: TimeLimit): ActorSchedule =
    new ActorSchedule(if first.millis > maximum.millis then maximum else first, maximum, None)

enum CancelOutcome:
  case Stopped, AlreadyFired

trait ActorTimer:
  /** Stop further sends. AlreadyFired means the final message was admitted. */
  def cancel: CancelOutcome < Async

  /** Wait for the timer to finish without cancelling it. */
  def join: Unit < Async

trait ActorTimers[K, M]:
  /** Replace this key and remove the previous generation’s queued messages. */
  def startRepeated(key: K, schedule: ActorSchedule, message: M): Unit < Sync

  /** Replace the key with a single delayed send to the owning actor. */
  final def startSingle(key: K, delay: TimeLimit, message: M): Unit < Sync =
    startRepeated(key, ActorSchedule.fixed(delay).upTo(MessageCount.one), message)

  /** Cancel the keyed schedule and invalidate any queued or blocked ticks. */
  def cancel(key: K): Unit < Sync

final private[actors] class AdmissionMarker:
  @volatile private var admitted = false
  def record(): Unit = admitted = true
  def outcome: CancelOutcome =
    if admitted then CancelOutcome.AlreadyFired else CancelOutcome.Stopped

private[actors] object Scheduled:
  /** Capture the first alarm before forking. Later delays begin only after admission. */
  def prepare(
      schedule: ActorSchedule
  )(send: Boolean => Unit < (Async & Abort[ActorError])): (() => Boolean < Async) < Sync =
    Sync.defer {
      val delays = schedule.delays
      def loop(left: Duration): Boolean < Async =
        Async.sleep(left).andThen(Abort.run[ActorError](send(!delays.hasNext))).map {
          case Result.Failure(ActorError.Closed) => false
          case Result.Success(_) if delays.hasNext => loop(delays.next().toKyoDuration)
          case Result.Success(_) => true
          case _ => false
        }
      Clock.deadline(delays.next().toKyoDuration).map(d => () => d.timeLeft.map(loop))
    }

  def scoped[M](
      ref: ActorRef[M],
      schedule: ActorSchedule,
      message: M
  ): ActorTimer < (Sync & Scope) =
    Sync.defer {
      val marker = new AdmissionMarker
      prepare(schedule)(last => if last then ref.sendFinal(message, marker) else ref.send(message))
        .map { run =>
          Fiber.init(run()).map { task =>
            new ActorTimer:
              def cancel = task.interruptAwait.map(_ => marker.outcome)
              def join = task.uninterruptible.map(_.getResult.unit)
          }
        }
    }
end Scheduled
