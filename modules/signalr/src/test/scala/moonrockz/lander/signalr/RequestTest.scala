package moonrockz.lander.signalr

import kyo.Chunk
import kyo.Result
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.{Assertions, must}

/** Unit and boundary tests for the pure request, response, route, negotiation, credential,
  * redaction, and hub URL values (`R120–R123`, `R126`, `R128`, `R131`, `R135`, `R136`).
  */
class RequestTest extends Test[Any] with Assertions:

  private val chat: EndpointPath = must(EndpointPath.parse("/chat"))

  private def request(
      method: HttpMethod,
      target: String,
      headers: Vector[(String, String)] = Vector.empty
  ): HttpRequest =
    must(HttpRequest.parse(method, target, headers))

  private def cid(text: String): ConnectionId =
    must(ConnectionId.parse(text))

  private def token(text: String): ConnectionToken =
    must(ConnectionToken.parse(text))

  private def v1(id: String, tok: String): NegotiatedConnection =
    NegotiatedConnection(
      cid(id),
      NegotiatedToken.Version1(token(tok)),
      Vector(AvailableTransport.WebSocketsDefault)
    )

  private def v0(id: String): NegotiatedConnection =
    NegotiatedConnection(
      cid(id),
      NegotiatedToken.Version0,
      Vector(AvailableTransport.WebSocketsDefault)
    )

  "R120 Route.of compares the raw path with the endpoint path and its negotiate URL" in {
    def route(method: HttpMethod, target: String): Route = Route.of(chat, request(method, target))
    assert(route(HttpMethod.Post, "/news/negotiate") == Route.Other)
    assert(route(HttpMethod.Get, "/chat/negotiate") == Route.MethodNotAllowed)
    assert(route(HttpMethod.Post, "/Chat/negotiate") == Route.Other)
    assert(route(HttpMethod.Post, "/chat/negotiate/") == Route.Other)
    assert(route(HttpMethod.Post, "/%63hat/negotiate") == Route.Other)
    assert(route(HttpMethod.Post, "/chatx/negotiate") == Route.Other)
    assert(route(HttpMethod.Post, "/chat/negotiate") == Route.Negotiate(NegotiateVersion.Version0))
    assert(route(HttpMethod.Get, "/chat") == Route.Connect(None))
    assert(route(HttpMethod.Delete, "/chat?id=abc") == Route.Connect(Some("abc")))
    assert(route(HttpMethod.Get, "/chat/") == Route.Other)
    assert(route(HttpMethod.Get, "/") == Route.Other)
  }

  "R121 the negotiate version is 1 only for decimal digits that are not all zero" in {
    def version(target: String): Route = Route.of(chat, request(HttpMethod.Post, target))
    val one = Route.Negotiate(NegotiateVersion.Version1)
    val zero = Route.Negotiate(NegotiateVersion.Version0)
    assert(version("/chat/negotiate?negotiateVersion=1") == one)
    assert(version("/chat/negotiate?negotiateVersion=2") == one)
    assert(version("/chat/negotiate?negotiateVersion=007") == one)
    assert(version("/chat/negotiate") == zero)
    assert(version("/chat/negotiate?negotiateVersion=abc") == zero)
    assert(version("/chat/negotiate?negotiateVersion=0") == zero)
    assert(version("/chat/negotiate?negotiateVersion=00") == zero)
    assert(version("/chat/negotiate?negotiateVersion=") == zero)
    assert(version("/chat/negotiate?negotiateVersion=-1") == zero)
    assert(version("/chat/negotiate?negotiateVersion=1a") == zero)
    // The first value of a repeated key wins, and the key is case-sensitive.
    assert(version("/chat/negotiate?negotiateVersion=0&negotiateVersion=1") == zero)
    assert(version("/chat/negotiate?NegotiateVersion=1") == zero)
  }

  "R122 Negotiations attaches a version 1 connection by token and a version 0 connection by ID" in {
    val start = Negotiations.empty().add(v1("c1", "t1"), Identity.Anonymous, 0L)
    assert(start.pending == 1)
    val (byId, idLookup) = start.attach("c1", 1L)
    assert(idLookup == Lookup.NotFound && byId.pending == 1)
    val (attached, found) = start.attach("t1", 1L)
    assert(found == Lookup.Found(v1("c1", "t1"), Identity.Anonymous))
    assert(attached.pending == 0 && attached.attached == 1)
    val (still, second) = attached.attach("t1", 2L)
    assert(second == Lookup.InUse && still.attached == 1)
    val released = attached.release(cid("c1"))
    assert(released.attached == 0)
    assert(released.attach("t1", 3L)._2 == Lookup.NotFound)
    assert(start.attach("unknown", 1L)._2 == Lookup.NotFound)

    val zero = Negotiations.empty().add(v0("c0"), Identity.Anonymous, 0L)
    assert(zero.attach("c0", 1L)._2 == Lookup.Found(v0("c0"), Identity.Anonymous))
  }

  "R122 Negotiations keeps the identity that a connection was negotiated for" in {
    val ana = Identity.user(must(UserId.parse("ana")))
    val reg = Negotiations.empty().add(v1("c1", "t1"), ana, 0L)
    assert(reg.attach("t1", 5L)._2 == Lookup.Found(v1("c1", "t1"), ana))
  }

  "R123 a pending connection attaches one millisecond before its timeout and not at it" in {
    val reg = Negotiations.empty().add(v1("c1", "t1"), Identity.Anonymous, 1000L)
    assert(reg.attach("t1", 1000L + 14999L)._2.isInstanceOf[Lookup.Found])
    val (after, lookup) = reg.attach("t1", 1000L + 15000L)
    assert(lookup == Lookup.NotFound && after.pending == 0)
    assert(reg.expire(1000L + 14999L).pending == 1)
    assert(reg.expire(1000L + 15000L).pending == 0)
    // An attached connection does not expire.
    val (attached, _) = reg.attach("t1", 1001L)
    assert(attached.expire(1000L + 60000L).attached == 1)
    // A custom timeout moves the boundary.
    val short = Negotiations
      .empty(must(TimeLimit.ofMillis(10)))
      .add(v1("c2", "t2"), Identity.Anonymous, 0L)
    assert(short.attach("t2", 9L)._2.isInstanceOf[Lookup.Found])
    assert(short.attach("t2", 10L)._2 == Lookup.NotFound)
  }

  "R672 the expiry of some connections among 200,000 takes exactly those, and a request does not walk the others" in {
    // One connection comes each millisecond, and each request expires first, as the endpoint does.
    // A registry that walks all entries for that looks at 20,000,000,000 of them here.
    val count = 200000
    val limit = must(TimeLimit.ofMillis(count))
    val from = java.lang.System.nanoTime()
    val full = (0 until count).foldLeft(Negotiations.empty(limit)) { (registry, n) =>
      registry.expire(n.toLong).add(v1(s"c$n", s"t$n"), Identity.Anonymous, n.toLong)
    }
    assert(full.pending == count)
    // At this time the first 1,000 reached the limit.
    val now = count.toLong + 999L
    val later = full.expire(now)
    assert(later.pending == count - 1000)
    assert(later.attach("t999", now)._2 == Lookup.NotFound)
    assert(later.attach("t1000", now)._2.isInstanceOf[Lookup.Found])
    assert(later.attach(s"t${count - 1}", now)._2.isInstanceOf[Lookup.Found])
    // It takes a second or two. The walk takes minutes.
    val seconds = (java.lang.System.nanoTime() - from) / 1000000000L
    assert(seconds < 45)
  }

  "R672 a connection that was added late and reads an earlier time expires first" in {
    val reg = Negotiations
      .empty(must(TimeLimit.ofMillis(50)))
      .add(v1("c1", "t1"), Identity.Anonymous, 105L)
      .add(v1("c2", "t2"), Identity.Anonymous, 100L)
      .expire(150L)
    assert(reg.pending == 1)
    assert(reg.attach("t2", 150L)._2 == Lookup.NotFound)
    assert(reg.attach("t1", 150L)._2.isInstanceOf[Lookup.Found])
  }

  "R126 a repeated header is one value joined with a comma, and names are lower case" in {
    val built = request(
      HttpMethod.Get,
      "/chat",
      Vector("Origin" -> "https://a.example", "X-One" -> " 1 ", "origin" -> "https://b.example")
    )
    assert(built.header("ORIGIN").contains("https://a.example,https://b.example"))
    assert(built.headers.map(_._1) == Vector("origin", "x-one"))
    assert(built.header("x-one").contains("1"))
    val same = request(
      HttpMethod.Get,
      "/chat",
      Vector("origin" -> "https://a.example,https://b.example", "x-one" -> "1")
    )
    assert(built == same)
  }

  "R127 a request keeps the raw path and gives decoded query values in order" in {
    val built = request(HttpMethod.Get, "/a%20b/c?x=1&name=a+b%21&x=2&flag&bad=%zz&=v")
    assert(built.path == "/a%20b/c")
    assert(
      built.query == Vector(
        "x" -> "1",
        "name" -> "a b!",
        "x" -> "2",
        "flag" -> "",
        "bad" -> "%zz",
        "" -> "v"
      )
    )
    assert(built.queryValue("x").contains("1"))
    assert(built.queryValue("X").isEmpty)
    assert(built.target == "/a%20b/c?x=1&name=a+b%21&x=2&flag&bad=%zz&=v")
  }

  "R129 HttpRequest.parse names the broken rule" in {
    def parse(target: String, headers: Vector[(String, String)] = Vector.empty) =
      HttpRequest.parse(HttpMethod.Get, target, headers)
    assert(parse("chat").failure.contains(HttpRequestError.TargetNotOriginForm))
    assert(parse("").failure.contains(HttpRequestError.TargetNotOriginForm))
    assert(parse("http://example.test/chat").failure.contains(HttpRequestError.TargetNotOriginForm))
    assert(parse("/a b").failure.contains(HttpRequestError.TargetNotOriginForm))
    assert(
      parse("/", Vector("bad name" -> "v")).failure
        .contains(HttpRequestError.InvalidHeaderName("bad name"))
    )
    assert(
      parse("/", Vector("X-A" -> "a\r\nb")).failure
        .contains(HttpRequestError.InvalidHeaderValue("x-a"))
    )
    assert(
      parse("/", Vector("X-A" -> "a\u010Ab")).failure
        .contains(HttpRequestError.InvalidHeaderValue("x-a"))
    )
    assert(parse("/", Vector("X-A" -> "caf\u00E9")).isSuccess)
  }

  "R122 isWebSocketUpgrade needs GET, the upgrade headers, version 13, and a 16-byte key" in {
    val key = Base64.encode(Chunk.from(Array.fill[Byte](16)(7)))
    val headers = Vector(
      "Host" -> "example.test",
      "Upgrade" -> "WebSocket",
      "Connection" -> "keep-alive, Upgrade",
      "Sec-WebSocket-Version" -> "13",
      "Sec-WebSocket-Key" -> key
    )
    assert(request(HttpMethod.Get, "/chat", headers).isWebSocketUpgrade)
    assert(!request(HttpMethod.Post, "/chat", headers).isWebSocketUpgrade)
    assert(!request(HttpMethod.Get, "/chat").isWebSocketUpgrade)
    def without(name: String) = headers.filterNot(_._1 == name)
    assert(!request(HttpMethod.Get, "/chat", without("Upgrade")).isWebSocketUpgrade)
    assert(!request(HttpMethod.Get, "/chat", without("Connection")).isWebSocketUpgrade)
    assert(!request(HttpMethod.Get, "/chat", without("Sec-WebSocket-Key")).isWebSocketUpgrade)
    val version8 = without("Sec-WebSocket-Version") :+ ("Sec-WebSocket-Version" -> "8")
    assert(!request(HttpMethod.Get, "/chat", version8).isWebSocketUpgrade)
    val shortKey = without("Sec-WebSocket-Key") :+ ("Sec-WebSocket-Key" -> "AAAA")
    assert(!request(HttpMethod.Get, "/chat", shortKey).isWebSocketUpgrade)
  }

  "R128 HttpResponse.make returns a typed error that names the broken rule" in {
    val page = Utf8.encode("<p>hi</p>")
    assert(HttpResponse.make(199).failure.contains(HttpResponseError.InvalidStatus(199)))
    assert(HttpResponse.make(600).failure.contains(HttpResponseError.InvalidStatus(600)))
    assert(HttpResponse.make(200).isSuccess && HttpResponse.make(599).isSuccess)
    assert(
      HttpResponse
        .make(200, Vector("X-A" -> "a\nb"))
        .failure
        .contains(HttpResponseError.InvalidHeaderValue("X-A"))
    )
    // A header is written one byte for each character. A character beyond U+00FF has no single
    // byte, and its low byte can be a line break: U+010D U+010A would be written as CR LF.
    assert(
      HttpResponse
        .make(302, Vector("Location" -> "/login?next=\u010D\u010ASet-Cookie: x=y"))
        .failure
        .contains(HttpResponseError.InvalidHeaderValue("Location"))
    )
    assert(
      HttpResponse
        .make(200, Vector("X-A" -> "\u0100"))
        .failure
        .contains(HttpResponseError.InvalidHeaderValue("X-A"))
    )
    assert(HttpResponse.make(200, Vector("X-A" -> "caf\u00E9 \u00FF")).isSuccess)
    assert(
      HttpResponse
        .make(200, Vector("X\r\nA" -> "v"))
        .failure
        .contains(HttpResponseError.InvalidHeaderName("X\r\nA"))
    )
    assert(
      HttpResponse.make(204, body = page).failure.contains(HttpResponseError.BodyNotAllowed(204))
    )
    assert(
      HttpResponse.make(205, body = page).failure.contains(HttpResponseError.BodyNotAllowed(205))
    )
    assert(
      HttpResponse.make(304, body = page).failure.contains(HttpResponseError.BodyNotAllowed(304))
    )
    assert(HttpResponse.make(204).isSuccess)
    assert(
      HttpResponse
        .make(200, Vector("X-A" -> "1", "x-a" -> "2"))
        .failure
        .contains(HttpResponseError.DuplicateHeader("x-a"))
    )
    val ok = HttpResponse.make(200, Vector("Content-Type" -> "text/html"), page)
    assert(ok.exists(r => r.status == 200 && r.body == page))
    assert(ok.exists(_.header("content-type").contains("text/html")))
  }

  "R128 HttpResponse.make refuses each header that the server sets, in any letter case" in {
    val reserved =
      Vector("Content-Length", "Connection", "Host", "Keep-Alive", "Transfer-Encoding", "Upgrade")
    reserved.foreach { name =>
      Vector(name, name.toLowerCase, name.toUpperCase).foreach { spelled =>
        assert(
          HttpResponse
            .make(200, Vector(spelled -> "x"))
            .failure
            .contains(HttpResponseError.ReservedHeader(spelled)),
          spelled
        )
      }
    }
  }

  "R131 Credentials.from reads the bearer header first and the access_token query value second" in {
    def tokenOf(target: String, headers: Vector[(String, String)] = Vector.empty) =
      Credentials.from(request(HttpMethod.Get, target, headers)).map(_.token.map(_.expose))
    assert(tokenOf("/chat?access_token=abc") == Result.succeed(Some("abc")))
    assert(
      tokenOf("/chat?access_token=q", Vector("Authorization" -> "Bearer h")) ==
        Result.succeed(Some("h"))
    )
    assert(
      tokenOf("/chat", Vector("authorization" -> "bearer  h2 ")) == Result.succeed(Some("h2"))
    )
    assert(tokenOf("/chat", Vector("Authorization" -> "Basic abc")) == Result.succeed(None))
    assert(tokenOf("/chat") == Result.succeed(None))
    // The key is exact: another letter case is not the access token.
    assert(tokenOf("/chat?Access_Token=abc") == Result.succeed(None))
    val bad = Credentials.from(request(HttpMethod.Get, "/chat?access_token=a%01b"))
    assert(bad.isFailure)
    assert(bad.failure.exists(e => e.kind == IdentifierKind.AccessToken && e.text == "[REDACTED]"))
  }

  "R133 an empty user ID is a typed error that names the empty text" in {
    val error = failed(UserId.parse(""))
    assert(error.kind == IdentifierKind.UserId && error.rule == IdentifierRule.Empty)
    assert(error.message.contains("empty"))
  }

  "R135 a shown request target replaces each id and access_token value" in {
    assert(
      Redaction.target("/chat?id=t1&access_token=abc&room=7") ==
        "/chat?id=[REDACTED]&access_token=[REDACTED]&room=7"
    )
    val mixed = Redaction.target("/chat?%69d=t1&Access_Token=abc&id=t2")
    assert(!mixed.contains("t1") && !mixed.contains("abc") && !mixed.contains("t2"))
    assert(mixed == "/chat?%69d=[REDACTED]&Access_Token=[REDACTED]&id=[REDACTED]")
    assert(Redaction.target("/chat") == "/chat")
    assert(Redaction.target("/chat?") == "/chat?")
    assert(Redaction.target("/chat?id") == "/chat?id")
    assert(Redaction.target("/chat?a=1&&id=x") == "/chat?a=1&&id=[REDACTED]")
    val built = request(HttpMethod.Get, "/chat?id=t1&access_token=abc&room=7")
    assert(built.redactedTarget == "/chat?id=[REDACTED]&access_token=[REDACTED]&room=7")
  }

  "R135 a free text loses each secret in raw and percent-encoded form" in {
    val secrets = Vector("t ana/1", "", "abc")
    val shown = Redaction.text("raw t ana/1, enc t%20ana%2F1 t%20ana%2f1 t+ana%2F1, abc", secrets)
    assert(!shown.contains("ana") && !shown.contains("abc"))
    assert(shown == "raw [REDACTED], enc [REDACTED] [REDACTED] [REDACTED], [REDACTED]")
    // A longer secret is replaced before a secret that is a part of it.
    assert(Redaction.text("abcdef", Vector("abc", "abcdef")) == "[REDACTED]")
    assert(Redaction.text("nothing here", Vector.empty) == "nothing here")
  }

  "R135 a codec error loses each secret in the text of its value and keeps the rest" in {
    val secrets = Vector("abc")
    val path = ValuePath.named("result").index(1)
    val hidden = Vector[CodecError](
      CodecError.IntegerOutOfRange(path, "9abc9", "0", "8"),
      CodecError.UnknownEnumValue(path, "abc"),
      CodecError.InvalidText(path, TextFormat.Timestamp, "at abc"),
      CodecError.Rejected(path, "no abc here", Some(List("the abc"))),
      CodecError.Rejected(path, "too long", Some(List("a rule")))
    ).map(Redaction.codecError(_, secrets))
    assert(
      hidden == Vector[CodecError](
        CodecError.IntegerOutOfRange(path, "9[REDACTED]9", "0", "8"),
        CodecError.UnknownEnumValue(path, "[REDACTED]"),
        CodecError.InvalidText(path, TextFormat.Timestamp, "at [REDACTED]"),
        // A cause is a value of the program and cannot be rewritten: one whose text holds a
        // secret is dropped, and any other one is kept.
        CodecError.Rejected(path, "no [REDACTED] here", None),
        CodecError.Rejected(path, "too long", Some(List("a rule")))
      )
    )
    val noText = Vector[CodecError](
      CodecError.TypeMismatch(path, ValueKind.Bool, ValueKind.String),
      CodecError.LengthMismatch(path, 1, 2),
      CodecError.MissingProperty(path, "abc"),
      CodecError.NotAnInteger(path, 1.5),
      CodecError.NotFinite(path, Double.NaN),
      CodecError.NullInOption(path)
    )
    assert(noText.map(Redaction.codecError(_, secrets)).map(_.toString) == noText.map(_.toString))
    assert(
      hidden.forall(error => !error.message.contains("abc") && !error.toString.contains("abc"))
    )
  }

  "R135 the secrets of a request are its header credentials and its secret query values" in {
    val built = request(
      HttpMethod.Get,
      "/chat?id=t%2F1&Access_Token=q&room=7",
      Vector("Authorization" -> "Bearer h-tok")
    )
    assert(Redaction.secretsOf(built).toSet == Set("h-tok", "t%2F1", "t/1", "q"))
    assert(Redaction.secretsOf(request(HttpMethod.Get, "/chat?room=7")).isEmpty)
  }

  "R135 the debug text of a request and of a response shows no token" in {
    val built = request(
      HttpMethod.Post,
      "/chat/negotiate?access_token=q-tok",
      Vector("Authorization" -> "Bearer h-tok", "Origin" -> "https://a.example")
    )
    val shown = built.toString
    assert(!shown.contains("h-tok") && !shown.contains("q-tok"))
    assert(shown.contains("authorization: [REDACTED]") && shown.contains("https://a.example"))
    assert(shown.contains("POST /chat/negotiate?access_token=[REDACTED]"))

    val body = NegotiateResponse.Connection(v1("c1", "secret-token")).toJsonText
    val response = must(
      HttpResponse
        .make(200, Vector("Content-Type" -> "application/json"), Utf8.encode(body))
    )
    assert(response.toString == s"HttpResponse(200, ${Utf8.byteLength(body)} body bytes)")
    assert(
      !Negotiations
        .empty()
        .add(v1("c1", "secret-token"), Identity.Anonymous, 0L)
        .toString
        .contains("secret-token")
    )
  }

  "R136 HubUrl.parse names the broken rule and never shows the URL text" in {
    assert(
      HubUrl
        .parse("ftp://example.test/chat")
        .failure
        .contains(HubUrlError.UnsupportedScheme("ftp"))
    )
    assert(HubUrl.parse("http://example.test/chat#top").failure.contains(HubUrlError.HasFragment))
    assert(
      HubUrl.parse("http://ana:pw@example.test/chat").failure.contains(HubUrlError.HasUserInfo)
    )
    assert(HubUrl.parse("example.test/chat").failure.contains(HubUrlError.MissingScheme))
    assert(HubUrl.parse("http:///chat").failure.contains(HubUrlError.MissingHost))
    assert(HubUrl.parse("http://exa_mple/chat").failure.contains(HubUrlError.InvalidHost))
    assert(HubUrl.parse("http://example.test:0/chat").failure.contains(HubUrlError.InvalidPort))
    assert(HubUrl.parse("http://example.test:65536/chat").failure.contains(HubUrlError.InvalidPort))
    assert(HubUrl.parse("http://example.test/a b").failure.contains(HubUrlError.InvalidCharacter))
    // A scheme that could hold a secret is not shown.
    assert(
      HubUrl
        .parse("s3cr3t+tok://example.test")
        .failure
        .contains(HubUrlError.UnsupportedScheme("[REDACTED]"))
    )
    assert(HubUrlError.HasFragment.message.contains("fragment"))
    assert(HubUrlError.UnsupportedScheme("ftp").message.contains("ftp"))
  }

  "R136 HubUrl renders the negotiate URL and the WebSocket URL" in {
    val url = must(HubUrl.parse("http://127.0.0.1:5000/chat"))
    assert(!url.secure && url.host == "127.0.0.1" && url.port.contains(5000) && url.path == "/chat")
    assert(url.negotiate.render == "http://127.0.0.1:5000/chat/negotiate?negotiateVersion=1")
    assert(url.negotiate.requestTarget == "/chat/negotiate?negotiateVersion=1")
    assert(url.connect(Some("tok"), None).renderWebSocket == "ws://127.0.0.1:5000/chat?id=tok")

    val secure = must(HubUrl.parse("HTTPS://Example.Test/chat?tenant=a%20b"))
    assert(secure.secure && secure.host == "example.test" && secure.effectivePort == 443)
    assert(secure.queryValue("tenant").contains("a b"))
    assert(secure.connect(None, None).renderWebSocket == "wss://example.test/chat?tenant=a%20b")
    assert(
      secure.negotiate.render ==
        "https://example.test/chat/negotiate?tenant=a%20b&negotiateVersion=1"
    )
    val v6 = must(HubUrl.parse("ws://[::1]:8080/chat"))
    assert(v6.host == "[::1]" && v6.port.contains(8080) && v6.render == "http://[::1]:8080/chat")
    val bare = must(HubUrl.parse("http://example.test"))
    assert(bare.requestTarget == "/" && bare.negotiate.path == "/negotiate")
  }

  "R142 R135 a WebSocket URL holds the access token only for a transport and never in toString" in {
    val url = must(HubUrl.parse("http://example.test/chat"))
    val access = must(AccessToken.parse("a-tok"))
    val ws = url.connect(Some("c-tok"), Some(access))
    assert(ws.renderWebSocket == "ws://example.test/chat?id=c-tok&access_token=a-tok")
    assert(ws.toString == "http://example.test/chat?id=[REDACTED]&access_token=[REDACTED]")
    assert(!s"$ws".contains("-tok"))
  }
end RequestTest
