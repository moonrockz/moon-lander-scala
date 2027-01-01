package moonrockz.lander.signalr.client

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.*

/** Why a connection ended. */
enum CloseCause derives CanEqual:
  /** The program stopped the connection, or left its scope. */
  case Stopped

  /** The server sent a Close message. */
  case ServerClosed

  /** The server sent no message within the server timeout. */
  case TimedOut

  /** The WebSocket ended with no Close message. */
  case TransportLost(detail: String)

  /** The server sent a message that breaks the hub protocol or a limit of the client. */
  case ProtocolViolation(detail: String)
end CloseCause

/** How a connection ended: the cause, the error text of the server when it sent one, and whether
  * the server permits a reconnect. A text that the server sent has each token of the connection
  * replaced.
  */
final case class CloseInfo(cause: CloseCause, error: Option[String], allowReconnect: Boolean)
    derives CanEqual

/** Typed failure of a connection start or of a call. No text of a case holds an access token or a
  * connection token: each detail has the secrets of its connection replaced, also when the server
  * sent the text after the handshake. The `cause` of a `CodecError.Rejected` comes from a codec of
  * the program and cannot be rewritten, so a cause whose text holds a secret is dropped. A codec
  * that throws gives a `DecodeFailed` with the text of its error.
  */
enum ClientError derives CanEqual:
  /** The negotiate step failed. */
  case NegotiateFailed(detail: String)

  /** The server redirected the negotiate request more than `limit` times. */
  case TooManyRedirects(limit: Int)

  /** The WebSocket did not open. `status` is the HTTP status of a refused upgrade. */
  case WebSocketFailed(status: Option[Int], detail: String)

  /** The handshake failed, or no handshake response came in time. */
  case HandshakeFailed(detail: String)

  /** The hub completed the call with an error. */
  case HubError(text: String)

  /** The arguments of a call do not encode. */
  case EncodeFailed(error: CodecError)

  /** A result or a stream item does not decode. The connection stays open. */
  case DecodeFailed(error: CodecError)

  /** The connection ended before the call completed. */
  case Disconnected(info: CloseInfo)

  /** Human-readable description of the failure. */
  def message: String = this match
    case NegotiateFailed(detail) => s"The negotiate step failed: $detail"
    case TooManyRedirects(limit) =>
      s"The server redirected the negotiate request more than $limit times."
    case WebSocketFailed(Some(status), detail) =>
      s"The WebSocket did not open (status $status): $detail"
    case WebSocketFailed(None, detail) => s"The WebSocket did not open: $detail"
    case HandshakeFailed(detail) => s"The handshake failed: $detail"
    case HubError(text) => text
    case EncodeFailed(error) => s"The arguments do not encode: ${error.message}"
    case DecodeFailed(error) => s"The value from the hub does not decode: ${error.message}"
    case Disconnected(info) =>
      s"The connection ended before the call completed${info.error.fold("")(e => s": $e")}."
end ClientError

/** Configuration of one client connection.
  *
  * `accessToken` runs before each negotiate request and before the WebSocket start, until a
  * negotiate redirect gives its own token. A redirect with no token keeps this function, so the
  * host of the redirect URL gets the token of the program, as with the .NET and JavaScript clients:
  * connect only to a hub that you trust to redirect. Each call of the function must end within
  * `handshakeTimeout`: a function that gives no answer in that time, or that fails, fails the start
  * with the failure of its step, and the failure names only the type of the error. When the time
  * passes, the client interrupts the call. An interrupt in Kyo completes the promise that the
  * interrupted call waits on, so a function that waits on a promise it shares with other callers
  * must wait through `uninterruptible`. `server` declares the peer, which decides whether a
  * cancelled non-streaming invocation sends a CancelInvocation. `maxMessageSize` bounds one
  * received hub message; with `None` only the bound of the transport applies. `onUnhandled` gets
  * the name of each client method the server invoked that has no handler.
  */
final case class ClientOptions(
    skipNegotiation: Boolean = false,
    accessToken: Option[() => Option[AccessToken] < Async] = None,
    server: PeerProfile = PeerProfile.MoonLander,
    keepAliveInterval: TimeLimit = SignalRTimeDefaults.KeepAlive,
    serverTimeout: TimeLimit = SignalRTimeDefaults.ClientTimeout,
    handshakeTimeout: TimeLimit = SignalRTimeDefaults.HandshakeTimeout,
    maxMessageDepth: DepthLimit = DepthLimit.DefaultMessageDepth,
    maxMessageSize: Option[SizeLimit] = None,
    onUnhandled: MethodName => Unit < Sync = _ => ()
)

/** Immutable set of client method handlers. It is complete before the connection starts, so no
  * early call of the server is missed. Handlers of one connection run one after another, in the
  * order the server sent the calls.
  */
final class ClientHandlers private (
    private[client] val bound: Map[MethodName, ClientHandlers.Run]
):
  /** Add the handler of a client method with no result. A handler for the same name is replaced. */
  def on[A](method: ClientMethod[A])(handler: A => Unit < Async): ClientHandlers =
    new ClientHandlers(
      bound.updated(
        method.name,
        values =>
          ClientHandlers.decode(method.name, method.arguments, values).map { arguments =>
            handler(arguments).andThen(None)
          }
      )
    )

  /** Add the handler of a client method whose result goes back to the hub. A failure of the handler
    * goes to the hub as the error text of the result.
    */
  def onCall[A, R](call: ClientCall[A, R])(
      handler: A => R < (Async & Abort[String])
  ): ClientHandlers =
    new ClientHandlers(
      bound.updated(
        call.name,
        values =>
          ClientHandlers.decode(call.name, call.arguments, values).map { arguments =>
            handler(arguments).map { result =>
              call.result.encode(result, ValuePath.named("result")) match
                case Result.Success(value) => Some(value)
                case Result.Failure(error) => Abort.fail(error.message)
                case Result.Panic(_) =>
                  Abort.fail(s"The result of '${call.name.value}' does not encode.")
            }
          }
      )
    )

  /** Names of the client methods that have a handler. */
  def methods: Set[MethodName] = bound.keySet

  override def toString: String =
    s"ClientHandlers(${bound.keys.map(_.value).toVector.sorted.mkString(", ")})"
end ClientHandlers

object ClientHandlers:
  /** Decoded arguments in, the encoded result out; `None` for a handler with no result. */
  private[client] type Run = Vector[HubValue] => Option[HubValue] < (Async & Abort[String])

  /** A set with no handler. */
  val empty: ClientHandlers = new ClientHandlers(Map.empty)

  private def decode[A](
      name: MethodName,
      arguments: Arguments[A],
      values: Vector[HubValue]
  ): A < Abort[String] =
    arguments.decode(values) match
      case Result.Success(decoded) => decoded
      case Result.Failure(CodecError.Rejected(path, _, _)) =>
        Abort.fail(s"Failed to invoke '${name.value}': $path: the value is not valid")
      case Result.Failure(error) =>
        Abort.fail(s"Failed to invoke '${name.value}': ${error.message}")
      case Result.Panic(_) => Abort.fail(s"Failed to invoke '${name.value}'.")
end ClientHandlers

/** Why a transport could not give a negotiate response or a WebSocket. */
enum TransportFailure derives CanEqual:
  /** No response: a refused connection, a name that does not resolve, a TLS failure. */
  case Unreachable(detail: String)

  /** An HTTP response that is not `200` for negotiate, or not `101` for the WebSocket. */
  case Rejected(status: Option[Int])

  /** A response that is not usable. */
  case Malformed(detail: String)

  /** The WebSocket did not open, and the host does not say whether the server refused it or was not
    * there. A browser, Node.js and Bun say no more of a `WebSocket`.
    */
  case NotOpened

/** Response to a negotiate request. The connection core parses the body under its depth limit.
  * `toString` shows the status and the body length only, because a body can hold a token.
  */
final class NegotiateHttpResponse(val status: Int, val body: String):
  override def toString: String = s"NegotiateHttpResponse($status, ${body.length} body characters)"

/** What a WebSocket gave the client. */
enum ClientSocketEvent derives CanEqual:
  case Text(text: String)

  /** The socket ended. `code` is `None` when no close frame came. */
  case Closed(code: Option[Int])

/** Client-side port to one open WebSocket.
  *
  * `send` is safe to call from several fibers while another fiber waits in `receive`. After
  * `close`, or after the peer ended the socket, `receive` gives `Closed` and `send` gives `false`.
  */
trait ClientSocket:
  /** Wait for the next text message, or for the end of the socket. */
  def receive: ClientSocketEvent < Async

  /** Write one text message. Returns `false` once the socket is closed. */
  def send(text: String): Boolean < Async

  /** End the socket and free what it holds. Safe to call more than once.
    *
    * A close can wait for the Close frame of the peer, which only `receive` reads. So the
    * connection keeps a fiber in `receive` until it gives `Closed`.
    */
  def close: Unit < Async

/** Port to the network of a client: one HTTP request for negotiate and one WebSocket.
  *
  * A transport takes parsed URLs and tokens as values, so a URL text with a token exists only
  * inside its own request call. It has no time limit of its own that ends a step before
  * `ClientOptions.handshakeTimeout`. When the fiber that waits in `negotiate` or `open` is
  * interrupted, the transport frees what the step holds.
  */
trait ClientTransport:
  /** True when `open` can send an `Authorization` header. With `false` the connection core puts the
    * token in the `access_token` query value and passes no bearer token to `open`.
    */
  def headerAuthorization: Boolean

  /** Send `POST` to the negotiate URL, with the bearer token when there is one. */
  def negotiate(
      url: HubUrl,
      bearer: Option[AccessToken]
  ): NegotiateHttpResponse < (Async & Abort[TransportFailure])

  /** Open a WebSocket at the URL, with the bearer token when there is one.
    *
    * The socket belongs to the scope of the caller, which ends it at the latest. Register the
    * release in the step that makes the socket, with `Scope.acquireRelease`, so that an interrupt
    * cannot come between the two. The caller says goodbye with `ClientSocket.close` first, so the
    * release only has to free what is left, and it must do nothing for a socket that already ended.
    */
  def open(
      url: HubUrl,
      bearer: Option[AccessToken]
  ): ClientSocket < (Scope & Async & Abort[TransportFailure])
end ClientTransport
