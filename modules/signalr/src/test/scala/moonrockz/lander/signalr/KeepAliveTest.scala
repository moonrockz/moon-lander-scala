package moonrockz.lander.signalr

import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

/** The peer timeout of `KeepAlive` counts, stops and counts again (`R114`, `R155`). */
class KeepAliveTest extends Test[Any]:
  private val interval = must(TimeLimit.ofMillis(150))
  private val peerTimeout = must(TimeLimit.ofMillis(300))
  private val handshake = must(TimeLimit.ofMillis(1000))

  /** A connection that opened at 0 and completed its handshake at 100. */
  private val open: KeepAlive =
    KeepAlive.create(0L, interval, peerTimeout, handshake).handshakeCompleted(100L)

  "R114 the peer timeout counts from the last frame of the peer and takes precedence over a ping" in {
    assert(open.peer == PeerWatch.Counting(100L))
    assert(open.action(399L) == TimerAction.SendPing)
    assert(open.action(400L) == TimerAction.TimedOut)
    assert(open.received(250L).sent(390L).action(400L) == TimerAction.WaitUntil(540L))
    assert(open.received(250L).sent(450L).action(550L) == TimerAction.TimedOut)
  }

  "R114 before the handshake only the handshake timeout counts, and no pause or frame changes that" in {
    val waiting = KeepAlive.create(0L, interval, peerTimeout, handshake)
    assert(waiting.peer == PeerWatch.AwaitingHandshake)
    assert(waiting.received(500L) == waiting)
    assert(waiting.paused == waiting)
    assert(waiting.resumed(500L) == waiting)
    assert(waiting.action(999L) == TimerAction.WaitUntil(1000L))
    assert(waiting.action(1000L) == TimerAction.HandshakeTimedOut)
  }

  "R155 a paused peer timeout never fires, and pings still go out" in {
    val paused = open.paused
    assert(paused.peer == PeerWatch.Paused)
    assert(paused.sent(1000000L).action(1000100L) == TimerAction.WaitUntil(1000150L))
    assert(paused.sent(1000000L).action(1000150L) == TimerAction.SendPing)
    // A frame that is recorded during the pause does not start the count.
    assert(paused.received(5000L) == paused)
    assert(paused.paused == paused)
  }

  "R155 the end of a pause gives the peer its whole timeout again" in {
    val resumed = open.paused.resumed(5000L).sent(5000L)
    assert(resumed.peer == PeerWatch.Counting(5000L))
    assert(resumed.action(5100L) == TimerAction.WaitUntil(5150L))
    assert(resumed.sent(5200L).action(5299L) == TimerAction.WaitUntil(5300L))
    assert(resumed.sent(5200L).action(5300L) == TimerAction.TimedOut)
    // Without a pause there is nothing to resume, so the count keeps its start.
    assert(open.resumed(5000L) == open)
  }
end KeepAliveTest
