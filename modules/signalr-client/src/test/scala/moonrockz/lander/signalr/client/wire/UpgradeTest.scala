package moonrockz.lander.signalr.client.wire

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.{AccessToken, HubUrl, SizeLimit}
import moonrockz.lander.signalr.wire.WebSocketWire

/** The opening handshake of the client: its request head and its reading of the answer (`R136`).
  */
class UpgradeTest extends Test[Any]:
  import Upgrade.{Answer, Fault}

  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The test value is not valid: $result"))

  private val key: HandshakeKey =
    HandshakeKey.of(Chunk.from(Array.fill[Byte](16)(7))).getOrElse(sys.error("key"))

  private val accept: String = WebSocketWire.acceptKey(key.text)

  private def ascii(text: String): Chunk[Byte] = Chunk.from(text.map(_.toByte).toArray)

  private def answer(lines: String*): Chunk[Byte] = ascii(lines.mkString("", "\r\n", "\r\n\r\n"))

  private val good: Chunk[Byte] = answer(
    "HTTP/1.1 101 Switching Protocols",
    "Upgrade: websocket",
    "Connection: Upgrade",
    s"Sec-WebSocket-Accept: $accept"
  )

  private def read(bytes: Chunk[Byte], maxHead: Int = 16384): Answer =
    Upgrade.read(bytes, key, must(SizeLimit.bytes(maxHead)))

  private def shown(head: Maybe[Chunk[Byte]]): String =
    new String(head.getOrElse(sys.error("no request head")).toArray.map(b => (b & 0xff).toChar))

  "R136 a key is the Base64 text of sixteen bytes, and no other count makes one" in {
    assert(key.text == "BwcHBwcHBwcHBwcHBwcHBw==")
    assert(HandshakeKey.of(Chunk.from(Array.fill[Byte](15)(7))).isEmpty)
    assert(HandshakeKey.of(Chunk.from(Array.fill[Byte](17)(7))).isEmpty)
  }

  "R136 the request for a URL with no port and no token has no port in Host and no Authorization" in {
    val url = must(HubUrl.parse("https://hub.test/chat"))
    val head = shown(Upgrade.request(url, key, None))
    assert(
      head == "GET /chat HTTP/1.1\r\nHost: hub.test\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
        s"Sec-WebSocket-Key: ${key.text}\r\nSec-WebSocket-Version: 13\r\n\r\n"
    )
  }

  "R136 a whole answer switches and gives the bytes after its head" in {
    assert(read(good) == Answer.Switched(Chunk.empty))
    assert(read(good.concat(Chunk[Byte](1, 2, 3))) == Answer.Switched(Chunk[Byte](1, 2, 3)))
  }

  "R136 each strict prefix of an answer is incomplete" in
    assert((0 until good.length).forall(length => read(good.take(length)) == Answer.Incomplete))

  "R136 header names and the values of Upgrade and Connection match in any case, and Connection can list more" in {
    val mixed = answer(
      "HTTP/1.1 101 Switching Protocols",
      "UPGRADE: WebSocket",
      "connection: keep-alive, UPGRADE",
      s"sec-websocket-accept:   $accept  ",
      "Date: today"
    )
    assert(read(mixed) == Answer.Switched(Chunk.empty))
  }

  "R136 another status than 101 is a refusal with that status, whatever its headers" in {
    assert(
      read(answer("HTTP/1.1 401 Unauthorized", "WWW-Authenticate: Bearer")) == Answer.Refused(401)
    )
    assert(read(answer("HTTP/1.0 503 Service Unavailable")) == Answer.Refused(503))
    assert(read(answer("HTTP/1.1 200")) == Answer.Refused(200))
  }

  "R136 a status line that is not HTTP/1 with three digits is invalid" in {
    assert(read(answer("HTTP/2 101 Switching Protocols")) == Answer.Invalid(Fault.StatusLine))
    assert(read(answer("HTTP/1.1 10 Switching")) == Answer.Invalid(Fault.StatusLine))
    assert(read(answer("HTTP/1.1 1010 Switching")) == Answer.Invalid(Fault.StatusLine))
    assert(read(answer("101 Switching Protocols")) == Answer.Invalid(Fault.StatusLine))
  }

  "R136 a 101 answer that breaks a rule of the handshake names that rule" in {
    def with101(lines: String*): Answer =
      read(answer(("HTTP/1.1 101 Switching Protocols" +: lines)*))
    val upgrade = "Upgrade: websocket"
    val connection = "Connection: Upgrade"
    val acceptLine = s"Sec-WebSocket-Accept: $accept"
    assert(with101(connection, acceptLine) == Answer.Invalid(Fault.UpgradeHeader))
    assert(with101("Upgrade: h2c", connection, acceptLine) == Answer.Invalid(Fault.UpgradeHeader))
    assert(with101(upgrade, acceptLine) == Answer.Invalid(Fault.ConnectionHeader))
    assert(
      with101(upgrade, "Connection: close", acceptLine) == Answer.Invalid(Fault.ConnectionHeader)
    )
    assert(with101(upgrade, connection) == Answer.Invalid(Fault.AcceptKey))
    assert(
      with101(upgrade, connection, "Sec-WebSocket-Accept: AAAA") == Answer.Invalid(Fault.AcceptKey)
    )
    assert(with101(upgrade, connection, acceptLine, acceptLine) == Answer.Invalid(Fault.AcceptKey))
    assert(
      with101(upgrade, connection, acceptLine, "Sec-WebSocket-Extensions: permessage-deflate") ==
        Answer.Invalid(Fault.Extension)
    )
    assert(
      with101(upgrade, connection, acceptLine, "Sec-WebSocket-Protocol: json") ==
        Answer.Invalid(Fault.Subprotocol)
    )
    assert(with101(upgrade, "no colon here", acceptLine) == Answer.Invalid(Fault.HeaderLine))
    assert(with101(upgrade, " folded: line", acceptLine) == Answer.Invalid(Fault.HeaderLine))
  }

  "R136 a head beyond the bound is invalid, whether its end came or not" in {
    assert(read(good, maxHead = good.length) == Answer.Switched(Chunk.empty))
    assert(read(good, maxHead = good.length - 1) == Answer.Invalid(Fault.HeadTooLong))
    assert(
      read(ascii("HTTP/1.1 101 " + "x" * 40), maxHead = 32) == Answer.Invalid(Fault.HeadTooLong)
    )
    assert(read(ascii("HTTP/1.1 101 "), maxHead = 32) == Answer.Incomplete)
  }

  "R136 the bound gives one verdict for a head, however many of its bytes have come" in {
    // A head of one byte more than the bound is refused at the bound, with or without its end.
    val bound = good.length - 1
    assert(
      (bound to good.length).forall(length =>
        read(good.take(length), bound) == Answer.Invalid(Fault.HeadTooLong)
      )
    )
    assert((0 until bound).forall(length => read(good.take(length), bound) == Answer.Incomplete))
    // Bytes after a head that fits do not change the verdict.
    assert(read(good.concat(ascii("xyz")), maxHead = good.length) == Answer.Switched(ascii("xyz")))
  }

  "R135 a token or a path with a character beyond visible ASCII gives no request head" in {
    val plain = must(HubUrl.parse("http://hub.test/chat"))
    // U+010D and U+010A have the low bytes of a carriage return and a line feed.
    val forged = must(AccessToken.parse("a\u010d\u010aX-Evil:\u0120b"))
    assert(Upgrade.request(plain, key, Some(forged)).isEmpty)
    assert(Upgrade.request(plain, key, Some(must(AccessToken.parse("t\u00e4")))).isEmpty)
    val forgedPath = must(HubUrl.parse("http://hub.test/chat\u010d\u010aX-Evil:b"))
    assert(Upgrade.request(forgedPath, key, None).isEmpty)
    assert(Upgrade.request(must(HubUrl.parse("http://hub.test/ch\u00e4t")), key, None).isEmpty)
    // A host beyond ASCII is no hub URL at all, so it never reaches a request head.
    assert(HubUrl.parse("http://h\u00fcb.test/chat").isFailure)
  }

  "R136 visible ASCII passes into the request head as it is: a token with marks, an escaped path, a query, an IPv6 host" in {
    val url = must(HubUrl.parse("http://[::1]:5000/ch%C3%A4t?id=a%2Bb%2Fc%3D"))
    val head = shown(Upgrade.request(url, key, Some(must(AccessToken.parse("t-ana~!.+/=")))))
    assert(head.startsWith("GET /ch%C3%A4t?id=a%2Bb%2Fc%3D HTTP/1.1\r\nHost: [::1]:5000\r\n"))
    assert(head.contains("\r\nAuthorization: Bearer t-ana~!.+/=\r\n"))
  }

  "R136 a status below 100 or above 599 is no status" in {
    assert(read(answer("HTTP/1.1 000 Nothing")) == Answer.Invalid(Fault.StatusLine))
    assert(read(answer("HTTP/1.1 099 Nothing")) == Answer.Invalid(Fault.StatusLine))
    assert(read(answer("HTTP/1.1 600 Nothing")) == Answer.Invalid(Fault.StatusLine))
    assert(read(answer("HTTP/1.1 599 Last")) == Answer.Refused(599))
    assert(read(answer("HTTP/1.1 100 Continue")) == Answer.Refused(100))
  }
end UpgradeTest
