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

  /** The handshake completed, and this endpoint reads no frame of the peer for a reason of its own.
    * Pings go out. No timeout counts, because the silence is not the one of the peer.
    */
  case Busy private[signalr] (pingAt: Instant)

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
      case Busy(pingAt) =>
        if now >= pingAt then TimerAction.SendPing else TimerAction.WaitUntil(pingAt)
      case Ended(timeoutAt) =>
        if now >= timeoutAt then TimerAction.TimedOut else TimerAction.WaitUntil(timeoutAt)
end KeepAlive

/** Whether the silence of the peer counts toward its timeout, in one value, so the steps of a
  * connection cannot disagree about it. `since` is the time that the silence counts from: the
  * connection opened then, or the last frame of the peer arrived then.
  */
enum PeerSilence(val since: Instant) derives CanEqual:
  /** The silence counts from `from`. */
  case Counting(from: Instant) extends PeerSilence(from)

  /** This endpoint reads no frame of the peer for a reason of its own, such as a handler that has
    * not read what waits for it. The silence is then not the one of the peer, and does not count
    * while the protocol is open. `from` is the time that it counted from before.
    */
  case Paused(from: Instant) extends PeerSilence(from)

/** When a connection opened, when this endpoint last sent something, and from when the silence of
  * the peer counts, with the time limits that apply.
  *
  * Whether the handshake completed is known by `ProtocolState` alone, so there is no second record
  * of it here.
  */
final case class ConnectionTimes private (
    interval: TimeLimit,
    timeout: TimeLimit,
    handshakeTimeout: TimeLimit,
    openedAt: Instant,
    lastSent: Instant,
    peer: PeerSilence
) derives CanEqual:
  /** Record that this endpoint sent a frame at `at`. */
  def sent(at: Instant): ConnectionTimes = copy(lastSent = at)

  /** Record that this endpoint received a frame from the peer at `at`. During a pause it changes
    * nothing: the end of the pause gives the peer its time.
    */
  def received(at: Instant): ConnectionTimes =
    peer match
      case PeerSilence.Counting(_) => copy(peer = PeerSilence.Counting(at))
      case PeerSilence.Paused(_) => this

  /** Stop the count of the silence of the peer while this endpoint reads no frame of it. */
  def paused: ConnectionTimes =
    peer match
      case PeerSilence.Counting(from) => copy(peer = PeerSilence.Paused(from))
      case PeerSilence.Paused(_) => this

  /** Count the silence of the peer again, from `at`: the peer gets its whole timeout to send its
    * next frame. Without a pause it changes nothing.
    */
  def resumed(at: Instant): ConnectionTimes =
    peer match
      case PeerSilence.Paused(_) => copy(peer = PeerSilence.Counting(at))
      case PeerSilence.Counting(_) => this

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
        val pingAt = lastSent + interval.toKyoDuration
        peer match
          case PeerSilence.Counting(_) => KeepAlive.Open(pingAt = pingAt, timeoutAt = silentUntil)
          case PeerSilence.Paused(_) => KeepAlive.Busy(pingAt)
      case ProtocolState.Phase.Closed => ended

  /** The deadlines of a connection whose protocol has ended. A pause does not hold them back: a
    * protocol that ended reads nothing any more, and its connection has to end.
    */
  def ended: KeepAlive = KeepAlive.Ended(timeoutAt = silentUntil)

  private def silentUntil: Instant = peer.since + timeout.toKyoDuration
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
      peer = PeerSilence.Counting(openedAt)
    )
end ConnectionTimes
