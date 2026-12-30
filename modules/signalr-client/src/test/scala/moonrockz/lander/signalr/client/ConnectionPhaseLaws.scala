package moonrockz.lander.signalr.client

import kyo.{Absent, AllowUnsafe, Fiber, Instant, Maybe, Present}
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.testkit.{Messages, Names}

/** Laws of the pure state of a client connection (`R141`): the close releases exactly what the
  * connection holds, and a closing connection never holds anything again.
  */
class ConnectionPhaseLaws extends PropertyTest[Any]:

  private enum Step derives CanEqual:
    case Call
    case Settle(id: Int)
    case Ping
    case Cancel(id: Int)
    case Receive(message: ServerText)

  /** What a server can send: two texts that keep the protocol open, and two that end it. */
  private enum ServerText derives CanEqual:
    case Ping, Invocation, Close, NotAMessage

    def text: String = this match
      case Ping => HubMessage.Ping.toFrame.text
      case Invocation => Messages.post(target).toFrame.text
      case Close => Messages.close.toFrame.text
      case NotAMessage => Framing.frame("not a hub message")

    def ends: Boolean = this match
      case Ping | Invocation => false
      case Close | NotAMessage => true

  private val target = Names.method("m")
  private def id(index: Int): InvocationId =
    Names.invocation(index.toString)

  private val genIndex: Gen[Int] = Gen.oneOf(0, 1, 2, 3)
  private val genText: Gen[ServerText] = Gen.oneOf(ServerText.values.toSeq*)
  private val genStep: Gen[Step] =
    for
      kind <- Gen.oneOf(0, 0, 0, 1, 1, 2, 3, 4)
      index <- genIndex
      message <- genText
    yield kind match
      case 0 => Step.Call
      case 1 => Step.Settle(index)
      case 2 => Step.Ping
      case 3 => Step.Cancel(index)
      case _ => Step.Receive(message)

  private val genCause: Gen[CloseCause] = Gen.oneOf(
    CloseCause.Stopped,
    CloseCause.ServerClosed,
    CloseCause.TimedOut,
    CloseCause.TransportLost("gone")
  )

  private def entry: Pending =
    import AllowUnsafe.embrace.danger
    Pending.Single(Fiber.Promise.Unsafe.init[Either[ClientError, Outcome], Any]().safe)

  /** A connection whose handshake is done. */
  private val connected: ConnectionPhase =
    ConnectionPhase
      .Live(ProtocolState.client()._1, Map.empty)
      .receive(HandshakeResponse.Accepted.toFrame.text)
      ._1

  /** Take a step. The entries that wait are kept next to the phase, by invocation ID. */
  private def run(
      state: (ConnectionPhase, Map[InvocationId, Pending]),
      step: Step
  ): (ConnectionPhase, Map[InvocationId, Pending]) =
    val (phase, open) = state
    step match
      case Step.Call =>
        val waits = entry
        val (next, started) = phase.call(CallMode.Blocking, target, Vector.empty, Present(waits))
        val added: Maybe[InvocationId] =
          started.flatMap((invoked, _) => Maybe.fromOption(invoked.invocationId))
        (next, added.fold(open)(open.updated(_, waits)))
      case Step.Settle(index) => (phase.settle(id(index))._1, open - id(index))
      case Step.Ping => (phase.advance(_.ping)._1, open)
      case Step.Cancel(index) => (phase.advance(_.cancel(id(index)))._1, open)
      case Step.Receive(message) => (phase.receive(message.text)._1, open)
  end run

  private def after(steps: Seq[Step]): (ConnectionPhase, Map[InvocationId, Pending]) =
    steps.foldLeft((connected, Map.empty[InvocationId, Pending]))(run)

  private def same(left: Vector[Pending], right: Vector[Pending]): Boolean =
    left.size == right.size && left.forall(one => right.exists(_ eq one))

  "R141 a live connection never keeps a protocol state that closed" -
    forAll(Gen.list(genStep)) { steps =>
      after(steps)._1 match
        case ConnectionPhase.Live(protocol, _) => assert(protocol.isOpen)
        case ConnectionPhase.Ended(_, _) =>
          assert(steps.exists {
            case Step.Receive(message) => message.ends
            case _ => false
          })
        case ConnectionPhase.Closing => fail("Only a close begins the close.")
    }

  "R141 a close gives back each open call once" -
    forAll(Gen.list(genStep), genCause) { (steps, cause) =>
      val (phase, open) = after(steps)
      assert(phase.openCalls == open.size)
      open.foreach((id, waits) => assert(phase.waiting(id).exists(_ eq waits)))
      val (closing, held) = phase.close(cause)
      assert(same(held.calls, open.values.toVector))
      val (_, again) = closing.close(CloseCause.Stopped)
      assert(again.calls.isEmpty && again.farewell.isEmpty)
    }

  "R141 a stop writes one Close message, unless the server sent its own" -
    forAll(Gen.list(genStep)) { steps =>
      val firstEnd = steps.collectFirst { case Step.Receive(message) if message.ends => message }
      val (phase, _) = after(steps)
      val farewell = phase.close(CloseCause.Stopped)._2.farewell
      val messages = farewell.map(frame =>
        HubMessage.parse(frame.text.stripSuffix(Framing.RecordSeparator.toString)).toMaybe
      )
      firstEnd match
        case None =>
          assert(messages == Vector(Present(Messages.close)))
        case Some(ServerText.NotAMessage) =>
          assert(messages.size == 1)
          assert(messages.forall {
            case Present(HubMessage.Close(error, _, _)) => error.nonEmpty
            case _ => false
          })
        case Some(_) => assert(messages.isEmpty)
    }

  "R141 a server that went silent or is gone gets no Close message" -
    forAll(Gen.list(genStep)) { steps =>
      val (phase, _) = after(steps)
      assert(phase.close(CloseCause.TimedOut)._2.farewell.isEmpty)
      assert(phase.close(CloseCause.TransportLost("gone"))._2.farewell.isEmpty)
    }

  "R141 a closing connection takes no call and no text and writes nothing, whatever steps follow" -
    forAll(Gen.list(genStep), genIndex, genText) { (steps, index, message) =>
      val closing = connected.close(CloseCause.Stopped)._1
      val phase = steps.foldLeft((closing, Map.empty[InvocationId, Pending]))(run)._1
      assert(phase.call(CallMode.Blocking, target, Vector.empty, Present(entry))._2 == Absent)
      assert(phase.receive(message.text)._2.isEmpty)
      assert(phase.advance(_.ping)._2.isEmpty)
      assert(phase.settle(id(index))._2.isEmpty)
    }

  "R141 a client asks for a ping only while its protocol is open, whatever steps came before" -
    forAll(Gen.list(genStep)) { steps =>
      val phase = after(steps)._1
      val times = ConnectionTimes.opened(Instant.Epoch)
      // The deadlines of a pause ask for a ping in the same states.
      Vector(times, times.paused).foreach { each =>
        phase.keepAlive(each) match
          case KeepAlive.Open(_, _) | KeepAlive.Busy(_) =>
            assert(phase.advance(_.ping)._2 == Vector(Output.Send(HubMessage.Ping.toFrame)))
          case KeepAlive.Ended(_) => assert(phase.advance(_.ping)._2.isEmpty)
          case KeepAlive.AwaitingHandshake(_) => fail("The handshake is done.")
      }
    }
end ConnectionPhaseLaws
