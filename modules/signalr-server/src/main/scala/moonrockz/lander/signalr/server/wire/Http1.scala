package moonrockz.lander.signalr.server.wire

import kyo.*
import moonrockz.lander.signalr.*

/** Head of one request that the listener accepted. */
final case class RequestHead(
    request: HttpRequest,
    /** Bytes of the head, up to and including its empty line. */
    headLength: Int,
    /** Bytes of the body that follow the head. The listener reads and discards them. */
    bodyLength: Int,
    /** True when the connection stays open after the response. */
    keepAlive: Boolean
) derives CanEqual

/** What the bytes read so far hold. */
enum HeadResult derives CanEqual:
  /** The head is not complete yet. */
  case Incomplete

  /** A complete head that the listener accepts. */
  case Complete(head: RequestHead)

  /** A head that the listener answers with `status` and then closes the connection. */
  case Refused(status: Int, detail: String)

/** Strict HTTP/1.1 request heads and response encoding for the hub listener.
  *
  * The parser refuses each ambiguous form instead of choosing a reading for it: a bare line feed or
  * carriage return, an obsolete folded header line, `Transfer-Encoding`, differing `Content-Length`
  * values, a missing or repeated `Host` in HTTP/1.1, a control character, and a target that is not
  * in origin form.
  */
object Http1:
  /** Most bytes of a response or of a WebSocket frame that one write hands to a connection. */
  val SliceBytes: Int = 65536

  private val Cr: Byte = '\r'.toByte
  private val Lf: Byte = '\n'.toByte

  private def refused(detail: String): HeadResult = HeadResult.Refused(400, detail)

  /** End of the head in `bytes`: the index after its empty line, `-1` when it is not complete, or a
    * refusal for a bare line break.
    */
  private def headEnd(bytes: Array[Byte]): Either[HeadResult, Int] =
    var index = 0
    var end = -1
    var broken: Option[HeadResult] = None
    while end < 0 && broken.isEmpty && index < bytes.length do
      val byte = bytes(index)
      if byte == Lf then
        if index == 0 || bytes(index - 1) != Cr then
          broken = Some(refused("A line feed has no carriage return before it."))
        else if index >= 3 && bytes(index - 2) == Lf && bytes(index - 3) == Cr then end = index + 1
      else if byte == Cr && index + 1 < bytes.length && bytes(index + 1) != Lf then
        broken = Some(refused("A carriage return has no line feed after it."))
      index += 1
    broken.toLeft(end)

  /** Parse the head of the next request from the bytes read so far. */
  def parseHead(input: Chunk[Byte], maxHead: SizeLimit, maxBody: SizeLimit): HeadResult =
    val bytes = input.toArray
    headEnd(bytes) match
      case Left(refusal) => refusal
      case Right(end) =>
        if end < 0 then
          if bytes.length > maxHead.toBytes then
            HeadResult.Refused(431, s"The request head passes ${maxHead.toBytes} bytes.")
          else HeadResult.Incomplete
        else if end > maxHead.toBytes then
          HeadResult.Refused(431, s"The request head passes ${maxHead.toBytes} bytes.")
        else parseLines(latin1(bytes, end - 4).split("\r\n", -1).toVector, end, maxBody)

  private def latin1(bytes: Array[Byte], length: Int): String =
    val chars = new Array[Char](length)
    var index = 0
    while index < length do
      chars(index) = (bytes(index) & 0xff).toChar
      index += 1
    new String(chars)

  private def isTargetText(text: String): Boolean =
    text.nonEmpty && text.forall(c => c > 0x20 && c < 0x7f)

  private def parseLines(lines: Vector[String], headLength: Int, maxBody: SizeLimit): HeadResult =
    val parts = lines.head.split(" ", -1)
    if parts.length != 3 || parts.exists(_.isEmpty) then
      refused("The request line is not a method, a target, and an HTTP version.")
    else
      val method = parts(0)
      val target = parts(1)
      val version = parts(2)
      if version != "HTTP/1.1" && version != "HTTP/1.0" then
        refused("The HTTP version is not HTTP/1.1 or HTTP/1.0.")
      else if !HttpText.isToken(method) then refused("The method is not a token.")
      else if method == "CONNECT" then
        HeadResult.Refused(405, "The listener serves no CONNECT request.")
      else if !isTargetText(target) || target.charAt(0) != '/' then
        refused("The request target is not in origin form.")
      else parseHeaders(lines.tail, method, target, version == "HTTP/1.1", headLength, maxBody)
  end parseLines

  private def parseHeaders(
      lines: Vector[String],
      method: String,
      target: String,
      isVersion11: Boolean,
      headLength: Int,
      maxBody: SizeLimit
  ): HeadResult =
    val headers = Vector.newBuilder[(String, String)]
    var broken: Option[HeadResult] = None
    var index = 0
    while broken.isEmpty && index < lines.length do
      val line = lines(index)
      val colon = line.indexOf(':')
      if line.isEmpty then broken = Some(refused("A header line is empty."))
      else if line.charAt(0) == ' ' || line.charAt(0) == '\t' then
        broken = Some(refused("A header line is folded."))
      else if colon <= 0 || !HttpText.isToken(line.substring(0, colon)) then
        broken = Some(refused("A header line has no valid name."))
      else
        headers += (HttpText.lower(line.substring(0, colon)) -> HttpText.trimOws(
          line.substring(colon + 1)
        ))
      index += 1
    broken.getOrElse(
      checkHeaders(headers.result(), method, target, isVersion11, headLength, maxBody)
    )
  end parseHeaders

  private def checkHeaders(
      headers: Vector[(String, String)],
      method: String,
      target: String,
      isVersion11: Boolean,
      headLength: Int,
      maxBody: SizeLimit
  ): HeadResult =
    val lengths = headers.collect { case ("content-length", value) => value }.distinct
    val hosts = headers.count(_._1 == "host")
    if headers.exists(_._1 == "transfer-encoding") then
      refused("The listener accepts no Transfer-Encoding.")
    else if lengths.length > 1 then refused("The Content-Length values differ.")
    else if lengths.exists(v => v.isEmpty || v.length > 10 || !v.forall(c => c >= '0' && c <= '9'))
    then refused("The Content-Length is not a number.")
    else if isVersion11 && hosts != 1 then refused("An HTTP/1.1 request needs one Host header.")
    else
      val bodyLength = lengths.headOption.fold(0L)(_.toLong)
      if bodyLength > maxBody.toBytes then
        HeadResult.Refused(413, s"The request body passes ${maxBody.toBytes} bytes.")
      else
        // A repeated Content-Length with one value is one header, not a joined list.
        val single = headers.filterNot(_._1 == "content-length") ++
          lengths.map(value => "content-length" -> value)
        HttpRequest.parse(HttpMethod.fromToken(method), target, single) match
          case Result.Success(request) =>
            val connection = request
              .header("connection")
              .fold(Vector.empty[String])(
                _.split(',').toVector.map(t => HttpText.lower(HttpText.trimOws(t)))
              )
            val keepAlive =
              if isVersion11 then !connection.contains("close")
              else connection.contains("keep-alive")
            HeadResult.Complete(RequestHead(request, headLength, bodyLength.toInt, keepAlive))
          case Result.Failure(error) => refused(error.message)
          case Result.Panic(_) => refused("The request head is not valid.")
      end if
    end if
  end checkHeaders

  /** Reason phrase of a status. */
  def reason(status: Int): String = status match
    case 101 => "Switching Protocols"
    case 200 => "OK"
    case 201 => "Created"
    case 202 => "Accepted"
    case 204 => "No Content"
    case 205 => "Reset Content"
    case 206 => "Partial Content"
    case 301 => "Moved Permanently"
    case 302 => "Found"
    case 303 => "See Other"
    case 304 => "Not Modified"
    case 307 => "Temporary Redirect"
    case 308 => "Permanent Redirect"
    case 400 => "Bad Request"
    case 401 => "Unauthorized"
    case 403 => "Forbidden"
    case 404 => "Not Found"
    case 405 => "Method Not Allowed"
    case 409 => "Conflict"
    case 413 => "Content Too Large"
    case 431 => "Request Header Fields Too Large"
    case 500 => "Internal Server Error"
    case 503 => "Service Unavailable"
    case other if other < 300 => "Success"
    case other if other < 400 => "Redirection"
    case other if other < 500 => "Client Error"
    case _ => "Server Error"

  /** One byte for each character. `HttpResponse.make` admits no character beyond U+00FF; one that
    * arrives here anyway is written as `?`, never as its low byte.
    */
  private def ascii(text: String): Chunk[Byte] =
    val bytes = new Array[Byte](text.length)
    var index = 0
    while index < text.length do
      val c = text.charAt(index)
      bytes(index) = if c <= 0xff then c.toByte else '?'.toByte
      index += 1
    Chunk.from(bytes)

  /** True when a response to `method` with `status` has no body on the wire. */
  def omitsBody(method: HttpMethod, status: Int): Boolean =
    method == HttpMethod.Head || HttpResponse.forbidsBody(status)

  /** Head of a response. The listener sets `Content-Length` and `Connection` itself. A `HEAD`
    * response names the length of the body it does not send; the statuses 204 and 304 name none.
    */
  def responseHead(response: HttpResponse, keepAlive: Boolean): Chunk[Byte] =
    val text = new StringBuilder(256)
    text.append("HTTP/1.1 ").append(response.status).append(' ').append(reason(response.status))
    text.append("\r\n")
    response.headers.foreach { case (name, value) =>
      text.append(name).append(": ").append(value).append("\r\n")
    }
    val length =
      if response.status == 204 || response.status == 304 then ""
      else s"content-length: ${response.body.length}\r\n"
    text.append(length)
    text
      .append("connection: ")
      .append(if keepAlive then "keep-alive" else "close")
      .append("\r\n\r\n")
    ascii(text.toString)
  end responseHead

  /** A response with no body that closes the connection, for a request the listener refuses. */
  def refusal(status: Int): Chunk[Byte] =
    ascii(s"HTTP/1.1 $status ${reason(status)}\r\ncontent-length: 0\r\nconnection: close\r\n\r\n")

  /** The `101` response to a WebSocket upgrade with the client key `key`. */
  def switchingProtocols(key: String): Chunk[Byte] =
    ascii(
      "HTTP/1.1 101 Switching Protocols\r\nupgrade: websocket\r\nconnection: Upgrade\r\n" +
        s"sec-websocket-accept: ${acceptKey(key)}\r\n\r\n"
    )

  /** The `Sec-WebSocket-Accept` value for a client key (RFC 6455, section 4.2.2). */
  def acceptKey(key: String): String =
    val joined = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    moonrockz.lander.signalr.Base64.encode(Chunk.from(Sha1.digest(ascii(joined).toArray)))
end Http1

/** SHA-1, which the WebSocket opening handshake needs. It is here because no digest API exists on
  * all three targets. It is not used for any secret.
  */
private[wire] object Sha1:
  def digest(message: Array[Byte]): Array[Byte] =
    val bits = message.length.toLong * 8
    val padded = new Array[Byte](((message.length + 8) / 64 + 1) * 64)
    java.lang.System.arraycopy(message, 0, padded, 0, message.length)
    padded(message.length) = 0x80.toByte
    var index = 0
    while index < 8 do
      padded(padded.length - 1 - index) = (bits >>> (8 * index)).toByte
      index += 1
    var h0 = 0x67452301
    var h1 = 0xefcdab89
    var h2 = 0x98badcfe
    var h3 = 0x10325476
    var h4 = 0xc3d2e1f0
    val words = new Array[Int](80)
    var block = 0
    while block < padded.length do
      var t = 0
      while t < 16 do
        val at = block + 4 * t
        words(t) = ((padded(at) & 0xff) << 24) | ((padded(at + 1) & 0xff) << 16) |
          ((padded(at + 2) & 0xff) << 8) | (padded(at + 3) & 0xff)
        t += 1
      while t < 80 do
        words(t) =
          Integer.rotateLeft(words(t - 3) ^ words(t - 8) ^ words(t - 14) ^ words(t - 16), 1)
        t += 1
      var a = h0
      var b = h1
      var c = h2
      var d = h3
      var e = h4
      t = 0
      while t < 80 do
        val mixed =
          if t < 20 then ((b & c) | (~b & d)) + 0x5a827999
          else if t < 40 then (b ^ c ^ d) + 0x6ed9eba1
          else if t < 60 then ((b & c) | (b & d) | (c & d)) + 0x8f1bbcdc
          else (b ^ c ^ d) + 0xca62c1d6
        val next = Integer.rotateLeft(a, 5) + mixed + e + words(t)
        e = d
        d = c
        c = Integer.rotateLeft(b, 30)
        b = a
        a = next
        t += 1
      h0 += a
      h1 += b
      h2 += c
      h3 += d
      h4 += e
      block += 64
    end while
    val out = new Array[Byte](20)
    val state = Array(h0, h1, h2, h3, h4)
    index = 0
    while index < 20 do
      out(index) = (state(index / 4) >>> (24 - 8 * (index % 4))).toByte
      index += 1
    out
  end digest
end Sha1
