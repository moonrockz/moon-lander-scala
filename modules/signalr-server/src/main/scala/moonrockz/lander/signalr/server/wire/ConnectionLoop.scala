package moonrockz.lander.signalr.server.wire

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.Deadline
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.server.*
import moonrockz.lander.signalr.wire.{CloseCode, WebSocketWire}

/** One accepted connection, as bytes. */
trait ByteLink:
  /** Wait for the next bytes of the client. `Absent` at the end of its input. */
  def take: Maybe[Chunk[Byte]] < Async

  /** Hand one slice to the link. Returns when the link took it; `false` once the link is closed. */
  def put(bytes: Chunk[Byte]): Boolean < Async

  /** Returns when every byte that `put` took so far was handed to the operating system; `false`
    * once the link is closed.
    */
  def flushed: Boolean < Async

  /** End the link now. Bytes that were not handed to the operating system yet are dropped. Safe to
    * call more than once.
    */
  def close: Unit < Async
end ByteLink

/** Lets one fiber at a time write to a link, in the order the fibers asked.
  *
  * A writer that is interrupted while it waits gives its place to the next writer only after the
  * writer before it ended. Otherwise the next writer would write into the middle of a frame.
  */
final private[wire] class WriteLock private (private val tail: AtomicRef[Fiber.Promise[Unit, Any]]):
  def run[A](work: => A < Async): A < Async =
    for
      mine <- Fiber.Promise.init[Unit, Any]
      previous <- tail.getAndSet(mine)
      // The wait goes through a fiber that an interrupt cannot reach: an interrupt of a fiber that
      // waits on `previous` itself would complete it while its writer still writes.
      out <- Sync.ensure(previous.onComplete(_ => mine.completeUnitDiscard))(
        previous.uninterruptible.map(_.get).andThen(work)
      )
    yield out

private[wire] object WriteLock:
  def init: WriteLock < Sync =
    for
      free <- Fiber.Promise.init[Unit, Any]
      _ <- free.completeUnitDiscard
      tail <- AtomicRef.init(free)
    yield new WriteLock(tail)

/** Serves one connection: HTTP/1.1 requests one after another, and after an upgrade one WebSocket.
  *
  * Every wait on the client is bounded by `handshakeTimeout` on `Clock`: the wait for one complete
  * request, each write of at most 64 KiB, and the wait for a write to reach the operating system. A
  * wait that passes the bound ends the connection. The one wait with no bound is the wait for the
  * next WebSocket frame, which the hub session bounds with its own client timeout.
  */
object ConnectionLoop:
  private enum Read:
    case Ended
    case Refused(status: Int)
    case Ready(head: RequestHead, rest: Chunk[Byte])

  /** Serve `link` until the connection ends, then close it. */
  def run(
      link: ByteLink,
      endpoint: HubEndpoint,
      options: ListenerOptions,
      handshakeTimeout: TimeLimit
  ): Unit < Async =
    new ConnectionLoop(link, endpoint, options, handshakeTimeout)
      .serve(Chunk.empty)
      .andThen(link.close)
end ConnectionLoop

final private class ConnectionLoop(
    link: ByteLink,
    endpoint: HubEndpoint,
    options: ListenerOptions,
    limit: TimeLimit
):
  import ConnectionLoop.Read

  /** Write `bytes` in slices, each within the time limit. Gives `false` when the client did not
    * take a slice in time or the link is closed.
    */
  private def write(bytes: Chunk[Byte]): Boolean < Async =
    def loop(from: Int): Boolean < Async =
      if from >= bytes.length then true
      else
        val until = math.min(bytes.length, from + Http1.SliceBytes)
        Deadline.within(limit)(link.put(bytes.slice(from, until))).map {
          case Present(true) => loop(until)
          case _ => false
        }
    loop(0)

  /** Wait until what was written is with the operating system, within the time limit. */
  private def finish: Unit < Async = Deadline.within(limit)(link.flushed).unit

  /** Hand the refusal that was written to the operating system, then read and drop what the client
    * still sends, until it ends its side or `linger` passes. A close with unread input would reset
    * the connection, and the client could lose the refusal.
    */
  private def finishRefused: Unit < Async =
    def drop: Unit < Async = link.take.map {
      case Absent => ()
      case Present(_) => drop
    }
    finish.andThen(Deadline.within(options.linger)(drop).unit)

  /** Read one complete request: its head, and its body, which is discarded. */
  private def read(buffer: Chunk[Byte]): Read < Async =
    def more(held: Chunk[Byte])(next: Chunk[Byte] => Read < Async): Read < Async =
      link.take.map {
        case Absent => Read.Ended
        case Present(bytes) => next(held.concat(bytes))
      }
    def body(head: RequestHead, held: Chunk[Byte]): Read < Async =
      val total = head.headLength + head.bodyLength
      if held.length >= total then Read.Ready(head, held.drop(total))
      else more(held)(body(head, _))
    def head(held: Chunk[Byte]): Read < Async =
      Http1.parseHead(held, options.maxRequestHead, options.maxRequestBody) match
        case HeadResult.Incomplete => more(held)(head)
        case HeadResult.Refused(status, _) => Read.Refused(status)
        case HeadResult.Complete(parsed) => body(parsed, held)
    head(buffer)
  end read

  /** Serve the next request of the connection. `buffer` holds bytes that were read already. */
  def serve(buffer: Chunk[Byte]): Unit < Async =
    Deadline.within(limit)(read(buffer)).map {
      case Absent | Present(Read.Ended) => ()
      case Present(Read.Refused(status)) => write(Http1.refusal(status)).andThen(finishRefused)
      case Present(Read.Ready(head, rest)) => answer(head, rest)
    }

  private def answer(head: RequestHead, rest: Chunk[Byte]): Unit < Async =
    endpoint.handle(head.request).map {
      case Decision.Respond(response) =>
        val body =
          if Http1.omitsBody(head.request.method, response.status) then Chunk.empty[Byte]
          else response.body
        write(Http1.responseHead(response, head.keepAlive)).map {
          case false => ()
          case true =>
            write(body).map {
              case false => ()
              case true => if head.keepAlive then serve(rest) else finish
            }
        }
      case Decision.Upgrade(session) =>
        val key = head.request.header("sec-websocket-key").getOrElse("")
        for
          upgraded <- write(Http1.switchingProtocols(key))
          socket <- WireSocket.init(
            link,
            rest,
            options.maxWebSocketMessage.toBytes,
            limit,
            upgraded
          )
          _ <- session(socket)
          input <- socket.awaitPeerClose
          _ <- input match
            case _: PeerInput.Refused => finishRefused
            case PeerInput.Open | _: PeerInput.Ended => finish
        yield ()
        end for
    }
end ConnectionLoop

/** What the client can still send on an upgraded connection. */
private enum PeerInput:
  /** Its frames are read. */
  case Open

  /** Its Close frame came, or its input ended. Nothing follows. */
  case Ended(event: SocketEvent.Closed)

  /** The listener refused one of its frames and reads no frame after that. More bytes can come. */
  case Refused(event: SocketEvent.Closed)

/** The WebSocket of an upgraded connection, as the hub endpoint sees it. One fiber reads. */
final private class WireSocket private (
    link: ByteLink,
    limit: TimeLimit,
    bufferRef: AtomicRef[Chunk[Byte]],
    assemblerRef: AtomicRef[WebSocketWire.Assembler],
    lock: WriteLock,
    closeSent: AtomicBoolean,
    inputRef: AtomicRef[PeerInput]
) extends TextSocket:
  import WebSocketWire.*

  /** Write one frame as a whole, in slices that each must be taken within the time limit. A frame
    * that the client does not take ends the connection.
    */
  private def write(frame: Chunk[Byte]): Boolean < Async = lock.run(put(frame))

  private def put(frame: Chunk[Byte]): Boolean < Async =
    def loop(from: Int): Boolean < Async =
      if from >= frame.length then true
      else
        val until = math.min(frame.length, from + Http1.SliceBytes)
        Deadline.within(limit)(link.put(frame.slice(from, until))).map {
          case Present(true) => loop(until)
          case _ => link.close.andThen(false)
        }
    loop(0)

  private def sendClose(code: CloseCode, reason: String): Unit < Async =
    closeSent.compareAndSet(false, true).map {
      case true => write(encode(Close, closePayload(code, reason))).unit
      case false => ()
    }

  private def end(event: SocketEvent.Closed): SocketEvent < Sync =
    inputRef.set(PeerInput.Ended(event)).andThen(event)

  /** Answer a frame that breaks the protocol or a bound with a Close frame, and read no more. */
  private def refuse(code: CloseCode, detail: String): SocketEvent < Async =
    val event: SocketEvent.Closed = new SocketEvent.Closed(code.value, detail)
    sendClose(code, detail).andThen(inputRef.set(PeerInput.Refused(event))).andThen(event)

  def receive: SocketEvent < Async =
    inputRef.get.map {
      case PeerInput.Ended(event) => event
      case PeerInput.Refused(event) => event
      case PeerInput.Open => next
    }

  private def next: SocketEvent < Async =
    bufferRef.get.map { buffer =>
      assemblerRef.get.map { assembler =>
        decode(buffer, assembler.room, expectMasked = true) match
          case Decoded.Incomplete =>
            link.take.map {
              case Absent => end(SocketEvent.Closed(Abnormal, ""))
              case Present(bytes) => bufferRef.set(buffer.concat(bytes)).andThen(next)
            }
          case Decoded.Invalid(code, detail) => refuse(code, detail)
          case frame: Decoded.Frame =>
            val (assembled, inbound) = assembler.accept(frame)
            bufferRef.set(buffer.drop(frame.length)).andThen(assemblerRef.set(assembled)).andThen {
              inbound match
                case Inbound.Idle => next
                case Inbound.TextMessage(text) => SocketEvent.Text(text)
                case Inbound.BinaryMessage => SocketEvent.Binary
                case Inbound.PingFrame(payload) => write(encode(Pong, payload)).andThen(next)
                case Inbound.CloseFrame(code, reason) =>
                  // The echo completes the close handshake that the client started.
                  sendClose(code.getOrElse(CloseCode.Normal), "")
                    .andThen(end(SocketEvent.Closed(code.fold(NoStatus)(_.value), reason)))
                case Inbound.Invalid(code, detail) => refuse(code, detail)
            }
      }
    }

  /** The check is made under the lock. A check before it would let a message that waits for the
    * lock go out after the Close frame, which RFC 6455 forbids.
    */
  def send(text: String): Boolean < Async =
    lock.run(
      closeSent.get.map {
        case true => false
        case false => put(encode(Text, Utf8.encode(text)))
      }
    )

  def close(code: CloseCode, reason: String): Unit < Async = sendClose(code, reason)

  /** Closing the link ends a write that waits for the client, and ends the read. */
  def abort: Unit < Async = closeSent.set(true).andThen(link.close)

  /** After the server sent its Close frame, wait within the time limit for the Close frame of the
    * client, so the close handshake is complete before the connection ends. Gives what the client
    * can still send; `Open` when the time limit passed.
    */
  def awaitPeerClose: PeerInput < Async =
    def drain: Unit < Async =
      receive.map {
        case SocketEvent.Closed(_, _) => ()
        case _ => drain
      }
    Deadline.within(limit)(drain).andThen(inputRef.get)
end WireSocket

private object WireSocket:
  /** Make the socket of an upgraded link. With `open = false` the `101` response did not reach the
    * client, and the socket starts closed, so the hub session ends at once.
    */
  def init(
      link: ByteLink,
      buffered: Chunk[Byte],
      maxMessage: Int,
      limit: TimeLimit,
      open: Boolean
  ): WireSocket < Sync =
    for
      buffer <- AtomicRef.init(buffered)
      assembler <- AtomicRef.init(WebSocketWire.Assembler.empty(maxMessage))
      lock <- WriteLock.init
      // two-state: this side has sent its last message, or it has not. Each side ends its own
      // direction, so the end of the input in `input` can come before this or after it.
      closeSent <- AtomicBoolean.init(!open)
      input <- AtomicRef.init[PeerInput](
        if open then PeerInput.Open
        else PeerInput.Ended(SocketEvent.Closed(WebSocketWire.Abnormal, ""))
      )
    yield new WireSocket(link, limit, buffer, assembler, lock, closeSent, input)
end WireSocket
