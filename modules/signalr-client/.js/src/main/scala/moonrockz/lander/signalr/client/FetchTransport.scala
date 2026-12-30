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
      case Left(name) => Abort.fail(TransportFailure.Unreachable(name))
    }

  def open(
      url: HubUrl,
      bearer: Option[AccessToken]
  ): ClientSocket < (Async & Abort[TransportFailure]) =
    AtomicRef.init[SocketLife](SocketLife.Opening).map { life =>
      Mailbox.init[ClientSocketEvent].map { inbox =>
        Fiber.Promise.init[OpenAnswer, Any].map { opened =>
          AtomicRef.init[Maybe[WebSocketHandle]](Absent).map { handle =>
            val socket = new WebSocketOf(life, inbox, opened, handle)
            // The finalizer covers the making of the socket too, so an interrupt at any step
            // leaves no socket that opens with nobody to close it.
            Sync
              .ensure(socket.dispatch(SocketEvent.OpenWaitEnded)) {
                socket.make(host, url).andThen(opened.get)
              }
              .map(answer => handed(socket, answer))
          }
        }
      }
    }

  private def handed(
      socket: ClientSocket,
      answer: OpenAnswer
  ): ClientSocket < Abort[TransportFailure] =
    answer match
      case OpenAnswer.Open => socket
      case OpenAnswer.NotOpen => Abort.fail(TransportFailure.NotOpened)
end FetchTransport

object FetchTransport:
  /** A write waits while more bytes than this wait unsent, so a slow server slows the producer of
    * an upload stream. `WebSocket.send` itself takes any amount.
    */
  private[client] val WaitingLimit: Double = 1024.0 * 1024.0

  /** How often a write that waits looks again. */
  private[client] val WaitingLook: Duration = 10.millis

  /** The answer to the wait for the open. */
  private enum OpenAnswer derives CanEqual:
    case Open, NotOpen

  /** Wait for a promise. A rejection gives the name of its error and nothing else of it. */
  private def settled[A](promise: => js.Promise[A]): Either[String, A] < Async =
    Fiber.Promise.init[Either[String, A], Any].map { done =>
      Sync.Unsafe
        .defer {
          try
            val _ = promise.`then`[Unit](
              (value: A) => done.unsafe.completeDiscard(Result.succeed(Right(value))),
              js.defined((error: Any) =>
                done.unsafe.completeDiscard(Result.succeed(Left(nameOf(error))))
              )
            )
          catch
            case error: Throwable =>
              done.unsafe.completeDiscard(Result.succeed(Left(nameOf(error))))
        }
        .andThen(done.get)
    }

  /** The `name` of a JavaScript error, such as `TypeError`. Its message, its `cause` and each other
    * property can hold the URL, so none of them is read.
    */
  private def nameOf(error: Any): String =
    error match
      case js.JavaScriptException(thrown) => nameOf(thrown)
      case _ =>
        val value = error.asInstanceOf[js.Dynamic]
        if js.typeOf(value) != "object" || value == null then "Error"
        else if js.typeOf(value.name) == "string" then value.name.asInstanceOf[String]
        else "Error"

  /** One WebSocket of the transport. `life` is its whole state: each event of the host and of the
    * program is a step of `SocketLife`, and this class only does what the step says.
    */
  final private class WebSocketOf(
      life: AtomicRef[SocketLife],
      inbox: Mailbox[ClientSocketEvent],
      answered: Fiber.Promise[OpenAnswer, Any],
      // Set one time, in the step that makes the socket of the host.
      handle: AtomicRef[Maybe[WebSocketHandle]]
  ) extends ClientSocket,
        WebSocketEvents:

    /** Make the socket of the host. A host that refuses the URL gives a socket that ended. */
    def make(host: WebHost, url: HubUrl): Unit < Sync =
      life.get.map {
        case SocketLife.Opening =>
          Sync.Unsafe.defer {
            try handle.unsafe.set(Present(host.webSocket(url, this)))
            catch case _: Throwable => closed(None)
          }
        // The wait was over before the socket was made.
        case SocketLife.Open | SocketLife.Ended(_) => ()
      }

    def dispatch(event: SocketEvent): Unit < Sync =
      life.get.map { current =>
        val (next, effects) = SocketLife.step(current, event)
        life.compareAndSet(current, next).map {
          case true => Kyo.foreachDiscard(effects)(run)
          case false => dispatch(event)
        }
      }

    private def run(effect: SocketEffect): Unit < Sync =
      effect match
        case SocketEffect.OpenSucceeded =>
          answered.completeDiscard(Result.succeed(OpenAnswer.Open))
        case SocketEffect.OpenFailed =>
          answered.completeDiscard(Result.succeed(OpenAnswer.NotOpen))
        case SocketEffect.Deliver(text) => inbox.offer(ClientSocketEvent.Text(text))
        case SocketEffect.DeliverEnd(code) => inbox.offer(ClientSocketEvent.Closed(code))
        case SocketEffect.CloseSocket =>
          handle.get.map {
            case Present(socket) =>
              Sync.defer {
                try socket.close()
                catch case _: Throwable => ()
              }
            case Absent => ()
          }

    // ---- the host -----------------------------------------------------------------------------

    private def fromHost(event: SocketEvent): Unit =
      import AllowUnsafe.embrace.danger
      Sync.Unsafe.evalOrThrow(dispatch(event))

    def opened(): Unit = fromHost(SocketEvent.Opened)
    def text(text: String): Unit = fromHost(SocketEvent.Text(text))
    def notText(): Unit = fromHost(SocketEvent.NotText)
    def failed(): Unit = fromHost(SocketEvent.Failed)
    def closed(code: Option[Int]): Unit = fromHost(SocketEvent.Closed(code))

    // ---- the program --------------------------------------------------------------------------

    /** The end stays in the mailbox, so each later read gives it too. */
    def receive: ClientSocketEvent < Async =
      inbox.take.map {
        case end: ClientSocketEvent.Closed => inbox.offer(end).andThen(end)
        case text => text
      }

    def send(text: String): Boolean < Async =
      life.get.map {
        case SocketLife.Open =>
          handle.get.map {
            case Present(socket) =>
              // The life is read first: Bun keeps the unsent amount of a socket that ended.
              if socket.waitingBytes > WaitingLimit then
                Async.sleep(WaitingLook).andThen(send(text))
              else
                Sync.defer {
                  try
                    socket.send(text)
                    true
                  catch case _: Throwable => false
                }
            case Absent => false
          }
        case SocketLife.Opening | SocketLife.Ended(_) => false
      }

    /** End the socket at once. Node.js and Bun say nothing more when the server answers no Close
      * frame, so nothing waits for the host here.
      */
    def close: Unit < Async = dispatch(SocketEvent.CloseAsked)
  end WebSocketOf
end FetchTransport
