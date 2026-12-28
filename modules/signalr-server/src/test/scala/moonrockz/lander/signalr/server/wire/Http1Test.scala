package moonrockz.lander.signalr.server.wire

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.{HttpMethod, HttpResponse}

/** Unit and boundary tests for the HTTP/1.1 request head parser, the response encoding, and the
  * WebSocket accept key (`R129`).
  */
class Http1Test extends Test[Any]:
  private val MaxHead: SizeLimit = SizeLimit.DefaultRequestHead
  private val MaxBody: SizeLimit = SizeLimit.DefaultRequestBody

  private def bytes(text: String): Chunk[Byte] = Chunk.from(text.map(_.toByte).toArray)
  private def text(chunk: Chunk[Byte]): String = new String(
    chunk.toArray.map(b => (b & 0xff).toChar)
  )

  private def parse(
      head: String,
      maxHead: SizeLimit = MaxHead,
      maxBody: SizeLimit = MaxBody
  ): HeadResult =
    Http1.parseHead(bytes(head), maxHead, maxBody)

  private def accepted(head: String)(using AssertScope): RequestHead =
    parse(head) match
      case HeadResult.Complete(parsed) => parsed
      case other => fail(s"The head was not accepted: $other")

  private def status(result: HeadResult): Option[Int] =
    result match
      case HeadResult.Refused(code, _) => Some(code)
      case _ => None

  private def hex(digest: Array[Byte]): String = digest.map(b => f"${b & 0xff}%02x").mkString

  "R129 a request head gives its method, target, headers, and length" in {
    val head =
      "POST /chat/negotiate?negotiateVersion=1 HTTP/1.1\r\nHost: hub.test\r\nX-Trace:  a b \t\r\n\r\n"
    val parsed = accepted(head)
    assert(parsed.request.method == HttpMethod.Post)
    assert(parsed.request.target == "/chat/negotiate?negotiateVersion=1")
    assert(parsed.request.header("host") == Some("hub.test"))
    assert(parsed.request.header("x-trace") == Some("a b"))
    assert(parsed.headLength == head.length)
    assert(parsed.bodyLength == 0)
    assert(parsed.keepAlive)
  }

  "R129 bytes after the head do not change the head, and the body length comes from Content-Length" in {
    val head = "POST /chat HTTP/1.1\r\nHost: hub.test\r\nContent-Length: 5\r\n\r\n"
    val parsed = accepted(head + "helloGET / HTTP/1.1\r\n")
    assert(parsed.headLength == head.length)
    assert(parsed.bodyLength == 5)
  }

  "R129 a head that is not complete yet is incomplete, also with no byte at all" in {
    val head = "GET /chat HTTP/1.1\r\nHost: hub.test\r\n\r\n"
    assert((0 until head.length).forall(n => parse(head.take(n)) == HeadResult.Incomplete))
  }

  "R129 HTTP/1.1 stays open unless it says close, and HTTP/1.0 closes unless it says keep-alive" in {
    assert(accepted("GET / HTTP/1.1\r\nHost: a\r\n\r\n").keepAlive)
    assert(!accepted("GET / HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n").keepAlive)
    assert(!accepted("GET / HTTP/1.1\r\nHost: a\r\nConnection: Upgrade, CLOSE\r\n\r\n").keepAlive)
    assert(!accepted("GET / HTTP/1.0\r\n\r\n").keepAlive)
    assert(accepted("GET / HTTP/1.0\r\nConnection: Keep-Alive\r\n\r\n").keepAlive)
  }

  "R129 a request line that is not a method, a target, and a version is 400" in {
    assert(status(parse("GET /chat\r\nHost: a\r\n\r\n")) == Some(400))
    assert(status(parse("GET  /chat HTTP/1.1\r\nHost: a\r\n\r\n")) == Some(400))
    assert(status(parse("GET /chat HTTP/1.1 extra\r\nHost: a\r\n\r\n")) == Some(400))
    assert(status(parse("GET /chat HTTP/2.0\r\nHost: a\r\n\r\n")) == Some(400))
    assert(status(parse("GET /chat http/1.1\r\nHost: a\r\n\r\n")) == Some(400))
    assert(status(parse("G(T /chat HTTP/1.1\r\nHost: a\r\n\r\n")) == Some(400))
    assert(status(parse("\r\nGET /chat HTTP/1.1\r\nHost: a\r\n\r\n")) == Some(400))
  }

  "R129 a target that is not in origin form is 400, and CONNECT is 405" in {
    assert(status(parse("GET http://hub.test/chat HTTP/1.1\r\nHost: a\r\n\r\n")) == Some(400))
    assert(status(parse("OPTIONS * HTTP/1.1\r\nHost: a\r\n\r\n")) == Some(400))
    assert(status(parse("GET /ch\u0001at HTTP/1.1\r\nHost: a\r\n\r\n")) == Some(400))
    assert(status(parse("GET /ch\u00e9 HTTP/1.1\r\nHost: a\r\n\r\n")) == Some(400))
    assert(
      status(parse("CONNECT hub.test:443 HTTP/1.1\r\nHost: hub.test:443\r\n\r\n")) == Some(405)
    )
  }

  "R129 a folded header line, a header with no name, and a control character are 400" in {
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\r\nX-A: 1\r\n folded\r\n\r\n")) == Some(400))
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\r\nX-A: 1\r\n\tfolded\r\n\r\n")) == Some(400))
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\r\n: no name\r\n\r\n")) == Some(400))
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\r\nno colon\r\n\r\n")) == Some(400))
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\r\nX A: 1\r\n\r\n")) == Some(400))
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\r\nX-A: a\u0001b\r\n\r\n")) == Some(400))
  }

  "R129 a bare line feed and a bare carriage return are 400" in {
    assert(status(parse("GET / HTTP/1.1\nHost: a\n\n")) == Some(400))
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\nX-A: 1\r\n\r\n")) == Some(400))
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\rb\r\n\r\n")) == Some(400))
  }

  "R129 Transfer-Encoding and Content-Length values that differ or are no number are 400" in {
    assert(
      status(parse("POST / HTTP/1.1\r\nHost: a\r\nTransfer-Encoding: chunked\r\n\r\n")) == Some(400)
    )
    assert(
      status(
        parse("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n")
      ) == Some(400)
    )
    assert(status(parse("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 1, 1\r\n\r\n")) == Some(400))
    assert(status(parse("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: -1\r\n\r\n")) == Some(400))
    assert(status(parse("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: +1\r\n\r\n")) == Some(400))
    assert(status(parse("POST / HTTP/1.1\r\nHost: a\r\nContent-Length:\r\n\r\n")) == Some(400))
    assert(
      status(parse("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 99999999999\r\n\r\n")) == Some(
        400
      )
    )
  }

  "R129 one Content-Length value sent twice is one header" in {
    val parsed =
      accepted("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 3\r\nContent-Length: 3\r\n\r\n")
    assert(parsed.bodyLength == 3)
    assert(parsed.request.header("content-length") == Some("3"))
  }

  "R129 an HTTP/1.1 request needs exactly one Host header, and HTTP/1.0 needs none" in {
    assert(status(parse("GET / HTTP/1.1\r\n\r\n")) == Some(400))
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\r\nHost: b\r\n\r\n")) == Some(400))
    assert(status(parse("GET / HTTP/1.1\r\nHost: a\r\nHost: a\r\n\r\n")) == Some(400))
    assert(accepted("GET / HTTP/1.0\r\n\r\n").request.header("host").isEmpty)
  }

  "R126 two Origin header lines reach the request as one joined value" in {
    val parsed = accepted(
      "GET / HTTP/1.1\r\nHost: a\r\nOrigin: https://a.test\r\nOrigin: https://b.test\r\n\r\n"
    )
    assert(parsed.request.header("origin") == Some("https://a.test,https://b.test"))
  }

  "R129 a body of 65536 bytes is accepted, and a longer one is 413 from the head alone" in {
    assert(
      accepted("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 65536\r\n\r\n").bodyLength == 65536
    )
    assert(
      status(parse("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 65537\r\n\r\n")) == Some(413)
    )
    assert(
      status(parse("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 1000000\r\n\r\n")) == Some(413)
    )
    assert(
      status(parse("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 9999999999\r\n\r\n")) == Some(413)
    )
  }

  "R129 a head at the head bound is accepted, and one byte more is 431, complete or not" in {
    val bound = SizeLimit.bytes(64).getOrElse(sys.error("bound"))
    val start = "GET / HTTP/1.1\r\nHost: a\r\nX-Pad: "
    def head(length: Int): String = start + "a" * (length - start.length - 4) + "\r\n\r\n"
    assert(parse(head(64), maxHead = bound).isInstanceOf[HeadResult.Complete])
    assert(status(parse(head(65), maxHead = bound)) == Some(431))
    assert(parse("a" * 64, maxHead = bound) == HeadResult.Incomplete)
    assert(status(parse("a" * 65, maxHead = bound)) == Some(431))
  }

  "R129 a response head has the status line, the headers in order, the length, and the connection choice" in {
    val response = HttpResponse
      .make(200, Vector("Content-Type" -> "text/html", "X-One" -> "1"), bytes("<p>hi</p>"))
      .getOrElse(sys.error("response"))
    assert(
      text(Http1.responseHead(response, keepAlive = true)) ==
        "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nX-One: 1\r\ncontent-length: 9\r\nconnection: keep-alive\r\n\r\n"
    )
    assert(
      text(Http1.responseHead(response, keepAlive = false)).endsWith("connection: close\r\n\r\n")
    )
  }

  "R129 a header value is written as one byte for each character" in {
    val response =
      HttpResponse.make(200, Vector("X-Name" -> "caf\u00E9")).getOrElse(sys.error("response"))
    val head = Http1.responseHead(response, keepAlive = true)
    assert(head.count(_ == 0xe9.toByte) == 1 && !head.exists(_ == 0xc3.toByte))
  }

  "R129 a HEAD response names the length of the body it leaves out, and 204 and 304 name none" in {
    val page =
      HttpResponse.make(200, Vector.empty, bytes("<p>hi</p>")).getOrElse(sys.error("response"))
    assert(Http1.omitsBody(HttpMethod.Head, 200))
    assert(!Http1.omitsBody(HttpMethod.Get, 200))
    assert(Http1.omitsBody(HttpMethod.Get, 204) && Http1.omitsBody(HttpMethod.Get, 304))
    assert(text(Http1.responseHead(page, keepAlive = true)).contains("content-length: 9\r\n"))
    assert(
      !text(Http1.responseHead(HttpResponse.bare(204), keepAlive = true)).contains("content-length")
    )
    assert(
      !text(Http1.responseHead(HttpResponse.bare(304), keepAlive = true)).contains("content-length")
    )
  }

  "R129 a refusal is a response with no body that closes the connection" in {
    assert(
      text(
        Http1.refusal(400)
      ) == "HTTP/1.1 400 Bad Request\r\ncontent-length: 0\r\nconnection: close\r\n\r\n"
    )
    assert(text(Http1.refusal(413)).startsWith("HTTP/1.1 413 Content Too Large\r\n"))
    assert(text(Http1.refusal(431)).startsWith("HTTP/1.1 431 Request Header Fields Too Large\r\n"))
  }

  "R129 each status has a reason phrase, also a status with no name of its own" in {
    assert(Http1.reason(101) == "Switching Protocols")
    assert(Http1.reason(404) == "Not Found")
    assert(Http1.reason(503) == "Service Unavailable")
    assert(Http1.reason(299) == "Success")
    assert(Http1.reason(399) == "Redirection")
    assert(Http1.reason(499) == "Client Error")
    assert(Http1.reason(599) == "Server Error")
  }

  "R129 the 101 response holds the accept key of RFC 6455 for the sample client key" in {
    assert(Http1.acceptKey("dGhlIHNhbXBsZSBub25jZQ==") == "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=")
    assert(
      text(Http1.switchingProtocols("dGhlIHNhbXBsZSBub25jZQ==")) ==
        "HTTP/1.1 101 Switching Protocols\r\nupgrade: websocket\r\nconnection: Upgrade\r\n" +
        "sec-websocket-accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n"
    )
  }

  "R129 SHA-1 gives the digests of the standard test vectors" in {
    assert(hex(Sha1.digest(Array.emptyByteArray)) == "da39a3ee5e6b4b0d3255bfef95601890afd80709")
    assert(hex(Sha1.digest(bytes("abc").toArray)) == "a9993e364706816aba3e25717850c26c9cd0d89d")
    assert(
      hex(Sha1.digest(bytes("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq").toArray)) ==
        "84983e441c3bd26ebaae4aa1f95129e5e54670f1"
    )
    // Lengths around the padding boundary of one block.
    assert(hex(Sha1.digest(bytes("a" * 55).toArray)) == "c1c8bbdc22796e28c0e15163d20899b65621d65a")
    assert(hex(Sha1.digest(bytes("a" * 56).toArray)) == "c2db330f6083854c99d4b5bfb6e8f29f201be699")
    assert(hex(Sha1.digest(bytes("a" * 64).toArray)) == "0098ba824b5c16427bd7a1122a5a442a25ec644d")
  }
end Http1Test
