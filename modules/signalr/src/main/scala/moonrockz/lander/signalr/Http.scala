package moonrockz.lander.signalr

import kyo.Chunk
import kyo.Result

/** HTTP request method. A method the server gives no meaning to is kept in `Other`. */
enum HttpMethod derives CanEqual:
  case Get, Head, Post, Put, Patch, Delete, Options, Connect, Trace
  case Other(token: String)

  /** Method token as it is written in a request line. */
  def name: String = this match
    case Get => "GET"
    case Head => "HEAD"
    case Post => "POST"
    case Put => "PUT"
    case Patch => "PATCH"
    case Delete => "DELETE"
    case Options => "OPTIONS"
    case Connect => "CONNECT"
    case Trace => "TRACE"
    case Other(token) => token
end HttpMethod

object HttpMethod:
  /** Method for a request-line token. Tokens are case-sensitive, so `get` is `Other("get")`. */
  def fromToken(token: String): HttpMethod = token match
    case "GET" => Get
    case "HEAD" => Head
    case "POST" => Post
    case "PUT" => Put
    case "PATCH" => Patch
    case "DELETE" => Delete
    case "OPTIONS" => Options
    case "CONNECT" => Connect
    case "TRACE" => Trace
    case other => Other(other)

/** The rule a request broke when `HttpRequest.parse` refused it. */
enum HttpRequestError derives CanEqual:
  /** The target does not start with `/`, or holds a space or a control character. */
  case TargetNotOriginForm
  case InvalidHeaderName(name: String)
  case InvalidHeaderValue(name: String)

  /** Human-readable description of the broken rule. It never holds a header value. */
  def message: String = this match
    case TargetNotOriginForm =>
      "The request target must start with '/' and hold no space or control character."
    case InvalidHeaderName(name) =>
      s"The header name '${HttpText.printable(name)}' is not an HTTP token."
    case InvalidHeaderValue(name) =>
      s"The value of the header '$name' holds a line break, a control character, or a character beyond U+00FF."

/** Character rules shared by the request and response values. */
private[signalr] object HttpText:
  def isTokenChar(c: Char): Boolean =
    Identifiers.isAsciiLetter(c) || Identifiers.isAsciiDigit(c) || "!#$%&'*+-.^_`|~".indexOf(c) >= 0

  def isToken(text: String): Boolean =
    text.nonEmpty && text.forall(isTokenChar)

  /** A header value holds no control character other than a horizontal tab, and no character beyond
    * U+00FF. A header is written as one byte for each character, so a character beyond U+00FF has
    * no byte of its own, and its low byte could be a line break.
    */
  def isFieldValue(text: String): Boolean =
    text.forall(c => c == '\t' || (c >= 0x20 && c != 0x7f && c <= 0xff))

  def trimOws(text: String): String =
    var start = 0
    var end = text.length
    while start < end && (text.charAt(start) == ' ' || text.charAt(start) == '\t') do start += 1
    while end > start && (text.charAt(end - 1) == ' ' || text.charAt(end - 1) == '\t') do end -= 1
    text.substring(start, end)

  def lower(text: String): String = HubMap.toAsciiLower(text)

  def printable(text: String): String =
    text.map(c => if c < 0x20 || c == 0x7f then '?' else c)

  private def hexValue(c: Char): Int =
    if c >= '0' && c <= '9' then c - '0'
    else if c >= 'a' && c <= 'f' then c - 'a' + 10
    else if c >= 'A' && c <= 'F' then c - 'A' + 10
    else -1

  /** Decode one query key or value: `+` is a space and `%XX` is a UTF-8 byte. A text that does not
    * decode is returned as it is, so decoding never fails.
    */
  def decodeQueryPart(raw: String): String =
    if raw.indexOf('%') < 0 && raw.indexOf('+') < 0 then raw
    else
      val bytes = new scala.collection.mutable.ArrayBuilder.ofByte
      var i = 0
      val len = raw.length
      while i < len do
        val c = raw.charAt(i)
        if c == '%' then
          if i + 2 >= len then return raw
          val hi = hexValue(raw.charAt(i + 1))
          val lo = hexValue(raw.charAt(i + 2))
          if hi < 0 || lo < 0 then return raw
          bytes += ((hi << 4) | lo).toByte
          i += 3
        else if c == '+' then
          bytes += ' '.toByte
          i += 1
        else if Character.isHighSurrogate(c) && i + 1 < len &&
          Character.isLowSurrogate(raw.charAt(i + 1))
        then
          bytes ++= Utf8.encodeArray(raw.substring(i, i + 2))
          i += 2
        else
          bytes ++= Utf8.encodeArray(c.toString)
          i += 1
        end if
      end while
      Utf8.decodeArray(bytes.result()).getOrElse(raw)

  /** Percent-encode one query key or value, keeping only the unreserved characters. */
  def encodeQueryPart(text: String, upperHex: Boolean = true): String =
    val digits = if upperHex then "0123456789ABCDEF" else "0123456789abcdef"
    val sb = new StringBuilder(text.length + 8)
    val bytes = Utf8.encodeArray(text)
    var i = 0
    while i < bytes.length do
      val b = bytes(i) & 0xff
      val c = b.toChar
      if Identifiers.isAsciiLetter(c) || Identifiers.isAsciiDigit(c) || c == '-' || c == '.' ||
        c == '_' || c == '~'
      then sb.append(c)
      else
        sb.append('%')
        sb.append(digits.charAt(b >>> 4))
        sb.append(digits.charAt(b & 0x0f))
      i += 1
    sb.toString
  end encodeQueryPart

  /** Split a raw query into its `key=value` pieces as they were sent, skipping empty pieces. */
  def rawQueryParts(rawQuery: String): Vector[(String, Option[String])] =
    if rawQuery.isEmpty then Vector.empty
    else
      rawQuery.split('&').toVector.filter(_.nonEmpty).map { piece =>
        val eq = piece.indexOf('=')
        if eq < 0 then (piece, None) else (piece.substring(0, eq), Some(piece.substring(eq + 1)))
      }

  def decodeQuery(rawQuery: String): Vector[(String, String)] =
    rawQueryParts(rawQuery).map { case (key, value) =>
      (decodeQueryPart(key), value.fold("")(decodeQueryPart))
    }
end HttpText

/** Parsed request head.
  *
  * Header names are lower case, and a repeated name holds its values joined by `,`. The path is the
  * text the client sent, not percent-decoded. Query keys and values are percent-decoded, in order.
  * `toString` shows the redacted target and no `authorization` value.
  */
final case class HttpRequest private (
    method: HttpMethod,
    path: String,
    query: Vector[(String, String)],
    headers: Vector[(String, String)],
    private val sentQuery: Option[String]
) derives CanEqual:
  /** Value of the header `name` in any letter case. */
  def header(name: String): Option[String] =
    val wanted = HttpText.lower(name)
    headers.collectFirst { case (k, v) if k == wanted => v }

  /** First value of the query key `name`. The match is exact and case-sensitive. */
  def queryValue(name: String): Option[String] =
    query.collectFirst { case (k, v) if k == name => v }

  /** Request target as the client sent it. It can hold tokens: show `redactedTarget` instead. */
  def target: String = sentQuery.fold(path)(q => s"$path?$q")

  /** Request target with each `id` and `access_token` value replaced. */
  def redactedTarget: String = Redaction.target(target)

  private[signalr] def rawQuery: String = sentQuery.getOrElse("")

  private def headerTokens(name: String): Vector[String] =
    header(name).fold(Vector.empty[String]) { value =>
      value.split(',').toVector.map(part => HttpText.lower(HttpText.trimOws(part)))
    }

  /** True for a `GET` that asks for a version 13 WebSocket with a 16-byte key. */
  def isWebSocketUpgrade: Boolean =
    method == HttpMethod.Get &&
      headerTokens("upgrade").contains("websocket") &&
      headerTokens("connection").contains("upgrade") &&
      header("sec-websocket-version").contains("13") &&
      header("sec-websocket-key").flatMap(Base64.decode).exists(_.length == 16)

  override def toString: String =
    val shown = headers.map { case (k, v) =>
      if k == "authorization" || k == "proxy-authorization" || k == "cookie" then
        s"$k: ${Redaction.Mask}"
      else s"$k: $v"
    }
    s"HttpRequest(${method.name} $redactedTarget, [${shown.mkString(", ")}])"
end HttpRequest

object HttpRequest:
  /** Parse a request head. This is the one place that joins repeated headers, so a request made by
    * a test equals the one a listener makes.
    */
  def parse(
      method: HttpMethod,
      target: String,
      headers: Vector[(String, String)] = Vector.empty
  ): Result[HttpRequestError, HttpRequest] =
    if !target.startsWith("/") || target.exists(c => c <= 0x20 || c == 0x7f) then
      Result.fail(HttpRequestError.TargetNotOriginForm)
    else
      val mark = target.indexOf('?')
      val path = if mark < 0 then target else target.substring(0, mark)
      val sentQuery = if mark < 0 then None else Some(target.substring(mark + 1))
      val order = Vector.newBuilder[String]
      val values = scala.collection.mutable.HashMap.empty[String, String]
      var i = 0
      while i < headers.length do
        val (rawName, rawValue) = headers(i)
        if !HttpText.isToken(rawName) then
          return Result.fail(HttpRequestError.InvalidHeaderName(rawName))
        val name = HttpText.lower(rawName)
        if !HttpText.isFieldValue(rawValue) then
          return Result.fail(HttpRequestError.InvalidHeaderValue(name))
        val value = HttpText.trimOws(rawValue)
        values.get(name) match
          case Some(previous) => values.update(name, s"$previous,$value")
          case None =>
            order += name
            values.update(name, value)
        i += 1
      Result.succeed(
        HttpRequest(
          method,
          path,
          sentQuery.fold(Vector.empty)(HttpText.decodeQuery),
          order.result().map(name => name -> values(name)),
          sentQuery
        )
      )
end HttpRequest

/** The rule a response broke when `HttpResponse.make` refused it. */
enum HttpResponseError derives CanEqual:
  case InvalidStatus(status: Int)
  case BodyNotAllowed(status: Int)
  case InvalidHeaderName(name: String)
  case InvalidHeaderValue(name: String)
  case ReservedHeader(name: String)
  case DuplicateHeader(name: String)

  /** Human-readable description of the broken rule. */
  def message: String = this match
    case InvalidStatus(status) => s"The status $status is not between 200 and 599."
    case BodyNotAllowed(status) => s"A response with the status $status cannot have a body."
    case InvalidHeaderName(name) =>
      s"The header name '${HttpText.printable(name)}' is not an HTTP token."
    case InvalidHeaderValue(name) =>
      s"The value of the header '$name' holds a line break, a control character, or a character beyond U+00FF."
    case ReservedHeader(name) => s"The server sets the header '$name' itself."
    case DuplicateHeader(name) => s"The header '$name' is given more than once."
end HttpResponseError

/** Parsed full response: a status from 200 to 599, headers, and the whole body.
  *
  * `toString` shows the status and the body length only, because a negotiate response body holds a
  * connection token.
  */
final case class HttpResponse private (
    status: Int,
    headers: Vector[(String, String)],
    body: Chunk[Byte]
) derives CanEqual:
  /** Value of the header `name` in any letter case. */
  def header(name: String): Option[String] =
    val wanted = HttpText.lower(name)
    headers.collectFirst { case (k, v) if HttpText.lower(k) == wanted => v }

  override def toString: String = s"HttpResponse($status, ${body.length} body bytes)"

object HttpResponse:
  /** Headers that the server writes itself, in lower case. */
  val ReservedHeaders: Set[String] =
    Set("connection", "content-length", "host", "keep-alive", "transfer-encoding", "upgrade")

  /** True for a status whose response never has a body. */
  def forbidsBody(status: Int): Boolean =
    status == 204 || status == 205 || status == 304

  /** Make a response, or name the rule it breaks. */
  def make(
      status: Int,
      headers: Vector[(String, String)] = Vector.empty,
      body: Chunk[Byte] = Chunk.empty
  ): Result[HttpResponseError, HttpResponse] =
    if status < 200 || status > 599 then Result.fail(HttpResponseError.InvalidStatus(status))
    else if forbidsBody(status) && body.nonEmpty then
      Result.fail(HttpResponseError.BodyNotAllowed(status))
    else
      val seen = scala.collection.mutable.HashSet.empty[String]
      var i = 0
      while i < headers.length do
        val (name, value) = headers(i)
        if !HttpText.isToken(name) then
          return Result.fail(HttpResponseError.InvalidHeaderName(name))
        if !HttpText.isFieldValue(value) then
          return Result.fail(HttpResponseError.InvalidHeaderValue(name))
        val key = HttpText.lower(name)
        if ReservedHeaders.contains(key) then
          return Result.fail(HttpResponseError.ReservedHeader(name))
        if !seen.add(key) then return Result.fail(HttpResponseError.DuplicateHeader(name))
        i += 1
      Result.succeed(HttpResponse(status, headers, body))

  /** A response with a status and no header and no body, for the statuses the server sends itself.
    */
  private[signalr] def bare(status: Int): HttpResponse =
    HttpResponse(status, Vector.empty, Chunk.empty)

  /** A `200` response with a UTF-8 JSON body. */
  private[signalr] def json(text: String): HttpResponse =
    HttpResponse(200, Vector("Content-Type" -> "application/json"), Utf8.encode(text))
end HttpResponse
