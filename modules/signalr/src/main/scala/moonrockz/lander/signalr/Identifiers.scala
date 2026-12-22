package moonrockz.lander.signalr

import kyo.Result

/** Kind of a SignalR identifier or secret token, reported in parse errors. */
enum IdentifierKind derives CanEqual:
  case HubName
  case MethodName
  case InvocationId
  case StreamId
  case ConnectionId
  case ConnectionToken
  case UserId
  case GroupName
  case EndpointPath
  case AccessToken

  /** Human-readable label for diagnostics. */
  def label: String = this match
    case IdentifierKind.HubName => "hub name"
    case IdentifierKind.MethodName => "method name"
    case IdentifierKind.InvocationId => "invocation ID"
    case IdentifierKind.StreamId => "stream ID"
    case IdentifierKind.ConnectionId => "connection ID"
    case IdentifierKind.ConnectionToken => "connection token"
    case IdentifierKind.UserId => "user ID"
    case IdentifierKind.GroupName => "group name"
    case IdentifierKind.EndpointPath => "endpoint path"
    case IdentifierKind.AccessToken => "access token"
end IdentifierKind

/** The invariant violated when parsing a SignalR identifier. */
enum IdentifierRule derives CanEqual:
  case Empty
  case TooLong(limit: Int, length: Int)
  case FirstCharNotAllowed(char: Char)
  case CharNotAllowed(char: Char)
  case UnpairedSurrogate
  case NoLeadingSlash
  case EmptySegment

/** Typed error returned when parsing an invalid identifier.
  *
  * For secret token kinds (`ConnectionToken`, `AccessToken`), `text` is always `"[REDACTED]"`.
  */
final case class IdentifierError(
    kind: IdentifierKind,
    text: String,
    rule: IdentifierRule
) derives CanEqual:
  /** Human-readable description naming the identifier kind and broken rule. */
  def message: String =
    val reason = rule match
      case IdentifierRule.Empty => "the text is empty"
      case IdentifierRule.TooLong(limit, length) =>
        s"the text has $length characters; the limit is $limit"
      case IdentifierRule.FirstCharNotAllowed(c) =>
        s"the first character '${escapeChar(c)}' is not allowed"
      case IdentifierRule.CharNotAllowed(c) =>
        s"the character '${escapeChar(c)}' is not allowed"
      case IdentifierRule.UnpairedSurrogate =>
        "the text contains an unpaired UTF-16 surrogate"
      case IdentifierRule.NoLeadingSlash => "the path must start with '/'"
      case IdentifierRule.EmptySegment => "the path has an empty segment"
    s"Invalid ${kind.label} \"$text\": $reason"

  private def escapeChar(c: Char): String =
    if c < 0x20 || (c >= 0x7f && c <= 0x9f) then f"\\u${c.toInt}%04x" else c.toString
end IdentifierError

/** Shared length limits and Unicode-scalar validation helpers for SignalR identifiers. */
object Identifiers:
  /** Maximum Unicode scalar length of peer-chosen IDs (`InvocationId`, `StreamId`, `HubName`,
    * `MethodName`).
    */
  val IdLengthLimit: Int = 128

  /** Maximum Unicode scalar length of server-assigned names and IDs. */
  val NameLengthLimit: Int = 256

  /** Maximum Unicode scalar length of bearer access tokens. */
  val AccessTokenLengthLimit: Int = 16384

  /** Redaction placeholder for secret token representations and errors. */
  val Redacted: String = "[REDACTED]"

  private[signalr] def isAsciiLetter(c: Char): Boolean =
    (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')

  private[signalr] def isAsciiDigit(c: Char): Boolean =
    c >= '0' && c <= '9'

  private[signalr] def isControl(cp: Int): Boolean =
    cp < 0x20 || (cp >= 0x7f && cp <= 0x9f)

  /** Validate non-empty, Unicode scalar count <= limit, no lone surrogates, no control chars, and
    * optional whitespace ban.
    */
  private[signalr] def checkText(
      kind: IdentifierKind,
      text: String,
      limit: Int,
      noSpace: Boolean = false,
      redact: Boolean = false
  ): Result[IdentifierError, String] =
    val shown = if redact then Redacted else text
    if text.isEmpty then Result.fail(IdentifierError(kind, shown, IdentifierRule.Empty))
    else
      var i = 0
      var scalars = 0
      val len = text.length
      while i < len do
        val c = text.charAt(i)
        if Character.isHighSurrogate(c) then
          if i + 1 < len && Character.isLowSurrogate(text.charAt(i + 1)) then
            scalars += 1
            i += 2
          else return Result.fail(IdentifierError(kind, shown, IdentifierRule.UnpairedSurrogate))
        else if Character.isLowSurrogate(c) then
          return Result.fail(IdentifierError(kind, shown, IdentifierRule.UnpairedSurrogate))
        else
          val cp = c.toInt
          if isControl(cp) || (noSpace && Character.isWhitespace(c)) then
            return Result.fail(IdentifierError(kind, shown, IdentifierRule.CharNotAllowed(c)))
          scalars += 1
          i += 1
      end while
      if scalars > limit then
        Result.fail(IdentifierError(kind, shown, IdentifierRule.TooLong(limit, scalars)))
      else Result.succeed(text)
    end if
  end checkText
end Identifiers

/** Validated hub name (1..128 ASCII letters, digits, `-` or `_`, starting with an ASCII letter). */
opaque type HubName = String

object HubName:
  given CanEqual[HubName, HubName] = CanEqual.derived

  /** Parse a hub name. */
  def parse(text: String): Result[IdentifierError, HubName] =
    Identifiers.checkText(IdentifierKind.HubName, text, Identifiers.IdLengthLimit).flatMap { s =>
      val first = s.charAt(0)
      if !Identifiers.isAsciiLetter(first) then
        Result.fail(
          IdentifierError(IdentifierKind.HubName, s, IdentifierRule.FirstCharNotAllowed(first))
        )
      else
        var i = 0
        while i < s.length do
          val c = s.charAt(i)
          if !(Identifiers.isAsciiLetter(c) || Identifiers.isAsciiDigit(c) || c == '-' || c == '_')
          then
            return Result.fail(
              IdentifierError(IdentifierKind.HubName, s, IdentifierRule.CharNotAllowed(c))
            )
          i += 1
        Result.succeed(s)
      end if
    }

  extension (name: HubName)
    /** Raw hub name text. */
    def value: String = name
end HubName

/** Validated hub or client method name (1..128 Unicode scalars, no control or whitespace). */
opaque type MethodName = String

object MethodName:
  given CanEqual[MethodName, MethodName] = CanEqual.derived

  /** Parse a method name. */
  def parse(text: String): Result[IdentifierError, MethodName] =
    Identifiers.checkText(
      IdentifierKind.MethodName,
      text,
      Identifiers.IdLengthLimit,
      noSpace = true
    )

  extension (name: MethodName)
    /** Raw method name text. */
    def value: String = name
end MethodName

/** Validated invocation ID (1..128 Unicode scalars, no control chars). */
opaque type InvocationId = String

object InvocationId:
  given CanEqual[InvocationId, InvocationId] = CanEqual.derived

  /** Parse an invocation ID. */
  def parse(text: String): Result[IdentifierError, InvocationId] =
    Identifiers.checkText(IdentifierKind.InvocationId, text, Identifiers.IdLengthLimit)

  /** Decimal counter invocation ID matching .NET and JS SignalR clients. */
  def fromCounter(counter: Long): InvocationId =
    java.lang.Long.toUnsignedString(counter)

  /** Server-prefixed counter invocation ID avoiding accidental client counter overlap. */
  private[signalr] def fromServerCounter(counter: Long): InvocationId =
    "s" + java.lang.Long.toUnsignedString(counter)

  /** Convert a validated `StreamId` into an `InvocationId` for wire framing (identical rules). */
  private[signalr] def fromStreamId(streamId: StreamId): InvocationId =
    streamId.value

  extension (id: InvocationId)
    /** Raw invocation ID text. */
    def value: String = id
end InvocationId

/** Validated upload stream ID (1..128 Unicode scalars, no control chars). */
opaque type StreamId = String

object StreamId:
  given CanEqual[StreamId, StreamId] = CanEqual.derived

  /** Parse an upload stream ID. */
  def parse(text: String): Result[IdentifierError, StreamId] =
    Identifiers.checkText(IdentifierKind.StreamId, text, Identifiers.IdLengthLimit)

  /** Decimal counter stream ID. */
  def fromCounter(counter: Long): StreamId =
    java.lang.Long.toUnsignedString(counter)

  /** Convert a validated `InvocationId` into a `StreamId` for incoming stream lookup. */
  private[signalr] def fromInvocationId(invocationId: InvocationId): StreamId =
    invocationId.value

  extension (id: StreamId)
    /** Raw stream ID text. */
    def value: String = id
end StreamId

/** Validated public connection ID (1..256 Unicode scalars, no control or whitespace). */
opaque type ConnectionId = String

object ConnectionId:
  given CanEqual[ConnectionId, ConnectionId] = CanEqual.derived

  /** Parse a connection ID. */
  def parse(text: String): Result[IdentifierError, ConnectionId] =
    Identifiers.checkText(
      IdentifierKind.ConnectionId,
      text,
      Identifiers.NameLengthLimit,
      noSpace = true
    )

  extension (id: ConnectionId)
    /** Raw connection ID text. */
    def value: String = id
end ConnectionId

/** Private connection token from negotiate v1.
  *
  * Always renders as `"[REDACTED]"` in `toString` and parse errors; callers must explicitly call
  * `expose` at the transport boundary.
  */
final class ConnectionToken private (private val raw: String) derives CanEqual:
  /** Expose the raw token text strictly for building transport requests. */
  def expose: String = raw

  override def equals(other: Any): Boolean = other match
    case that: ConnectionToken => this.raw == that.raw
    case _ => false

  override def hashCode(): Int = raw.hashCode()

  override def toString: String = Identifiers.Redacted

object ConnectionToken:
  /** Parse a connection token; parse errors never contain the raw token text. */
  def parse(text: String): Result[IdentifierError, ConnectionToken] =
    Identifiers
      .checkText(
        IdentifierKind.ConnectionToken,
        text,
        Identifiers.NameLengthLimit,
        noSpace = true,
        redact = true
      )
      .map(new ConnectionToken(_))

/** Validated user identifier (1..256 Unicode scalars, no control chars). */
opaque type UserId = String

object UserId:
  given CanEqual[UserId, UserId] = CanEqual.derived

  /** Parse a user ID. */
  def parse(text: String): Result[IdentifierError, UserId] =
    Identifiers.checkText(IdentifierKind.UserId, text, Identifiers.NameLengthLimit)

  extension (id: UserId)
    /** Raw user ID text. */
    def value: String = id

/** Validated group name (1..256 Unicode scalars, no control chars). */
opaque type GroupName = String

object GroupName:
  given CanEqual[GroupName, GroupName] = CanEqual.derived

  /** Parse a group name. */
  def parse(text: String): Result[IdentifierError, GroupName] =
    Identifiers.checkText(IdentifierKind.GroupName, text, Identifiers.NameLengthLimit)

  extension (name: GroupName)
    /** Raw group name text. */
    def value: String = name

/** Validated URL path of a hub endpoint such as `/chat` or `/hubs/chat`. */
opaque type EndpointPath = String

object EndpointPath:
  given CanEqual[EndpointPath, EndpointPath] = CanEqual.derived

  /** Parse an endpoint path: leading `/`, non-empty unreserved segments, at most 256 chars. */
  def parse(text: String): Result[IdentifierError, EndpointPath] =
    Identifiers.checkText(IdentifierKind.EndpointPath, text, Identifiers.NameLengthLimit).flatMap {
      s =>
        if !s.startsWith("/") then
          Result.fail(
            IdentifierError(IdentifierKind.EndpointPath, s, IdentifierRule.NoLeadingSlash)
          )
        else
          var prev = ' '
          var i = 0
          while i < s.length do
            val c = s.charAt(i)
            if c == '/' && prev == '/' then
              return Result.fail(
                IdentifierError(IdentifierKind.EndpointPath, s, IdentifierRule.EmptySegment)
              )
            if !(c == '/' || Identifiers.isAsciiLetter(c) || Identifiers.isAsciiDigit(c) ||
                c == '-' || c == '.' || c == '_' || c == '~')
            then
              return Result.fail(
                IdentifierError(IdentifierKind.EndpointPath, s, IdentifierRule.CharNotAllowed(c))
              )
            prev = c
            i += 1
          if prev == '/' then
            Result.fail(
              IdentifierError(IdentifierKind.EndpointPath, s, IdentifierRule.EmptySegment)
            )
          else Result.succeed(s)
        end if
    }

  extension (path: EndpointPath)
    /** Raw endpoint path text. */
    def value: String = path

    /** Corresponding negotiate URL path (`<endpoint>/negotiate`). */
    def negotiate: String = s"$path/negotiate"
end EndpointPath

/** Private bearer access token (1..16,384 Unicode scalars, no control or whitespace).
  *
  * Always renders as `"[REDACTED]"` in `toString` and parse errors; callers must explicitly call
  * `expose` at the authentication or transport boundary.
  */
final class AccessToken private (private val raw: String) derives CanEqual:
  /** Expose the raw bearer token strictly at the authentication or transport boundary. */
  def expose: String = raw

  override def equals(other: Any): Boolean = other match
    case that: AccessToken => this.raw == that.raw
    case _ => false

  override def hashCode(): Int = raw.hashCode()

  override def toString: String = Identifiers.Redacted

object AccessToken:
  /** Parse an access token; parse errors never contain the raw token text. */
  def parse(text: String): Result[IdentifierError, AccessToken] =
    Identifiers
      .checkText(
        IdentifierKind.AccessToken,
        text,
        Identifiers.AccessTokenLengthLimit,
        noSpace = true,
        redact = true
      )
      .map(new AccessToken(_))

/** Credentials extracted from a request (bearer token or absent). */
final case class Credentials(token: Option[AccessToken]) derives CanEqual

object Credentials:
  /** Credentials with no token. */
  val Empty: Credentials = Credentials(None)

  /** Read the access token of a request: the `Authorization: Bearer` header first, and the
    * `access_token` query value when there is no bearer header. A token text that is not a valid
    * token value is an error that never holds the text.
    */
  def from(request: HttpRequest): Result[IdentifierError, Credentials] =
    val bearer = request.header("authorization").flatMap { value =>
      if value.length >= 7 && HubMap.toAsciiLower(value.substring(0, 7)) == "bearer " then
        Some(HttpText.trimOws(value.substring(7)))
      else None
    }
    bearer.orElse(request.queryValue("access_token")) match
      case None => Result.succeed(Credentials.Empty)
      case Some(text) => AccessToken.parse(text).map(token => Credentials(Some(token)))
end Credentials

/** Caller identity attached to a SignalR connection. */
final case class Identity private (
    userId: Option[UserId],
    claims: Vector[(String, String)]
) derives CanEqual:
  /** True when the identity holds the exact claim `(claimType, claimValue)`. */
  def hasClaim(claimType: String, claimValue: String): Boolean =
    claims.exists { case (k, v) => k == claimType && v == claimValue }

object Identity:
  /** An unauthenticated anonymous connection identity. */
  val Anonymous: Identity = Identity(None, Vector.empty)

  /** An authenticated user identity with optional claims. */
  def user(userId: UserId, claims: Vector[(String, String)] = Vector.empty): Identity =
    Identity(Some(userId), claims)

/** Cause of a SignalR connection disconnect reported to hub disconnect handlers. */
enum DisconnectCause derives CanEqual:
  case ClientClosed(error: Option[String])
  case TimedOut
  case HandshakeTimedOut
  case TransportError(detail: String)
  case ProtocolViolation(detail: String)
  case ClosedByServer
  case SlowClient
  case ServerStopped
