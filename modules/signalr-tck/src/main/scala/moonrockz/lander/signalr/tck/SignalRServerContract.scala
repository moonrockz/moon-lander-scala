package moonrockz.lander.signalr.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.{DrainReport, HubOptions}
import moonrockz.lander.signalr.*
// `kyo-http` brings its own `kyo.HttpMethod`, `kyo.HttpRequest`, and `kyo.HttpResponse` on the JVM,
// so the hub values are imported by name.
import moonrockz.lander.signalr.{HttpMethod, HttpRequest, HttpResponse}
import moonrockz.lander.signalr.server.*

/** Black-box contract for the hub endpoint without a socket (`R120–R127`): every request decision,
  * the limits of a transported session, and the graceful drain. It runs over `MemoryNetwork` on
  * JVM, Scala.js, and Scala Native, and it checks each time limit on a virtual clock, one
  * millisecond before the limit and at it.
  */
abstract class SignalRServerContract extends Test[Async]:
  import RawPeer.{connect, negotiate, open, respond, status}
  import Waits.{advanceUntil, eventually, settle}

  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The test value is not valid: $result"))

  private def block(fill: Int): Chunk[Byte] = Chunk.from(Array.fill[Byte](16)(fill.toByte))

  /** Sixty-four different identifiers, then the same ones again. */
  private def entropy: Entropy = Entropy.fixed((1 to 64).map(block)*)

  private val fiveSeconds: TimeLimit = must(TimeLimit.ofSeconds(5))
  private val twoMinutes: TimeLimit = must(TimeLimit.ofSeconds(120))
  private val Negotiate1 = "/chat/negotiate?negotiateVersion=1"

  private def serve(
      probe: ChatProbe,
      configure: ServerOptions => ServerOptions = identity,
      random: Entropy = entropy
  ): Served < (Scope & Async) =
    MemoryNetwork.serve(
      ChatSample.hub(probe),
      configure(ServerOptions(ChatSample.endpoint)),
      random
    )

  private def text(answer: Answer.Responded): String = Utf8.decode(answer.body).getOrElse("")

  private def int(value: Int): HubValue = HubValue.Int64(value.toLong)

  private def completion(id: String, value: HubValue): HubMessage =
    HubMessage.Completion(must(InvocationId.parse(id)), Outcome.Result(value))

  private def page(body: String): HttpResponse =
    must(HttpResponse.make(200, Vector("Content-Type" -> "text/html"), Utf8.encode(body)))

  /** One hub message with `levels` of JSON nesting: the object, its arguments, and nested arrays.
    */
  private def nested(levels: Int): String =
    val arrays = levels - 2
    Framing.frame(s"""{"type":1,"target":"log","arguments":[${"[" * arrays}${"]" * arrays}]}""")

  private val SizedStart = """{"type":1,"target":"log","arguments":[""""
  private val SizedEnd = """"]}"""

  /** Length of the text that `sized(bytes)` passes to `log`. */
  private def sizedText(bytes: Int): Int = bytes - SizedStart.length - SizedEnd.length

  /** A `log` invocation whose text without the record separator is `bytes` UTF-8 bytes long. */
  private def sized(bytes: Int): String =
    Framing.frame(SizedStart + "a" * sizedText(bytes) + SizedEnd)

  private def closeError(messages: Vector[HubMessage]): Option[String] =
    messages.collectFirst { case HubMessage.Close(error, _, _) => error }.flatten

  // ---- R120 -----------------------------------------------------------------------------------

  "R120 another path is 404, and another method at the negotiate URL is 405 with no connection" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        other <- status(served, Requests.post("/news/negotiate"))
        method <- status(served, Requests.get("/chat/negotiate"))
        pending <- served.endpoint.pendingNegotiations
      yield
        assert(other == 404)
        assert(method == 405)
        assert(pending == 0)
    }

  "R120 the path is compared as sent: case, a trailing slash, and percent-encoding make another path" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        upper <- status(served, Requests.post("/Chat/negotiate"))
        slash <- status(served, Requests.post("/chat/negotiate/"))
        encoded <- status(served, Requests.post("/%63hat/negotiate"))
        pending <- served.endpoint.pendingNegotiations
      yield
        assert(upper == 404 && slash == 404 && encoded == 404)
        assert(pending == 0)
    }

  // ---- R121 -----------------------------------------------------------------------------------

  "R121 negotiate version 1 gives the connection ID and the different token of the random source" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        answer <- respond(served, Requests.post(Negotiate1))
        connection <- negotiate(served, "/chat/negotiate?negotiateVersion=2")
      yield
        val first = NegotiateResponse.parse(text(answer))
        assert(answer.status == 200)
        assert(text(answer).contains("\"negotiateVersion\":1"))
        // Sixteen bytes of 1 and of 2 as unpadded base64url text, written out here by hand.
        assert(text(answer).contains("\"connectionId\":\"AQEBAQEBAQEBAQEBAQEBAQ\""))
        assert(text(answer).contains("\"connectionToken\":\"AgICAgICAgICAgICAgICAg\""))
        assert(
          first == Result.succeed(
            NegotiateResponse.Connection(
              NegotiatedConnection(
                must(ConnectionId.parse(Entropy.identifierText(block(1)))),
                NegotiatedToken.Version1(
                  must(ConnectionToken.parse(Entropy.identifierText(block(2))))
                ),
                Vector(AvailableTransport.WebSocketsDefault)
              )
            )
          )
        )
        // A newer client still gets version 1 and a token.
        assert(connection.negotiateVersion == NegotiateVersion.Version1)
        assert(connection.transportId != connection.connectionId.value)
    }

  "R121 no version, a version that is not a number, and version 0 give version 0 with no token" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        answers <- Kyo.foreach(
          Seq(
            "/chat/negotiate",
            "/chat/negotiate?negotiateVersion=abc",
            "/chat/negotiate?negotiateVersion=0"
          )
        )(target => respond(served, Requests.post(target)))
      yield
        assert(answers.forall(_.status == 200))
        assert(answers.forall(answer => text(answer).contains("\"negotiateVersion\":0")))
        assert(answers.forall(answer => !text(answer).contains("connectionToken")))
        assert(answers.map(answer => NegotiateResponse.parse(text(answer))).forall {
          case Result.Success(NegotiateResponse.Connection(connection)) =>
            connection.token == NegotiatedToken.Version0 &&
            connection.transports == Vector(AvailableTransport.WebSocketsDefault)
          case _ => false
        })
    }

  "R121 a random source that gives too few bytes fails the negotiate with 500 and no connection" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe, random = Entropy.fixed(Chunk.from(Array.fill[Byte](15)(7))))
        code <- status(served, Requests.post(Negotiate1))
        pending <- served.endpoint.pendingNegotiations
      yield
        assert(code == 500)
        assert(pending == 0)
    }

  // ---- R122 -----------------------------------------------------------------------------------

  "R122 a WebSocket attaches by token, by the ID of a version 0 connection, and with no negotiate" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        byToken <- connect(served)
        zero <- negotiate(served, "/chat/negotiate")
        byId <- open(served, Requests.upgrade(s"/chat?id=${zero.connectionId.value}"))
        _ <- byId.handshake
        direct <- open(served, Requests.upgrade("/chat"))
        _ <- direct.handshake
        _ <- Kyo.foreachDiscard(Seq(byToken, byId, direct))(_.invoke("1", "add", int(1), int(2)))
        answers <- Kyo.foreach(Seq(byToken, byId, direct))(_.message)
        seen <- probe.connected
      yield
        assert(answers == Seq.fill(3)(completion("1", int(3))))
        assert(seen.length == 3)
        assert(seen.map(_._1).contains(zero.connectionId))
    }

  "R122 the connection ID of a version 1 connection and an unknown token are 404 with no upgrade" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- negotiate(served, Negotiate1)
        byId <- status(served, Requests.upgrade(s"/chat?id=${connection.connectionId.value}"))
        unknown <- status(served, Requests.upgrade("/chat?id=no-such-token"))
        // The token itself still attaches afterwards.
        peer <- open(served, Requests.upgrade(s"/chat?id=${connection.transportId}"))
        _ <- peer.handshake
        // The handshake response comes before the connected handler runs.
        seen <- eventually(probe.connected)(_.nonEmpty)
      yield
        assert(byId == 404)
        assert(unknown == 404)
        assert(seen.map(_._1) == Vector(connection.connectionId))
    }

  "R122 a second WebSocket for one connection is 409, and the attached connection keeps working" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- negotiate(served, Negotiate1)
        target = s"/chat?id=${connection.transportId}"
        peer <- open(served, Requests.upgrade(target))
        _ <- peer.handshake
        second <- status(served, Requests.upgrade(target))
        _ <- peer.invoke("1", "add", int(20), int(22))
        answer <- peer.message
      yield
        assert(second == 409)
        assert(answer == completion("1", int(42)))
    }

  "R122 the token of a connection is 404 after its WebSocket ended" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- negotiate(served, Negotiate1)
        target = s"/chat?id=${connection.transportId}"
        peer <- open(served, Requests.upgrade(target))
        _ <- peer.handshake
        _ <- peer.socket.close
        // The session ends on a fiber of the server; until then the token is still in use.
        after <- eventually(status(served, Requests.upgrade(target)))(_ != 409)
      yield assert(after == 404)
    }

  "R122 a request for the endpoint path that is no upgrade is 400 before any authentication" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicInt.init(0)
        served <- serve(
          probe,
          _.copy(authenticate = Some(_ => calls.incrementAndGet.andThen(Identity.Anonymous)))
        )
        plain <- status(served, Requests.get("/chat"))
        delete <- status(served, Requests.of(HttpMethod.Delete, "/chat"))
        authenticated <- calls.get
        seen <- probe.connected
        pending <- served.endpoint.pendingNegotiations
      yield
        assert(plain == 400 && delete == 400)
        assert(authenticated == 0)
        assert(seen.isEmpty && pending == 0)
    }

  // ---- R123 -----------------------------------------------------------------------------------

  "R123 a negotiated connection attaches 14.999 seconds after negotiate and is 404 at 15 seconds" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          probe <- ChatProbe.init
          served <- serve(probe)
          first <- negotiate(served, Negotiate1)
          _ <- control.advance(14999.millis, Duration.Zero)
          early <- open(served, Requests.upgrade(s"/chat?id=${first.transportId}"))
          _ <- early.handshake
          second <- negotiate(served, Negotiate1)
          pendingBefore <- served.endpoint.pendingNegotiations
          _ <- control.advance(15.seconds, Duration.Zero)
          late <- status(served, Requests.upgrade(s"/chat?id=${second.transportId}"))
          pendingAfter <- served.endpoint.pendingNegotiations
        yield
          assert(pendingBefore == 1)
          assert(late == 404)
          assert(pendingAfter == 0)
      }
    }

  // ---- R124 -----------------------------------------------------------------------------------

  "R124 a silent connection gets one Ping at 15 seconds and is closed with a timeout cause at 30 seconds" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          probe <- ChatProbe.init
          served <- serve(probe)
          peer <- connect(served)
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(14999.millis, Duration.Zero)
          reader <- Fiber.init(peer.nextText)
          _ <- settle()
          early <- reader.poll
          _ <- control.advance(1.millis, Duration.Zero)
          ping <- reader.get
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- settle()
          before <- probe.disconnected
          _ <- control.advance(1.millis, Duration.Zero)
          rest <- peer.drain
          after <- eventually(probe.disconnected)(_.nonEmpty)
        yield
          assert(early.isEmpty)
          assert(ping == Right(HubMessage.Ping.toJsonText))
          assert(before.isEmpty)
          assert(rest._1.lastOption.exists(_.isInstanceOf[HubMessage.Close]))
          // The second Ping is due at the instant of the timeout, so it can come before the Close.
          assert(rest._1.length <= 2 && rest._1.dropRight(1).forall(_ == HubMessage.Ping))
          assert(after.map(_._2) == Vector(DisconnectCause.TimedOut))
      }
    }

  "R124 a WebSocket with no handshake is open at 14.999 seconds and closed at 15, and the hub sees no connection" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          probe <- ChatProbe.init
          served <- serve(probe)
          peer <- open(served, Requests.upgrade("/chat"))
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(14999.millis, Duration.Zero)
          reader <- Fiber.init(peer.nextText)
          _ <- settle()
          early <- reader.poll
          _ <- control.advance(1.millis, Duration.Zero)
          first <- reader.get
          // The read returns only when the server ended the socket.
          _ <- (if first.isLeft then () else peer.texts.unit): Unit < Async
          ended <- peer.nextText
          seen <- probe.connected
          gone <- probe.disconnected
        yield
          assert(early.isEmpty)
          assert(ended.isLeft)
          assert(seen.isEmpty && gone.isEmpty)
      }
    }

  "R124 a 32768-byte message is read, and a 32769-byte message closes with an error that names 32768" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        peer <- connect(served)
        _ <- peer.sendText(sized(32768))
        _ <- peer.invoke("1", "add", int(1), int(2))
        answer <- peer.message
        logged <- probe.logged
        _ <- peer.sendText(sized(32769))
        rest <- peer.drain
      yield
        assert(answer == completion("1", int(3)))
        assert(logged.map(_.length) == Vector(sizedText(32768)))
        assert(closeError(rest._1).exists(_.contains("limit of 32768 bytes")))
    }

  "R124 a message 65 levels deep closes its connection with an error that names 64, and another client still works" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        deep <- connect(served)
        other <- connect(served)
        _ <- deep.sendText(nested(64))
        _ <- deep.invoke("1", "add", int(1), int(1))
        atLimit <- deep.message
        _ <- deep.sendText(nested(65))
        rest <- deep.drain
        _ <- other.invoke("7", "add", int(3), int(4))
        answer <- other.message
      yield
        assert(atLimit == completion("1", int(2)))
        assert(closeError(rest._1).exists(_.contains("limit of 64 levels")))
        assert(answer == completion("7", int(7)))
    }

  "R124 a server with a depth limit of 8 handles 8 levels and closes at 9 with an error that names 8" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(
          probe,
          _.copy(hub = HubOptions(maxMessageDepth = must(DepthLimit.levels(8))))
        )
        peer <- connect(served)
        _ <- peer.sendText(nested(8))
        _ <- peer.invoke("1", "add", int(2), int(2))
        atLimit <- peer.message
        _ <- peer.sendText(nested(9))
        rest <- peer.drain
      yield
        assert(atLimit == completion("1", int(4)))
        assert(closeError(rest._1).exists(_.contains("limit of 8 levels")))
    }

  "R124 a binary WebSocket message closes the connection with a protocol error" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        peer <- connect(served)
        _ <- peer.socket.sendBinary
        rest <- peer.drain
        gone <- eventually(probe.disconnected)(_.nonEmpty)
      yield
        assert(closeError(rest._1).exists(_.contains("binary")))
        assert(
          gone
            .map(_._2)
            .forall(_.isInstanceOf[DisconnectCause.ProtocolViolation]) && gone.length == 1
        )
    }

  // ---- R125 -----------------------------------------------------------------------------------

  "R125 a stop waits for an invocation that ends one millisecond before the drain limit" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          probe <- ChatProbe.init
          served <- serve(probe)
          peer <- connect(served)
          _ <- peer.invoke("1", "nap", int(4999))
          // The keep-alive timer and the handler sleep.
          _ <- control.awaitPendingSleepers(2)
          stop <- Fiber.init(served.endpoint.stop(fiveSeconds))
          _ <- control.awaitPendingSleepers(3)
          _ <- control.advance(4998.millis, Duration.Zero)
          early <- stop.poll
          _ <- control.advance(1.millis, Duration.Zero)
          answer <- peer.message
          close <- peer.message
          report <- stop.get
          rest <- peer.drain
        yield
          assert(early.isEmpty)
          assert(answer == completion("1", HubValue.Str("rested")))
          assert(close == HubMessage.Close(None, allowReconnect = true))
          assert(report == DrainReport(connections = 1, cancelled = 0))
          assert(rest._1.isEmpty)
      }
    }

  "R125 a stop cancels an invocation that still runs at the drain limit and counts it" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          probe <- ChatProbe.init
          served <- serve(probe)
          peer <- connect(served)
          _ <- peer.invoke("1", "hold")
          _ <- probe.awaitHeld(1)
          _ <- control.awaitPendingSleepers(1)
          stop <- Fiber.init(served.endpoint.stop(fiveSeconds))
          _ <- control.awaitPendingSleepers(2)
          _ <- control.advance(4999.millis, Duration.Zero)
          early <- stop.poll
          cancelledBefore <- probe.cancelled
          _ <- control.advance(1.millis, Duration.Zero)
          report <- stop.get
          rest <- peer.drain
          // The handler counts its interrupt on its own fiber.
          cancelled <- eventually(probe.cancelled)(_ == 1)
        yield
          assert(early.isEmpty && cancelledBefore == 0)
          assert(report == DrainReport(connections = 1, cancelled = 1))
          assert(rest._1.lastOption == Some(HubMessage.Close(None, allowReconnect = true)))
          assert(cancelled == 1)
      }
    }

  "R125 a stream that completes during a stop sends its items, then the Completion, then the Close" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        peer <- connect(served)
        _ <- peer.stream("1", "gated", int(3))
        first <- peer.message
        _ <- probe.awaitHeld(1)
        stop <- Fiber.init(served.endpoint.stop(fiveSeconds))
        _ <- eventually(served.endpoint.draining)(identity)
        _ <- probe.release
        rest <- peer.drain
        report <- stop.get
      yield
        val id = must(InvocationId.parse("1"))
        assert(first == HubMessage.StreamItem(id, int(1)))
        assert(
          rest._1 == Vector(
            HubMessage.StreamItem(id, int(2)),
            HubMessage.StreamItem(id, int(3)),
            HubMessage.Completion(id, Outcome.NoResult),
            HubMessage.Close(None, allowReconnect = true)
          )
        )
        assert(report == DrainReport(connections = 1, cancelled = 0))
    }

  "R125 negotiate, upgrade, and fallback requests get 503 during a stop, and the fallback is not called" in
    Scope.run {
      for
        probe <- ChatProbe.init
        pages <- AtomicInt.init(0)
        served <- serve(
          probe,
          _.copy(fallback = Some(_ => pages.incrementAndGet.andThen(page("home"))))
        )
        peer <- connect(served)
        before <- status(served, Requests.get("/"))
        _ <- peer.invoke("1", "hold")
        _ <- probe.awaitHeld(1)
        stop <- Fiber.init(served.endpoint.stop(fiveSeconds))
        _ <- eventually(served.endpoint.draining)(identity)
        negotiated <- status(served, Requests.post(Negotiate1))
        upgraded <- status(served, Requests.upgrade("/chat"))
        fallback <- status(served, Requests.get("/"))
        plain <- status(served, Requests.get("/chat"))
        called <- pages.get
        _ <- probe.release
        report <- stop.get
      yield
        assert(before == 200)
        assert(negotiated == 503 && upgraded == 503 && fallback == 503)
        assert(plain == 400)
        assert(called == 1)
        assert(report == DrainReport(connections = 1, cancelled = 0))
    }

  "R125 during a stop another path is still 404 with no fallback, and a new invocation gets a stopping error" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        peer <- connect(served)
        _ <- peer.invoke("1", "hold")
        _ <- probe.awaitHeld(1)
        stop <- Fiber.init(served.endpoint.stop(fiveSeconds))
        _ <- eventually(served.endpoint.draining)(identity)
        other <- status(served, Requests.get("/news"))
        _ <- peer.invoke("2", "log", HubValue.Str("late"))
        refused <- peer.message
        logged <- probe.logged
        _ <- probe.release
        held <- peer.message
        close <- peer.message
        _ <- stop.get
      yield
        assert(other == 404)
        assert(
          refused == HubMessage.Completion(
            must(InvocationId.parse("2")),
            Outcome.Error("The server is stopping and accepts no new invocation.")
          )
        )
        assert(logged.isEmpty)
        assert(held == HubMessage.Completion(must(InvocationId.parse("1")), Outcome.NoResult))
        assert(close == HubMessage.Close(None, allowReconnect = true))
    }

  "R125 a stop ends a socket that does not take its last messages within the close grace" in {
    val shouts = 20
    Clock.withTimeControl { control =>
      Scope.run {
        for
          probe <- ChatProbe.init
          // The clock moves in steps of one second to the end of the grace, so a long grace keeps
          // the two limits far apart.
          served <- serve(probe, _.copy(closeGrace = twoMinutes))
          silent <- connect(served)
          // The handshake answer goes out before the hub counts the client as connected. One call
          // and its answer show that the client gets each message that follows.
          _ <- silent.invoke("0", "add", int(1), int(2))
          _ <- silent.message
          active <- connect(served)
          // The silent client reads nothing more. Twenty messages and the Close message do not fit
          // the sixteen places of its link, so its session cannot finish.
          _ <- Kyo.foreachDiscard(1 to shouts) { round =>
            active
              .invoke(round.toString, "shout", HubValue.Str("hello"))
              .andThen(active.message)
              .andThen(active.message)
          }
          // An answer goes out before its call stops counting as open.
          _ <- eventually(served.endpoint.openInvocations, tries = Int.MaxValue)(_ == 0)
          stop <- Fiber.init(served.endpoint.stop(fiveSeconds))
          // The keep-alive timers of the two sessions and the drain limit sleep. The clock moves
          // once to the limit, so it cannot run on to a client timeout.
          _ <- control.awaitPendingSleepers(3)
          _ <- control.advance(5.seconds, Duration.Zero)
          atLimit <- probe.awaitDisconnected(2)
          _ <- settle()
          early <- stop.poll
          _ <- advanceUntil(control, stop.done, seconds = 300)
          report <- stop.get
          rest <- silent.texts
          others <- active.drain
        yield
          assert(atLimit.map(_._2) == Vector.fill(2)(DisconnectCause.ServerStopped))
          assert(early.isEmpty)
          assert(report == DrainReport(connections = 2, cancelled = 0))
          assert(rest._1.length == MemoryLink.DefaultCapacity)
          // The forced end has no close handshake, as on a network: no close code arrives.
          assert(rest._2.isEmpty)
          assert(others._1.lastOption == Some(HubMessage.Close(None, allowReconnect = true)))
          assert(others._2 == Some(1000))
      }
    }
  }

  // ---- R126 -----------------------------------------------------------------------------------

  "R126 a WebSocket from a denied origin is 403 with no upgrade and no connection" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(
          probe,
          _.copy(admit =
            request =>
              if request.header("origin").contains("https://other.example") then
                RequestAdmission.Deny("The origin is not allowed.")
              else RequestAdmission.Admit
          )
        )
        denied <- respond(served, Requests.upgrade("/chat", "origin" -> "https://other.example"))
        seen <- probe.connected
        allowed <- open(served, Requests.upgrade("/chat", "origin" -> "https://chat.example"))
        _ <- allowed.handshake
      yield
        assert(denied.status == 403)
        assert(denied.body.isEmpty)
        assert(seen.isEmpty)
    }

  "R126 the check gets a repeated header as one value joined with a comma" in
    Scope.run {
      for
        probe <- ChatProbe.init
        // The check is a plain function, so it records what it gets in a plain reference.
        requests = new java.util.concurrent.atomic.AtomicReference(Vector.empty[HttpRequest])
        served <- serve(
          probe,
          _.copy(admit = request =>
            val _ = requests.updateAndGet(_ :+ request)
            RequestAdmission.Admit)
        )
        sent = Requests.get("/", "origin" -> "https://a.example", "Origin" -> "https://b.example")
        _ <- status(served, sent)
        seen <- Sync.defer(requests.get())
      yield
        assert(seen == Vector(sent))
        assert(seen.map(_.header("origin")) == Vector(Some("https://a.example,https://b.example")))
    }

  "R126 a denial comes before the authenticator and before the fallback" in
    Scope.run {
      for
        probe <- ChatProbe.init
        authenticated <- AtomicInt.init(0)
        pages <- AtomicInt.init(0)
        served <- serve(
          probe,
          _.copy(
            admit = _ => RequestAdmission.Deny("Nothing is allowed."),
            authenticate = Some(_ => authenticated.incrementAndGet.andThen(Identity.Anonymous)),
            fallback = Some(_ => pages.incrementAndGet.andThen(page("home")))
          )
        )
        negotiated <- status(served, Requests.post(Negotiate1))
        other <- status(served, Requests.get("/"))
        calls <- authenticated.get
        called <- pages.get
      yield
        assert(negotiated == 403 && other == 403)
        assert(calls == 0 && called == 0)
    }

  "R126 a reason that holds the bearer token reaches the program with the token replaced, and never the client" in {
    val token = "secret-token-0123456789"
    Scope.run {
      for
        probe <- ChatProbe.init
        events <- AtomicRef.init(Vector.empty[ServerEvent])
        served <- serve(
          probe,
          _.copy(
            admit = request =>
              RequestAdmission.Deny(s"Denied: ${request.header("authorization").getOrElse("")}"),
            onEvent = event => events.updateAndGet(_ :+ event).unit
          )
        )
        answer <- respond(served, Requests.post(Negotiate1, Requests.bearer(token)))
        seen <- events.get
      yield
        val reasons = seen.collect { case ServerEvent.Refused(_, 403, reason) => reason }
        assert(answer.status == 403 && answer.body.isEmpty)
        assert(reasons == Vector(s"Denied: Bearer ${Redaction.Mask}"))
        assert(!seen.exists(_.toString.contains(token)))
    }
  }

  // ---- R127 -----------------------------------------------------------------------------------

  "R127 a fallback serves a page beside the hub, and gets no request for a hub URL" in
    Scope.run {
      for
        probe <- ChatProbe.init
        paths <- AtomicRef.init(Vector.empty[String])
        served <- serve(
          probe,
          _.copy(fallback =
            Some(request => paths.updateAndGet(_ :+ request.path).andThen(page("<h1>chat</h1>")))
          )
        )
        home <- respond(served, Requests.get("/?theme=dark"))
        peer <- connect(served)
        _ <- peer.invoke("1", "add", int(1), int(2))
        answer <- peer.message
        seen <- paths.get
      yield
        assert(home.status == 200)
        assert(home.headers.contains("Content-Type" -> "text/html"))
        assert(text(home) == "<h1>chat</h1>")
        assert(answer == completion("1", int(3)))
        assert(seen == Vector("/"))
    }

  "R127 a CONNECT request is 405 before the admission check and the fallback" in
    Scope.run {
      for
        probe <- ChatProbe.init
        admitted = new java.util.concurrent.atomic.AtomicInteger(0)
        pages <- AtomicInt.init(0)
        served <- serve(
          probe,
          _.copy(
            admit = _ =>
              val _ = admitted.incrementAndGet()
              RequestAdmission.Deny("Nothing is allowed.")
            ,
            fallback = Some(_ => pages.incrementAndGet.andThen(page("home")))
          )
        )
        code <- status(served, Requests.of(HttpMethod.Connect, "/"))
        checks <- Sync.defer(admitted.get())
        called <- pages.get
      yield
        assert(code == 405)
        assert(checks == 0 && called == 0)
    }

  "R127 a failing fallback is 500 with no detail, and its reason reaches the program with the token replaced" in {
    val token = "secret-token-0123456789"
    Scope.run {
      for
        probe <- ChatProbe.init
        events <- AtomicRef.init(Vector.empty[ServerEvent])
        served <- serve(
          probe,
          _.copy(
            fallback = Some(request =>
              Abort.fail(
                new IllegalStateException(s"No page for ${request.queryValue("access_token")}")
              )
            ),
            onEvent = event => events.updateAndGet(_ :+ event).unit
          )
        )
        answer <- respond(served, Requests.get(s"/page?access_token=$token"))
        seen <- events.get
      yield
        val failures = seen.collect { case failed: ServerEvent.FallbackFailed => failed }
        assert(answer.status == 500 && answer.body.isEmpty)
        assert(
          failures == Vector(
            ServerEvent.FallbackFailed(
              s"/page?access_token=${Redaction.Mask}",
              s"No page for Some(${Redaction.Mask})"
            )
          )
        )
        assert(!seen.exists(_.toString.contains(token)))
    }
  }

  "R127 a failing event handler changes no response" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe, _.copy(onEvent = _ => throw new IllegalStateException("no log")))
        code <- status(served, Requests.post(Negotiate1))
        peer <- connect(served)
        _ <- peer.invoke("1", "add", int(2), int(3))
        answer <- peer.message
      yield
        assert(code == 200)
        assert(answer == completion("1", int(5)))
    }
end SignalRServerContract
