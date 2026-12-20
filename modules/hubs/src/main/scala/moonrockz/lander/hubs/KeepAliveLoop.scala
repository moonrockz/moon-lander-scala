package moonrockz.lander.hubs

import kyo.*
import moonrockz.lander.signalr.*

/** Event fired when a `KeepAlive` timer reaches a deadline on Kyo `Clock`. */
enum KeepAliveEvent derives CanEqual:
  case SendPing
  case TimedOut
  case HandshakeTimedOut

/** Kyo `Clock` driver for pure `KeepAlive` timer decisions.
  *
  * Reads the current instant from `Clock.now`, sleeps via `Async.sleep` until the exact next
  * boundary, and yields the resulting `KeepAliveEvent` without wall-clock dependencies — compatible
  * with `Clock.withTimeControl`.
  */
object KeepAliveLoop:
  /** Wait on Kyo `Clock` until `readState` reaches `SendPing`, `TimedOut`, or `HandshakeTimedOut`.
    */
  def awaitNext(readState: => KeepAlive < Sync): KeepAliveEvent < Async =
    def loop: KeepAliveEvent < Async =
      for
        now <- Clock.now
        nowMs = now.toJava.toEpochMilli
        state <- readState
        event <- (state.action(nowMs) match
          case TimerAction.SendPing => KeepAliveEvent.SendPing
          case TimerAction.TimedOut => KeepAliveEvent.TimedOut
          case TimerAction.HandshakeTimedOut => KeepAliveEvent.HandshakeTimedOut
          case TimerAction.WaitUntil(untilMillis) =>
            val waitMillis = math.max(1L, untilMillis - nowMs)
            Async.sleep(waitMillis.millis).andThen(loop)
        ): KeepAliveEvent < Async
      yield event
    loop
  end awaitNext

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
