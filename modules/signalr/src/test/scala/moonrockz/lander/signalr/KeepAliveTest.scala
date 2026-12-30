package moonrockz.lander.signalr

import kyo.Instant
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

/** The silence of a peer counts toward its timeout, stops and counts again (`R114`, `R155`). */
class KeepAliveTest extends Test[Any]:
  private val interval = must(TimeLimit.ofMillis(150))
  private val peerTimeout = must(TimeLimit.ofMillis(300))
  private val handshake = must(TimeLimit.ofMillis(1000))

  private def at(millis: Long): Instant = Instant.fromJava(java.time.Instant.ofEpochMilli(millis))

  /** The protocol of a server before the handshake, after it, and after the Close message of the
    * client.
    */
  private val awaiting: ProtocolState = ProtocolState.server()
  private val shaken: ProtocolState = awaiting.receive(HandshakeRequest.JsonV1.toFrame.text)._1
  private val ended: ProtocolState =
    shaken.receive(HubMessage.Close(None, allowReconnect = false).toFrame.text)._1

  /** A connection that opened at 0. */
  private val opened: ConnectionTimes =
    ConnectionTimes.opened(at(0L), interval, peerTimeout, handshake)

  /** The same connection after the handshake of its peer arrived at 100. */
  private val open: ConnectionTimes = opened.received(at(100L))

  private def whenOpen(times: ConnectionTimes, millis: Long): TimerAction =
    times.keepAlive(shaken).action(at(millis))

  "R114 the peer timeout counts from the last frame of the peer and takes precedence over a ping" in {
    assert(open.peer == PeerSilence.Counting(at(100L)))
    assert(whenOpen(open, 399L) == TimerAction.SendPing)
    assert(whenOpen(open, 400L) == TimerAction.TimedOut)
    val heard = open.received(at(250L))
    assert(whenOpen(heard.sent(at(390L)), 400L) == TimerAction.WaitUntil(at(540L)))
    assert(whenOpen(heard.sent(at(450L)), 550L) == TimerAction.TimedOut)
  }

  "R114 before the handshake only the handshake timeout counts, and no pause or frame changes that" in {
    val each =
      Vector(opened, opened.received(at(500L)), opened.paused, open.paused.resumed(at(500L)))
    assert(each.forall(_.keepAlive(awaiting) == opened.keepAlive(awaiting)))
    assert(opened.keepAlive(awaiting).action(at(999L)) == TimerAction.WaitUntil(at(1000L)))
    assert(opened.keepAlive(awaiting).action(at(1000L)) == TimerAction.HandshakeTimedOut)
  }

  "R155 a paused peer timeout never fires while the protocol is open, and pings still go out" in {
    val paused = open.paused
    assert(paused.peer == PeerSilence.Paused(at(100L)))
    val late = paused.sent(at(1000000L))
    assert(whenOpen(late, 1000100L) == TimerAction.WaitUntil(at(1000150L)))
    assert(whenOpen(late, 1000150L) == TimerAction.SendPing)
    // A frame that is recorded during the pause does not start the count.
    assert(paused.received(at(5000L)) == paused)
    assert(paused.paused == paused)
  }

  "R155 the end of a pause gives the peer its whole timeout again" in {
    val resumed = open.paused.resumed(at(5000L)).sent(at(5000L))
    assert(resumed.peer == PeerSilence.Counting(at(5000L)))
    assert(whenOpen(resumed, 5100L) == TimerAction.WaitUntil(at(5150L)))
    assert(whenOpen(resumed.sent(at(5200L)), 5299L) == TimerAction.WaitUntil(at(5300L)))
    assert(whenOpen(resumed.sent(at(5200L)), 5300L) == TimerAction.TimedOut)
    // Without a pause there is nothing to resume, so the count keeps its start.
    assert(open.resumed(at(5000L)) == open)
  }

  "R114 R155 a protocol that ended gets no ping and times out from the last frame of its peer, also during a pause" in {
    assert(open.paused.keepAlive(ended) == open.keepAlive(ended))
    assert(open.paused.ended == open.ended)
    val late = open.paused.sent(at(0L))
    assert(late.keepAlive(ended).action(at(399L)) == TimerAction.WaitUntil(at(400L)))
    assert(late.keepAlive(ended).action(at(400L)) == TimerAction.TimedOut)
  }

  private enum Step derives CanEqual:
    case Received, Paused, Resumed, Sent

  private def after(times: ConnectionTimes, step: Step, millis: Long): ConnectionTimes =
    step match
      case Step.Received => times.received(at(millis))
      case Step.Paused => times.paused
      case Step.Resumed => times.resumed(at(millis))
      case Step.Sent => times.sent(at(millis))

  private def orders(length: Int): Vector[Vector[Step]] =
    if length == 0 then Vector(Vector.empty)
    else orders(length - 1).flatMap(order => Step.values.toVector.map(order :+ _))

  "R114 R155 after each order of five steps the silence of the peer counts from a time that passed or is stopped, and each state of the protocol has its own deadlines" in {
    val holds = orders(5).map { order =>
      val times = order.zipWithIndex.foldLeft(opened) { case (times, (step, index)) =>
        after(times, step, 100L * (index + 1))
      }
      val last = 100L * order.length
      val late = at(last + 1000000L)
      val since = times.peer.since.toJava.toEpochMilli
      // The pause is the last word of the two steps that speak of it.
      val pausedLast = order.findLast(step => step == Step.Paused || step == Step.Resumed)
      val inTime = since >= 0L && since <= last
      val beforeHandshake = times.keepAlive(awaiting).action(late) == TimerAction.HandshakeTimedOut
      // An ended protocol asks for no ping, and counts the silence from its start, paused or not.
      val afterEnd =
        times.keepAlive(ended).action(at(since + 299L)) == TimerAction.WaitUntil(
          at(since + 300L)
        ) &&
          times.keepAlive(ended).action(late) == TimerAction.TimedOut
      val whileOpen = times.peer match
        case PeerSilence.Paused(_) =>
          pausedLast.contains(Step.Paused) &&
          times.keepAlive(shaken).action(late) == TimerAction.SendPing && times.paused == times
        case PeerSilence.Counting(_) =>
          !pausedLast.contains(Step.Paused) &&
          whenOpen(times, since + 299L) != TimerAction.TimedOut &&
          whenOpen(times, since + 300L) == TimerAction.TimedOut &&
          times.resumed(late) == times
      inTime && beforeHandshake && afterEnd && whileOpen
    }
    assert(holds.size == 1024)
    assert(holds.forall(identity))
  }
end KeepAliveTest
