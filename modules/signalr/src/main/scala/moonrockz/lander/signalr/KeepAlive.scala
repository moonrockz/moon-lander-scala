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

/** What the timeout of the peer counts, in one value, so the steps of a connection cannot disagree
  * about it.
  */
enum PeerWatch derives CanEqual:
  /** No handshake completed yet. Only the handshake timeout counts. */
  case AwaitingHandshake

  /** The peer timeout counts from `sinceMillis`, the time of the last frame of the peer. */
  case Counting(sinceMillis: Long)

  /** The peer timeout does not count, because this endpoint reads no frame of the peer for a reason
    * of its own. The silence is then not the one of the peer.
    */
  case Paused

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
    lastSentMillis: Long,
    peer: PeerWatch
) derives CanEqual:
  /** Record that this endpoint sent a frame at `nowMillis`. */
  def sent(nowMillis: Long): KeepAlive =
    copy(lastSentMillis = nowMillis)

  /** Record that this endpoint received a frame from the peer at `nowMillis`. Before the handshake
    * and during a pause it changes nothing, because the peer timeout does not count then.
    */
  def received(nowMillis: Long): KeepAlive =
    peer match
      case PeerWatch.Counting(_) => copy(peer = PeerWatch.Counting(nowMillis))
      case PeerWatch.AwaitingHandshake | PeerWatch.Paused => this

  /** Record that the SignalR handshake completed at `nowMillis`. The peer timeout counts from then.
    */
  def handshakeCompleted(nowMillis: Long): KeepAlive =
    copy(peer = PeerWatch.Counting(nowMillis))

  /** Stop the peer timeout while this endpoint reads no frame of the peer. Pings still go out.
    * Before the handshake it changes nothing.
    */
  def paused: KeepAlive =
    peer match
      case PeerWatch.Counting(_) => copy(peer = PeerWatch.Paused)
      case PeerWatch.AwaitingHandshake | PeerWatch.Paused => this

  /** Count the peer timeout again, from `nowMillis`: the peer gets the whole timeout to send its
    * next frame. Without a pause it changes nothing.
    */
  def resumed(nowMillis: Long): KeepAlive =
    peer match
      case PeerWatch.Paused => copy(peer = PeerWatch.Counting(nowMillis))
      case PeerWatch.AwaitingHandshake | PeerWatch.Counting(_) => this

  /** Compute the action due at `nowMillis`. Timeout always takes precedence over `SendPing`. */
  def action(nowMillis: Long): TimerAction =
    val pingAt = lastSentMillis + interval.millis.toLong
    peer match
      case PeerWatch.AwaitingHandshake =>
        val deadline = openedAtMillis + handshakeTimeout.millis.toLong
        if nowMillis >= deadline then TimerAction.HandshakeTimedOut
        else TimerAction.WaitUntil(deadline)
      case PeerWatch.Counting(sinceMillis) =>
        val timeoutAt = sinceMillis + timeout.millis.toLong
        if nowMillis >= timeoutAt then TimerAction.TimedOut
        else if nowMillis >= pingAt then TimerAction.SendPing
        else TimerAction.WaitUntil(math.min(pingAt, timeoutAt))
      case PeerWatch.Paused =>
        if nowMillis >= pingAt then TimerAction.SendPing
        else TimerAction.WaitUntil(pingAt)
  end action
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
      lastSentMillis = openedAtMillis,
      peer = PeerWatch.AwaitingHandshake
    )
end KeepAlive
