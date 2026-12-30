package moonrockz.lander.signalr.client

import kyo.test.*

/** Laws of the life of a WebSocket of the web transport (`R157`): each event has one answer in each
  * state, and no order of events gives a second answer to the open, a second end, or a socket of
  * the host that is closed two times or left open with nobody to close it.
  */
class SocketLifeLaws extends Test[Any]:
  import SocketEffect.*
  import SocketLife.{step, Ended, Open, Opened, Opening, Unmade}

  private type Life = SocketLife[Int]
  private type Event = SocketEvent[Int]

  private val gone: Option[EndCode] = EndCode.of(1006)
  private val normal: Option[EndCode] = EndCode.of(1000)

  private def after(life: Life, event: Event): (Life, Vector[SocketEffect[Int]]) = step(life, event)

  "R157 a close code is a number from 1000 to 4999, and an amount of unsent bytes is zero or more" in {
    assert(EndCode.of(1000).map(_.value) == Some(1000) && EndCode.of(4999).nonEmpty)
    assert(EndCode.of(999).isEmpty && EndCode.of(5000).isEmpty && EndCode.of(401).isEmpty)
    assert(
      UnsentBytes.of(Double.NaN) == UnsentBytes.of(0) && UnsentBytes.of(-1) == UnsentBytes.of(0)
    )
    assert(
      UnsentBytes.of(2).isMoreThan(UnsentBytes.of(1)) && !UnsentBytes
        .of(1)
        .isMoreThan(UnsentBytes.of(1))
    )
    assert(UnsentBytes.of(Double.PositiveInfinity).isMoreThan(UnsentBytes.of(1)))
  }

  "R157 before the host made a socket, a close or a host with no socket fails the open and closes nothing" in {
    assert(after(Unmade, SocketEvent.Made(1)) == (Opening(1), Vector.empty))
    assert(after(Unmade, SocketEvent.CloseAsked) == (Ended(None), Vector(OpenFailed)))
    assert(after(Unmade, SocketEvent.WaitEnded) == (Ended(None), Vector(OpenFailed)))
    assert(after(Unmade, SocketEvent.Closed(None)) == (Ended(None), Vector(OpenFailed)))
    assert(after(Unmade, SocketEvent.Taken) == (Unmade, Vector.empty))
    assert(after(Unmade, SocketEvent.Opened) == (Unmade, Vector.empty))
    assert(after(Unmade, SocketEvent.Text("a")) == (Unmade, Vector.empty))
    assert(after(Unmade, SocketEvent.NotText) == (Unmade, Vector.empty))
    assert(after(Unmade, SocketEvent.Failed) == (Unmade, Vector.empty))
  }

  "R157 a socket that is not open yet answers its open one time and gives nothing to a reader" in {
    assert(after(Opening(1), SocketEvent.Opened) == (Opened(1), Vector(OpenSucceeded)))
    assert(after(Opening(1), SocketEvent.Closed(gone)) == (Ended(gone), Vector(OpenFailed)))
    // The wait that ends closes the socket, as a close of the program does.
    val closed = (Ended(None), Vector(CloseSocket(1), OpenFailed))
    assert(after(Opening(1), SocketEvent.WaitEnded) == closed)
    assert(after(Opening(1), SocketEvent.CloseAsked) == closed)
    assert(after(Opening(1), SocketEvent.Taken) == (Opening(1), Vector.empty))
    // An error says nothing by itself: the close that follows ends the socket.
    assert(after(Opening(1), SocketEvent.Failed) == (Opening(1), Vector.empty))
    assert(after(Opening(1), SocketEvent.Text("a")) == (Opening(1), Vector.empty))
    assert(after(Opening(1), SocketEvent.NotText) == (Opening(1), Vector.empty))
    assert(after(Opening(1), SocketEvent.Made(2)) == (Opening(1), Vector(CloseSocket(2))))
  }

  "R157 a socket that the host opened and nobody took yet is taken by the fiber that waited, and closes when the wait ends without that" in {
    assert(after(Opened(1), SocketEvent.Taken) == (Open(1), Vector.empty))
    val closed = (Ended(None), Vector(CloseSocket(1), DeliverEnd(None)))
    // An interrupt of the wait after the host opened the socket: nobody has it, so it closes.
    assert(after(Opened(1), SocketEvent.WaitEnded) == closed)
    assert(after(Opened(1), SocketEvent.CloseAsked) == closed)
    assert(after(Opened(1), SocketEvent.NotText) == closed)
    // What the host gives meanwhile waits for the reader.
    assert(after(Opened(1), SocketEvent.Text("a")) == (Opened(1), Vector(Deliver("a"))))
    assert(after(Opened(1), SocketEvent.Closed(gone)) == (Ended(gone), Vector(DeliverEnd(gone))))
    assert(after(Opened(1), SocketEvent.Opened) == (Opened(1), Vector.empty))
    assert(after(Opened(1), SocketEvent.Failed) == (Opened(1), Vector.empty))
    assert(after(Opened(1), SocketEvent.Made(2)) == (Opened(1), Vector(CloseSocket(2))))
  }

  "R157 an open socket gives each text and one end to its reader, closes for a message that is not text, and stays open when the wait for it ends" in {
    assert(after(Open(1), SocketEvent.Text("a")) == (Open(1), Vector(Deliver("a"))))
    assert(
      after(Open(1), SocketEvent.Closed(normal)) == (Ended(normal), Vector(DeliverEnd(normal)))
    )
    val closed = (Ended(None), Vector(CloseSocket(1), DeliverEnd(None)))
    assert(after(Open(1), SocketEvent.NotText) == closed)
    assert(after(Open(1), SocketEvent.CloseAsked) == closed)
    // The program has the socket.
    assert(after(Open(1), SocketEvent.WaitEnded) == (Open(1), Vector.empty))
    assert(after(Open(1), SocketEvent.Taken) == (Open(1), Vector.empty))
    assert(after(Open(1), SocketEvent.Opened) == (Open(1), Vector.empty))
    assert(after(Open(1), SocketEvent.Failed) == (Open(1), Vector.empty))
    assert(after(Open(1), SocketEvent.Made(2)) == (Open(1), Vector(CloseSocket(2))))
  }

  "R157 an ended socket takes no event, and closes a socket that the host makes for it" in {
    val ended: Vector[Life] = Vector(Ended(None), Ended(normal))
    val quiet: Vector[Event] = Vector(
      SocketEvent.Opened,
      SocketEvent.Text("a"),
      SocketEvent.NotText,
      SocketEvent.Failed,
      SocketEvent.Closed(gone),
      SocketEvent.CloseAsked,
      SocketEvent.Taken,
      SocketEvent.WaitEnded
    )
    assert(ended.forall(life => quiet.forall(event => after(life, event) == (life, Vector.empty))))
    assert(ended.forall(life => after(life, SocketEvent.Made(7)) == (life, Vector(CloseSocket(7)))))
  }

  private enum Kind derives CanEqual:
    case Made, Opened, Text, NotText, Failed, Closed, CloseAsked, Taken, WaitEnded

  private def eventOf(kind: Kind, index: Int): Event = kind match
    case Kind.Made => SocketEvent.Made(index)
    case Kind.Opened => SocketEvent.Opened
    case Kind.Text => SocketEvent.Text("a")
    case Kind.NotText => SocketEvent.NotText
    case Kind.Failed => SocketEvent.Failed
    case Kind.Closed => SocketEvent.Closed(normal)
    case Kind.CloseAsked => SocketEvent.CloseAsked
    case Kind.Taken => SocketEvent.Taken
    case Kind.WaitEnded => SocketEvent.WaitEnded

  private def orders(length: Int): Vector[Vector[Kind]] =
    if length == 0 then Vector(Vector.empty)
    else orders(length - 1).flatMap(order => Kind.values.toVector.map(order :+ _))

  "R157 after each order of five of the nine events the open has at most one answer, the reader at most one end behind its texts, and each socket of the host is held, was closed one time, or was ended by the host" in {
    val holds = orders(5).map { order =>
      val events = order.zipWithIndex.map((kind, index) => eventOf(kind, index))
      val steps = events.scanLeft((Unmade: Life, Vector.empty[SocketEffect[Int]])) {
        case ((life, _), event) => step(life, event)
      }
      // `lives(index + 1)` is the life after the event at `index`.
      val lives = steps.map(_._1)
      val last = lives.last
      val effects = steps.flatMap(_._2)
      val waitEnded = order.indexOf(Kind.WaitEnded)
      val isOpen = (life: Life) =>
        life match
          case Open(_) => true
          case _ => false
      val isEnded = (life: Life) =>
        life match
          case Ended(_) => true
          case _ => false
      // After the end of the wait a socket is with the program or ended: none is left open with
      // nobody to close it.
      val nothingLeft =
        waitEnded < 0 || lives.drop(waitEnded + 1).forall(life => isOpen(life) || isEnded(life))
      // The program has a socket only when the fiber took it before its wait ended.
      val takenInTime =
        !isOpen(last) || waitEnded < 0 || lives.take(waitEnded + 1).exists(isOpen)
      val answers = effects.count(effect => effect == OpenSucceeded || effect == OpenFailed)
      val ends = effects.collect { case end @ DeliverEnd(_) => end }
      val succeeded = effects.indexOf(OpenSucceeded)
      val firstEnd = effects.indexWhere {
        case DeliverEnd(_) => true
        case _ => false
      }
      val texts = effects.zipWithIndex.collect { case (Deliver(_), at) => at }
      // A reader exists only behind an open that succeeded, and reads nothing behind its end.
      val readerInOrder =
        texts.forall(at => succeeded >= 0 && at > succeeded && (firstEnd < 0 || at < firstEnd)) &&
          (ends.isEmpty || (succeeded >= 0 && firstEnd > succeeded))
      val made = events.collect { case SocketEvent.Made(socket) => socket }
      val closed = effects.collect { case CloseSocket(socket) => socket }
      val open = made.toSet -- closed.toSet
      val socketsAgree = closed.distinct == closed && (last match
        case Unmade => made.isEmpty
        case Opening(socket) => open == Set(socket)
        case Opened(socket) => open == Set(socket)
        case Open(socket) => open == Set(socket) && order.contains(Kind.Taken)
        // The transport ended the socket itself, so it closed each one that the host made.
        case Ended(None) => open.isEmpty
        // The host ended the one socket of the life, and each other one was closed.
        case Ended(Some(_)) => open.size <= 1)
      val lifeAgrees = last match
        case Unmade => effects.isEmpty
        case Opening(_) => answers == 0 && ends.isEmpty
        case Opened(_) => answers == 1 && succeeded >= 0 && ends.isEmpty
        case Open(_) => answers == 1 && succeeded >= 0 && ends.isEmpty
        case Ended(code) =>
          answers == 1 && (if succeeded >= 0 then ends == Vector(DeliverEnd(code))
                           else ends.isEmpty && effects.contains(OpenFailed))
      answers <= 1 && ends.size <= 1 && readerInOrder && socketsAgree && lifeAgrees &&
      nothingLeft && takenInTime
    }
    assert(holds.size == 59049)
    assert(holds.forall(identity))
  }
end SocketLifeLaws
