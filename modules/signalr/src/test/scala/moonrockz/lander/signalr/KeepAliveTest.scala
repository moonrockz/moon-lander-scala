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

  private enum Step derives CanEqual:
    case Handshake, Received, Paused, Resumed, Sent

  private def after(state: KeepAlive, step: Step, at: Long): KeepAlive = step match
    case Step.Handshake => state.handshakeCompleted(at)
    case Step.Received => state.received(at)
    case Step.Paused => state.paused
    case Step.Resumed => state.resumed(at)
    case Step.Sent => state.sent(at)

  private def orders(length: Int): Vector[Vector[Step]] =
    if length == 0 then Vector(Vector.empty)
    else orders(length - 1).flatMap(order => Step.values.toVector.map(order :+ _))

  "R114 R155 after each order of five steps the peer timeout waits for the handshake, counts from a time that passed, or is stopped, and it fires only when it counts" in {
    val start = KeepAlive.create(0L, interval, peerTimeout, handshake)
    val holds = orders(5).map { order =>
      val state = order.zipWithIndex.foldLeft(start) { case (state, (step, index)) =>
        after(state, step, 100L * (index + 1))
      }
      val last = 100L * order.length
      val late = last + 1000000L
      val shook = order.contains(Step.Handshake)
      state.peer match
        case PeerWatch.AwaitingHandshake =>
          !shook && state.action(late) == TimerAction.HandshakeTimedOut
        case PeerWatch.Paused =>
          shook && state.action(late) == TimerAction.SendPing && state.paused == state
        case PeerWatch.Counting(since) =>
          shook && since >= 100L && since <= last &&
          state.action(since + 299L) != TimerAction.TimedOut &&
          state.action(since + 300L) == TimerAction.TimedOut &&
          state.resumed(late) == state
    }
    assert(holds.size == 3125)
    assert(holds.forall(identity))
  }
end KeepAliveTest
