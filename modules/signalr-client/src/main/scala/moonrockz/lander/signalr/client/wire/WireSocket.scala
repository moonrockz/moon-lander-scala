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
trait ClientLink:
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

/** Random bytes for the handshake key and for the masking key of each frame. A masking key must
  * not be predictable (RFC 6455, section 10.3), so a platform gives a secure source.
  */
trait WireEntropy:
  def bytes(count: Int): Chunk[Byte] < Sync

/** A client WebSocket over a `ClientLink`: the opening handshake, text messages in one frame or in
  * fragments, Ping answers, and the close handshake.
  *
  * The socket has one state, `Phase`, and each step is one compare-and-set on it. `receive` is the
  * only reader of the link, as the contract of `ClientSocket` gives it one fiber.
  */
final class WireSocket private (
    link: ClientLink,
    entropy: WireEntropy,
    closeWait: TimeLimit,
    phase: AtomicRef[WireSocket.Phase],
    reading: AtomicRef[WireSocket.Reading],
    ended: Fiber.Promise[Unit, Any]
) extends ClientSocket:
  import WireSocket.*

  private def writeFrame(opcode: Int, payload: Chunk[Byte]): Boolean < Async =
    entropy.bytes(MaskKeyBytes).map { key =>
      link.put(WebSocketWire.encode(opcode, payload, maskKey = Present(key)))
    }

  /** Move to `Ended` unless the socket is there already, and give the phase before the move. */
  private def end(code: Option[Int]): Phase < Sync =
    phase.getAndUpdate {
      case ended: Phase.Ended => ended
      case _ => Phase.Ended(code)
    }

  /** Free the link and wake a `close` that waits. Runs after each move to `Ended`. */
  private def release: Unit < Sync = link.close.andThen(ended.completeUnitDiscard)

  private def report: ClientSocketEvent < Sync =
    phase.get.map {
      case Phase.Ended(code) => ClientSocketEvent.Closed(code)
      // `receive` reports only after a move to `Ended`.
      case _ => ClientSocketEvent.Closed(None)
    }

  /** The peer sent its Close frame. A socket that did not send one yet answers with the same code.
    */
  private def peerClosed(code: Int): ClientSocketEvent < Async =
    end(Some(code)).map {
      case Phase.Open =>
        val payload =
          if WebSocketWire.isSendableCode(code) then WebSocketWire.closePayload(code, "")
          else Chunk.empty[Byte]
        Deadline
          .within(closeWait)(writeFrame(WebSocketWire.Close, payload).andThen(link.flushed))
          .andThen(release)
          .andThen(report)
      case _ => release.andThen(report)
    }

  /** The socket ends because the server broke a rule, or sent a message this client does not take.
    * The Close frame with `code` is sent when there is still time for it.
    */
  private def fail(code: Int): ClientSocketEvent < Async =
    end(Some(code)).map {
      case Phase.Open =>
        Deadline
          .within(closeWait)(
            writeFrame(WebSocketWire.Close, WebSocketWire.closePayload(code, ""))
              .andThen(link.flushed)
          )
          .andThen(release)
          .andThen(report)
      case _ => release.andThen(report)
    }

  private def lost: ClientSocketEvent < Async = end(None).andThen(release).andThen(report)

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
            reading.set(after).andThen(ClientSocketEvent.Text(text))
          case Inbound.PingFrame(payload) =>
            writeFrame(WebSocketWire.Pong, payload).andThen(next(after))
          case Inbound.CloseFrame(code, _) => peerClosed(code)
          // The JSON hub protocol has text messages only.
          case Inbound.BinaryMessage => fail(WebSocketWire.UnsupportedData)
          case Inbound.Invalid(code, _) => fail(code)
        end match
      case Decoded.Invalid(code, _) => fail(code)

  def receive: ClientSocketEvent < Async =
    phase.get.map {
      case Phase.Ended(code) => ClientSocketEvent.Closed(code)
      case _ => reading.get.map(next)
    }

  def send(text: String): Boolean < Async =
    phase.get.map {
      case Phase.Open => writeFrame(WebSocketWire.Text, Utf8.encode(text))
      case _ => false
    }

  /** Send the Close frame, wait for the Close frame of the server for the close wait at most, and
    * free the link. The wait needs a fiber in `receive`, which the connection core keeps there.
    *
    * The link is freed whatever the close met: a server that reads nothing, a server that answers
    * nothing, and an interrupt of the closing fiber.
    */
  def close: Unit < Async =
    val goodbye = phase.compareAndSet(Phase.Open, Phase.Closing).map {
      case true =>
        writeFrame(WebSocketWire.Close, WebSocketWire.closePayload(WebSocketWire.NormalClosure, ""))
          .andThen(link.flushed)
          .unit
      case false => ()
    }
    phase.get.map {
      case _: Phase.Ended => release
      case _ =>
        Sync.ensure(end(None).andThen(release)) {
          Deadline.within(closeWait)(goodbye.andThen(ended.uninterruptible.map(_.get))).unit
        }
    }
  end close
end WireSocket

object WireSocket:
  /** Bytes of a masking key. */
  private val MaskKeyBytes = 4

  /** The life of one socket. */
  enum Phase derives CanEqual:
    /** The opening handshake runs. No caller has the socket yet. */
    case Handshaking

    /** Messages go both ways. */
    case Open

    /** This side sent its Close frame, or is sending it, and waits for the one of the server. */
    case Closing

    /** The socket ended. `code` is the close code that ended it: the one of the server, or the one
      * this side sent for a broken rule. It is `None` when the connection ended with no Close frame.
      */
    case Ended(code: Option[Int])
  end Phase

  /** What the reader holds between two calls of `receive`: the bytes that are not a whole frame
    * yet, and the fragments of the message in progress.
    */
  final private case class Reading(buffer: Chunk[Byte], assembler: Assembler)

  private def answer(
      link: ClientLink,
      seen: Chunk[Byte],
      key: HandshakeKey,
      maxHead: SizeLimit
  ): Upgrade.Answer < Async =
    Upgrade.read(seen, key, maxHead.toBytes) match
      case Upgrade.Answer.Incomplete =>
        link.take.map {
          case Present(more) => answer(link, seen.concat(more), key, maxHead)
          case Absent => Upgrade.Answer.Incomplete
        }
      case decided => decided

  /** Run the opening handshake on `link` and give the open socket.
    *
    * The link is closed when the handshake fails and when the fiber is interrupted before the
    * socket is given. After that the caller ends the socket with `ClientSocket.close`.
    */
  def open(
      link: ClientLink,
      url: HubUrl,
      bearer: Option[AccessToken],
      entropy: WireEntropy,
      closeWait: TimeLimit,
      maxMessage: SizeLimit,
      maxHead: SizeLimit = SizeLimit.DefaultRequestHead
  ): ClientSocket < (Async & Abort[TransportFailure]) =
    val handshake =
      entropy.bytes(HandshakeKey.Bytes).map(HandshakeKey.of).map {
        case Absent => Abort.fail(TransportFailure.Malformed("HandshakeKey"))
        case Present(key) =>
          link.put(Upgrade.request(url, key, bearer)).map {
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
      // The socket owns the link from here, so a failure and an interrupt of the handshake find
      // one place that frees it.
      phase <- AtomicRef.init[Phase](Phase.Handshaking)
      reading <- AtomicRef.init(Reading(Chunk.empty, Assembler.empty(maxMessage.toBytes)))
      ended <- Fiber.Promise.init[Unit, Any]
      socket = new WireSocket(link, entropy, closeWait, phase, reading, ended)
      opened <- Sync.ensure(
        phase.get.map {
          case Phase.Open => ()
          case _ => socket.end(None).andThen(socket.release)
        }
      ) {
        Abort.run[TransportFailure](handshake).map {
          case Result.Success(rest) =>
            reading
              .set(Reading(rest, Assembler.empty(maxMessage.toBytes)))
              .andThen(phase.compareAndSet(Phase.Handshaking, Phase.Open))
              .andThen(Result.succeed[TransportFailure, ClientSocket](socket))
          case Result.Failure(failure) => Result.fail(failure)
          case Result.Panic(error) => Abort.panic(error)
        }
      }
      result <- Abort.get(opened)
    yield result
    end for
  end open
end WireSocket
