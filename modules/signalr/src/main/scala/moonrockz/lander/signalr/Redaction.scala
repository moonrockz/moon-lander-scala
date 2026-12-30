package moonrockz.lander.signalr

import kyo.Result

/** Replaces access tokens and connection tokens before a text reaches a log, an event, or an error.
  */
object Redaction:
  /** Text shown in place of a secret. */
  val Mask: String = Identifiers.Redacted

  /** True for a query key whose value is a secret: `id` or `access_token` in any letter case, after
    * percent-decoding. The match is wider than `HttpRequest.queryValue` on purpose: a key that the
    * server ignores can still hold a secret that the client meant to send.
    */
  def isSecretKey(rawKey: String): Boolean =
    val key = HttpText.lower(HttpText.decodeQueryPart(rawKey))
    key == "id" || key == "access_token"

  /** Redact a request target or a URL by key: every value of a secret key becomes `[REDACTED]`. The
    * text before the first `?` is kept as it is.
    */
  def target(target: String): String =
    val mark = target.indexOf('?')
    if mark < 0 then target
    else target.substring(0, mark + 1) + query(target.substring(mark + 1))

  private[signalr] def query(rawQuery: String): String =
    rawQuery
      .split("&", -1)
      .map { piece =>
        val eq = piece.indexOf('=')
        if eq >= 0 && isSecretKey(piece.substring(0, eq)) then piece.substring(0, eq + 1) + Mask
        else piece
      }
      .mkString("&")

  /** Redact a free text by value: each secret is replaced in its raw form and in its
    * percent-encoded forms. Empty secrets are skipped, and longer secrets are replaced first.
    */
  def text(text: String, secrets: Iterable[String]): String =
    val forms = secrets.iterator
      .filter(_.nonEmpty)
      .flatMap { secret =>
        Iterator(
          secret,
          HttpText.encodeQueryPart(secret, upperHex = true),
          HttpText.encodeQueryPart(secret, upperHex = false),
          HttpText.encodeQueryPart(secret, upperHex = true).replace("%20", "+")
        )
      }
      .toVector
      .distinct
      .sortBy(form => -form.length)
    forms.foldLeft(text)((acc, form) => acc.replace(form, Mask))
  end text

  /** Redact a codec error by value: each secret is replaced in the part of the error that holds
    * text of the value that did not decode. The path and the expected kinds are kept as they are.
    * The `cause` of `CodecError.Rejected` is a value of the program that cannot be rewritten, so a
    * cause whose text holds a secret is dropped, and any other cause is kept.
    */
  def codecError(error: CodecError, secrets: Iterable[String]): CodecError =
    error match
      case CodecError.IntegerOutOfRange(path, value, min, max) =>
        CodecError.IntegerOutOfRange(path, text(value, secrets), min, max)
      case CodecError.UnknownEnumValue(path, value) =>
        CodecError.UnknownEnumValue(path, text(value, secrets))
      case CodecError.InvalidText(path, format, invalid) =>
        CodecError.InvalidText(path, format, text(invalid, secrets))
      case CodecError.Rejected(path, detail, cause) =>
        val safe = cause.filter(value => text(value.toString, secrets) == value.toString)
        CodecError.Rejected(path, text(detail, secrets), safe)
      case other => other

  /** The secrets of a request: the credentials of its `Authorization` header, and each value of a
    * secret query key, both as it was sent and percent-decoded.
    */
  def secretsOf(request: HttpRequest): Vector[String] =
    val fromHeader = request.header("authorization").toVector.flatMap { value =>
      val space = value.indexOf(' ')
      if space < 0 then Vector(value) else Vector(HttpText.trimOws(value.substring(space + 1)))
    }
    val fromQuery = HttpText.rawQueryParts(request.rawQuery).flatMap {
      case (key, Some(value)) if isSecretKey(key) =>
        Vector(value, HttpText.decodeQueryPart(value))
      case _ => Vector.empty
    }
    (fromHeader ++ fromQuery).filter(_.nonEmpty).distinct
end Redaction

/** The rule a hub URL broke when `HubUrl.parse` refused it. No case holds the URL text. */
enum HubUrlError derives CanEqual:
  case UnsupportedScheme(scheme: String)
  case MissingScheme
  case HasFragment
  case HasUserInfo
  case MissingHost
  case InvalidHost
  case InvalidPort
  case InvalidCharacter

  /** Human-readable description of the broken rule. */
  def message: String = this match
    case UnsupportedScheme(scheme) =>
      s"The scheme '$scheme' is not supported. Use http, https, ws, or wss."
    case MissingScheme => "The hub URL has no scheme."
    case HasFragment => "A hub URL cannot have a fragment."
    case HasUserInfo => "A hub URL cannot hold user information."
    case MissingHost => "The hub URL has no host."
    case InvalidHost => "The host of the hub URL is not valid."
    case InvalidPort => "The port of the hub URL is not a number from 1 to 65535."
    case InvalidCharacter => "The hub URL holds a space or a control character."
end HubUrlError

/** Parsed URL of a hub endpoint, a negotiate request, or a WebSocket request.
  *
  * Query keys and values are held percent-decoded. `toString` redacts the value of each `id` and
  * `access_token` key; only `render` and `renderWebSocket` show the values, for a transport.
  */
final case class HubUrl private (
    secure: Boolean,
    host: String,
    port: Option[Int],
    path: String,
    query: Vector[(String, String)]
) derives CanEqual:
  /** Port the URL names, or the default port of its scheme. */
  def effectivePort: Int = port.getOrElse(if secure then 443 else 80)

  /** Path and query as a request target, starting with `/`. It can hold tokens. */
  def requestTarget: String =
    val shownPath = if path.isEmpty then "/" else path
    if query.isEmpty then shownPath else s"$shownPath?$queryText"

  private def queryText: String =
    query
      .map { case (k, v) => s"${HttpText.encodeQueryPart(k)}=${HttpText.encodeQueryPart(v)}" }
      .mkString("&")

  private def authority: String = port.fold(host)(p => s"$host:$p")

  private def renderWith(scheme: String): String =
    val tail = if query.isEmpty then path else s"$path?$queryText"
    s"$scheme://$authority$tail"

  /** The URL with an `http` or `https` scheme. It can hold tokens: pass it only to a transport. */
  def render: String = renderWith(if secure then "https" else "http")

  /** The URL with a `ws` or `wss` scheme. It can hold tokens: pass it only to a transport. */
  def renderWebSocket: String = renderWith(if secure then "wss" else "ws")

  /** This URL with one more query pair at the end. */
  def withQuery(key: String, value: String): HubUrl =
    copy(query = query :+ (key -> value))

  /** First value of the query key `name`. */
  def queryValue(name: String): Option[String] =
    query.collectFirst { case (k, v) if k == name => v }

  /** The negotiate URL of this endpoint: the path followed by `/negotiate`, the query kept, and
    * `negotiateVersion=1` added.
    */
  def negotiate: HubUrl =
    val base = if path.endsWith("/") then path.dropRight(1) else path
    copy(path = s"$base/negotiate").withQuery("negotiateVersion", "1")

  /** The WebSocket URL of this endpoint, with the transport `id` and, for a transport that permits
    * no header, the access token.
    */
  def connect(id: Option[String], accessToken: Option[AccessToken]): HubUrl =
    val withId = id.fold(this)(withQuery("id", _))
    accessToken.fold(withId)(token => withId.withQuery("access_token", token.expose))

  override def toString: String = Redaction.target(render)
end HubUrl

object HubUrl:
  private def isHostChar(c: Char): Boolean =
    Identifiers.isAsciiLetter(c) || Identifiers.isAsciiDigit(c) || c == '-' || c == '.'

  private def isAddressChar(c: Char): Boolean =
    Identifiers.isAsciiDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F') || c == ':' ||
      c == '.'

  private def parsePort(text: String): Result[HubUrlError, Int] =
    if text.isEmpty || text.length > 5 || !text.forall(Identifiers.isAsciiDigit) then
      Result.fail(HubUrlError.InvalidPort)
    else
      val port = text.toInt
      if port < 1 || port > 65535 then Result.fail(HubUrlError.InvalidPort)
      else Result.succeed(port)

  private def parseAuthority(text: String): Result[HubUrlError, (String, Option[Int])] =
    if text.indexOf('@') >= 0 then Result.fail(HubUrlError.HasUserInfo)
    else if text.isEmpty then Result.fail(HubUrlError.MissingHost)
    else if text.startsWith("[") then
      val close = text.indexOf(']')
      if close < 2 || !text.substring(1, close).forall(isAddressChar) then
        Result.fail(HubUrlError.InvalidHost)
      else
        val host = text.substring(0, close + 1)
        val rest = text.substring(close + 1)
        if rest.isEmpty then Result.succeed((host, None))
        else if rest.startsWith(":") then parsePort(rest.substring(1)).map(p => (host, Some(p)))
        else Result.fail(HubUrlError.InvalidHost)
    else
      val colon = text.indexOf(':')
      val host = if colon < 0 then text else text.substring(0, colon)
      if host.isEmpty then Result.fail(HubUrlError.MissingHost)
      else if !host.forall(isHostChar) then Result.fail(HubUrlError.InvalidHost)
      else if colon < 0 then Result.succeed((host, None))
      else parsePort(text.substring(colon + 1)).map(p => (host, Some(p)))

  /** Parse a hub URL with the scheme `http`, `https`, `ws`, or `wss`. A fragment and user
    * information are refused. No error holds the URL text, which can hold a token.
    */
  def parse(text: String): Result[HubUrlError, HubUrl] =
    if text.exists(c => c <= 0x20 || c == 0x7f) then Result.fail(HubUrlError.InvalidCharacter)
    else
      val schemeEnd = text.indexOf("://")
      if schemeEnd <= 0 then Result.fail(HubUrlError.MissingScheme)
      else
        val scheme = HttpText.lower(text.substring(0, schemeEnd))
        val secure: Result[HubUrlError, Boolean] = scheme match
          case "http" | "ws" => Result.succeed(false)
          case "https" | "wss" => Result.succeed(true)
          case other =>
            Result.fail(
              HubUrlError.UnsupportedScheme(
                if other.forall(c => Identifiers.isAsciiLetter(c) || Identifiers.isAsciiDigit(c))
                then other
                else Redaction.Mask
              )
            )
        val rest = text.substring(schemeEnd + 3)
        if rest.indexOf('#') >= 0 then secure.flatMap(_ => Result.fail(HubUrlError.HasFragment))
        else
          val pathStart = rest.indexWhere(c => c == '/' || c == '?')
          val authority = if pathStart < 0 then rest else rest.substring(0, pathStart)
          val tail = if pathStart < 0 then "" else rest.substring(pathStart)
          val mark = tail.indexOf('?')
          val path = if mark < 0 then tail else tail.substring(0, mark)
          val query =
            if mark < 0 then Vector.empty else HttpText.decodeQuery(tail.substring(mark + 1))
          for
            isSecure <- secure
            hostPort <- parseAuthority(authority)
          yield HubUrl(isSecure, HttpText.lower(hostPort._1), hostPort._2, path, query)
      end if
end HubUrl
