package moonrockz.lander.signalr

import kyo.Chunk
import kyo.Result
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

/** Property-based laws for the request target split, route totality, response validation,
  * redaction, the negotiation registry, and hub URLs (`R120–R123`, `R128`, `R135`, `R136`).
  */
class RequestLaws extends PropertyTest[Any]:

  private val chat: EndpointPath = must(EndpointPath.parse("/chat"))

  private val safeChars: Vector[Char] =
    (('a' to 'z') ++ ('A' to 'Z') ++ ('0' to '9') ++ Vector('-', '.', '_', '~')).toVector

  private val genSafeText: Gen[String] =
    for
      head <- Gen.oneOf(safeChars*)
      tail <- Gen.list(Gen.oneOf(safeChars*)).map(_.take(12))
    yield head.toString + tail.mkString

  /** Text with characters that a query value must percent-encode. */
  private val genAnyText: Gen[String] =
    Gen
      .list(Gen.oneOf("a", "Z", "7", " ", "/", "&", "=", "+", "%", "é", "中", "🚀", "?", "#"))
      .map(_.take(10).mkString)

  /** Spellings of a secret key: percent-encoded letters, mixed case, and the plain form. */
  private val genSecretKey: Gen[String] =
    Gen.oneOf(
      "id",
      "ID",
      "Id",
      "%69d",
      "i%64",
      "%49%44",
      "access_token",
      "Access_Token",
      "ACCESS_TOKEN",
      "access%5Ftoken",
      "%61ccess_token"
    )

  private val genPath: Gen[String] =
    Gen
      .list(Gen.oneOf("chat", "news", "negotiate", "Chat", "%63hat", "a.b", "x-1"))
      .map(parts => "/" + parts.take(4).mkString("/"))

  private val genMethod: Gen[HttpMethod] =
    Gen.oneOf(
      HttpMethod.Get,
      HttpMethod.Head,
      HttpMethod.Post,
      HttpMethod.Put,
      HttpMethod.Patch,
      HttpMethod.Delete,
      HttpMethod.Options,
      HttpMethod.Connect,
      HttpMethod.Trace,
      HttpMethod.Other("PURGE")
    )

  private def pair[A, B](a: Gen[A], b: Gen[B]): Gen[(A, B)] =
    for
      x <- a
      y <- b
    yield (x, y)

  private def connection(n: Int): NegotiatedConnection =
    NegotiatedConnection(
      must(ConnectionId.parse(s"c$n")),
      NegotiatedToken.Version1(must(ConnectionToken.parse(s"t$n"))),
      Vector(AvailableTransport.WebSocketsDefault)
    )

  "R120 a request target splits into a raw path and a query that round-trips its pairs" -
    forAll(genPath, Gen.list(genSafeText), Gen.list(genAnyText)) { (path, keys, values) =>
      val pairs = keys.take(4).zipAll(values.take(4), "k", "").take(4)
      val rawQuery = pairs
        .map { case (k, v) => s"${HttpText.encodeQueryPart(k)}=${HttpText.encodeQueryPart(v)}" }
        .mkString("&")
      val target = if pairs.isEmpty then path else s"$path?$rawQuery"
      val request = must(HttpRequest.parse(HttpMethod.Get, target))
      assert(request.path == path)
      assert(request.query == pairs.toVector)
      assert(request.target == target)
      pairs.headOption.foreach { case (k, _) =>
        assert(request.queryValue(k) == pairs.collectFirst { case (`k`, v) => v })
      }
    }

  "R120 Route.of is total and gives a hub route only for the two hub paths" -
    forAll(genMethod, genPath, Gen.oneOf("", "?id=x", "?negotiateVersion=1", "?a=b")) {
      (method, path, query) =>
        val request = must(HttpRequest.parse(method, path + query))
        Route.of(chat, request) match
          case Route.Connect(id) =>
            assert(path == "/chat" && id == request.queryValue("id"))
          case Route.Negotiate(_) =>
            assert(path == "/chat/negotiate" && method == HttpMethod.Post)
          case Route.MethodNotAllowed =>
            assert(path == "/chat/negotiate" && method != HttpMethod.Post)
          case Route.Other =>
            assert(path != "/chat" && path != "/chat/negotiate")
    }

  "R128 HttpResponse.make accepts exactly the statuses from 200 to 599" -
    forAll(Gen.int) { n =>
      val status = (n % 1000).abs
      val made = HttpResponse.make(status)
      if status >= 200 && status <= 599 then assert(made.exists(_.status == status))
      else assert(made.failure.contains(HttpResponseError.InvalidStatus(status)))
    }

  "R128 a response keeps valid headers and its body, and refuses a line break in a header" -
    forAll(Gen.list(genSafeText), genSafeText, Gen.oneOf("\r", "\n", "\r\n", "\u0000")) {
      (names, value, breakText) =>
        val headers = names.take(4).distinct.map(n => s"X-$n" -> value).toVector
        val unique = headers.map(_._1.toLowerCase).distinct.length == headers.length
        val body = Utf8.encode(value)
        val made = HttpResponse.make(200, headers, body)
        if unique then assert(made.exists(r => r.headers == headers && r.body == body))
        else assert(made.failure.exists(_.isInstanceOf[HttpResponseError.DuplicateHeader]))
        assert(
          HttpResponse
            .make(200, Vector("X-Bad" -> s"a${breakText}b"))
            .failure
            .contains(HttpResponseError.InvalidHeaderValue("X-Bad"))
        )
        assert(
          HttpResponse
            .make(200, Vector(s"X${breakText}Bad" -> "v"))
            .failure
            .exists(_.isInstanceOf[HttpResponseError.InvalidHeaderName])
        )
    }

  "R135 a redacted target never holds the value of a secret key, however the key is spelled" -
    forAll(genPath, Gen.list(genSecretKey), pair(genSafeText, genSafeText), Gen.int) {
      case (path, keys, (marker, plain), salt) =>
        // The marker cannot appear by chance in a key, in the path, or in the mask.
        val secret = s"zq${salt.abs}Qz$marker"
        val secretPairs = keys.take(4).map(k => s"$k=$secret")
        val pieces = (s"room=$plain" +: secretPairs) :+ s"last=$plain"
        val target = s"$path?${pieces.mkString("&")}"
        val shown = Redaction.target(target)
        assert(!shown.contains(secret), shown)
        assert(shown.startsWith(s"$path?room=$plain"))
        assert(shown.endsWith(s"last=$plain"))
        assert(shown.split('&').length == pieces.length)
        val request = must(HttpRequest.parse(HttpMethod.Get, target))
        assert(!request.redactedTarget.contains(secret))
        assert(!request.toString.contains(secret))
        // Every value that the server reads as a token is a secret of the request.
        val read = request.queryValue("id").toVector ++ request.queryValue("access_token").toVector
        assert(read.forall(Redaction.secretsOf(request).contains))
    }

  "R135 a redacted free text never holds a secret in raw or percent-encoded form" -
    forAll(genAnyText, genSafeText, genSafeText, Gen.int) { (odd, prefix, suffix, salt) =>
      val secret = s"zq${salt.abs}Qz$odd"
      val encoded = HttpText.encodeQueryPart(secret)
      val lowerHex = HttpText.encodeQueryPart(secret, upperHex = false)
      val text = s"$prefix $secret failed at ?id=$encoded and $lowerHex $suffix"
      val shown = Redaction.text(text, Vector(secret))
      assert(!shown.contains(secret), shown)
      assert(!shown.contains(encoded) && !shown.contains(lowerHex), shown)
      assert(shown.startsWith(prefix) && shown.endsWith(suffix))
    }

  "R135 query decoding never fails and inverts query encoding" -
    forAll(genAnyText, Gen.list(Gen.oneOf("%", "%z", "%4", "+", "a", "%C3", "%ff", "%41"))) {
      (text, rawParts) =>
        assert(HttpText.decodeQueryPart(HttpText.encodeQueryPart(text)) == text)
        assert(HttpText.decodeQueryPart(HttpText.encodeQueryPart(text, upperHex = false)) == text)
        val raw = rawParts.take(6).mkString
        // A text that does not decode is kept as it is.
        val decoded = HttpText.decodeQueryPart(raw)
        assert(decoded == raw || Utf8.byteLength(decoded) <= raw.length)
    }

  "R122 a negotiated connection attaches once, and a released connection is gone" -
    forAll(Gen.list(Gen.oneOf(0, 1, 2, 3, 4, 5, 6, 7)), Gen.oneOf(0, 1, 2, 3)) { (ids, pick) =>
      val distinct = ids.distinct.take(6)
      val filled = distinct.foldLeft(Negotiations.empty()) { (reg, n) =>
        reg.add(connection(n), Identity.Anonymous, 0L)
      }
      assert(filled.pending == distinct.length && filled.attached == 0)
      if distinct.nonEmpty then
        val chosen = distinct(pick % distinct.length)
        val (once, first) = filled.attach(s"t$chosen", 1L)
        assert(first == Lookup.Found(connection(chosen), Identity.Anonymous))
        val (twice, second) = once.attach(s"t$chosen", 2L)
        assert(second == Lookup.InUse)
        assert(twice.pending == distinct.length - 1 && twice.attached == 1)
        // The connection ID of a version 1 connection never attaches.
        assert(filled.attach(s"c$chosen", 1L)._2 == Lookup.NotFound)
        val released = twice.release(connection(chosen).connectionId)
        assert(released.attach(s"t$chosen", 3L)._2 == Lookup.NotFound)
        assert(released.pending == distinct.length - 1 && released.attached == 0)
        // A release of a connection that is not attached changes nothing.
        assert(filled.release(connection(chosen).connectionId).pending == filled.pending)
    }

  "R123 a pending connection lives exactly until its timeout" -
    forAll(Gen.int, Gen.int, Gen.int) { (rawTimeout, rawAdded, rawElapsed) =>
      val timeout = (rawTimeout % 100000).abs + 1
      val added = (rawAdded % 1000000).abs.toLong
      val elapsed = (rawElapsed % 200000).abs.toLong
      val limit = must(TimeLimit.ofMillis(timeout.toLong))
      val reg = Negotiations.empty(limit).add(connection(1), Identity.Anonymous, added)
      val lookup = reg.attach("t1", added + elapsed)._2
      val alive = elapsed < timeout
      assert(lookup.isInstanceOf[Lookup.Found] == alive)
      assert(reg.expire(added + elapsed).pending == (if alive then 1 else 0))
      // The boundary: one millisecond before the timeout attaches, the timeout itself does not.
      assert(reg.attach("t1", added + timeout - 1)._2.isInstanceOf[Lookup.Found])
      assert(reg.attach("t1", added + timeout)._2 == Lookup.NotFound)
    }

  "R672 the registry agrees with one that looks at each connection on each step" -
    forAll(Gen.list(pair(Gen.oneOf(0, 1, 2, 3), Gen.int))) { steps =>
      final case class Known(added: Long, attached: Boolean)
      val timeout = 50L
      val limit = must(TimeLimit.ofMillis(timeout))
      var registry = Negotiations.empty(limit)
      var model = Map.empty[Int, Known]
      var now = 0L
      steps.zipWithIndex.foreach { case ((kind, raw), next) =>
        val n = (raw % (next + 1)).abs
        now += (raw % 20).abs
        registry = registry.expire(now)
        model = model.filter((_, known) => known.attached || now - known.added < timeout)
        kind match
          case 0 | 1 =>
            // A request reads the clock before it adds its entry, so a later one can come first.
            val added = now - (raw % 7).abs
            registry = registry.add(connection(next), Identity.Anonymous, added)
            model = model.updated(next, Known(added, attached = false))
          case 2 =>
            val (after, lookup) = registry.attach(s"t$n", now)
            registry = after
            val expected = model.get(n) match
              case None => Lookup.NotFound
              case Some(Known(_, true)) => Lookup.InUse
              case Some(Known(_, false)) => Lookup.Found(connection(n), Identity.Anonymous)
            assert(lookup == expected)
            model = model.updatedWith(n)(_.map(_.copy(attached = true)))
          case _ =>
            registry = registry.release(connection(n).connectionId)
            model = model.filterNot((id, known) => id == n && known.attached)
        end match
        assert(registry.attached == model.count((_, known) => known.attached))
        assert(registry.pending == model.count((_, known) => !known.attached))
      }
    }

  "R136 a hub URL round-trips through its rendered text and keeps its tokens out of toString" -
    forAll(
      pair(
        Gen.boolean,
        Gen.oneOf("example.test", "127.0.0.1", "localhost", "[::1]", "a-b.example")
      ),
      Gen.oneOf(0, 1, 80, 443, 5000, 65535),
      pair(genPath, genSafeText),
      Gen.list(genAnyText)
    ) { case ((secure, host), port, (path, marker), values) =>
      val scheme = if secure then "https" else "http"
      val authority = if port == 0 then host else s"$host:$port"
      val base = must(HubUrl.parse(s"$scheme://$authority$path"))
      val url = values.take(3).zipWithIndex.foldLeft(base) { case (u, (v, i)) =>
        u.withQuery(s"k$i", v)
      }
      assert(HubUrl.parse(url.render) == Result.succeed(url))
      assert(HubUrl.parse(url.renderWebSocket) == Result.succeed(url))
      assert(url.secure == secure && url.host == host && url.path == path)
      assert(url.port == (if port == 0 then None else Some(port)))
      val secret = s"zqQz$marker"
      val access = must(AccessToken.parse(secret))
      val socket = url.connect(Some(secret), Some(access))
      assert(socket.renderWebSocket.contains(secret))
      assert(!socket.toString.contains(secret))
      assert(HubUrl.parse(socket.render).exists(_.queryValue("id").contains(secret)))
    }

  "R129 strict UTF-8 decoding inverts encoding and refuses malformed bytes" -
    forAll(genAnyText, Gen.oneOf(0x80, 0xbf, 0xc0, 0xc1, 0xf5, 0xff)) { (text, bad) =>
      val bytes = Utf8.encode(text)
      assert(Utf8.decode(bytes).contains(text))
      assert(bytes.length == Utf8.byteLength(text))
      assert(Utf8.decode(bytes.append(bad.toByte)).isEmpty)
      // A truncated multi-byte sequence, an encoded surrogate, and an overlong form are refused.
      assert(Utf8.decode(Chunk.from(Array(0xe4.toByte, 0xb8.toByte))).isEmpty)
      assert(Utf8.decode(Chunk.from(Array(0xed.toByte, 0xa0.toByte, 0x80.toByte))).isEmpty)
      assert(Utf8.decode(Chunk.from(Array(0xe0.toByte, 0x80.toByte, 0x80.toByte))).isEmpty)
      assert(
        Utf8.decode(Chunk.from(Array(0xf4.toByte, 0x90.toByte, 0x80.toByte, 0x80.toByte))).isEmpty
      )
    }
end RequestLaws
