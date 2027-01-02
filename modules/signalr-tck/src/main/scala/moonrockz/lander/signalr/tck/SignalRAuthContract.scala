package moonrockz.lander.signalr.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.*
// `kyo-http` brings its own `kyo.HttpMethod` on the JVM, so the hub value is imported by name.
import moonrockz.lander.signalr.HttpMethod
import moonrockz.lander.signalr.server.*
import moonrockz.lander.signalr.testkit.{Messages, Names, Users}
import moonrockz.lander.testkit.Waits.eventually

/** Black-box contract for authentication at the hub endpoint (`R131–R135`): where the access token
  * comes from, what the authenticator decides, user addressing, hub and method policies, and the
  * rule that no token reaches an event. It runs over `MemoryNetwork` on JVM, Scala.js, and Scala
  * Native.
  */
abstract class SignalRAuthContract extends Test[Async]:
  import RawPeer.{connect, negotiate, open, respond, status}

  private val Negotiate1 = "/chat/negotiate?negotiateVersion=1"

  private def serve(
      probe: ChatProbe,
      configure: ServerOptions => ServerOptions = identity
  ): Served < (Scope & Async) =
    MemoryNetwork.serve(
      ChatSample.hub(probe),
      configure(ServerOptions(ChatSample.endpoint)),
      Entropies.counted
    )

  // ---- R131 -----------------------------------------------------------------------------------

  "R131 the token comes from the bearer header first and from the access_token query value second" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(SampleTokens.authenticator(calls))))
        fromQuery <- open(served, Requests.upgrade(s"/chat?access_token=${SampleTokens.Ana}"))
        _ <- fromQuery.handshake
        // The handshake response comes before the connected handler runs, so each step waits for it.
        _ <- eventually(probe.connected)(_.length == 1)
        both <- open(
          served,
          Requests.upgrade(
            s"/chat?access_token=${SampleTokens.Ana}",
            Requests.bearer(SampleTokens.Bob)
          )
        )
        _ <- both.handshake
        _ <- eventually(probe.connected)(_.length == 2)
        basic <- open(served, Requests.upgrade("/chat", "authorization" -> "Basic abc"))
        _ <- basic.handshake
        seen <- calls.get
        users <- eventually(probe.connected)(_.length == 3)
      yield
        assert(seen == Vector(Some(SampleTokens.Ana), Some(SampleTokens.Bob), None))
        assert(users.map(_._2) == Vector(Some(Users.ana), Some(Users.bob), None))
    }

  "R131 a token text that is no valid token value is 401, and the authenticator is not called" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(SampleTokens.authenticator(calls))))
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
        served <- serve(probe, _.copy(authenticate = Some(SampleTokens.authenticator(calls))))
        negotiated <- respond(
          served,
          Requests.post(Negotiate1, Requests.bearer(SampleTokens.Unknown))
        )
        upgraded <- respond(
          served,
          Requests.upgrade("/chat", Requests.bearer(SampleTokens.Unknown))
        )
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
        served <- serve(probe, _.copy(authenticate = Some(SampleTokens.authenticator(calls))))
        connection <- negotiate(served, Negotiate1, Requests.bearer(SampleTokens.Ana))
        // The WebSocket request has the connection token and no access token.
        peer <- open(served, Requests.upgrade(s"/chat?id=${connection.transportId}"))
        _ <- peer.handshake
        _ <- peer.invoke("1", "whoAmI")
        answer <- peer.message
        seen <- calls.get
        users <- probe.connected
      yield
        assert(answer == Messages.result(Names.invocation("1"), HubValue.Str("ana")))
        assert(seen == Vector(Some(SampleTokens.Ana)))
        assert(users == Vector(connection.connectionId -> Some(Users.ana)))
    }

  "R132 a server with no authenticator gives each connection no user ID" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        peer <- connect(served, Requests.bearer(SampleTokens.Ana))
        _ <- peer.invoke("1", "whoAmI")
        answer <- peer.message
        users <- probe.connected
      yield
        assert(answer == Messages.result(Names.invocation("1"), HubValue.Str("anonymous")))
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
            authenticate = Some(SampleTokens.authenticator(calls)),
            onEvent = event => events.updateAndGet(_ :+ event).unit
          )
        )
        answer <- respond(served, Requests.post(Negotiate1, Requests.bearer(SampleTokens.Broken)))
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
        assert(!seen.exists(_.toString.contains(SampleTokens.Broken)))
    }

  // ---- R133 -----------------------------------------------------------------------------------

  "R133 a message for a user reaches each connection of that user and no other connection" in
    Scope.run {
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(SampleTokens.authenticator(calls))))
        first <- connect(served, Requests.bearer(SampleTokens.Ana))
        second <- connect(served, Requests.bearer(SampleTokens.Ana))
        other <- connect(served, Requests.bearer(SampleTokens.Bob))
        // A client can read the answer to its handshake before the hub adds its connection.
        _ <- eventually(probe.connected)(_.length == 3)
        _ <- other.invoke("1", "whisper", HubValue.Str("ana"), HubValue.Str("hello"))
        done <- other.message
        toFirst <- first.message
        toSecond <- second.message
        // The next message of the sender is the answer to its next call, so it got no copy.
        _ <- other.invoke("2", "add", HubValue.Int64(1), HubValue.Int64(1))
        next <- other.message
      yield
        val expected =
          Messages.post(Names.method("receiveMessage"), HubValue.Str("bob"), HubValue.Str("hello"))
        assert(done == Messages.done(Names.invocation("1")))
        assert(toFirst == expected && toSecond == expected)
        assert(next == Messages.result(Names.invocation("2"), HubValue.Int64(2)))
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
          _.copy(
            authenticate = Some(SampleTokens.authenticator(calls)),
            authorize = _.userId.isDefined
          )
        )
        negotiated <- respond(served, Requests.post(Negotiate1))
        upgraded <- respond(served, Requests.upgrade("/chat"))
        pending <- served.endpoint.pendingNegotiations
        users <- probe.connected
        // A request with a user still connects.
        peer <- connect(served, Requests.bearer(SampleTokens.Ana))
        _ <- peer.invoke("1", "whoAmI")
        answer <- peer.message
      yield
        assert(negotiated.status == 403 && negotiated.body.isEmpty)
        assert(upgraded.status == 403 && upgraded.body.isEmpty)
        assert(pending == 0 && users.isEmpty)
        assert(answer == Messages.result(Names.invocation("1"), HubValue.Str("ana")))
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
        served <- serve(probe, _.copy(authenticate = Some(SampleTokens.authenticator(calls))))
        user <- connect(served, Requests.bearer(SampleTokens.Ana))
        admin <- connect(served, Requests.bearer(SampleTokens.Admin))
        _ <- user.invoke("1", "adminOnly")
        refused <- user.message
        _ <- user.invoke("2", "add", HubValue.Int64(2), HubValue.Int64(2))
        after <- user.message
        _ <- admin.invoke("1", "adminOnly")
        allowed <- admin.message
      yield
        assert(
          refused == Messages.failed(
            Names.invocation("1"),
            "Failed to invoke 'adminOnly' because the call is not authorized"
          )
        )
        assert(after == Messages.result(Names.invocation("2"), HubValue.Int64(4)))
        assert(allowed == Messages.result(Names.invocation("1"), HubValue.Str("ok")))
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
            authenticate = Some(SampleTokens.authenticator(calls)),
            onEvent = event => events.updateAndGet(_ :+ event).unit
          )
        )
        byHeader <- status(served, Requests.post(Negotiate1, Requests.bearer(SampleTokens.Unknown)))
        byQuery <- status(served, Requests.upgrade(s"/chat?access_token=${SampleTokens.Unknown}"))
        seen <- events.get
      yield
        val reasons = seen.collect { case ServerEvent.Refused(_, 401, reason) => reason }
        assert(byHeader == 401 && byQuery == 401)
        assert(reasons == Vector.fill(2)(s"The token ${Redaction.Mask} is unknown."))
        assert(!seen.exists(_.toString.contains(SampleTokens.Unknown)))
    }

  "R135 a text that a client sends after the handshake reaches the hub with each token of its request replaced" in
    Scope.run {
      val mask = Redaction.Mask

      /** Negotiate as ana and open the WebSocket with the connection token and the access token. */
      def opened(served: Served): (RawPeer, String) < (Scope & Async) =
        for
          connection <- negotiate(served, Negotiate1, Requests.bearer(SampleTokens.Ana))
          id = connection.transportId
          peer <- open(served, Requests.upgrade(s"/chat?id=$id&access_token=${SampleTokens.Ana}"))
          _ <- peer.handshake
        yield (peer, id)
      for
        probe <- ChatProbe.init
        calls <- AtomicRef.init(Vector.empty[Option[String]])
        served <- serve(probe, _.copy(authenticate = Some(SampleTokens.authenticator(calls))))
        first <- opened(served)
        (closing, closingId) = first
        // The error of a client result reaches the handler, which gives it back in its own error.
        _ <- closing.invoke("1", "ask", HubValue.Str("sure?"))
        asked <- closing.message
        askedId = asked match
          case HubMessage.Invocation(Some(id), _, _, _, _) => id
          case other => fail(s"The hub did not ask the client: $other")
        _ <- closing.send(
          Messages.failed(askedId, s"no: $closingId and ${SampleTokens.Ana}")
        )
        answer <- closing.message
        _ <- closing.send(
          HubMessage.Close(
            Some(s"I was $closingId with ${SampleTokens.Ana}"),
            allowReconnect = false
          )
        )
        _ <- eventually(probe.disconnected)(_.length == 1)
        second <- opened(served)
        (breaking, breakingId) = second
        _ <- breaking.sendText(Framing.frame(s"""{"type":6,"$breakingId/${SampleTokens.Ana}":1}"""))
        gone <- eventually(probe.disconnected)(_.length == 2)
      yield
        assert(
          answer == Messages.failed(
            Names.invocation("1"),
            s"confirm failed: ClientFailed(no: $mask and $mask)"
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
