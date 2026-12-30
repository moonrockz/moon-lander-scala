package moonrockz.lander.signalr.client

import kyo.test.*

/** Laws of the life of a WebSocket of the web transport (`R157`): each event has one answer in each
  * state, and no order of events gives a second answer to the open or a second end.
  */
class SocketLifeLaws extends Test[Any]:
  import SocketEffect.*
  import SocketLife.{step, Ended, Open, Opening}

  private val events: Vector[SocketEvent] = Vector(
    SocketEvent.Opened,
    SocketEvent.Text("a"),
    SocketEvent.NotText,
    SocketEvent.Failed,
    SocketEvent.Closed(Some(1000)),
    SocketEvent.CloseAsked,
    SocketEvent.OpenWaitEnded
  )

  "R157 a socket that is not open yet answers its open one time and gives nothing to a reader" in {
    assert(step(Opening, SocketEvent.Opened) == (Open, Vector(OpenSucceeded)))
    assert(step(Opening, SocketEvent.Closed(Some(1006))) == (Ended(Some(1006)), Vector(OpenFailed)))
    assert(step(Opening, SocketEvent.Closed(None)) == (Ended(None), Vector(OpenFailed)))
    // The wait that ends without an open socket closes it, and so does a close of the program.
    assert(
      step(Opening, SocketEvent.OpenWaitEnded) == (Ended(None), Vector(CloseSocket, OpenFailed))
    )
    assert(step(Opening, SocketEvent.CloseAsked) == (Ended(None), Vector(CloseSocket, OpenFailed)))
    // An error says nothing by itself: the close that follows ends the socket.
    assert(step(Opening, SocketEvent.Failed) == (Opening, Vector.empty))
    assert(step(Opening, SocketEvent.Text("a")) == (Opening, Vector.empty))
    assert(step(Opening, SocketEvent.NotText) == (Opening, Vector.empty))
  }

  "R157 an open socket gives each text and one end to its reader, and closes for a message that is not text" in {
    assert(step(Open, SocketEvent.Text("a")) == (Open, Vector(Deliver("a"))))
    assert(
      step(Open, SocketEvent.Closed(Some(1000))) == (
        Ended(Some(1000)),
        Vector(DeliverEnd(Some(1000)))
      )
    )
    assert(step(Open, SocketEvent.NotText) == (Ended(None), Vector(CloseSocket, DeliverEnd(None))))
    assert(
      step(Open, SocketEvent.CloseAsked) == (Ended(None), Vector(CloseSocket, DeliverEnd(None)))
    )
    // The wait for the open is over with an open socket: the caller has it.
    assert(step(Open, SocketEvent.OpenWaitEnded) == (Open, Vector.empty))
    assert(step(Open, SocketEvent.Opened) == (Open, Vector.empty))
    assert(step(Open, SocketEvent.Failed) == (Open, Vector.empty))
  }

  "R157 an ended socket takes no event" in {
    val ended = Vector(Ended(None), Ended(Some(1000)))
    assert(ended.forall(life => events.forall(event => step(life, event) == (life, Vector.empty))))
  }

  private def orders(length: Int): Vector[Vector[SocketEvent]] =
    if length == 0 then Vector(Vector.empty)
    else orders(length - 1).flatMap(order => events.map(order :+ _))

  "R157 after each order of five events the open has at most one answer, the reader at most one end behind its texts, and the socket at most one close" in {
    val holds = orders(5).map { order =>
      val (last, effects) = order.foldLeft((Opening: SocketLife, Vector.empty[SocketEffect])) {
        case ((life, done), event) =>
          val (next, more) = step(life, event)
          (next, done ++ more)
      }
      val answers = effects.count(effect => effect == OpenSucceeded || effect == OpenFailed)
      val ends = effects.collect { case end: DeliverEnd => end }
      val closes = effects.count(_ == CloseSocket)
      val succeeded = effects.indexOf(OpenSucceeded)
      val firstEnd = effects.indexWhere {
        case _: DeliverEnd => true
        case _ => false
      }
      val texts = effects.zipWithIndex.collect { case (Deliver(_), at) => at }
      // A reader exists only behind an open that succeeded, and reads nothing behind its end.
      val readerInOrder =
        texts.forall(at => succeeded >= 0 && at > succeeded && (firstEnd < 0 || at < firstEnd)) &&
          (ends.isEmpty || (succeeded >= 0 && firstEnd > succeeded))
      val lifeAgrees = last match
        case Opening => effects.isEmpty
        case Open => answers == 1 && succeeded >= 0 && ends.isEmpty && closes == 0
        case Ended(code) =>
          answers == 1 && (if succeeded >= 0 then ends == Vector(DeliverEnd(code))
                           else ends.isEmpty && effects.contains(OpenFailed))
      answers <= 1 && ends.size <= 1 && closes <= 1 && readerInOrder && lifeAgrees
    }
    assert(holds.size == 16807)
    assert(holds.forall(identity))
  }
end SocketLifeLaws
