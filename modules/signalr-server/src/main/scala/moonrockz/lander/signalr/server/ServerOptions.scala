package moonrockz.lander.signalr.server

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.HubOptions
import moonrockz.lander.signalr.*

/** Random source of connection IDs and connection tokens. It is an input of the server, so a test
  * can fix the identifiers that a negotiate response holds.
  */
trait Entropy:
  /** Give `count` random bytes. */
  def bytes(count: Int): Chunk[Byte] < Sync

object Entropy:
  /** A source that gives the blocks in order and starts again after the last one. For tests. */
  def fixed(blocks: Chunk[Byte]*): Entropy =
    val all = blocks.toVector
    val next = new java.util.concurrent.atomic.AtomicInteger(0)
    new Entropy:
      def bytes(count: Int): Chunk[Byte] < Sync =
        Sync.defer {
          if all.isEmpty then Chunk.empty
          else all(Math.floorMod(next.getAndIncrement(), all.length))
        }

  /** Number of random bytes in one identifier: 128 bits. */
  val IdentifierBytes: Int = 16

  /** Text of an identifier: unpadded base64url, 22 characters for 16 bytes. */
  def identifierText(bytes: Chunk[Byte]): String =
    moonrockz.lander.signalr.Base64.encodeUrl(bytes)
end Entropy

/** Refusal of an authenticator. The reason goes to the program as an event with secrets replaced
  * and never to the client.
  */
final case class AuthRefused(reason: String) derives CanEqual

/** Program code that decides who a connection belongs to. A refusal is `401`; any other failure is
  * `500`.
  */
type Authenticator = Credentials => Identity < (Async & Abort[AuthRefused])

/** Result of an admission check. The name avoids `kyo.Admission`. */
enum RequestAdmission derives CanEqual:
  case Admit
  case Deny(reason: String)

/** TCP address of a hub listener. Port 0 asks the operating system for a free port. */
final case class BindAddress private (host: String, port: Int) derives CanEqual:
  override def toString: String =
    if host.indexOf(':') >= 0 then s"[$host]:$port" else s"$host:$port"

/** The rule a bind address broke. */
enum BindAddressError derives CanEqual:
  case MissingPort(text: String)
  case InvalidHost(text: String)
  case InvalidPort(text: String)

  /** Human-readable description of the broken rule. */
  def message: String = this match
    case MissingPort(text) => s"The bind address '$text' has no port. Use host:port."
    case InvalidHost(text) => s"The bind address '$text' has no valid host."
    case InvalidPort(text) => s"The port of the bind address '$text' is not from 0 to 65535."

object BindAddress:
  private def validHost(host: String): Boolean =
    host.nonEmpty && host.forall { c =>
      (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' ||
      c == '-' || c == ':'
    }

  /** Make a bind address from a host name or IP address and a port from 0 to 65535. */
  def of(host: String, port: Int): Result[BindAddressError, BindAddress] =
    if !validHost(host) then Result.fail(BindAddressError.InvalidHost(s"$host:$port"))
    else if port < 0 || port > 65535 then Result.fail(BindAddressError.InvalidPort(s"$host:$port"))
    else Result.succeed(BindAddress(host, port))

  /** Parse `host:port`, such as `127.0.0.1:5000` or `[::1]:5000`. */
  def parse(text: String): Result[BindAddressError, BindAddress] =
    val colon = text.lastIndexOf(':')
    if colon < 0 || (text.startsWith("[") && !text.substring(0, colon).endsWith("]")) then
      Result.fail(BindAddressError.MissingPort(text))
    else
      val rawHost = text.substring(0, colon)
      val host =
        if rawHost.startsWith("[") && rawHost.endsWith("]") then
          rawHost.substring(1, rawHost.length - 1)
        else rawHost
      val portText = text.substring(colon + 1)
      if !validHost(host) || (rawHost.indexOf(':') >= 0 && !rawHost.startsWith("[")) then
        Result.fail(BindAddressError.InvalidHost(text))
      else if portText.isEmpty || portText.length > 5 || !portText.forall(c => c >= '0' && c <= '9')
      then Result.fail(BindAddressError.InvalidPort(text))
      else
        val port = portText.toInt
        if port > 65535 then Result.fail(BindAddressError.InvalidPort(text))
        else Result.succeed(BindAddress(host, port))
    end if
  end parse
end BindAddress

/** What a hub endpoint or its listener did with a request. Each target is redacted, and each reason
  * has the secrets of its request replaced.
  */
enum ServerEvent derives CanEqual:
  /** The server answered a request with a response. */
  case Responded(method: HttpMethod, target: String, status: Int)

  /** The server upgraded a request to the WebSocket of a connection. */
  case Upgraded(target: String, connectionId: ConnectionId)

  /** The admission check, the authenticator, or the hub policy refused a request. */
  case Refused(target: String, status: Int, reason: String)

  /** The fallback failed, and the client got `500`. */
  case FallbackFailed(target: String, reason: String)

  /** A hosted hub service could not bind its address. */
  case BindFailed(address: BindAddress, detail: String)
end ServerEvent

/** Failure to start a hub listener. */
enum ServerError derives CanEqual:
  /** The address could not be bound, for example because it is in use. */
  case BindFailed(address: BindAddress, detail: String)

  /** The selected `kyo-net` backend is one the listener is not proven on. */
  case UnsupportedBackend(detail: String)

  /** Human-readable description that names the address or the backend. */
  def message: String = this match
    case BindFailed(address, detail) => s"The hub server could not bind $address: $detail"
    case UnsupportedBackend(detail) => s"The hub server does not support this backend: $detail"

/** Bounds of the hub listener.
  *
  * Keep `maxWebSocketMessage` above the message size limit of the hub (`HubOptions`). The listener
  * closes a WebSocket message beyond its own bound with the code `1009` before the hub sees it, so
  * with a smaller bound the client gets no hub Close message that names the hub limit.
  *
  * @param linger
  *   How long the listener still reads and drops the input of a client after it refused a request
  *   or a WebSocket frame. A close with unread input resets the connection, and a reset can remove
  *   the answer before the client reads it. The connection keeps its place of `maxConnections` for
  *   that time, or until the client ends its side.
  */
final case class ListenerOptions(
    maxConnections: CountLimit = CountLimit.DefaultConnections,
    maxRequestHead: SizeLimit = SizeLimit.DefaultRequestHead,
    maxRequestBody: SizeLimit = SizeLimit.DefaultRequestBody,
    maxWebSocketMessage: SizeLimit = SizeLimit.DefaultWebSocketMessage,
    linger: TimeLimit = SignalRTimeDefaults.Linger
) derives CanEqual

/** Configuration of one hub endpoint.
  *
  * `admit` sees every request other than `CONNECT` before routing. `fallback` serves each path that
  * is not of the hub. `authenticate` runs for each negotiate request and for each WebSocket upgrade
  * with no `id`; `authorize` is the hub policy for the identity of each new connection. A failing
  * `onEvent` is contained and never changes a response.
  */
final case class ServerOptions(
    endpoint: EndpointPath,
    hub: HubOptions = HubOptions.Default,
    negotiateTimeout: TimeLimit = SignalRTimeDefaults.NegotiateTimeout,
    closeGrace: TimeLimit = SignalRTimeDefaults.CloseGrace,
    authenticate: Option[Authenticator] = None,
    authorize: Identity => Boolean = _ => true,
    admit: HttpRequest => RequestAdmission = _ => RequestAdmission.Admit,
    fallback: Option[HttpRequest => HttpResponse < (Async & Abort[Throwable])] = None,
    onEvent: ServerEvent => Unit < Sync = _ => ()
)
