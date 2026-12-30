package moonrockz.lander.signalr.client.wire

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.Deadline
import moonrockz.lander.signalr.{AccessToken, HubUrl, SizeLimit, Utf8}
import moonrockz.lander.signalr.client.{ClientSocket, ClientSocketEvent, TransportFailure}
import moonrockz.lander.signalr.wire.WebSocketWire
import moonrockz.lander.signalr.wire.WebSocketWire.{Assembler, Decoded, Inbound}

/** The bytes of one connection to a server, as a client sees them. A platform gives one for each
  * WebSocket; the frames and the handshake are in `WireSocket`.
  */
private[client] trait ClientLink:
  /** The next bytes from the server, or `Absent` once the connection ended. One fiber reads. */
  def take: Maybe[Chunk[Byte]] < Async

  /** Write the bytes of one call together: calls from several fibers never mix their bytes. Gives
    * `false` once the connection ended.
    */
  def put(bytes: Chunk[Byte]): Boolean < Async

  /** Wait until each byte written so far left the program. Gives `false` when the connection ended
    * first.
    */
  def flushed: Boolean < Async

  /** End the connection now. A `take` or a `put` that waits then ends. Safe to call more than once.
    */
  def close: Unit < Sync
end ClientLink

/** Random bytes for the handshake key and for the masking key of each frame. A masking key must not
  * be predictable (RFC 6455, section 10.3), so a platform gives a secure source.
  */
private[client] trait WireEntropy:
  def bytes(count: Int): Chunk[Byte] < Sync

/** The masking key of one client frame: four random bytes. */
final private[client] case class MaskKey private (bytes: Chunk[Byte]) derives CanEqual

private[client] object MaskKey:
  /** Number of bytes in a masking key. */
  val Bytes: Int = 4

  /** Make the key from four random bytes. */
  def of(random: Chunk[Byte]): Maybe[MaskKey] =
    if random.length == Bytes then Present(MaskKey(random)) else Absent

/** A close code that a Close frame may hold (RFC 6455, section 7.4). Only `of` and the named values
  * make one, so an opcode or another number is no close code.
  */
final private[client] case class CloseCode private (value: Int) derives CanEqual

private[client] object CloseCode:
  val Normal: CloseCode = CloseCode(WebSocketWire.NormalClosure)
  val ProtocolError: CloseCode = CloseCode(WebSocketWire.ProtocolError)
  val UnsupportedData: CloseCode = CloseCode(WebSocketWire.UnsupportedData)

  /** The code with this number, when a Close frame may hold it. */
  def of(value: Int): Maybe[CloseCode] =
    if WebSocketWire.isSendableCode(value) then Present(CloseCode(value)) else Absent

/** What a Close frame says about the end of a socket: a code, or nothing. */
private[client] enum CloseStatus derives CanEqual:
  /** A Close frame with an empty payload. */
  case NoCode

  /** A Close frame with a code. */
  case Code(code: CloseCode)

private[client] object CloseStatus:
  /** The status for a number of the frame codec: the code of a Close frame of the server, or the
    * code that the codec names for a broken rule. The codec gives 1005 for a frame with no code. A
    * number that no Close frame may hold is a protocol error.
    */
  def ofFrame(number: Int): CloseStatus =
    if number == WebSocketWire.NoStatus then NoCode
    else Code(CloseCode.of(number).getOrElse(CloseCode.ProtocolError))

/** A client WebSocket over a `ClientLink`: the opening handshake, text messages in one frame or in
  * fragments, Ping answers, and the close handshake.
  *
  * The socket has one state, `Phase`, and each step is one compare-and-set on it. `receive` is the
  * only reader of the link, as the contract of `ClientSocket` gives it one fiber. The reader takes
  * what it holds out of `reading` while it reads, so a read that was interrupted, and can have lost
  * bytes, is seen by the next one, which ends the socket.
  */
final private[client] class WireSocket private (
    link: ClientLink,
    entropy: WireEntropy,
    closeWait: TimeLimit,
    phase: AtomicRef[WireSocket.Phase],
    reading: AtomicRef[Maybe[WireSocket.Reading]],
    ended: Fiber.Promise[Unit, Any]
) extends ClientSocket:
  import WireSocket.*

  /** Write one frame with a fresh masking key. Gives `false` when the link refused it. */
  private def write(frame: Out): Boolean < Async =
    entropy.bytes(MaskKey.Bytes).map(MaskKey.of).map {
      case Absent => false
      case Present(key) =>
        val mask = Present(key.bytes)
        val bytes = frame match
          case Out.Text(payload) =>
            WebSocketWire.encode(WebSocketWire.Text, payload, maskKey = mask)
          case Out.Pong(payload) =>
            WebSocketWire.encode(WebSocketWire.Pong, payload, maskKey = mask)
          case Out.Close(status) =>
            val payload = status match
              case CloseStatus.NoCode => Chunk.empty[Byte]
              case CloseStatus.Code(code) => WebSocketWire.closePayload(code.value, "")
            WebSocketWire.encode(WebSocketWire.Close, payload, maskKey = mask)
        link.put(bytes)
    }

  /** Move to `Ended` unless the socket is there already, and give the phase before the move. */
  private def end(status: Maybe[CloseStatus]): Phase < Sync =
    phase.getAndUpdate {
      case ended: Phase.Ended => ended
      case _ => Phase.Ended(status)
    }

  /** Free the link and wake a `close` that waits. Runs after each move to `Ended`. */
  private def release: Unit < Sync = link.close.andThen(ended.completeUnitDiscard)

  private def report: ClientSocketEvent < Sync =
    phase.get.map {
      case Phase.Ended(status) => closed(status)
      // `receive` reports only after a move to `Ended`.
      case _ => ClientSocketEvent.Closed(None)
    }

  /** End the socket with `status`. A socket that sent no Close frame yet sends one with that
    * status, for the close wait at most; the link is freed whatever that write met.
    */
  private def endWith(status: CloseStatus): ClientSocketEvent < Async =
    Sync
      .ensure(release) {
        end(Present(status)).map {
          case Phase.Open =>
            Deadline.within(closeWait)(write(Out.Close(status)).andThen(link.flushed)).unit
          case _ => ()
        }
      }
      .andThen(report)

  private def lost: ClientSocketEvent < Sync =
    Sync.ensure(release)(end(Absent)).andThen(report)

  /** Read frames until one gives an event. The state is given back to `reading` only with a text,
    * which is the one result after which the next `receive` reads on.
    */
  private def next(state: Reading): ClientSocketEvent < Async =
    WebSocketWire.decode(state.buffer, state.assembler.room, expectMasked = false) match
      case Decoded.Incomplete =>
        link.take.map {
          case Present(more) => next(state.copy(buffer = state.buffer.concat(more)))
          case Absent => lost
        }
      case frame: Decoded.Frame =>
        val (assembler, inbound) = state.assembler.accept(frame)
        val after = Reading(state.buffer.drop(frame.length), assembler)
        inbound match
          case Inbound.Idle => next(after)
          case Inbound.TextMessage(text) =>
            reading.set(Present(after)).andThen(ClientSocketEvent.Text(text))
          case Inbound.PingFrame(payload) => write(Out.Pong(payload)).andThen(next(after))
          // The Close frame of the server is answered with its status.
          case Inbound.CloseFrame(code, _) => endWith(CloseStatus.ofFrame(code))
          // The JSON hub protocol has text messages only.
          case Inbound.BinaryMessage => endWith(CloseStatus.Code(CloseCode.UnsupportedData))
          case Inbound.Invalid(code, _) => endWith(CloseStatus.ofFrame(code))
      case Decoded.Invalid(code, _) => endWith(CloseStatus.ofFrame(code))

  /** Wait for the next text, or for the end of the socket.
    *
    * An interrupt of a fiber that waits here can lose bytes of the server, so it ends the socket
    * for the next `receive`. An interrupt in the last step, after a text was read, loses that text
    * only.
    */
  def receive: ClientSocketEvent < Async =
    phase.get.map {
      // The link is freed here too, for a reader that was interrupted while it ended the socket.
      case Phase.Ended(status) => release.andThen(closed(status))
      case _ =>
        reading.getAndSet(Absent).map {
          case Present(state) => next(state)
          // An earlier `receive` was interrupted while it read. Its bytes can be lost, so the
          // messages that follow cannot be trusted.
          case Absent => lost
        }
    }

  /** Write one text. A send that starts while `close` runs can still be written after the Close
    * frame; the server drops it.
    */
  def send(text: String): Boolean < Async =
    phase.get.map {
      case Phase.Open => write(Out.Text(Utf8.encode(text)))
      case _ => false
    }

  /** Send the Close frame, wait for the Close frame of the server for the close wait at most, and
    * free the link. The wait needs a fiber in `receive`, which the connection core keeps there.
    *
    * The link is freed whatever the close met: a server that reads nothing, a server that answers
    * nothing, and an interrupt of the closing fiber. A socket that already ended waits only for the
    * answer that its reader may still write.
    */
  def close: Unit < Async =
    val goodbye = phase.compareAndSet(Phase.Open, Phase.Closing).map {
      case true => write(Out.Close(CloseStatus.Code(CloseCode.Normal))).andThen(link.flushed).unit
      case false => ()
    }
    Sync.ensure(end(Absent).andThen(release)) {
      Deadline.within(closeWait)(goodbye.andThen(ended.uninterruptible.map(_.get))).unit
    }
end WireSocket

private[client] object WireSocket:
  /** The life of one socket. */
  enum Phase derives CanEqual:
    /** The opening handshake runs. No caller has the socket yet. */
    case Handshaking

    /** Messages go both ways. */
    case Open

    /** This side sent its Close frame, or is sending it, and waits for the one of the server. */
    case Closing

    /** The socket ended. `status` is the close status that ended it: the one of the server, or the
      * one this side sent for a broken rule. It is `Absent` when the connection ended with no Close
      * frame.
      */
    case Ended(status: Maybe[CloseStatus])
  end Phase

  /** The event for a socket that ended. `ClientSocketEvent.Closed` holds the status as a number:
    * 1005 stands for a Close frame with no code, as RFC 6455 names it.
    */
  private def closed(status: Maybe[CloseStatus]): ClientSocketEvent =
    status match
      case Absent => ClientSocketEvent.Closed(None)
      case Present(CloseStatus.NoCode) => ClientSocketEvent.Closed(Some(WebSocketWire.NoStatus))
      case Present(CloseStatus.Code(code)) => ClientSocketEvent.Closed(Some(code.value))

  /** What the reader holds between two calls of `receive`: the bytes that are not a whole frame
    * yet, and the fragments of the message in progress.
    */
  final private case class Reading(buffer: Chunk[Byte], assembler: Assembler)

  /** A frame that this side writes. */
  private enum Out:
    case Text(payload: Chunk[Byte])
    case Pong(payload: Chunk[Byte])
    case Close(status: CloseStatus)

  private def answer(
      link: ClientLink,
      seen: Chunk[Byte],
      key: HandshakeKey,
      maxHead: SizeLimit
  ): Upgrade.Answer < Async =
    Upgrade.read(seen, key, maxHead) match
      case Upgrade.Answer.Incomplete =>
        link.take.map {
          case Present(more) => answer(link, seen.concat(more), key, maxHead)
          case Absent => Upgrade.Answer.Incomplete
        }
      case decided => decided

  /** Make `link` ready with `prepare`, run the opening handshake on it, and give the open socket.
    *
    * The socket owns the link from the first step: the link is closed when `prepare` or the
    * handshake fails, and when the fiber is interrupted while they run. After that the caller ends
    * the socket with `ClientSocket.close`.
    *
    * One gap is left. An interrupt that comes after the last step of this call, and before the
    * caller holds the socket, leaves an open socket that nobody ends. The port `ClientTransport`
    * gives a socket as a plain value, so only a scope in that port can close the gap.
    */
  def open(
      link: ClientLink,
      url: HubUrl,
      bearer: Option[AccessToken],
      entropy: WireEntropy,
      closeWait: TimeLimit,
      maxMessage: SizeLimit,
      maxHead: SizeLimit = SizeLimit.DefaultRequestHead,
      prepare: Unit < (Async & Abort[TransportFailure]) = ()
  ): ClientSocket < (Async & Abort[TransportFailure]) =
    // A method, and deferred below: no step of the handshake may run before `prepare` did.
    def handshake: Chunk[Byte] < (Async & Abort[TransportFailure]) =
      entropy.bytes(HandshakeKey.Bytes).map(HandshakeKey.of).map {
        case Absent => Abort.fail(TransportFailure.Malformed("Upgrade.HandshakeKey"))
        case Present(key) =>
          Upgrade.request(url, key, bearer) match
            case Absent => Abort.fail(TransportFailure.Malformed("Upgrade.RequestText"))
            case Present(head) =>
              link.put(head).map {
                case false => Abort.fail(TransportFailure.Unreachable("ConnectionClosed"))
                case true =>
                  answer(link, Chunk.empty, key, maxHead).map {
                    case Upgrade.Answer.Switched(rest) => rest
                    case Upgrade.Answer.Refused(status) =>
                      Abort.fail(TransportFailure.Rejected(Some(status)))
                    case Upgrade.Answer.Invalid(fault) =>
                      Abort.fail(TransportFailure.Malformed(s"Upgrade.$fault"))
                    case Upgrade.Answer.Incomplete =>
                      Abort.fail(TransportFailure.Unreachable("ConnectionClosed"))
                  }
              }
      }
    for
      phase <- AtomicRef.init[Phase](Phase.Handshaking)
      reading <- AtomicRef.init(Maybe.empty[Reading])
      ended <- Fiber.Promise.init[Unit, Any]
      socket = new WireSocket(link, entropy, closeWait, phase, reading, ended)
      // A failure leaves the phase at `Handshaking`, and an interrupt can come at any step, also
      // after the move to `Open`: both end the socket here, because no caller has it yet.
      opened <- Sync.ensure((failure: Maybe[Result.Error[Any]]) =>
        phase.get.map {
          case Phase.Open if failure.isEmpty => ()
          case _ => socket.end(Absent).andThen(socket.release)
        }
      ) {
        Abort.run[TransportFailure](prepare.andThen(Sync.defer(handshake))).map {
          case Result.Success(rest) =>
            reading
              .set(Present(Reading(rest, Assembler.empty(maxMessage.toBytes))))
              .andThen(phase.compareAndSet(Phase.Handshaking, Phase.Open))
              .map {
                case true => Result.succeed[TransportFailure, ClientSocket](socket)
                case false => Result.fail(TransportFailure.Unreachable("ConnectionClosed"))
              }
          case Result.Failure(failure) => Result.fail(failure)
          case Result.Panic(error) => Abort.panic(error)
        }
      }
      result <- Abort.get(opened)
    yield result
    end for
  end open
end WireSocket
