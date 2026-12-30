package moonrockz.lander.signalr.client.wire

import kyo.*
import moonrockz.lander.signalr.{AccessToken, HubUrl}
import moonrockz.lander.signalr.wire.WebSocketWire

/** The opening handshake of a WebSocket from the side of the client (RFC 6455, section 4): the
  * request head, and the reading of the answer. Pure, so it runs on every target.
  */
object Upgrade:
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

  /** The request head for `url`. `key` is the `Sec-WebSocket-Key` value, and the bearer token goes
    * in an `Authorization` header. The text of a URL and of a token holds no space and no control
    * character, by the rules of `HubUrl` and `AccessToken`.
    */
  def request(url: HubUrl, key: HandshakeKey, bearer: Option[AccessToken]): Chunk[Byte] =
    val authority = url.port.fold(url.host)(port => s"${url.host}:$port")
    val authorization = bearer.fold("")(token => s"Authorization: Bearer ${token.expose}\r\n")
    ascii(
      s"GET ${url.requestTarget} HTTP/1.1\r\nHost: $authority\r\nUpgrade: websocket\r\n" +
        s"Connection: Upgrade\r\nSec-WebSocket-Key: ${key.text}\r\nSec-WebSocket-Version: 13\r\n" +
        authorization + "\r\n"
    )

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
      if ends && digits.forall(c => c >= '0' && c <= '9') then Some(digits.toInt) else None

  private def headers(lines: Array[String]): Option[Vector[(String, String)]] =
    val parsed = lines.toVector.map { line =>
      val colon = line.indexOf(':')
      if colon <= 0 || line.charAt(0) == ' ' || line.charAt(0) == '\t' then None
      else Some(line.substring(0, colon).toLowerCase -> line.substring(colon + 1).trim)
    }
    if parsed.forall(_.isDefined) then Some(parsed.flatten) else None

  /** Read the answer to a request that sent `key`. A head longer than `maxHead` bytes is invalid.
    */
  def read(bytes: Chunk[Byte], key: HandshakeKey, maxHead: Int): Answer =
    val end = endOfHead(bytes)
    if end < 0 then
      if bytes.length > maxHead then Answer.Invalid(Fault.HeadTooLong) else Answer.Incomplete
    else if end > maxHead then Answer.Invalid(Fault.HeadTooLong)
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
              val tokens = values("connection").flatMap(_.split(',')).map(_.trim.toLowerCase)
              if !values("upgrade").exists(_.equalsIgnoreCase("websocket")) then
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
final case class HandshakeKey private (text: String) derives CanEqual

object HandshakeKey:
  /** Number of random bytes in a key. */
  val Bytes: Int = 16

  /** Make the key from sixteen random bytes. */
  def of(nonce: Chunk[Byte]): Maybe[HandshakeKey] =
    if nonce.length == Bytes then
      Present(HandshakeKey(moonrockz.lander.signalr.Base64.encode(nonce)))
    else Absent
