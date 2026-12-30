package moonrockz.lander.signalr.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.*
// `kyo-http` brings its own `kyo.HttpMethod` on the JVM, so the hub value is imported by name.
import moonrockz.lander.signalr.HttpMethod
import moonrockz.lander.signalr.server.*

/** Black-box contract for authentication at the hub endpoint (`R131–R135`): where the access token
  * comes from, what the authenticator decides, user addressing, hub and method policies, and the
  * rule that no token reaches an event. It runs over `MemoryNetwork` on JVM, Scala.js, and Scala
  * Native.
  */
abstract class SignalRAuthContract extends Test[Async]:
  import RawPeer.{connect, negotiate, open, respond, status}
  import Waits.eventually

  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The test value is not valid: $result"))

  private def block(fill: Int): Chunk[Byte] = Chunk.from(Array.fill[Byte](16)(fill.toByte))
  private def entropy: Entropy = Entropy.fixed((1 to 64).map(block)*)

  private val ana: UserId = must(UserId.parse("ana"))
  private val bob: UserId = must(UserId.parse("bob"))
  private val Negotiate1 = "/chat/negotiate?negotiateVersion=1"

  /** The tokens that the sample authenticator knows. */
  private val AnaToken = "ana-token-0123456789"
  private val BobToken = "bob-token-0123456789"
  private val AdminToken = "admin-token-0123456789"
  private val BrokenToken = "broken-token-0123456789"
  private val UnknownToken = "unknown-token-0123456789"

  /** An authenticator that records the token text of each call. It accepts three tokens, fails for
    * one, takes a request with no token as anonymous, and refuses each other token with a reason
    * that holds the token text.
    */
  private def authenticator(calls: AtomicRef[Vector[Option[String]]]): Authenticator =
    credentials =>
      val token = credentials.token.map(_.expose)
      calls.updateAndGet(_ :+ token).andThen {
        token match
          case Some(AnaToken) => Identity.user(ana)
          case Some(BobToken) => Identity.user(bob)
          case Some(AdminToken) =>
            Identity.user(must(UserId.parse("root")), Vector("role" -> "admin"))
          case Some(BrokenToken) =>
            throw new IllegalStateException(s"The directory is down for $BrokenToken")
          case Some(other) => Abort.fail(AuthRefused(s"The token $other is unknown."))
          case None => Identity.Anonymous
      }

  private def serve(
      probe: ChatProbe,
      configure: ServerOptions => ServerOptions = identity
  ): Served < (Scope & Async) =
    MemoryNetwork.serve(
      ChatSample.hub(probe),
      configure(ServerOptions(ChatSample.endpoint)),
      entropy
    )

  private def completion(id: String, outcome: Outcome): HubMessage =
    HubMessage.Completion(must(InvocationId.parse(id)), outcome)

  // ---- R131 -----------------------------------------------------------------------------------

  "R131 the token comes from the bearer header first and from the access_token query value second" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(authenticator(calls))))
        fromQuery <- open(served, Requests.upgrade(s"/chat?access_token=$AnaToken"))
        _ <- fromQuery.handshake
        // The handshake response comes before the connected handler runs, so each step waits for it.
        _ <- eventually(probe.connected)(_.length == 1)
        both <- open(
          served,
          Requests.upgrade(s"/chat?access_token=$AnaToken", Requests.bearer(BobToken))
        )
        _ <- both.handshake
        _ <- eventually(probe.connected)(_.length == 2)
        basic <- open(served, Requests.upgrade("/chat", "authorization" -> "Basic abc"))
        _ <- basic.handshake
        seen <- calls.get
        users <- eventually(probe.connected)(_.length == 3)
      yield
        assert(seen == Vector(Some(AnaToken), Some(BobToken), None))
        assert(users.map(_._2) == Vector(Some(ana), Some(bob), None))
    }

  "R131 a token text that is no valid token value is 401, and the authenticator is not called" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(authenticator(calls))))
        negotiated <- status(served, Requests.post(s"$Negotiate1&access_token=a%01b"))
        upgraded <- status(served, Requests.upgrade("/chat?access_token=a%01b"))
        seen <- calls.get
        pending <- served.endpoint.pendingNegotiations
      yield
        assert(negotiated == 401 && upgraded == 401)
        assert(seen.isEmpty)
        assert(pending == 0)
    }

  // ---- R132 -----------------------------------------------------------------------------------

  "R132 a refused token is 401 at negotiate and at a WebSocket upgrade, with no connection" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(authenticator(calls))))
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

  "R132 a negotiated connection keeps the identity of its negotiate request, and the authenticator runs once" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(authenticator(calls))))
        connection <- negotiate(served, Negotiate1, Requests.bearer(AnaToken))
        // The WebSocket request has the connection token and no access token.
        peer <- open(served, Requests.upgrade(s"/chat?id=${connection.transportId}"))
        _ <- peer.handshake
        _ <- peer.invoke("1", "whoAmI")
        answer <- peer.message
        seen <- calls.get
        users <- probe.connected
      yield
        assert(answer == completion("1", Outcome.Result(HubValue.Str("ana"))))
        assert(seen == Vector(Some(AnaToken)))
        assert(users == Vector(connection.connectionId -> Some(ana)))
    }

  "R132 a server with no authenticator gives each connection no user ID" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        peer <- connect(served, Requests.bearer(AnaToken))
        _ <- peer.invoke("1", "whoAmI")
        answer <- peer.message
        users <- probe.connected
      yield
        assert(answer == completion("1", Outcome.Result(HubValue.Str("anonymous"))))
        assert(users.map(_._2) == Vector(None))
    }

  "R132 an authenticator that fails is 500 with no detail, and its reason reaches the program with the token replaced" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        events <- AtomicRef.init(Vector.empty[ServerEvent])
        served <- serve(
          probe,
          _.copy(
            authenticate = Some(authenticator(calls)),
            onEvent = event => events.updateAndGet(_ :+ event).unit
          )
        )
        answer <- respond(served, Requests.post(Negotiate1, Requests.bearer(BrokenToken)))
        pending <- served.endpoint.pendingNegotiations
        seen <- events.get
      yield
        val reasons = seen.collect { case ServerEvent.Refused(_, 500, reason) => reason }
        assert(answer.status == 500 && answer.body.isEmpty)
        assert(pending == 0)
        assert(
          reasons == Vector(
            s"The authenticator failed: The directory is down for ${Redaction.Mask}"
          )
        )
        assert(!seen.exists(_.toString.contains(BrokenToken)))
    }

  // ---- R133 -----------------------------------------------------------------------------------

  "R133 a message for a user reaches each connection of that user and no other connection" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(authenticator(calls))))
        first <- connect(served, Requests.bearer(AnaToken))
        second <- connect(served, Requests.bearer(AnaToken))
        other <- connect(served, Requests.bearer(BobToken))
        _ <- other.invoke("1", "whisper", HubValue.Str("ana"), HubValue.Str("hello"))
        done <- other.message
        toFirst <- first.message
        toSecond <- second.message
        // The next message of the sender is the answer to its next call, so it got no copy.
        _ <- other.invoke("2", "add", HubValue.Int64(1), HubValue.Int64(1))
        next <- other.message
      yield
        val expected = HubMessage.Invocation(
          None,
          must(MethodName.parse("receiveMessage")),
          Vector(HubValue.Str("bob"), HubValue.Str("hello"))
        )
        assert(done == completion("1", Outcome.NoResult))
        assert(toFirst == expected && toSecond == expected)
        assert(next == completion("2", Outcome.Result(HubValue.Int64(2))))
    }

  "R133 an empty user ID is a typed error that names the empty text" in {
    UserId.parse("") match
      case Result.Failure(error) =>
        assert(error.kind == IdentifierKind.UserId)
        assert(error.rule == IdentifierRule.Empty)
        assert(error.text == "")
      case other => fail(s"Expected a typed error, got $other")
  }

  // ---- R134 -----------------------------------------------------------------------------------

  "R134 a hub policy that needs a user ID refuses an anonymous negotiate and upgrade with 403" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(
          probe,
          _.copy(authenticate = Some(authenticator(calls)), authorize = _.userId.isDefined)
        )
        negotiated <- respond(served, Requests.post(Negotiate1))
        upgraded <- respond(served, Requests.upgrade("/chat"))
        pending <- served.endpoint.pendingNegotiations
        users <- probe.connected
        // A request with a user still connects.
        peer <- connect(served, Requests.bearer(AnaToken))
        _ <- peer.invoke("1", "whoAmI")
        answer <- peer.message
      yield
        assert(negotiated.status == 403 && negotiated.body.isEmpty)
        assert(upgraded.status == 403 && upgraded.body.isEmpty)
        assert(pending == 0 && users.isEmpty)
        assert(answer == completion("1", Outcome.Result(HubValue.Str("ana"))))
    }

  "R134 a hub policy that throws is 500 with no detail, no upgrade, and no connection" in
    Scope.run {
      for
        probe <- ChatProbe.init
        events <- AtomicRef.init(Vector.empty[ServerEvent])
        served <- serve(
          probe,
          _.copy(
            authorize = _ => throw new IllegalStateException("The policy store is down."),
            onEvent = event => events.updateAndGet(_ :+ event).unit
          )
        )
        negotiated <- respond(served, Requests.post(Negotiate1))
        upgraded <- respond(served, Requests.upgrade("/chat"))
        pending <- served.endpoint.pendingNegotiations
        users <- probe.connected
        seen <- events.get
      yield
        val reasons = seen.collect { case ServerEvent.Refused(_, 500, reason) => reason }
        assert(negotiated.status == 500 && negotiated.body.isEmpty)
        assert(upgraded.status == 500 && upgraded.body.isEmpty)
        assert(pending == 0 && users.isEmpty)
        assert(reasons == Vector.fill(2)("The hub policy failed: The policy store is down."))
    }

  "R134 a method policy refuses a caller without the claim, and the connection stays open" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(authenticator(calls))))
        user <- connect(served, Requests.bearer(AnaToken))
        admin <- connect(served, Requests.bearer(AdminToken))
        _ <- user.invoke("1", "adminOnly")
        refused <- user.message
        _ <- user.invoke("2", "add", HubValue.Int64(2), HubValue.Int64(2))
        after <- user.message
        _ <- admin.invoke("1", "adminOnly")
        allowed <- admin.message
      yield
        assert(
          refused == completion(
            "1",
            Outcome.Error("Failed to invoke 'adminOnly' because the call is not authorized")
          )
        )
        assert(after == completion("2", Outcome.Result(HubValue.Int64(4))))
        assert(allowed == completion("1", Outcome.Result(HubValue.Str("ok"))))
    }

  // ---- R135 -----------------------------------------------------------------------------------

  "R135 an event shows a request target with each id and access_token value replaced" in
    Scope.run {
      for
        probe <- ChatProbe.init
        events <- AtomicRef.init(Vector.empty[ServerEvent])
        served <- serve(probe, _.copy(onEvent = event => events.updateAndGet(_ :+ event).unit))
        _ <- status(served, Requests.upgrade("/chat?id=t1&access_token=abc&room=7"))
        _ <- status(served, Requests.upgrade("/chat?%69d=t1&Access_Token=abc&id=t2"))
        seen <- events.get
      yield
        val mask = Redaction.Mask
        assert(
          seen.headOption == Some(
            ServerEvent.Responded(HttpMethod.Get, s"/chat?id=$mask&access_token=$mask&room=7", 404)
          )
        )
        assert(seen.length == 2)
        assert(seen.lastOption.exists { event =>
          val shown = event.toString
          !shown.contains("t1") && !shown.contains("abc") && !shown.contains("t2")
        })
    }

  "R135 a refusal whose reason holds the token reaches the program with the token replaced" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        events <- AtomicRef.init(Vector.empty[ServerEvent])
        served <- serve(
          probe,
          _.copy(
            authenticate = Some(authenticator(calls)),
            onEvent = event => events.updateAndGet(_ :+ event).unit
          )
        )
        byHeader <- status(served, Requests.post(Negotiate1, Requests.bearer(UnknownToken)))
        byQuery <- status(served, Requests.upgrade(s"/chat?access_token=$UnknownToken"))
        seen <- events.get
      yield
        val reasons = seen.collect { case ServerEvent.Refused(_, 401, reason) => reason }
        assert(byHeader == 401 && byQuery == 401)
        assert(reasons == Vector.fill(2)(s"The token ${Redaction.Mask} is unknown."))
        assert(!seen.exists(_.toString.contains(UnknownToken)))
    }

  "R135 a text that a client sends after the handshake reaches the hub with each token of its request replaced" in
    Scope.run {
      val mask = Redaction.Mask

      /** Negotiate as ana and open the WebSocket with the connection token and the access token. */
      def opened(served: Served): (RawPeer, String) < (Scope & Async) =
        for
          connection <- negotiate(served, Negotiate1, Requests.bearer(AnaToken))
          id = connection.transportId
          peer <- open(served, Requests.upgrade(s"/chat?id=$id&access_token=$AnaToken"))
          _ <- peer.handshake
        yield (peer, id)
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(authenticator(calls))))
        first <- opened(served)
        (closing, closingId) = first
        // The error of a client result reaches the handler, which gives it back in its own error.
        _ <- closing.invoke("1", "ask", HubValue.Str("sure?"))
        asked <- closing.message
        askedId = asked match
          case HubMessage.Invocation(Some(id), _, _, _, _) => id
          case other => fail(s"The hub did not ask the client: $other")
        _ <- closing.send(
          HubMessage.Completion(askedId, Outcome.Error(s"no: $closingId and $AnaToken"))
        )
        answer <- closing.message
        _ <- closing.send(
          HubMessage.Close(Some(s"I was $closingId with $AnaToken"), allowReconnect = false)
        )
        _ <- eventually(probe.disconnected)(_.length == 1)
        second <- opened(served)
        (breaking, breakingId) = second
        _ <- breaking.sendText(Framing.frame(s"""{"type":6,"$breakingId/$AnaToken":1}"""))
        gone <- eventually(probe.disconnected)(_.length == 2)
      yield
        assert(
          answer == completion(
            "1",
            Outcome.Error(s"confirm failed: ClientFailed(no: $mask and $mask)")
          )
        )
        assert(
          gone.map(_._2) == Vector(
            DisconnectCause.ClientClosed(Some(s"I was $mask with $mask")),
            DisconnectCause.ProtocolViolation(s"Unknown field '$mask/$mask'")
          )
        )
      end for
    }
end SignalRAuthContract
