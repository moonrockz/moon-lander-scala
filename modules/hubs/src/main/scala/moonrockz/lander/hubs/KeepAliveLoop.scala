package moonrockz.lander.hubs

import kyo.*
import moonrockz.lander.signalr.*

/** Event fired when a `KeepAlive` timer reaches a deadline on Kyo `Clock`. */
enum KeepAliveEvent derives CanEqual:
  case SendPing
  case TimedOut
  case HandshakeTimedOut

/** Wake signal that interrupts an in-progress `KeepAliveLoop` wait when state updates may advance
  * the next timer deadline (for example when handshake completion switches from a longer handshake
  * timeout to a shorter keep-alive interval or peer timeout).
  */
final class KeepAliveSignal private (
    private val ref: AtomicRef[Fiber.Promise[Unit, Any]]
):
  private[hubs] def current: Fiber.Promise[Unit, Any] < Sync = ref.get

  /** Wake any timer currently waiting on this signal so it recomputes its deadline immediately. */
  def notifyChanged: Unit < Sync =
    for
      fresh <- Fiber.Promise.init[Unit, Any]
      prev <- ref.getAndSet(fresh)
      _ <- prev.completeUnitDiscard
    yield ()

object KeepAliveSignal:
  /** Create a fresh wake signal for `KeepAliveLoop.awaitNext`. */
  def init: KeepAliveSignal < Sync =
    for
      initial <- Fiber.Promise.init[Unit, Any]
      ref <- AtomicRef.init(initial)
    yield new KeepAliveSignal(ref)

/** Kyo `Clock` driver for pure `KeepAlive` timer decisions.
  *
  * Reads the current instant from `Clock.now`, sleeps until the exact next boundary, and yields the
  * resulting `KeepAliveEvent` without wall-clock dependencies — compatible with
  * `Clock.withTimeControl`.
  */
object KeepAliveLoop:
  /** Wait on Kyo `Clock` until `readState` reaches `SendPing`, `TimedOut`, or `HandshakeTimedOut`.
    */
  def awaitNext(readState: => KeepAlive < Sync): KeepAliveEvent < Async =
    KeepAliveSignal.init.map(signal => awaitNext(readState, signal))

  /** Wait on Kyo `Clock` until `readState` reaches a terminal timer event, waking and recomputing
    * the wait deadline whenever `signal.notifyChanged` fires.
    */
  def awaitNext(
      readState: => KeepAlive < Sync,
      signal: KeepAliveSignal
  ): KeepAliveEvent < Async =
    def loop: KeepAliveEvent < Async =
      for
        // Capture the current wake promise BEFORE reading state so concurrent updates never lose a wake.
        wake <- signal.current
        now <- Clock.now
        nowMs = now.toJava.toEpochMilli
        state <- readState
        event <- (state.action(nowMs) match
          case TimerAction.SendPing => KeepAliveEvent.SendPing
          case TimerAction.TimedOut => KeepAliveEvent.TimedOut
          case TimerAction.HandshakeTimedOut => KeepAliveEvent.HandshakeTimedOut
          case TimerAction.WaitUntil(untilMillis) =>
            pauseFor(math.max(1L, untilMillis - nowMs), nowMs, wake).andThen(loop)
        ): KeepAliveEvent < Async
      yield event
    loop
  end awaitNext

  /** Sleep for `waitMillis`, or return early when `wake` completes or when the clock already moved
    * past `readAtMillis`, the time that `waitMillis` was computed from.
    *
    * `Async.timeout` arms the timer before it runs its body. So a clock that moves before the timer
    * is armed is seen by the body, and a clock that moves after that fires the timer. Without the
    * check, the timer would be late by the time that passed between the read and the sleep.
    */
  private def pauseFor(
      waitMillis: Long,
      readAtMillis: Long,
      wake: Fiber.Promise[Unit, Any]
  ): Unit < Async =
    Abort
      .run[Timeout](
        Async.timeout(waitMillis.millis)(
          Clock.now.map { armedAt =>
            if armedAt.toJava.toEpochMilli > readAtMillis then ()
            else
              for
                // The end of the timeout interrupts the wait, and an interrupt completes the
                // promise that is waited on. `wake` is shared, so the wait is on its own promise.
                woken <- Fiber.Promise.init[Unit, Any]
                _ <- wake.onComplete(_ => woken.completeUnitDiscard)
                _ <- woken.get
              yield ()
          }
        )
      )
      .unit

  private[hubs] def modifyRef[A, B](ref: AtomicRef[A])(f: A => (A, B)): B < Sync =
    def loop: B < Sync =
      ref.get.map { cur =>
        val (next, out) = f(cur)
        ref.compareAndSet(cur, next).map {
          case true => out
          case false => loop
        }
      }
    loop

  private[hubs] def updateRef[A](ref: AtomicRef[A])(f: A => A): Unit < Sync =
    ref.updateAndGet(f).unit
end KeepAliveLoop
