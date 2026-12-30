package moonrockz.lander.signalr.client.wire

import kyo.*
import moonrockz.lander.signalr.{AccessToken, HttpText, HubUrl, SizeLimit}
import moonrockz.lander.signalr.wire.WebSocketWire

/** The opening handshake of a WebSocket from the side of the client (RFC 6455, section 4): the
  * request head, and the reading of the answer. Pure, so it runs on every target.
  */
private[client] object Upgrade:
  /** What the bytes received so far say about the answer of the server. */
  enum Answer derives CanEqual:
    /** The head of the answer is not complete yet. */
    case Incomplete

    /** The server switched to the WebSocket protocol. `rest` holds the bytes after the head, which
      * are the first frames.
      */
    case Switched(rest: Chunk[Byte])

    /** The server answered with another status than `101`. */
    case Refused(status: Int)

    /** The answer is not a usable handshake answer. `reason` names the broken rule and holds no
      * byte of the answer.
      */
    case Invalid(reason: Fault)
  end Answer

  /** The rule that an answer broke. */
  enum Fault derives CanEqual:
    case HeadTooLong, StatusLine, HeaderLine, UpgradeHeader, ConnectionHeader, AcceptKey,
      Extension, Subprotocol

  private def ascii(text: String): Chunk[Byte] =
    val bytes = new Array[Byte](text.length)
    var index = 0
    while index < text.length do
      bytes(index) = text.charAt(index).toByte
      index += 1
    Chunk.from(bytes)

  /** True when each character is a visible ASCII character. A head is written as one byte for each
    * character, so another character has no byte of its own, and its low byte could be a space or a
    * line break.
    */
  private def isVisibleAscii(text: String): Boolean = text.forall(c => c >= 0x21 && c <= 0x7e)

  /** The request head for `url`. `key` is the `Sec-WebSocket-Key` value, and the bearer token goes
    * in an `Authorization` header.
    *
    * `HubUrl` and `AccessToken` refuse a space and a control character, and allow other characters
    * beyond ASCII. Gives `Absent` when the request target, the host or the token holds a character
    * that is not visible ASCII, so no text from a URL or a token can add a line to the head.
    */
  def request(url: HubUrl, key: HandshakeKey, bearer: Option[AccessToken]): Maybe[Chunk[Byte]] =
    val target = url.requestTarget
    val authority = url.port.fold(url.host)(port => s"${url.host}:$port")
    val token = bearer.map(_.expose)
    if !isVisibleAscii(target) || !isVisibleAscii(authority) || !token.forall(isVisibleAscii) then
      Absent
    else
      val authorization = token.fold("")(text => s"Authorization: Bearer $text\r\n")
      Present(
        ascii(
          s"GET $target HTTP/1.1\r\nHost: $authority\r\nUpgrade: websocket\r\n" +
            s"Connection: Upgrade\r\nSec-WebSocket-Key: ${key.text}\r\nSec-WebSocket-Version: 13\r\n" +
            authorization + "\r\n"
        )
      )
  end request

  private def endOfHead(bytes: Chunk[Byte]): Int =
    var index = 0
    var found = -1
    while found < 0 && index + 3 < bytes.length do
      if bytes(index) == '\r' && bytes(index + 1) == '\n' && bytes(index + 2) == '\r' &&
        bytes(index + 3) == '\n'
      then found = index
      index += 1
    found

  private def status(line: String): Option[Int] =
    val prefix = line.startsWith("HTTP/1.1 ") || line.startsWith("HTTP/1.0 ")
    if !prefix || line.length < 12 then None
    else
      val digits = line.substring(9, 12)
      val ends = line.length == 12 || line.charAt(12) == ' '
      // A status has three digits, and the first one is 1 to 5.
      val known = digits.forall(c => c >= '0' && c <= '9') && digits.charAt(0) >= '1' &&
        digits.charAt(0) <= '5'
      if ends && known then Some(digits.toInt) else None

  private def headers(lines: Array[String]): Option[Vector[(String, String)]] =
    val parsed = lines.toVector.map { line =>
      val colon = line.indexOf(':')
      if colon <= 0 || line.charAt(0) == ' ' || line.charAt(0) == '\t' then None
      else
        Some(
          HttpText.lower(line.substring(0, colon)) -> HttpText.trimOws(line.substring(colon + 1))
        )
    }
    if parsed.forall(_.isDefined) then Some(parsed.flatten) else None

  /** Read the answer to a request that sent `key`. A head of more than `maxHead` bytes, with its
    * empty line, is invalid, however the bytes arrive.
    */
  def read(bytes: Chunk[Byte], key: HandshakeKey, maxHead: SizeLimit): Answer =
    val end = endOfHead(bytes)
    val bound = maxHead.toBytes
    if end < 0 then
      // An end that comes later would lie beyond the bound.
      if bytes.length >= bound then Answer.Invalid(Fault.HeadTooLong) else Answer.Incomplete
    else if end + 4 > bound then Answer.Invalid(Fault.HeadTooLong)
    else
      val head = new String(bytes.take(end).toArray.map(b => (b & 0xff).toChar))
      val lines = head.split("\r\n", -1)
      status(lines(0)) match
        case None => Answer.Invalid(Fault.StatusLine)
        case Some(code) if code != 101 => Answer.Refused(code)
        case Some(_) =>
          headers(lines.drop(1)) match
            case None => Answer.Invalid(Fault.HeaderLine)
            case Some(fields) =>
              def values(name: String): Vector[String] = fields.collect { case (`name`, v) => v }
              val tokens =
                values("connection")
                  .flatMap(_.split(','))
                  .map(token => HttpText.lower(HttpText.trimOws(token)))
              if !values("upgrade").exists(value => HttpText.lower(value) == "websocket") then
                Answer.Invalid(Fault.UpgradeHeader)
              else if !tokens.contains("upgrade") then Answer.Invalid(Fault.ConnectionHeader)
              else if values("sec-websocket-accept") != Vector(WebSocketWire.acceptKey(key.text))
              then Answer.Invalid(Fault.AcceptKey)
              else if values("sec-websocket-extensions").nonEmpty then
                Answer.Invalid(Fault.Extension)
              else if values("sec-websocket-protocol").nonEmpty then
                Answer.Invalid(Fault.Subprotocol)
              else Answer.Switched(bytes.drop(end + 4))
      end match
    end if
  end read
end Upgrade

/** The `Sec-WebSocket-Key` of one handshake: sixteen random bytes as Base64 text. */
final private[client] case class HandshakeKey private (text: String) derives CanEqual

private[client] object HandshakeKey:
  /** Number of random bytes in a key. */
  val Bytes: Int = 16

  /** Make the key from sixteen random bytes. */
  def of(nonce: Chunk[Byte]): Maybe[HandshakeKey] =
    if nonce.length == Bytes then
      Present(HandshakeKey(moonrockz.lander.signalr.Base64.encode(nonce)))
    else Absent
