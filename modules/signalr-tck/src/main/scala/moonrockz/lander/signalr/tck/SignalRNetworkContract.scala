package moonrockz.lander.signalr.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.DrainReport
import moonrockz.lander.signalr.*
// `kyo-http` brings its own `kyo.HttpMethod`, `kyo.HttpRequest`, and `kyo.HttpResponse` on the JVM,
// so the hub values are imported by name.
import moonrockz.lander.signalr.{HttpMethod, HttpRequest, HttpResponse}
import moonrockz.lander.signalr.client.*
import moonrockz.lander.signalr.server.*

/** Reusable black-box contract for a served hub and a typed client, for any `NetworkFixture`: the
  * in-memory network on JVM, Scala.js, and Scala Native, and a loopback socket on the JVM.
  *
  * It holds the cases that need no virtual clock, so a real socket can run them: the status of each
  * refused request, with no upgrade; a typed client from its start to its stop; and the bearer
  * token on its way to the authenticator. No case measures a time.
  */
abstract class SignalRNetworkContract extends Test[Async]:
  import RawPeer.{connect, negotiate, open, respond, status}
  import Waits.poll

  /** The network under test. */
  def fixture: NetworkFixture

  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The test value is not valid: $result"))

  private def block(fill: Int): Chunk[Byte] = Chunk.from(Array.fill[Byte](16)(fill.toByte))

  /** Identifiers a test can predict: block 1 is the first connection ID and block 2 is its token.
    */
  protected def entropy: Entropy = Entropy.fixed((1 to 64).map(block)*)

  private val Negotiate1 = "/chat/negotiate?negotiateVersion=1"
  private val ana: UserId = must(UserId.parse("ana"))
  private val AnaToken = "ana-token-0123456789"
  private val UnknownToken = "unknown-token-0123456789"

  /** Longer than any case runs: no case waits for it. */
  private val drainLimit: TimeLimit = must(TimeLimit.ofSeconds(60))

  /** Accepts one token, takes a request with no token as anonymous, and refuses each other token
    * with a reason that holds the token text.
    */
  private def authenticator(calls: AtomicRef[Vector[Option[String]]]): Authenticator =
    credentials =>
      val token = credentials.token.map(_.expose)
      calls.updateAndGet(_ :+ token).andThen {
        token match
          case Some(AnaToken) => Identity.user(ana)
          case Some(other) => Abort.fail(AuthRefused(s"The token $other is unknown."))
          case None => Identity.Anonymous
      }

  private def tokenOf(text: String): Option[() => Option[AccessToken] < Async] =
    Some(() => Option(must(AccessToken.parse(text))))

  protected def serveChat(
      probe: ChatProbe,
      configure: ServerOptions => ServerOptions = identity
  ): Served < (Scope & Async) =
    fixture.serve(ChatSample.hub(probe), configure(ServerOptions(ChatSample.endpoint)), entropy)

  protected def connectTo(
      served: Served,
      handlers: ClientHandlers = ClientHandlers.empty,
      options: ClientOptions = ClientOptions()
  )(using AssertScope): HubConnection < (Scope & Async) =
    Abort
      .run[ClientError](
        HubConnection.connect(served.url, handlers, options)(using served.transport)
      )
      .map {
        case Result.Success(connection) => connection
        case other => fail(s"The connection did not start: $other")
      }

  /** The error of a start that must fail. */
  protected def startFailure(served: Served, options: ClientOptions)(using
      AssertScope
  ): ClientError < (Scope & Async) =
    Abort
      .run[ClientError](
        HubConnection.connect(served.url, ClientHandlers.empty, options)(using served.transport)
      )
      .map {
        case Result.Failure(error) => error
        case other => fail(s"The connection start did not fail with a client error: $other")
      }

  protected def call[A](work: A < (Async & Abort[ClientError]))(using AssertScope): A < Async =
    Abort.run[ClientError](work).map {
      case Result.Success(value) => value
      case other => fail(s"The call failed: $other")
    }

  private def text(answer: Answer.Responded): String = Utf8.decode(answer.body).getOrElse("")

  private def header(answer: Answer.Responded, name: String): Option[String] =
    answer.headers.collectFirst { case (key, value) if key.equalsIgnoreCase(name) => value }

  private def int(value: Int): HubValue = HubValue.Int64(value.toLong)

  private def completion(id: String, outcome: Outcome): HubMessage =
    HubMessage.Completion(must(InvocationId.parse(id)), outcome)

  // ---- R120–R122: routing, negotiate, attach -----------------------------------------------------

  "R120 another path is 404, another method at the negotiate URL is 405, and an encoded path is another path" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(probe)
        other <- status(served, Requests.post("/news/negotiate"))
        method <- status(served, Requests.get("/chat/negotiate"))
        encoded <- status(served, Requests.post("/%63hat/negotiate"))
        pending <- served.endpoint.pendingNegotiations
      yield
        assert(other == 404)
        assert(method == 405)
        assert(encoded == 404)
        assert(pending == 0)
    }

  "R121 a version 1 response holds the connection ID and a different token, and a version 0 response holds no token" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(probe)
        one <- respond(served, Requests.post(Negotiate1))
        zero <- respond(served, Requests.post("/chat/negotiate"))
      yield
        assert(one.status == 200 && zero.status == 200)
        assert(
          NegotiateResponse.parse(text(one)) == Result.succeed(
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
        assert(text(zero).contains("\"negotiateVersion\":0"))
        assert(!text(zero).contains("connectionToken"))
    }

  "R122 a WebSocket attaches by its token, and a second WebSocket for the connection is 409 with no upgrade" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(probe)
        connection <- negotiate(served, Negotiate1)
        target = s"/chat?id=${connection.transportId}"
        peer <- open(served, Requests.upgrade(target))
        _ <- peer.handshake
        second <- status(served, Requests.upgrade(target))
        _ <- peer.invoke("1", "add", int(20), int(22))
        answer <- peer.message
        seen <- probe.connected
      yield
        assert(second == 409)
        assert(answer == completion("1", Outcome.Result(int(42))))
        assert(seen.map(_._1) == Vector(connection.connectionId))
    }

  "R122 a request for the hub path that is no upgrade is 400, and an unknown token is 404, with no upgrade" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(probe)
        connection <- negotiate(served, Negotiate1)
        plain <- status(served, Requests.get("/chat"))
        unknown <- status(served, Requests.upgrade("/chat?id=no-such-token"))
        byId <- status(served, Requests.upgrade(s"/chat?id=${connection.connectionId.value}"))
        seen <- probe.connected
      yield
        assert(plain == 400)
        assert(unknown == 404 && byId == 404)
        assert(seen.isEmpty)
    }

  // ---- R125–R127: drain, admission, fallback -----------------------------------------------------

  "R125 a stop answers new requests with 503 while a stream is open, then sends its Completion and the Close" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(probe)
        peer <- connect(served)
        _ <- peer.stream("1", "gated", int(2))
        first <- peer.message
        _ <- probe.awaitHeld(1)
        stop <- Fiber.init(served.endpoint.stop(drainLimit))
        _ <- poll(served.endpoint.draining)(identity)
        negotiated <- status(served, Requests.post(Negotiate1))
        upgraded <- status(served, Requests.upgrade("/chat"))
        _ <- probe.release
        rest <- peer.drain
        report <- stop.get
      yield
        val id = must(InvocationId.parse("1"))
        assert(first == HubMessage.StreamItem(id, int(1)))
        assert(negotiated == 503 && upgraded == 503)
        assert(
          rest._1 == Vector(
            HubMessage.StreamItem(id, int(2)),
            HubMessage.Completion(id, Outcome.NoResult),
            HubMessage.Close(None, allowReconnect = true)
          )
        )
        assert(report == DrainReport(connections = 1, cancelled = 0))
    }

  "R126 a WebSocket from a denied origin is 403 with no upgrade, and an allowed origin connects" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(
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
        _ <- allowed.invoke("1", "add", int(1), int(2))
        answer <- allowed.message
      yield
        assert(denied.status == 403)
        assert(denied.body.isEmpty)
        assert(seen.isEmpty)
        assert(answer == completion("1", Outcome.Result(int(3))))
    }

  "R127 a fallback serves a page at the address of the hub, and a CONNECT request is 405" in
    Scope.run {
      for
        probe <- ChatProbe.init
        paths <- AtomicRef.init(Vector.empty[String])
        page = must(
          HttpResponse.make(
            200,
            Vector("Content-Type" -> "text/html"),
            Utf8.encode("<h1>chat</h1>")
          )
        )
        served <- serveChat(
          probe,
          _.copy(fallback = Some(request => paths.updateAndGet(_ :+ request.path).andThen(page)))
        )
        home <- respond(served, Requests.get("/?theme=dark"))
        peer <- connect(served)
        _ <- peer.invoke("1", "add", int(1), int(2))
        answer <- peer.message
        tunnel <- status(served, Requests.of(HttpMethod.Connect, "/"))
        seen <- paths.get
      yield
        assert(home.status == 200)
        assert(header(home, "content-type") == Some("text/html"))
        assert(text(home) == "<h1>chat</h1>")
        assert(answer == completion("1", Outcome.Result(int(3))))
        assert(tunnel == 405)
        assert(seen == Vector("/"))
    }

  // ---- R131–R135: credentials, authenticator, policy, redaction ----------------------------------

  "R131 the authenticator gets the token of the bearer header, and the token of the access_token query value" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serveChat(probe, _.copy(authenticate = Some(authenticator(calls))))
        byHeader <- open(served, Requests.upgrade("/chat", Requests.bearer(AnaToken)))
        _ <- byHeader.handshake
        byQuery <- open(served, Requests.upgrade(s"/chat?access_token=$AnaToken"))
        _ <- byQuery.handshake
        _ <- Kyo.foreachDiscard(Seq(byHeader, byQuery))(_.invoke("1", "whoAmI"))
        answers <- Kyo.foreach(Seq(byHeader, byQuery))(_.message)
        seen <- calls.get
      yield
        assert(seen == Vector(Some(AnaToken), Some(AnaToken)))
        assert(answers == Seq.fill(2)(completion("1", Outcome.Result(HubValue.Str("ana")))))
    }

  "R132 a refused token is 401 at negotiate and at a WebSocket upgrade, with no upgrade and no connection" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serveChat(probe, _.copy(authenticate = Some(authenticator(calls))))
        negotiated <- respond(served, Requests.post(Negotiate1, Requests.bearer(UnknownToken)))
        upgraded <- respond(served, Requests.upgrade("/chat", Requests.bearer(UnknownToken)))
        pending <- served.endpoint.pendingNegotiations
        users <- probe.connected
      yield
        assert(negotiated.status == 401 && negotiated.body.isEmpty)
        assert(upgraded.status == 401 && upgraded.body.isEmpty)
        assert(pending == 0)
        assert(users.isEmpty)
    }

  "R132 a negotiated connection keeps the identity of its negotiate request" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serveChat(probe, _.copy(authenticate = Some(authenticator(calls))))
        connection <- negotiate(served, Negotiate1, Requests.bearer(AnaToken))
        // The WebSocket request has the connection token and no access token.
        peer <- open(served, Requests.upgrade(s"/chat?id=${connection.transportId}"))
        _ <- peer.handshake
        _ <- peer.invoke("1", "whoAmI")
        answer <- peer.message
        seen <- calls.get
      yield
        assert(answer == completion("1", Outcome.Result(HubValue.Str("ana"))))
        assert(seen == Vector(Some(AnaToken)))
    }

  "R134 a hub policy that needs a user ID refuses an anonymous negotiate and upgrade with 403 and no upgrade" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serveChat(
          probe,
          _.copy(authenticate = Some(authenticator(calls)), authorize = _.userId.isDefined)
        )
        negotiated <- respond(served, Requests.post(Negotiate1))
        upgraded <- respond(served, Requests.upgrade("/chat"))
        users <- probe.connected
        // A request with a user still connects.
        peer <- connect(served, Requests.bearer(AnaToken))
        _ <- peer.invoke("1", "whoAmI")
        answer <- peer.message
      yield
        assert(negotiated.status == 403 && negotiated.body.isEmpty)
        assert(upgraded.status == 403 && upgraded.body.isEmpty)
        assert(users.isEmpty)
        assert(answer == completion("1", Outcome.Result(HubValue.Str("ana"))))
    }

  "R135 the event of a request shows its target with each id and access_token value replaced" in
    Scope.run {
      for
        probe <- ChatProbe.init
        events <- AtomicRef.init(Vector.empty[ServerEvent])
        served <- serveChat(probe, _.copy(onEvent = event => events.updateAndGet(_ :+ event).unit))
        code <- status(served, Requests.upgrade("/chat?id=t1&access_token=abc&room=7"))
        seen <- poll(events.get)(_.nonEmpty)
      yield
        val mask = Redaction.Mask
        assert(code == 404)
        assert(
          seen == Vector(
            ServerEvent.Responded(HttpMethod.Get, s"/chat?id=$mask&access_token=$mask&room=7", 404)
          )
        )
    }

  "R135 R136 a client whose token is refused fails with the status 401, and no failure holds the token" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        events <- AtomicRef.init(Vector.empty[ServerEvent])
        served <- serveChat(
          probe,
          _.copy(
            authenticate = Some(authenticator(calls)),
            onEvent = event => events.updateAndGet(_ :+ event).unit
          )
        )
        atUpgrade <- startFailure(
          served,
          ClientOptions(skipNegotiation = true, accessToken = tokenOf(UnknownToken))
        )
        atNegotiate <- startFailure(served, ClientOptions(accessToken = tokenOf(UnknownToken)))
        seen <- poll(events.get)(_.length >= 2)
        users <- probe.connected
      yield
        assert(
          atUpgrade == ClientError.WebSocketFailed(
            Some(401),
            "The server answered with the status 401."
          )
        )
        assert(atNegotiate match
          case ClientError.NegotiateFailed(detail) => detail.contains("401")
          case _ => false)
        assert(
          !atUpgrade.message.contains(UnknownToken) && !atNegotiate.message.contains(UnknownToken)
        )
        assert(
          seen.collect { case ServerEvent.Refused(_, 401, reason) => reason } ==
            Vector.fill(2)(s"The token ${Redaction.Mask} is unknown.")
        )
        assert(!seen.exists(_.toString.contains(UnknownToken)))
        assert(users.isEmpty)
    }

  // ---- R136–R142: the typed client ---------------------------------------------------------------

  "R136 R138 negotiate, attach, handshake, invoke add(1, 2) gives 3" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(probe)
        connection <- connectTo(served)
        sum <- call(connection.invoke(ChatSample.add, (1, 2)))
        seen <- probe.connected
      yield
        assert(sum == 3)
        assert(connection.connectionId.map(_.value) == Some(Entropy.identifierText(block(1))))
        assert(seen.map(_._1) == connection.connectionId.toVector)
    }

  "R136 a client that skips negotiation opens the WebSocket at the hub URL and invokes" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(probe)
        connection <- connectTo(served, options = ClientOptions(skipNegotiation = true))
        echoed <- call(connection.invoke(ChatSample.echo, "hi"))
        seen <- probe.connected
        pending <- served.endpoint.pendingNegotiations
      yield
        assert(echoed == "hi")
        assert(connection.connectionId.isEmpty)
        assert(seen.length == 1)
        assert(pending == 0)
    }

  "R138 a send runs the hub method with no answer, and a stream gives its items in order" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(probe)
        connection <- connectTo(served)
        _ <- call(connection.send(ChatSample.log, "hi"))
        // The Completion of a later call comes after the hub ran the send: one connection, in order.
        sum <- call(connection.invoke(ChatSample.add, (2, 2)))
        logged <- probe.logged
        items <- call(connection.stream(ChatSample.countTo, 3).run)
        refused <- Abort.run[ClientError](connection.invoke(ChatSample.refuse, "not today"))
      yield
        assert(sum == 4)
        assert(logged == Vector("hi"))
        assert(items == Chunk(1, 2, 3))
        assert(refused == Result.fail(ClientError.HubError("not today")))
    }

  "R139 a message from the hub reaches the client handler, and the result of a client call goes back to the hub" in
    Scope.run {
      for
        probe <- ChatProbe.init
        _ <- probe.greetWith("host", "welcome")
        got <- Fiber.Promise.init[(String, String), Any]
        served <- serveChat(probe)
        connection <- connectTo(
          served,
          ClientHandlers.empty
            .on(ChatSample.receiveMessage)(pair => got.completeDiscard(Result.succeed(pair)))
            .onCall(ChatSample.confirm)(text => text == "sure?")
        )
        message <- got.get
        yes <- call(connection.invoke(ChatSample.ask, "sure?"))
        no <- call(connection.invoke(ChatSample.ask, "really?"))
      yield
        assert(message == ("host" -> "welcome"))
        assert(yes && !no)
    }

  "R141 a stop ends the connection as stopped, and the hub sees a client-closed disconnect" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serveChat(probe)
        connection <- connectTo(served)
        _ <- call(connection.invoke(ChatSample.add, (1, 2)))
        _ <- connection.stop
        info <- connection.closed
        gone <- poll(probe.disconnected)(_.nonEmpty)
        later <- Abort.run[ClientError](connection.invoke(ChatSample.add, (1, 2)))
      yield
        assert(info == CloseInfo(CloseCause.Stopped, None, allowReconnect = false))
        assert(gone.map(_._2) == Vector(DisconnectCause.ClientClosed(None)))
        assert(later == Result.fail(ClientError.Disconnected(info)))
    }

  "R142 the access token goes to negotiate and to the upgrade as a bearer header, and no URL holds it" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        // The check is a plain function, so it records what it gets in a plain reference.
        requests = new java.util.concurrent.atomic.AtomicReference(Vector.empty[HttpRequest])
        served <- serveChat(
          probe,
          _.copy(
            authenticate = Some(authenticator(calls)),
            admit = request =>
              val _ = requests.updateAndGet(_ :+ request)
              RequestAdmission.Admit
          )
        )
        connection <- connectTo(served, options = ClientOptions(accessToken = tokenOf(AnaToken)))
        name <- call(connection.invoke(ChatSample.whoAmI, ()))
        sent <- Sync.defer(requests.get())
        seen <- calls.get
      yield
        assert(name == "ana")
        assert(sent.map(_.method) == Vector(HttpMethod.Post, HttpMethod.Get))
        assert(sent.map(_.header("authorization")) == Vector.fill(2)(Some(s"Bearer $AnaToken")))
        assert(sent.forall(request => !request.target.contains(AnaToken)))
        assert(sent.forall(_.queryValue("access_token").isEmpty))
        // The connection keeps the identity of its negotiate request.
        assert(seen == Vector(Some(AnaToken)))
    }
end SignalRNetworkContract
