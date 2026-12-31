package moonrockz.lander.signalr.client

import kyo.*
import moonrockz.lander.signalr.{AccessToken, HubUrl}
import scala.scalajs.js

/** `ClientTransport` on the two globals that a browser, Node.js and Bun share: `fetch` for
  * negotiate and `WebSocket` for the socket. It needs no module of Node.js.
  *
  * The `WebSocket` of these hosts takes no request header, so the connection core puts the token in
  * the `access_token` query value. A WebSocket that does not open gives `NotOpened`: the host does
  * not say whether the server refused it or was not there. A failure holds the name of an error and
  * never its text, because that text can hold the URL.
  *
  * A received message has no size bound of this transport, because the host reads a whole message
  * before it gives it. `ClientOptions.maxMessageSize` bounds each hub message after the read.
  *
  * @param host
  *   The host of the transport. A test gives its own.
  */
final class FetchTransport(host: WebHost = WebHost.global) extends ClientTransport:
  import FetchTransport.*

  /** A `WebSocket` of these hosts takes no request header. */
  val headerAuthorization: Boolean = false

  /** An interrupt of the fiber that waits does not stop the request, because `fetch` stops only
    * with a third global. The response is dropped when it comes.
    */
  def negotiate(
      url: HubUrl,
      bearer: Option[AccessToken]
  ): NegotiateHttpResponse < (Async & Abort[TransportFailure]) =
    settled(host.post(url, bearer)).map {
      case Right(response) => response
      case Left(name) => Abort.fail(TransportFailure.Unreachable(name.text))
    }

  /** The connection core gives no bearer token here, because `headerAuthorization` is false: the
    * token is in the URL. One that comes anyway is not sent.
    */
  def open(
      url: HubUrl,
      bearer: Option[AccessToken]
  ): ClientSocket < (Scope & Async & Abort[TransportFailure]) =
    AtomicRef.init[SocketLife[WebSocketHandle]](SocketLife.Unmade).map { life =>
      Mailbox.init[ClientSocketEvent].map { inbox =>
        Fiber.Promise.init[Unit, Any].map { opened =>
          // The scope of the caller owns the socket before the host makes one. So a socket that
          // was taken and then lost on its way to the caller ends with that scope.
          Scope
            .acquireRelease(Sync.defer(new WebSocketOf(life, inbox, opened)))(
              _.dispatch(SocketEvent.CloseAsked)
            )
            .map { socket =>
              // The finalizer covers each step of the wait: the making of the socket, the wait for
              // the host, and the step in which this fiber takes the socket. A socket that nobody
              // took when the wait ends, by a failure or by an interrupt, ends there.
              Sync.ensure(socket.dispatch(SocketEvent.WaitEnded)) {
                socket.make(host, url).andThen(opened.get).andThen(socket.take)
              }
            }
        }
      }
    }
end FetchTransport

object FetchTransport:
  /** A write waits while more bytes than this wait unsent, so a slow server slows the producer of
    * an upload stream. `WebSocket.send` itself takes any amount.
    */
  private[client] val WaitingLimit: UnsentBytes = UnsentBytes.of(1024.0 * 1024.0)

  /** How often a write that waits looks again. */
  private[client] val WaitingLook: Duration = 10.millis

  /** Wait for a promise. A rejection gives the name of its error and nothing else of it. */
  private def settled[A](promise: => js.Promise[A]): Either[ErrorName, A] < Async =
    Fiber.Promise.init[Either[ErrorName, A], Any].map { done =>
      Sync.Unsafe
        .defer {
          try
            val _ = promise.`then`[Unit](
              (value: A) => done.unsafe.completeDiscard(Result.succeed(Right(value))),
              js.defined((error: Any) =>
                done.unsafe.completeDiscard(Result.succeed(Left(ErrorName.of(error))))
              )
            )
          catch
            case error: Throwable =>
              done.unsafe.completeDiscard(Result.succeed(Left(ErrorName.of(error))))
        }
        .andThen(done.get)
    }

  /** One WebSocket of the transport. `life` is its whole state, with the socket of the host in it.
    * Each event of the host and of the program is a step of `SocketLife`, and the step and what
    * follows from it run in one turn of the JavaScript thread, so nothing comes between a new life
    * and its effects.
    */
  final private class WebSocketOf(
      life: AtomicRef[SocketLife[WebSocketHandle]],
      inbox: Mailbox[ClientSocketEvent],
      // The fiber that waits for the open wakes here. The life says what it wakes to.
      answered: Fiber.Promise[Unit, Any]
  ) extends ClientSocket,
        WebSocketEvents:

    private def applyNow(event: SocketEvent[WebSocketHandle])(using AllowUnsafe): Unit =
      val (next, effects) = SocketLife.step(life.unsafe.get(), event)
      life.unsafe.set(next)
      effects.foreach(runNow)

    private def runNow(effect: SocketEffect[WebSocketHandle])(using AllowUnsafe): Unit =
      effect match
        case SocketEffect.OpenSucceeded | SocketEffect.OpenFailed =>
          answered.unsafe.completeDiscard(Result.succeed(()))
        case SocketEffect.Deliver(text) =>
          Sync.Unsafe.evalOrThrow(inbox.offer(ClientSocketEvent.Text(text)))
        case SocketEffect.DeliverEnd(code) =>
          Sync.Unsafe.evalOrThrow(inbox.offer(ClientSocketEvent.Closed(code.map(_.value))))
        case SocketEffect.CloseSocket(socket) =>
          // A host can answer inside `close`. The life has moved on by then, so that is no event.
          try socket.close()
          catch case _: Throwable => ()

    /** A step of the program. */
    def dispatch(event: SocketEvent[WebSocketHandle]): Unit < Sync =
      Sync.Unsafe.defer(applyNow(event))

    /** Take the socket for the fiber that waited for it. The life says in the same step whether the
      * socket is still open, so the fiber gets an open socket or a failure, and never a socket that
      * ended while the fiber was on its way.
      */
    def take: ClientSocket < (Sync & Abort[TransportFailure]) =
      Sync.Unsafe
        .defer {
          applyNow(SocketEvent.Taken)
          life.unsafe.get() match
            case SocketLife.Open(_) => true
            case _ => false
        }
        .map(open => if open then this else Abort.fail(TransportFailure.NotOpened))

    /** Make the socket of the host, unless the wait for it was given up already. A host that makes
      * none, such as one that refuses the URL, gives a socket that ended.
      */
    def make(host: WebHost, url: HubUrl): Unit < Sync =
      Sync.Unsafe.defer {
        life.unsafe.get() match
          case SocketLife.Unmade =>
            val made =
              try SocketEvent.Made(host.webSocket(url, this))
              catch case _: Throwable => SocketEvent.Closed(None)
            applyNow(made)
          case SocketLife.Opening(_) | SocketLife.Opened(_) | SocketLife.Open(_) |
              SocketLife.Ended(_) =>
            ()
      }

    // ---- the host -----------------------------------------------------------------------------

    /** A step of the host. It throws nothing into the host: a step that fails is a defect of this
      * transport, and the socket ends, so its reader does not wait for a message that was lost.
      */
    private def fromHost(event: SocketEvent[WebSocketHandle]): Unit =
      import AllowUnsafe.embrace.danger
      try applyNow(event)
      catch
        case _: Throwable =>
          try applyNow(SocketEvent.CloseAsked)
          catch case _: Throwable => ()

    def opened(): Unit = fromHost(SocketEvent.Opened)
    def text(text: String): Unit = fromHost(SocketEvent.Text(text))
    def notText(): Unit = fromHost(SocketEvent.NotText)
    def failed(): Unit = fromHost(SocketEvent.Failed)
    def closed(code: Option[EndCode]): Unit = fromHost(SocketEvent.Closed(code))

    // ---- the program --------------------------------------------------------------------------

    /** The end stays the oldest item of the mailbox, so each later read gives it too. */
    def receive: ClientSocketEvent < Async =
      inbox.takeKeeping {
        case _: ClientSocketEvent.Closed => true
        case _: ClientSocketEvent.Text => false
      }

    def send(text: String): Boolean < Async =
      life.get.map {
        case SocketLife.Open(socket) =>
          // The life is read first: Bun keeps the unsent amount of a socket that ended.
          if socket.unsent.isMoreThan(WaitingLimit) then
            Async.sleep(WaitingLook).andThen(send(text))
          else
            Sync.defer {
              try
                socket.send(text)
                true
              catch case _: Throwable => false
            }
        case SocketLife.Unmade | SocketLife.Opening(_) | SocketLife.Opened(_) |
            SocketLife.Ended(_) =>
          false
      }

    /** End the socket at once. Node.js and Bun say nothing more when the server answers no Close
      * frame, so nothing waits for the host here.
      */
    def close: Unit < Async = dispatch(SocketEvent.CloseAsked)
  end WebSocketOf
end FetchTransport
