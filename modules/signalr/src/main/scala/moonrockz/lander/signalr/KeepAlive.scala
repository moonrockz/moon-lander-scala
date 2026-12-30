package moonrockz.lander.signalr

import kyo.Instant
import moonrockz.lander.core.TimeLimit

/** Timer decision computed by `KeepAlive` at a given time. */
enum TimerAction derives CanEqual:
  /** Wait until the next timer deadline. */
  case WaitUntil(deadline: Instant)

  /** Send a SignalR `Ping` message because the keep-alive interval elapsed. */
  case SendPing

  /** End the connection because the peer sent nothing within the peer timeout. */
  case TimedOut

  /** End the connection because no handshake completed within the handshake timeout. */
  case HandshakeTimedOut

/** The deadlines of one connection in the state that its protocol has now.
  *
  * Each case holds only the deadlines that count in that state. `ConnectionTimes.keepAlive` makes
  * it from the protocol state each time a timer looks, so it is never stored next to that state and
  * cannot contradict it.
  */
enum KeepAlive derives CanEqual:
  /** The handshake has not completed. */
  case AwaitingHandshake private[signalr] (timeoutAt: Instant)

  /** The handshake completed, and messages can go both ways. */
  case Open private[signalr] (pingAt: Instant, timeoutAt: Instant)

  /** The protocol has ended, so there is no ping any more. A peer that stays silent still times
    * out, also when the program is slow to end the connection.
    */
  case Ended private[signalr] (timeoutAt: Instant)

  /** Compute the action due at `now`. A timeout always takes precedence over `SendPing`. */
  def action(now: Instant): TimerAction =
    this match
      case AwaitingHandshake(timeoutAt) =>
        if now >= timeoutAt then TimerAction.HandshakeTimedOut else TimerAction.WaitUntil(timeoutAt)
      case Open(pingAt, timeoutAt) =>
        if now >= timeoutAt then TimerAction.TimedOut
        else if now >= pingAt then TimerAction.SendPing
        else TimerAction.WaitUntil(if pingAt < timeoutAt then pingAt else timeoutAt)
      case Ended(timeoutAt) =>
        if now >= timeoutAt then TimerAction.TimedOut else TimerAction.WaitUntil(timeoutAt)
end KeepAlive

/** When a connection opened, and when each side last sent something, with the time limits that
  * apply.
  *
  * These are facts about time only. Whether the handshake completed is known by `ProtocolState`
  * alone, so there is no second record of it here.
  */
final case class ConnectionTimes private (
    interval: TimeLimit,
    timeout: TimeLimit,
    handshakeTimeout: TimeLimit,
    openedAt: Instant,
    lastSent: Instant,
    lastReceived: Instant
) derives CanEqual:
  /** Record that this endpoint sent a frame at `at`. */
  def sent(at: Instant): ConnectionTimes = copy(lastSent = at)

  /** Record that this endpoint received a frame from the peer at `at`. */
  def received(at: Instant): ConnectionTimes = copy(lastReceived = at)

  /** The deadlines that count in the state that `protocol` has.
    *
    * With the two values in separate references, read `protocol` first. A receiver records the time
    * before it steps the protocol, so an open protocol then always comes with the time of its
    * handshake.
    */
  def keepAlive(protocol: ProtocolState): KeepAlive =
    protocol.phase match
      case ProtocolState.Phase.Handshake =>
        KeepAlive.AwaitingHandshake(timeoutAt = openedAt + handshakeTimeout.toKyoDuration)
      case ProtocolState.Phase.Open =>
        KeepAlive.Open(pingAt = lastSent + interval.toKyoDuration, timeoutAt = silentUntil)
      case ProtocolState.Phase.Closed => ended

  /** The deadlines of a connection whose protocol has ended. */
  def ended: KeepAlive = KeepAlive.Ended(timeoutAt = silentUntil)

  private def silentUntil: Instant = lastReceived + timeout.toKyoDuration
end ConnectionTimes

object ConnectionTimes:
  /** The times of a connection that opened at `openedAt`. */
  def opened(
      openedAt: Instant,
      interval: TimeLimit = SignalRTimeDefaults.KeepAlive,
      timeout: TimeLimit = SignalRTimeDefaults.ClientTimeout,
      handshakeTimeout: TimeLimit = SignalRTimeDefaults.HandshakeTimeout
  ): ConnectionTimes =
    ConnectionTimes(
      interval = interval,
      timeout = timeout,
      handshakeTimeout = handshakeTimeout,
      openedAt = openedAt,
      lastSent = openedAt,
      lastReceived = openedAt
    )
end ConnectionTimes
