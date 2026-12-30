package moonrockz.lander.signalr.client

import kyo.*
import moonrockz.lander.signalr.*

/** A WebSocket that a test holds both ends of: it pushes what the server sends and reads what the
  * client wrote.
  */
final class FakeSocket private (
    private val inbox: Mailbox[ClientSocketEvent],
    private val written: AtomicRef[Vector[String]],
    private val ended: AtomicBoolean,
    private val stalled: AtomicBoolean,
    private val waiting: AtomicInt,
    private val reads: Fiber.Promise[Boolean, Any]
) extends ClientSocket:
  def receive: ClientSocketEvent < Async = inbox.take

  def send(text: String): Boolean < Async =
    ended.get.map {
      case true => false
      case false =>
        stalled.get.map {
          // The wait is shared by every stalled write. The masked wait keeps an interrupt of one
          // writer from completing it for the others.
          case true =>
            waiting.incrementAndGet
              .andThen(reads.uninterruptible.map(_.get))
              .map(taken => if taken then write(text) else false)
          case false => write(text)
        }
    }

  private def write(text: String): Boolean < Sync = written.updateAndGet(_ :+ text).andThen(true)

  def close: Unit < Async =
    ended.compareAndSet(false, true).map {
      // A closed socket refuses each write that waits, as a real socket does.
      case true =>
        reads
          .completeDiscard(Result.succeed(false))
          .andThen(inbox.offer(ClientSocketEvent.Closed(Some(1000))))
      case false => ()
    }

  /** Give the client one text from the server. */
  def push(text: String): Unit < Sync = inbox.offer(ClientSocketEvent.Text(text))

  /** Give the client one hub message from the server. */
  def push(message: HubMessage): Unit < Sync = push(message.toFrame.text)

  /** Make each later `send` wait until the socket is closed, as a server that stopped reading does.
    */
  def stall: Unit < Sync = stalled.set(true)

  /** Read again: each write that waits is taken, and later ones do not wait. A socket stalls once.
    */
  def resume: Unit < Sync =
    stalled.set(false).andThen(reads.completeDiscard(Result.succeed(true)))

  /** Wait, without a clock, until `count` writes of the client wait on the stalled socket. Gives
    * `false` when they do not come in time.
    */
  def awaitStalled(count: Int, tries: Int = 100000): Boolean < Async =
    waiting.get.map { seen =>
      if seen >= count then true
      else if tries <= 0 then false
      else Fiber.initUnscoped(()).map(_.get).andThen(awaitStalled(count, tries - 1))
    }

  /** True once the client closed the socket. */
  def isEnded: Boolean < Sync = ended.get

  /** The hub messages that the client wrote after its handshake request, oldest first. */
  def messages: Vector[HubMessage] < Sync =
    written.get.map { texts =>
      texts
        .drop(1)
        .flatMap(text =>
          HubMessage.parse(text.stripSuffix(Framing.RecordSeparator.toString)).toMaybe.toOption
        )
    }

  /** Wait, without a clock, until the client wrote `count` hub messages after its handshake. */
  def awaitMessages(count: Int, tries: Int = 100000): Vector[HubMessage] < Async =
    messages.map { seen =>
      if seen.length >= count || tries <= 0 then seen
      else Fiber.initUnscoped(()).map(_.get).andThen(awaitMessages(count, tries - 1))
    }
end FakeSocket

object FakeSocket:
  /** An open socket whose server already accepted the handshake. */
  def accepted: FakeSocket < Sync =
    for
      inbox <- Mailbox.init[ClientSocketEvent]
      written <- AtomicRef.init(Vector.empty[String])
      ended <- AtomicBoolean.init(false)
      stalled <- AtomicBoolean.init(false)
      waiting <- AtomicInt.init(0)
      reads <- Fiber.Promise.init[Boolean, Any]
      socket = new FakeSocket(inbox, written, ended, stalled, waiting, reads)
      _ <- socket.push(HandshakeResponse.Accepted.toFrame.text)
    yield socket

  /** A transport that negotiates the connection `c1` and opens `socket`. */
  def transport(socket: FakeSocket): ClientTransport = new ClientTransport:
    val headerAuthorization: Boolean = true

    def negotiate(
        url: HubUrl,
        bearer: Option[AccessToken]
    ): NegotiateHttpResponse < (Async & Abort[TransportFailure]) =
      new NegotiateHttpResponse(
        200,
        """{"negotiateVersion":1,"connectionId":"c1","connectionToken":"t1",""" +
          """"availableTransports":[{"transport":"WebSockets","transferFormats":["Text"]}]}"""
      )

    def open(
        url: HubUrl,
        bearer: Option[AccessToken]
    ): ClientSocket < (Async & Abort[TransportFailure]) = socket
end FakeSocket
