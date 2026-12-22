package moonrockz.lander.signalr

import moonrockz.lander.core.TimeLimit

/** Timer decision computed by `KeepAlive` at a given millisecond timestamp. */
enum TimerAction derives CanEqual:
  /** Wait until `untilMillis` before the next timer deadline. */
  case WaitUntil(untilMillis: Long)

  /** Send a SignalR `Ping` message because the keep-alive interval elapsed. */
  case SendPing

  /** End the connection because the peer sent nothing within the peer timeout. */
  case TimedOut

  /** End the connection because no handshake completed within the handshake timeout. */
  case HandshakeTimedOut

/** Pure, immutable SignalR keep-alive and timeout decision state machine.
  *
  * Operates on explicit millisecond timestamps so tests can evaluate exact boundaries with zero
  * real-time sleeps, and Kyo shells can drive it via `kyo.Clock`.
  */
final case class KeepAlive private (
    interval: TimeLimit,
    timeout: TimeLimit,
    handshakeTimeout: TimeLimit,
    openedAtMillis: Long,
    handshakeDone: Boolean,
    lastSentMillis: Long,
    lastReceivedMillis: Long
) derives CanEqual:
  /** Record that this endpoint sent a frame at `nowMillis`. */
  def sent(nowMillis: Long): KeepAlive =
    copy(lastSentMillis = nowMillis)

  /** Record that this endpoint received a frame from the peer at `nowMillis`. */
  def received(nowMillis: Long): KeepAlive =
    copy(lastReceivedMillis = nowMillis)

  /** Record that the SignalR handshake completed at `nowMillis`. */
  def handshakeCompleted(nowMillis: Long): KeepAlive =
    copy(handshakeDone = true, lastReceivedMillis = nowMillis)

  /** Compute the action due at `nowMillis`. Timeout always takes precedence over `SendPing`. */
  def action(nowMillis: Long): TimerAction =
    if !handshakeDone then
      val deadline = openedAtMillis + handshakeTimeout.millis.toLong
      if nowMillis >= deadline then TimerAction.HandshakeTimedOut
      else TimerAction.WaitUntil(deadline)
    else
      val timeoutAt = lastReceivedMillis + timeout.millis.toLong
      if nowMillis >= timeoutAt then TimerAction.TimedOut
      else
        val pingAt = lastSentMillis + interval.millis.toLong
        if nowMillis >= pingAt then TimerAction.SendPing
        else TimerAction.WaitUntil(math.min(pingAt, timeoutAt))
end KeepAlive

object KeepAlive:
  /** Create initial keep-alive state for a connection opened at `openedAtMillis`. */
  def create(
      openedAtMillis: Long,
      interval: TimeLimit = SignalRTimeDefaults.KeepAlive,
      timeout: TimeLimit = SignalRTimeDefaults.ClientTimeout,
      handshakeTimeout: TimeLimit = SignalRTimeDefaults.HandshakeTimeout
  ): KeepAlive =
    KeepAlive(
      interval = interval,
      timeout = timeout,
      handshakeTimeout = handshakeTimeout,
      openedAtMillis = openedAtMillis,
      handshakeDone = false,
      lastSentMillis = openedAtMillis,
      lastReceivedMillis = openedAtMillis
    )
end KeepAlive
