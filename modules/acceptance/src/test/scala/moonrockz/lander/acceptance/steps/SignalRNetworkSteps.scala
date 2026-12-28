package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import java.net.URI
import java.net.http.{HttpClient as JHttpClient, HttpHeaders as JHeaders, HttpRequest as JRequest}
import java.net.http.HttpResponse.BodyHandlers
import java.util.concurrent.atomic.AtomicReference
import kyo.{Hub as _, *}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.{ServiceName, ServicePlan, StopReason}
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
// `kyo-http` brings its own `kyo.HttpRequest` and `kyo.HttpResponse`, so the hub values are
// imported by name.
import moonrockz.lander.signalr.{HttpRequest, HttpResponse}
import moonrockz.lander.signalr.client.*
import moonrockz.lander.signalr.server.*

/** What a scenario saw of one behavior, with the values to show when it is not as expected. */
final private case class Fact(name: String, holds: Boolean, detail: Any)

/** The J3.2 journey over a loopback `HubServer`, with `KyoHttpTransport` as the typed client and
  * the HTTP client of the JDK for the requests a typed client never sends.
  */
final class SignalRNetworkSteps extends ScalaDsl with EN:
  private var facts = Vector.empty[Fact]

  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(60.seconds)(body).getOrThrow

  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The journey value is not valid: $result"))

  private def expect(names: String*): Unit =
    names.foreach { name =>
      facts.find(_.name == name) match
        case Some(fact) => assert(fact.holds, s"'$name' does not hold: ${fact.detail}")
        case None => assert(false, s"The scenario recorded nothing for '$name'.")
    }

  private val loopback: BindAddress = must(BindAddress.of("127.0.0.1", 0))
  private val chatPath: EndpointPath = must(EndpointPath.parse("/chat"))
  private val ana: UserId = must(UserId.parse("ana"))
  private val bob: UserId = must(UserId.parse("bob"))
  private val AnaToken = "ana-token-0123456789"
  private val BobToken = "bob-token-0123456789"
  private val StrangerToken = "stranger-token-0123456789"
  private val Negotiate = "/chat/negotiate?negotiateVersion=1"
  private val PageText = "<h1>chat</h1>"
  private val transport: ClientTransport = new KyoHttpTransport()

  private def seconds(count: Int): TimeLimit = must(TimeLimit.ofSeconds(count.toLong))

  private def page(status: Int, contentType: String, body: String): HttpResponse =
    must(HttpResponse.make(status, Vector("Content-Type" -> contentType), Utf8.encode(body)))

  private def tokenOf(text: String): Option[() => Option[AccessToken] < Async] =
    Some(() => Option(must(AccessToken.parse(text))))

  /** Knows Ana and Bob, takes a request with no token as anonymous, and refuses each other token
    * with a reason that holds the token text.
    */
  private val authenticator: Authenticator = credentials =>
    (credentials.token.map(_.expose) match
      case Some(AnaToken) => Identity.user(ana)
      case Some(BobToken) => Identity.user(bob)
      case Some(other) => Abort.fail(AuthRefused(s"The token $other is unknown."))
      case None => Identity.Anonymous
    ): Identity < Abort[AuthRefused]

  private def bind(options: ServerOptions, hub: Hub): HubServer < (Scope & Async) =
    Abort.run[ServerError](HubServer.bind(loopback, hub, options)).map {
      case Result.Success(server) => server
      case other => sys.error(s"The server did not start: $other")
    }

  private def hubUrl(server: HubServer, path: String = "/chat"): HubUrl =
    must(HubUrl.parse(s"http://${server.address}$path"))

  private def start(
      url: HubUrl,
      handlers: ClientHandlers = ClientHandlers.empty,
      options: ClientOptions = ClientOptions()
  ): Result[ClientError, HubConnection] < (Scope & Async) =
    Abort.run[ClientError](HubConnection.connect(url, handlers, options)(using transport))

  private def connect(
      url: HubUrl,
      handlers: ClientHandlers = ClientHandlers.empty,
      options: ClientOptions = ClientOptions()
  ): HubConnection < (Scope & Async) =
    start(url, handlers, options).map {
      case Result.Success(connection) => connection
      case other => sys.error(s"The connection did not start: $other")
    }

  private def call[A](work: A < (Async & Abort[ClientError])): A < Async =
    Abort.run[ClientError](work).map {
      case Result.Success(value) => value
      case other => sys.error(s"The call failed: $other")
    }

  private def errorOf[A](result: Result[ClientError, A]): Option[ClientError] =
    result match
      case Result.Failure(error) => Some(error)
      case _ => None

  /** Read again until `done` holds, for about ten seconds. Gives the last value. */
  private def poll[A, S](read: => A < S, tries: Int = 2000)(done: A => Boolean): A < (S & Async) =
    read.map { value =>
      if done(value) || tries <= 0 then value
      else Async.sleep(5.millis).andThen(poll(read, tries - 1)(done))
    }

  // ---- Requests a typed client never sends ------------------------------------------------------

  final private case class Reply(status: Int, body: String, headers: JHeaders):
    def header(name: String): Option[String] =
      val value = headers.firstValue(name)
      if value.isPresent then Some(value.get) else None

  private val http: JHttpClient =
    JHttpClient.newBuilder().version(JHttpClient.Version.HTTP_1_1).build()

  private def request(method: String, url: String, headers: (String, String)*): Reply < Sync =
    Sync.defer {
      val builder =
        JRequest.newBuilder(URI.create(url)).method(method, JRequest.BodyPublishers.noBody())
      headers.foreach { case (name, value) =>
        val _ = builder.header(name, value)
      }
      val response = http.send(builder.build(), BodyHandlers.ofString())
      Reply(response.statusCode(), response.body(), response.headers())
    }

  /** Negotiate version 1 and give the token for the WebSocket. */
  private def negotiate(server: HubServer): String < Sync =
    request("POST", s"http://${server.address}$Negotiate").map { reply =>
      NegotiateResponse.parse(reply.body) match
        case Result.Success(NegotiateResponse.Connection(connection)) => connection.transportId
        case other =>
          sys.error(s"The negotiate response ${reply.status} holds no connection: $other")
    }

  private def open(url: HubUrl): Result[TransportFailure, ClientSocket] < Async =
    Abort.run[TransportFailure](transport.open(url, None))

  private def rejected(result: Result[TransportFailure, ClientSocket], status: Int): Boolean =
    result match
      case Result.Failure(TransportFailure.Rejected(Some(found))) => found == status
      case _ => false

  /** Connect a plain socket, send nothing, and say whether the server ended the connection. */
  private def silentSocketEnds(port: Int): Boolean < Sync =
    Sync.defer {
      val socket = new java.net.Socket("127.0.0.1", port)
      try
        socket.setSoTimeout(20000)
        val in = socket.getInputStream
        while in.read() >= 0 do ()
        true
      catch
        case _: java.net.SocketTimeoutException => false
        case _: java.io.IOException => true
      finally socket.close()
    }

  // ---- j32.endpoint -----------------------------------------------------------------------------

  When(
    "a program binds the chat hub with a fallback page and sends page, negotiate, and misrouted requests"
  ) { () =>
    facts = run {
      Scope.run {
        for
          state <- ChatState.init
          hub = NetChat.hub(state)
          server <- bind(
            ServerOptions(chatPath, fallback = Some(_ => page(200, "text/html", PageText))),
            hub
          )
          base = s"http://${server.address}"
          home <- request("GET", s"$base/")
          head <- request("HEAD", s"$base/")
          negotiated <- request("POST", s"$base$Negotiate")
          // A fallback gets each path that is not of the hub, so a server with no fallback shows
          // what the endpoint itself answers for another path.
          bare <- bind(ServerOptions(chatPath), hub)
          news <- request("POST", s"http://${bare.address}/news/negotiate")
          wrong <- request("GET", s"$base/chat/negotiate")
          second <- Abort.run[ServerError](
            HubServer.bind(server.address, hub, ServerOptions(chatPath))
          )
        yield
          val connection = NegotiateResponse.parse(negotiated.body) match
            case Result.Success(NegotiateResponse.Connection(found)) => Some(found)
            case _ => None
          val named = second match
            case Result.Failure(error @ ServerError.BindFailed(address, _)) =>
              address == server.address && error.message.contains(server.address.toString)
            case _ => false
          Vector(
            Fact(
              "page",
              home.status == 200 && home.body == PageText &&
                home.header("content-type").contains("text/html"),
              home
            ),
            Fact(
              "head",
              head.status == 200 && head.body.isEmpty &&
                head.header("content-length").contains(PageText.length.toString),
              head
            ),
            Fact(
              "negotiate",
              negotiated.status == 200 && connection.exists { found =>
                found.negotiateVersion == NegotiateVersion.Version1 &&
                found.transportId != found.connectionId.value
              },
              negotiated.status
            ),
            Fact("routes", news.status == 404 && wrong.status == 405, (news.status, wrong.status)),
            Fact("bind", named, second)
          )
      }
    }
  }

  Then(
    "the page is served for GET and for HEAD, and negotiate gives a connection ID and a different token"
  )(() => expect("page", "head", "negotiate"))

  Then(
    "another path is 404, another method at the negotiate URL is 405, and a second server at the address fails with an error that names it"
  )(() => expect("routes", "bind"))

  // ---- j32.attach -------------------------------------------------------------------------------

  When(
    "clients attach with a fresh token, the same token again, an unknown token, and a token older than the negotiate time limit"
  ) { () =>
    facts = run {
      Scope.run {
        for
          state <- ChatState.init
          hub = NetChat.hub(state)
          server <- bind(ServerOptions(chatPath), hub)
          url = hubUrl(server)
          fresh <- negotiate(server)
          first <- open(url.connect(Some(fresh), None))
          again <- open(url.connect(Some(fresh), None))
          unknown <- open(url.connect(Some("no-such-token"), None))
          plain <- request("GET", s"http://${server.address}/chat")
          _ <- (first match
            case Result.Success(socket) => socket.close
            case _ => ()
          ): Unit < Async
          // A second server forgets a negotiation after 100 milliseconds.
          hasty <- bind(
            ServerOptions(chatPath, negotiateTimeout = must(TimeLimit.ofMillis(100))),
            hub
          )
          old <- negotiate(hasty)
          _ <- Async.sleep(600.millis)
          expired <- open(hubUrl(hasty).connect(Some(old), None))
          connection <- connect(url)
          oversized <- Abort.run[ClientError](connection.invoke(NetChat.echo, "a" * 40000))
          info <- connection.closed
        yield Vector(
          Fact("first upgrade", first.isSuccess, first),
          Fact(
            "refused upgrades",
            rejected(again, 409) && rejected(unknown, 404) && rejected(expired, 404) &&
              plain.status == 400,
            (again, unknown, expired, plain.status)
          ),
          Fact(
            "size limit",
            oversized.isFailure && info.cause == CloseCause.ServerClosed &&
              info.error.exists(_.contains("32768")),
            (oversized, info)
          )
        )
      }
    }
  }

  Then(
    "only the first WebSocket is upgraded, and the others get 409, 404, and 404 with no upgrade"
  )(() => expect("first upgrade", "refused upgrades"))

  Then(
    "a hub message over the size limit closes its connection with an error that names the limit"
  )(() => expect("size limit"))

  // ---- j32.guard --------------------------------------------------------------------------------

  When(
    "Ana and Bob connect with bearer tokens, and a stranger, an anonymous client, a denied origin, and a silent socket try"
  ) { () =>
    facts = run {
      Scope.run {
        for
          state <- ChatState.init
          events <- AtomicRef.init(Vector.empty[ServerEvent])
          server <- bind(
            ServerOptions(
              chatPath,
              hub = HubOptions(handshakeTimeout = seconds(2)),
              authenticate = Some(authenticator),
              authorize = _.userId.isDefined,
              admit = request =>
                if request.header("origin").contains("https://other.example") then
                  RequestAdmission.Deny("The origin is not allowed.")
                else RequestAdmission.Admit,
              onEvent = event => events.updateAndGet(_ :+ event).unit
            ),
            NetChat.hub(state)
          )
          url = hubUrl(server)
          anaInbox <- AtomicRef.init(Vector.empty[(String, String)])
          bobInbox <- Fiber.Promise.init[(String, String), Any]
          anaClient <- connect(
            url,
            ClientHandlers.empty.on(NetChat.receiveMessage) { message =>
              anaInbox.updateAndGet(_ :+ message).unit
            },
            ClientOptions(accessToken = tokenOf(AnaToken))
          )
          bobClient <- connect(
            url,
            ClientHandlers.empty.on(NetChat.receiveMessage) { message =>
              bobInbox.completeDiscard(Result.succeed(message))
            },
            ClientOptions(accessToken = tokenOf(BobToken))
          )
          anaName <- call(anaClient.invoke(NetChat.whoAmI, ()))
          bobName <- call(bobClient.invoke(NetChat.whoAmI, ()))
          _ <- call(anaClient.invoke(NetChat.whisper, ("bob", "hi")))
          toBob <- bobInbox.get
          // A message for Ana would be on her connection before the answer to her next call.
          _ <- call(anaClient.invoke(NetChat.add, (1, 1)))
          toAna <- anaInbox.get
          stranger <- start(url, options = ClientOptions(accessToken = tokenOf(StrangerToken)))
          direct <- start(
            url,
            options = ClientOptions(skipNegotiation = true, accessToken = tokenOf(StrangerToken))
          )
          anonymous <- start(url)
          denied <- request(
            "POST",
            s"http://${server.address}$Negotiate",
            "Origin" -> "https://other.example",
            "Authorization" -> s"Bearer $AnaToken"
          )
          silent <- silentSocketEnds(server.address.port)
          seen <- events.get
        yield
          def negotiateStatus(result: Result[ClientError, HubConnection], status: Int): Boolean =
            errorOf(result) match
              case Some(ClientError.NegotiateFailed(detail)) => detail.contains(status.toString)
              case _ => false
          val upgradeRefused = errorOf(direct) match
            case Some(ClientError.WebSocketFailed(Some(401), _)) => true
            case _ => false
          val failures = Vector(stranger, direct, anonymous).flatMap(errorOf(_)).map(_.message)
          val shown = failures ++ seen.map(_.toString)
          val tokens = Vector(AnaToken, BobToken, StrangerToken)
          val masked = seen.exists {
            case ServerEvent.Refused(_, 401, reason) => reason.contains(Redaction.Mask)
            case _ => false
          }
          Vector(
            Fact("identities", anaName == "ana" && bobName == "bob", (anaName, bobName)),
            Fact("user message", toBob == ("ana" -> "hi") && toAna.isEmpty, (toBob, toAna)),
            Fact("stranger", negotiateStatus(stranger, 401) && upgradeRefused, (stranger, direct)),
            Fact(
              "forbidden",
              negotiateStatus(anonymous, 403) && denied.status == 403,
              (anonymous, denied.status)
            ),
            Fact("silent socket", silent, silent),
            Fact(
              "no token",
              failures.length == 3 && !shown.exists(text => tokens.exists(text.contains)) && masked,
              shown
            )
          )
      }
    }
  }

  Then(
    "Ana and Bob are known by their user IDs, and the message of Ana for Bob reaches only Bob"
  )(() => expect("identities", "user message"))

  Then(
    "the stranger gets 401, the anonymous client and the denied origin get 403, and the silent socket is closed"
  )(() => expect("stranger", "forbidden", "silent socket"))

  Then("no client failure and no server event holds a token")(() => expect("no token"))

  // ---- j32.connect ------------------------------------------------------------------------------

  When(
    "clients start with negotiation, with negotiation skipped, and at a URL that redirects with an access token"
  ) { () =>
    facts = run {
      Scope.run {
        // The admission check and the fallback are plain functions, so they use plain references.
        val requests = new AtomicReference(Vector.empty[HttpRequest])
        val redirect = new AtomicReference("")
        for
          state <- ChatState.init
          server <- bind(
            ServerOptions(
              chatPath,
              authenticate = Some(authenticator),
              admit = request =>
                val _ = requests.updateAndGet(_ :+ request)
                RequestAdmission.Admit
              ,
              fallback = Some { request =>
                if request.path == "/front/negotiate" then
                  page(200, "application/json", redirect.get())
                else page(404, "text/plain", "")
              }
            ),
            NetChat.hub(state)
          )
          _ <- Sync.defer(
            redirect.set(s"""{"url":"http://${server.address}/chat","accessToken":"$AnaToken"}""")
          )
          url = hubUrl(server)
          negotiated <- connect(url, options = ClientOptions(accessToken = tokenOf(AnaToken)))
          first <- call(negotiated.invoke(NetChat.whoAmI, ()))
          skipped <- connect(
            url,
            options = ClientOptions(skipNegotiation = true, accessToken = tokenOf(AnaToken))
          )
          second <- call(skipped.invoke(NetChat.whoAmI, ()))
          redirected <- connect(hubUrl(server, "/front"))
          third <- call(redirected.invoke(NetChat.whoAmI, ()))
          sent <- Sync.defer(requests.get())
        yield
          val (front, hubRequests) = sent.partition(_.path.startsWith("/front"))
          Vector(
            Fact(
              "names",
              Vector(first, second, third) == Vector.fill(3)("ana"),
              (first, second, third)
            ),
            Fact(
              "connection IDs",
              negotiated.connectionId.isDefined && skipped.connectionId.isEmpty &&
                redirected.connectionId.isDefined,
              (negotiated.connectionId, skipped.connectionId, redirected.connectionId)
            ),
            Fact(
              "bearer",
              // Two requests for each negotiated start and one for the start with no negotiation.
              hubRequests.length == 5 &&
                hubRequests.forall(_.header("authorization").contains(s"Bearer $AnaToken")) &&
                hubRequests.forall(_.queryValue("access_token").isEmpty) &&
                !sent.exists(_.target.contains(AnaToken)) &&
                front.length == 1 && front.forall(_.header("authorization").isEmpty),
              sent.map(request => (request.method.name, request.redactedTarget))
            )
          )
        end for
      }
    }
  }

  Then(
    "each client invokes the hub as Ana, and only the negotiated ones have a connection ID"
  )(() => expect("names", "connection IDs"))

  Then("the access token reaches the hub as a bearer header and in no URL")(() => expect("bearer"))

  // ---- j32.call ---------------------------------------------------------------------------------

  When(
    "a client invokes, sends, streams, cancels a stream, and handles a message and a call of the hub"
  ) { () =>
    facts = run {
      Scope.run {
        for
          state <- ChatState.init
          server <- bind(ServerOptions(chatPath), NetChat.hub(state))
          url = hubUrl(server)
          inbox <- Fiber.Promise.init[(String, String), Any]
          connection <- connect(
            url,
            ClientHandlers.empty
              .on(NetChat.receiveMessage)(message => inbox.completeDiscard(Result.succeed(message)))
              .onCall(NetChat.confirm)(text => text == "sure?")
          )
          sum <- call(connection.invoke(NetChat.add, (1, 2)))
          _ <- call(connection.send(NetChat.log, "hi"))
          // The answer to a later call comes after the hub ran the send: one connection, in order.
          echoed <- call(connection.invoke(NetChat.echo, "hello"))
          logged <- state.logged
          items <- call(connection.stream(NetChat.countTo, 3).run)
          refused <- Abort.run[ClientError](connection.invoke(NetChat.refuse, "not today"))
          ticked <- AtomicRef.init(Vector.empty[Int])
          reader <- Fiber.init(
            Abort.run[ClientError](
              connection
                .stream(NetChat.ticks, 2)
                .foreach(item => ticked.updateAndGet(_ :+ item).unit)
            )
          )
          seenTicks <- poll(ticked.get)(_.length == 2)
          _ <- poll(state.held)(_ == 1)
          _ <- reader.interrupt
          cancelled <- poll(state.cancelled)(_ == 1)
          yes <- call(connection.invoke(NetChat.ask, "sure?"))
          no <- call(connection.invoke(NetChat.ask, "really?"))
          _ <- call(connection.invoke(NetChat.shout, "hello all"))
          message <- inbox.get
          small <- connect(
            url,
            options = ClientOptions(maxMessageSize = Some(must(SizeLimit.bytes(128))))
          )
          big <- Abort.run[ClientError](small.invoke(NetChat.echo, "a" * 200))
          info <- small.closed
        yield
          val named = info.cause match
            case CloseCause.ProtocolViolation(detail) => detail.contains("128")
            case _ => false
          Vector(
            Fact(
              "results",
              sum == 3 && echoed == "hello" && logged == Vector("hi") && items == Chunk(1, 2, 3) &&
                errorOf(refused).contains(ClientError.HubError("not today")),
              (sum, echoed, logged, items, refused)
            ),
            Fact("cancel", seenTicks == Vector(1, 2) && cancelled == 1, (seenTicks, cancelled)),
            Fact(
              "client handlers",
              yes && !no && message == ("anonymous" -> "hello all"),
              (yes, no, message)
            ),
            Fact("client limit", big.isFailure && named, (big, info))
          )
      }
    }
  }

  Then(
    "each call gives its typed result, the hub cancels the stream handler, and the client handlers get the calls of the hub"
  )(() => expect("results", "cancel", "client handlers"))

  Then(
    "a message over the client size limit closes the connection with an error that names the limit"
  )(() => expect("client limit"))

  // ---- j32.drain --------------------------------------------------------------------------------

  When(
    "a host runs the hub server as a service and gets a stop request while a client waits for a held invocation"
  ) { () =>
    facts = run {
      Scope.run {
        for
          state <- ChatState.init
          bound <- Fiber.Promise.init[HubServer, Any]
          stopNow <- Fiber.Promise.init[Unit, Any]
          reports <- AtomicRef.init(Vector.empty[DrainReport])
          service = HubHosting.service[Unit](
            must(ServiceName.parse("chat-hub")),
            loopback,
            NetChat.hub(state),
            ServerOptions(chatPath),
            seconds(10),
            started = server => bound.completeDiscard(Result.succeed(server)),
            drained = report => reports.updateAndGet(_ :+ report).unit
          )
          plan = must(ServicePlan.empty[Unit].add(service))
          // The command of the host waits for the scenario and then asks the host to stop.
          host <- Fiber.init(
            plan.run(must(AppName.parse("chat")), ())(_ => ()) { ctx =>
              stopNow.get.andThen(ctx.requestStop)
            }
          )
          server <- bound.get
          connection <- connect(hubUrl(server))
          held <- Fiber.init(Abort.run[ClientError](connection.invoke(NetChat.hold, "done")))
          _ <- poll(state.held)(_ == 1)
          _ <- stopNow.completeUnitDiscard
          during <- poll(request("POST", s"http://${server.address}$Negotiate").map(_.status))(
            _ == 503
          )
          _ <- state.release
          answer <- held.get
          info <- connection.closed
          outcome <- host.get
          drained <- reports.get
        yield Vector(
          Fact("refused during drain", during == 503, during),
          Fact("held invocation", answer == Result.succeed("done"), answer),
          Fact(
            "close",
            info == CloseInfo(CloseCause.ServerClosed, None, allowReconnect = true),
            info
          ),
          Fact(
            "host",
            outcome.reason == StopReason.Requested && outcome.faults.isEmpty,
            (outcome.reason, outcome.faults)
          ),
          Fact("report", drained == Vector(DrainReport(connections = 1, cancelled = 0)), drained)
        )
      }
    }
  }

  Then(
    "new requests get 503 during the drain, the held invocation completes, and the client gets a Close with the reconnect hint"
  )(() => expect("refused during drain", "held invocation", "close"))

  Then("the host stops as requested and reports one drained connection")(() =>
    expect("host", "report")
  )
end SignalRNetworkSteps
