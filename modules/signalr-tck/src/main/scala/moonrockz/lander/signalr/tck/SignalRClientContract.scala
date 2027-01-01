package moonrockz.lander.signalr.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.client.*
import moonrockz.lander.signalr.server.*
import moonrockz.lander.signalr.testkit.{Limits, Messages, Names, Tokens}
import moonrockz.lander.signalr.testkit.Names.invocation
import moonrockz.lander.testkit.Assertions
import moonrockz.lander.testkit.Waits.{eventually, settle}

/** Black-box contract for the typed hub client (`R136–R143`, and the client part of `R135`).
  *
  * A case that needs a real hub serves the sample chat hub over `MemoryNetwork`. A case that needs
  * the exact requests or hub messages of the client uses a `ScriptedTransport` and plays the server
  * by hand. Each time limit is checked on a virtual clock, one millisecond before the limit and at
  * it. The contract runs on JVM, Scala.js, and Scala Native.
  */
abstract class SignalRClientContract extends Test[Async] with Assertions:

  private type NegotiateStep =
    (Int, Sent.Negotiate) => Either[TransportFailure, NegotiateHttpResponse]
  private type OpenStep = (Int, Sent.Open) => Either[TransportFailure, MemoryLink]

  private val ChatUrl: HubUrl = Names.url("http://127.0.0.1:5000/chat")
  private val NegotiateUrl = "http://127.0.0.1:5000/chat/negotiate?negotiateVersion=1"
  private val HandshakeText = """{"protocol":"json","version":1}"""
  private val TimedOut = "the step timed out."

  /** Secrets of the cases that look for a secret in a failure. */
  private val SecretToken = "access-token-0123456789"
  private val SecretConnectionToken = "connection-token-0123456789"

  private val firstConnection: NegotiateStep = (_, _) => ScriptedTransport.connection("c1", "t1")
  private val noWebSocket: OpenStep =
    (_, _) => Left(TransportFailure.Unreachable("The test opens no WebSocket."))

  /** A token function that gives `<prefix>-<n>` for its call number `n`, from 1. */
  private def counted(
      calls: AtomicRef[Int],
      prefix: String
  ): Option[() => Option[AccessToken] < Async] =
    Some(() => calls.updateAndGet(_ + 1).map(n => Option(Tokens.access(s"$prefix-$n"))))

  private def started[A](
      work: A < (Scope & Async & Abort[ClientError])
  )(using AssertScope): A < (Scope & Async) =
    Abort.run[ClientError](work).map(succeeded[ClientError, A])

  private def call[A](work: A < (Async & Abort[ClientError]))(using AssertScope): A < Async =
    Abort.run[ClientError](work).map(succeeded[ClientError, A])

  /** The invocation ID that the client gave a call. */
  private def idOf(message: HubMessage)(using AssertScope): InvocationId =
    message match
      case HubMessage.Invocation(Some(id), _, _, _, _) => id
      case HubMessage.StreamInvocation(id, _, _, _, _) => id
      case other => fail(s"The message holds no invocation ID: $other")

  // ---- a real hub -----------------------------------------------------------------------------

  private def serve(probe: ChatProbe): Served < (Scope & Async) =
    MemoryNetwork.serve(
      ChatSample.hub(probe),
      ServerOptions(ChatSample.endpoint),
      Entropies.counted
    )

  private def connectTo(
      served: Served,
      handlers: ClientHandlers = ClientHandlers.empty,
      options: ClientOptions = ClientOptions()
  )(using AssertScope): HubConnection < (Scope & Async) =
    started(HubConnection.connect(served.url, handlers, options)(using served.transport))

  // ---- a server that the test plays -----------------------------------------------------------

  /** A started client, and the server side of its WebSocket for the test to play. */
  final private class Scripted(
      val connection: HubConnection,
      val server: RawPeer,
      val transport: ScriptedTransport,
      val link: MemoryLink
  )

  /** Start a client over a scripted transport. The handshake response waits in the link before the
    * start, so the start needs no second fiber.
    */
  private def scripted(
      handlers: ClientHandlers = ClientHandlers.empty,
      options: ClientOptions = ClientOptions(),
      url: HubUrl = ChatUrl,
      negotiate: NegotiateStep = firstConnection,
      headerAuthorization: Boolean = true
  )(using AssertScope): Scripted < (Scope & Async) =
    for
      link <- MemoryLink.init()
      transport <- ScriptedTransport.init((_, _) => Right(link), negotiate, headerAuthorization)
      server <- RawPeer.over(link.serverSide)
      _ <- server.sendText(HandshakeResponse.Accepted.toFrame.text)
      connection <- started(HubConnection.connect(url, handlers, options)(using transport))
      request <- server.nextText
    yield request match
      case Right(HandshakeText) => new Scripted(connection, server, transport, link)
      case other => fail(s"The client sent no JSON handshake request: $other")

  /** The failure of a start that must fail. The connection of a start that succeeds is stopped. */
  private def startFailure(
      url: HubUrl,
      options: ClientOptions,
      transport: ClientTransport
  )(using AssertScope): ClientError < Async =
    Scope
      .run(
        Abort.run[ClientError](
          HubConnection.connect(url, ClientHandlers.empty, options)(using transport)
        )
      )
      .map(failed[ClientError, HubConnection])

  /** Start a connection that must fail. Gives the failure and the requests of the transport. */
  private def failedStart(
      negotiate: NegotiateStep = firstConnection,
      open: OpenStep = noWebSocket,
      options: ClientOptions = ClientOptions()
  )(using AssertScope): (ClientError, Vector[Sent]) < Async =
    for
      transport <- ScriptedTransport.init(open, negotiate)
      error <- startFailure(ChatUrl, options, transport)
      sent <- transport.sent
    yield (error, sent)

  /** A link whose server already refused the handshake with `text`. */
  private def refusing(text: String): MemoryLink < Async =
    MemoryLink.init().map { link =>
      link.serverSide.send(HandshakeResponse.Refused(text).toFrame.text).andThen(link)
    }

  /** A call of the client that the test, as the server, has read and can answer. */
  final private class OpenCall[A](
      val id: InvocationId,
      val request: HubMessage,
      server: RawPeer,
      caller: Fiber[Result[ClientError, A], Any]
  ):
    def sendItems(items: Int*): Unit < Async =
      Kyo.foreachDiscard(items)(item => server.send(Messages.item(id, HubValue.Int64(item))))

    def complete(outcome: Outcome): Unit < Async =
      server.send(HubMessage.Completion(id, outcome)).unit

    /** Cancel the task of the program that waits for this call. */
    def cancelCaller: Unit < Async = caller.interrupt.unit

    def result: Result[ClientError, A] < Async = caller.get
  end OpenCall

  /** Start a call on a fiber of its own, and read its request. */
  private def opened[A](client: Scripted)(
      call: HubConnection => A < (Async & Abort[ClientError])
  )(using AssertScope): OpenCall[A] < (Scope & Async) =
    for
      caller <- Fiber.init(Abort.run[ClientError](call(client.connection)))
      request <- client.server.message
    yield new OpenCall(idOf(request), request, client.server, caller)

  /** Invoke `add(1, 2)` and answer it by hand: proof that the connection still works. */
  private def answered(client: Scripted)(using AssertScope): Int < (Scope & Async) =
    for
      sum <- opened(client)(_.invoke(ChatSample.add, (1, 2)))
      _ <- sum.complete(Outcome.Result(HubValue.Int64(3)))
      result <- sum.result
    yield succeeded[ClientError, Int](result)

  /** Stop the client. Gives the messages that it wrote and the test did not read, without its Close
    * message.
    */
  private def unread(client: Scripted): Vector[HubMessage] < Async =
    client.connection.stop.andThen(client.server.drain).map { (messages, _) =>
      messages.filterNot(_ == Messages.close)
    }

  /** A transport whose requests never get an answer. */
  private def silentTransport: ClientTransport < Sync =
    for
      noResponse <- Fiber.Promise.init[NegotiateHttpResponse, Any]
      noSocket <- Fiber.Promise.init[ClientSocket, Any]
    yield new ClientTransport:
      val headerAuthorization: Boolean = true
      def negotiate(
          url: HubUrl,
          bearer: Option[AccessToken]
      ): NegotiateHttpResponse < (Async & Abort[TransportFailure]) = noResponse.get
      def open(
          url: HubUrl,
          bearer: Option[AccessToken]
      ): ClientSocket < (Scope & Async & Abort[TransportFailure]) = noSocket.get

  /** JSON text with `levels` of nesting: one object and nested arrays. */
  private def deepJson(levels: Int): String =
    val arrays = levels - 1
    s"""{"deep":${"[" * arrays}${"]" * arrays}}"""

  /** A Completion for `id` whose result makes the message `levels` deep. */
  private def deepCompletion(id: InvocationId, levels: Int): String =
    val arrays = levels - 1
    Framing.frame(
      s"""{"type":3,"invocationId":"${id.value}","result":${"[" * arrays}${"]" * arrays}}"""
    )

  private val NoteStart = """{"type":1,"target":"note","arguments":[""""
  private val NoteEnd = """"]}"""

  /** An invocation of the client method `note` whose text without the record separator is `bytes`
    * UTF-8 bytes long.
    */
  private def note(bytes: Int): String =
    Framing.frame(NoteStart + "a" * (bytes - NoteStart.length - NoteEnd.length) + NoteEnd)

  private def violation(info: CloseInfo)(using AssertScope): String =
    info.cause match
      case CloseCause.ProtocolViolation(detail) => detail
      case other => fail(s"The connection did not end with a protocol violation: $other")

  // ---- R136 -----------------------------------------------------------------------------------

  "R136 a start negotiates, opens the WebSocket with the connection token, and completes the handshake" in
    Scope.run {
      for
        client <- scripted()
        sent <- client.transport.sent
      yield
        assert(
          sent == Vector(
            Sent.Negotiate(NegotiateUrl, None),
            Sent.Open("ws://127.0.0.1:5000/chat?id=t1", None)
          )
        )
        assert(client.connection.connectionId.map(_.value) == Some("c1"))
    }

  "R136 a start that skips negotiation sends no negotiate request and opens the wss URL at once" in
    Scope.run {
      for
        client <- scripted(
          options = ClientOptions(skipNegotiation = true),
          url = Names.url("https://example.test/chat")
        )
        sent <- client.transport.sent
      yield
        assert(sent == Vector(Sent.Open("wss://example.test/chat", None)))
        assert(client.connection.connectionId.isEmpty)
    }

  "R136 a refused negotiate fails the start with a negotiate failure that holds the server text" in {
    for
      refused <- failedStart(negotiate =
        (_, _) => ScriptedTransport.ok("""{"error":"not allowed"}""")
      )
      unavailable <- failedStart(negotiate = (_, _) => Right(new NegotiateHttpResponse(503, "")))
    yield
      refused._1 match
        case ClientError.NegotiateFailed(detail) => assert(detail.contains("not allowed"))
        case other => fail(s"The failure names another step: $other")
      assert(refused._2 == Vector(Sent.Negotiate(NegotiateUrl, None)))
      unavailable._1 match
        case ClientError.NegotiateFailed(detail) => assert(detail.contains("503"))
        case other => fail(s"The failure names another step: $other")
  }

  "R136 a refused WebSocket upgrade fails the start with a WebSocket failure that holds the status 401" in {
    for failed <- failedStart(open = (_, _) => Left(TransportFailure.Rejected(Some(401))))
    yield
      failed._1 match
        case ClientError.WebSocketFailed(status, _) => assert(status == Some(401))
        case other => fail(s"The failure names another step: $other")
      assert(failed._2.length == 2)
  }

  "R136 a handshake error fails the start with a handshake failure that holds the server text" in {
    for
      link <- refusing("The protocol 'json' is not offered here.")
      failed <- failedStart(open = (_, _) => Right(link))
      ended <- link.isEnded
    yield
      failed._1 match
        case ClientError.HandshakeFailed(detail) =>
          assert(detail.contains("The protocol 'json' is not offered here."))
        case other => fail(s"The failure names another step: $other")
      assert(ended)
  }

  "R136 a server that sends no handshake response fails the start at 15 seconds, not one millisecond before" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          link <- MemoryLink.init()
          transport <- ScriptedTransport.init((_, _) => Right(link))
          server <- RawPeer.over(link.serverSide)
          start <- Fiber.init(startFailure(ChatUrl, ClientOptions(), transport))
          request <- server.nextText
          _ <- control.awaitPendingSleepers(1)
          _ <- settle()
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- settle()
          early <- start.poll
          _ <- control.advance(1.millis, Duration.Zero)
          error <- start.get
          rest <- server.texts
        yield
          assert(request == Right(HandshakeText))
          assert(early.isEmpty)
          error match
            case ClientError.HandshakeFailed(detail) => assert(detail.endsWith(TimedOut))
            case other => fail(s"The failure names another step: $other")
          // The client ended the WebSocket.
          assert(rest._2 == Some(1000))
      }
    }

  "R136 a transport that gives no answer fails the negotiate step and the WebSocket step at 15 seconds" in
    Clock.withTimeControl { control =>
      Scope.run {
        def timed(options: ClientOptions): (Boolean, ClientError) < (Scope & Async) =
          for
            transport <- silentTransport
            start <- Fiber.init(startFailure(ChatUrl, options, transport))
            _ <- control.awaitPendingSleepers(1)
            _ <- settle()
            _ <- control.advance(14999.millis, Duration.Zero)
            _ <- settle()
            early <- start.poll
            _ <- control.advance(1.millis, Duration.Zero)
            error <- start.get
          yield (early.isEmpty, error)
        for
          negotiate <- timed(ClientOptions())
          socket <- timed(ClientOptions(skipNegotiation = true))
        yield
          assert(negotiate._1 && socket._1)
          negotiate._2 match
            case ClientError.NegotiateFailed(detail) => assert(detail.endsWith(TimedOut))
            case other => fail(s"The failure names another step: $other")
          socket._2 match
            case ClientError.WebSocketFailed(status, detail) =>
              assert(status.isEmpty && detail.endsWith(TimedOut))
            case other => fail(s"The failure names another step: $other")
      }
    }

  "R136 a hub URL with another scheme, a fragment, or user information gives a typed error" in {
    assert(
      HubUrl.parse("ftp://example.test/chat") == Result.fail(HubUrlError.UnsupportedScheme("ftp"))
    )
    assert(HubUrl.parse("http://example.test/chat#top") == Result.fail(HubUrlError.HasFragment))
    assert(HubUrl.parse("http://ana@example.test/chat") == Result.fail(HubUrlError.HasUserInfo))
    assert(HubUrlError.UnsupportedScheme("ftp").message.contains("ftp"))
    assert(HubUrlError.HasFragment.message.contains("fragment"))
    assert(HubUrlError.HasUserInfo.message.contains("user information"))
  }

  // ---- R137 -----------------------------------------------------------------------------------

  "R137 a redirect makes the client negotiate at the new URL with the new token and connect there" in
    Scope.run {
      for
        client <- scripted(negotiate =
          (index, _) =>
            if index == 0 then
              ScriptedTransport.redirect("https://hub.example.test/live", SecretToken)
            else ScriptedTransport.connection("c2", "t2")
        )
        sent <- client.transport.sent
      yield
        assert(
          sent == Vector(
            Sent.Negotiate(NegotiateUrl, None),
            Sent.Negotiate(
              "https://hub.example.test/live/negotiate?negotiateVersion=1",
              Some(SecretToken)
            ),
            Sent.Open("wss://hub.example.test/live?id=t2", Some(SecretToken))
          )
        )
        assert(client.connection.connectionId.map(_.value) == Some("c2"))
    }

  "R137 a redirect loop is followed 100 times and fails the start at the next redirect" in {
    for failed <- failedStart(negotiate =
        (index, _) => ScriptedTransport.redirect(s"http://hop${index + 1}.test/chat", SecretToken)
      )
    yield
      assert(HubConnection.MaxRedirects == 100)
      assert(failed._1 == ClientError.TooManyRedirects(100))
      assert(failed._2.length == 101)
      assert(failed._2.forall(_.isInstanceOf[Sent.Negotiate]))
      assert(failed._2.lastOption.exists {
        case Sent.Negotiate(url, _) => url == "http://hop100.test/chat/negotiate?negotiateVersion=1"
        case _ => false
      })
  }

  // ---- R138 -----------------------------------------------------------------------------------

  "R138 a Completion with an error fails the call with a hub error that holds the server text" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- connectTo(served)
        refused <- Abort.run[ClientError](connection.invoke(ChatSample.refuse, "denied"))
        sum <- call(connection.invoke(ChatSample.add, (1, 2)))
      yield
        assert(failed(refused) == ClientError.HubError("denied"))
        assert(sum == 3)
    }

  "R138 a send writes an Invocation with no invocation ID, and the hub runs the method" in
    Scope.run {
      for
        client <- scripted()
        _ <- call(client.connection.send(ChatSample.log, "hi"))
        written <- client.server.message
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- connectTo(served)
        _ <- call(connection.send(ChatSample.log, "hi"))
        logged <- eventually(probe.logged)(_.nonEmpty)
      yield
        assert(written == Messages.post(ChatSample.log.name, HubValue.Str("hi")))
        assert(logged == Vector("hi"))
    }

  "R138 a stream gives its items in order and then ends" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- connectTo(served)
        items <- call(connection.stream(ChatSample.countTo, 3).run)
        none <- call(connection.stream(ChatSample.countTo, 0).run)
      yield
        assert(items == Chunk(1, 2, 3))
        assert(none.isEmpty)
    }

  "R153 an invocation with an upload stream sends each item and gets the result of the hub" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- connectTo(served)
        sum <- call(connection.invoke(ChatSample.total, 5, Stream.init(1 to 200)))
        none <- call(connection.invoke(ChatSample.total, 7, Stream.init(Seq.empty[Int])))
        after <- call(connection.invoke(ChatSample.add, (1, 2)))
      yield
        assert(sum == 20105)
        assert(none == 7)
        assert(after == 3)
    }

  "R153 an invocation that the hub ends first stops the producer, and the connection stays open" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- connectTo(served)
        taken <- AtomicInt.init(0)
        opened <- Fiber.Promise.init[Unit, Any]
        answered <- Fiber.Promise.init[Unit, Any]
        released <- Fiber.Promise.init[Int, Any]
        take = (item: Int) => taken.incrementAndGet.andThen(Emit.value(Chunk(item)))
        // The source has one item before the answer and no end of items after it, so only the client
        // can end it. A client that does not stop it never releases it.
        endless = Stream[Int, Async] {
          Sync.ensure(taken.get.map(count => released.completeDiscard(Result.succeed(count)))) {
            opened.completeUnitDiscard
              .andThen(take(1))
              .andThen(answered.uninterruptible.map(_.get))
              .andThen(Loop(2)(next => take(next).andThen(Loop.continue(next + 1))))
          }
        }
        calling <- Fiber.init(
          Abort.run[ClientError](connection.invoke(ChatSample.refuseUpload, (), endless))
        )
        // The hub refuses only after the source opened. Without that order the client can end the
        // call before it opens the source, and then there is nothing to release.
        _ <- opened.get
        _ <- probe.release
        refused <- calling.get
        _ <- answered.completeUnitDiscard
        atRelease <- released.get
        after <- call(connection.invoke(ChatSample.add, (1, 2)))
      yield
        assert(refused == Result.fail(ClientError.HubError("no uploads here")))
        // The caller gets the answer before the producer ends, so the producer can take one more
        // item, which the client does not send.
        assert(atRelease <= 2)
        assert(after == 3)
    }

  "R138 a result that does not decode fails the call with the value path, and the connection stays open" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- connectTo(served)
        wrong <- Abort.run[ClientError](connection.invoke(ChatSample.echoAsInt, "abc"))
        sum <- call(connection.invoke(ChatSample.add, (1, 2)))
      yield
        failed(wrong) match
          case ClientError.DecodeFailed(error) => assert(error.path == ValuePath.named("result"))
          case other => fail(s"The call failed in another way: $other")
        assert(sum == 3)
    }

  // ---- R139 -----------------------------------------------------------------------------------

  "R139 a handler gets the decoded arguments of each message, in the order the server sent them" in
    Scope.run {
      for
        seen <- AtomicRef.init(Vector.empty[(String, String)])
        handlers = ClientHandlers.empty.on(ChatSample.receiveMessage)(pair =>
          seen.updateAndGet(_ :+ pair).unit
        )
        client <- scripted(handlers)
        _ <- client.server.send(
          Messages.post(ChatSample.receiveMessage.name, HubValue.Str("ana"), HubValue.Str("hi"))
        )
        _ <- client.server.send(
          Messages.post(ChatSample.receiveMessage.name, HubValue.Str("bob"), HubValue.Str("hello"))
        )
        messages <- eventually(seen.get)(_.length == 2)
      yield assert(messages == Vector("ana" -> "hi", "bob" -> "hello"))
    }

  "R139 a message that the hub sends from its connected handler reaches the client handler" in
    Scope.run {
      for
        probe <- ChatProbe.init
        _ <- probe.greetWith("host", "welcome")
        got <- Fiber.Promise.init[(String, String), Any]
        served <- serve(probe)
        _ <- connectTo(
          served,
          ClientHandlers.empty.on(ChatSample.receiveMessage)(pair =>
            got.completeDiscard(Result.succeed(pair))
          )
        )
        message <- got.get
      yield assert(message == ("host" -> "welcome"))
    }

  "R139 the result of a client call handler goes back to the hub handler" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- connectTo(
          served,
          ClientHandlers.empty.onCall(ChatSample.confirm)(text => text == "sure?")
        )
        yes <- call(connection.invoke(ChatSample.ask, "sure?"))
        no <- call(connection.invoke(ChatSample.ask, "really?"))
      yield assert(yes && !no)
    }

  "R139 a method with no handler is reported by name, and the connection stays open" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        unhandled <- AtomicRef.init(Vector.empty[String])
        connection <- connectTo(
          served,
          options =
            ClientOptions(onUnhandled = name => unhandled.updateAndGet(_ :+ name.value).unit)
        )
        _ <- call(connection.invoke(ChatSample.poke, ()))
        names <- eventually(unhandled.get)(_.nonEmpty)
        sum <- call(connection.invoke(ChatSample.add, (1, 2)))
      yield
        assert(names == Vector("unknownMethod"))
        assert(sum == 3)
    }

  "R139 a client call with no handler gets an error result, and the connection stays open" in
    Scope.run {
      for
        client <- scripted()
        _ <- client.server.send(
          Messages.invoke(invocation("s1"), ChatSample.confirm.name, HubValue.Str("sure?"))
        )
        answer <- client.server.message
        sum <- answered(client)
      yield
        assert(
          answer == Messages.failed(invocation("s1"), "The client has no handler for 'confirm'.")
        )
        assert(sum == 3)
    }

  // ---- R140 -----------------------------------------------------------------------------------

  "R140 a cancelled stream reader makes the hub cancel the stream handler" in
    Scope.run {
      for
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- connectTo(served)
        seen <- AtomicRef.init(Vector.empty[Int])
        reader <- Fiber.init(
          Abort.run[ClientError](
            connection
              .stream(ChatSample.ticks, 2)
              .foreach(item => seen.updateAndGet(_ :+ item).unit)
          )
        )
        items <- eventually(seen.get)(_.length == 2)
        _ <- probe.awaitHeld(1)
        _ <- reader.interrupt
        cancelled <- eventually(probe.cancelled)(_ == 1)
        sum <- call(connection.invoke(ChatSample.add, (1, 2)))
      yield
        assert(items == Vector(1, 2))
        assert(cancelled == 1)
        assert(sum == 3)
    }

  "R140 a cancelled stream reader sends a CancelInvocation for the stream ID, and later items are ignored" in
    Scope.run {
      for
        client <- scripted()
        seen <- AtomicRef.init(Vector.empty[Int])
        ticks <- opened(client)(
          _.stream(ChatSample.ticks, 5).foreach(item => seen.updateAndGet(_ :+ item).unit)
        )
        _ <- ticks.sendItems(1, 2)
        _ <- eventually(seen.get)(_.length == 2)
        _ <- ticks.cancelCaller
        cancel <- client.server.message
        _ <- ticks.sendItems(3)
        _ <- ticks.complete(Outcome.NoResult)
        sum <- answered(client)
        after <- seen.get
        rest <- unread(client)
      yield
        assert(
          ticks.request ==
            Messages.openStream(ticks.id, ChatSample.ticks.name, HubValue.Int64(5))
        )
        assert(cancel == Messages.cancel(ticks.id))
        assert(after == Vector(1, 2))
        assert(sum == 3)
        assert(rest.isEmpty)
    }

  "R140 a stream whose reader takes two items and stops sends one CancelInvocation for the stream ID" in
    Scope.run {
      for
        client <- scripted()
        ticks <- opened(client)(_.stream(ChatSample.ticks, 5).take(2).run)
        _ <- ticks.sendItems(1, 2)
        taken <- ticks.result
        _ <- Fiber.init(Abort.run[ClientError](client.connection.invoke(ChatSample.add, (1, 2))))
        // The cancel does not hold back the program, so the next call can be written before it.
        first <- client.server.message
        second <- client.server.message
        rest <- unread(client)
      yield
        val (cancels, others) = Vector(first, second).partition {
          case _: HubMessage.CancelInvocation => true
          case _ => false
        }
        assert(taken == Result.succeed(Chunk(1, 2)))
        assert(cancels == Vector(Messages.cancel(ticks.id)))
        assert(others.map(idOf).forall(_ != ticks.id))
        assert(rest.isEmpty)
    }

  "R140 a cancelled invocation at a .NET 10 server sends no CancelInvocation, and its late Completion is ignored" in
    Scope.run {
      for
        client <- scripted(options = ClientOptions(server = PeerProfile.DotNet10))
        late <- opened(client)(_.invoke(ChatSample.echo, "late"))
        _ <- late.cancelCaller
        _ <- settle()
        _ <- late.complete(Outcome.Result(HubValue.Str("late")))
        next <- opened(client)(_.invoke(ChatSample.add, (1, 2)))
        _ <- next.complete(Outcome.Result(HubValue.Int64(3)))
        sum <- next.result
        rest <- unread(client)
      yield
        // The next message of the client is the next call: no CancelInvocation came before it.
        assert(
          next.request ==
            Messages.invoke(next.id, ChatSample.add.name, HubValue.Int64(1), HubValue.Int64(2))
        )
        assert(next.id != late.id)
        assert(succeeded(sum) == 3)
        assert(rest.isEmpty)
    }

  "R140 a cancelled invocation at a Moon-Lander or a .NET 11 server sends a CancelInvocation for its ID" in
    Kyo.foreachDiscard(Seq(PeerProfile.MoonLander, PeerProfile.DotNet11)) { profile =>
      Scope.run {
        for
          client <- scripted(options = ClientOptions(server = profile))
          late <- opened(client)(_.invoke(ChatSample.echo, "late"))
          _ <- late.cancelCaller
          cancel <- client.server.message
          _ <- late.complete(Outcome.Result(HubValue.Str("late")))
          sum <- answered(client)
          rest <- unread(client)
        yield
          assert(cancel == Messages.cancel(late.id))
          assert(sum == 3)
          assert(rest.isEmpty)
      }
    }

  // ---- R141 -----------------------------------------------------------------------------------

  "R141 a client of a silent server sends one Ping at 15 seconds and reports a timeout at 30 seconds" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          client <- scripted()
          _ <- control.awaitPendingSleepers(1)
          _ <- settle()
          _ <- control.advance(14999.millis, Duration.Zero)
          reader <- Fiber.init(client.server.nextText)
          _ <- settle()
          early <- reader.poll
          _ <- control.advance(1.millis, Duration.Zero)
          ping <- reader.get
          _ <- control.awaitPendingSleepers(1)
          _ <- settle()
          _ <- control.advance(14999.millis, Duration.Zero)
          ended <- Fiber.init(client.connection.closed)
          _ <- settle()
          before <- ended.poll
          _ <- control.advance(1.millis, Duration.Zero)
          info <- ended.get
          rest <- client.server.texts
        yield
          assert(early.isEmpty)
          assert(ping == Right(HubMessage.Ping.toJsonText))
          assert(before.isEmpty)
          assert(info.cause == CloseCause.TimedOut)
          assert(info.error.exists(_.contains("server timeout")))
          assert(!info.allowReconnect)
          // No second Ping, and the client ended the WebSocket.
          assert(rest._1.isEmpty && rest._2 == Some(1000))
      }
    }

  "R141 a server Close with an error fails each open call and gives the error text and the reconnect hint" in
    Scope.run {
      for
        client <- scripted()
        pending <- Fiber.init(
          Abort.run[ClientError](client.connection.invoke(ChatSample.echo, "open"))
        )
        _ <- client.server.message
        _ <- client.server.send(HubMessage.Close(Some("restart"), allowReconnect = true))
        outcome <- pending.get
        info <- client.connection.closed
        later <- Abort.run[ClientError](client.connection.invoke(ChatSample.add, (1, 2)))
        rest <- client.server.texts
      yield
        val expected = CloseInfo(CloseCause.ServerClosed, Some("restart"), allowReconnect = true)
        assert(info == expected)
        assert(failed(outcome) == ClientError.Disconnected(expected))
        assert(failed(later) == ClientError.Disconnected(expected))
        assert(rest._2 == Some(1000))
    }

  "R141 a stop sends a Close message and ends the WebSocket, and the hub sees a client-closed disconnect" in
    Scope.run {
      for
        client <- scripted()
        _ <- client.connection.stop
        written <- client.server.drain
        probe <- ChatProbe.init
        served <- serve(probe)
        connection <- connectTo(served)
        _ <- connection.stop
        info <- connection.closed
        gone <- eventually(probe.disconnected)(_.nonEmpty)
        // A second stop does nothing more.
        _ <- connection.stop
        later <- Abort.run[ClientError](connection.invoke(ChatSample.add, (1, 2)))
      yield
        assert(written._1 == Vector(Messages.close))
        assert(written._2 == Some(1000))
        assert(info == CloseInfo(CloseCause.Stopped, None, allowReconnect = false))
        assert(gone.map(_._2) == Vector(DisconnectCause.ClientClosed(None)))
        assert(failed(later) == ClientError.Disconnected(info))
    }

  "R141 a WebSocket that ends with no Close message fails each open call with a transport cause and no reconnect hint" in
    Scope.run {
      for
        client <- scripted()
        pending <- Fiber.init(
          Abort.run[ClientError](client.connection.invoke(ChatSample.echo, "open"))
        )
        _ <- client.server.message
        _ <- client.link.break
        outcome <- pending.get
        info <- client.connection.closed
      yield
        info.cause match
          case CloseCause.TransportLost(detail) => assert(detail.nonEmpty)
          case other => fail(s"The connection ended in another way: $other")
        assert(info.error.isEmpty && !info.allowReconnect)
        assert(failed(outcome) == ClientError.Disconnected(info))
    }

  // ---- R142 -----------------------------------------------------------------------------------

  "R142 a transport with headers gets the token of each request as a bearer token and a URL with no token" in
    Scope.run {
      for
        calls <- AtomicRef.init(0)
        client <- scripted(options = ClientOptions(accessToken = counted(calls, SecretToken)))
        sent <- client.transport.sent
        count <- calls.get
      yield
        assert(
          sent == Vector(
            Sent.Negotiate(NegotiateUrl, Some(s"$SecretToken-1")),
            Sent.Open("ws://127.0.0.1:5000/chat?id=t1", Some(s"$SecretToken-2"))
          )
        )
        assert(count == 2)
    }

  "R142 a transport without headers gets the token in the access_token query value and no bearer token" in
    Scope.run {
      for
        calls <- AtomicRef.init(0)
        client <- scripted(
          options = ClientOptions(accessToken = counted(calls, SecretToken)),
          headerAuthorization = false
        )
        sent <- client.transport.sent
      yield assert(
        sent == Vector(
          Sent.Negotiate(NegotiateUrl, Some(s"$SecretToken-1")),
          Sent.Open(s"ws://127.0.0.1:5000/chat?id=t1&access_token=$SecretToken-2", None)
        )
      )
    }

  "R142 the token function runs before the first negotiate request, and a redirect token replaces it" in
    Scope.run {
      for
        calls <- AtomicRef.init(0)
        client <- scripted(
          options = ClientOptions(accessToken = counted(calls, SecretToken)),
          negotiate = (index, _) =>
            if index == 0 then
              ScriptedTransport
                .redirect("http://hub.example.test/live", "redirect-token-0123456789")
            else ScriptedTransport.connection("c2", "t2")
        )
        sent <- client.transport.sent
        count <- calls.get
      yield
        assert(
          sent == Vector(
            Sent.Negotiate(NegotiateUrl, Some(s"$SecretToken-1")),
            Sent.Negotiate(
              "http://hub.example.test/live/negotiate?negotiateVersion=1",
              Some("redirect-token-0123456789")
            ),
            Sent.Open("ws://hub.example.test/live?id=t2", Some("redirect-token-0123456789"))
          )
        )
        assert(count == 1)
    }

  "R142 a token function that gives no answer fails the negotiate step and the WebSocket step at the handshake timeout, and no request is sent" in
    Clock.withTimeControl { control =>
      Scope.run {

        /** Start with a token function that never answers, and look at `millis - 1` and at `millis`
          * milliseconds.
          */
        def timed(
            options: ClientOptions,
            millis: Int
        ): (Boolean, ClientError, Vector[Sent]) < (Scope & Async) =
          for
            never <- Fiber.Promise.init[Option[AccessToken], Any]
            transport <- ScriptedTransport.init(noWebSocket, firstConnection)
            asking = options.copy(accessToken = Some(() => never.get))
            start <- Fiber.init(startFailure(ChatUrl, asking, transport))
            _ <- control.awaitPendingSleepers(1)
            _ <- settle()
            _ <- control.advance((millis - 1).millis, Duration.Zero)
            _ <- settle()
            early <- start.poll
            _ <- control.advance(1.millis, Duration.Zero)
            error <- start.get
            sent <- transport.sent
          yield (early.isEmpty, error, sent)
        val sevenSeconds = Limits.seconds(7)
        for
          negotiate <- timed(ClientOptions(), 15000)
          socket <- timed(ClientOptions(skipNegotiation = true), 15000)
          // The bound is the handshake timeout of the program, not a constant.
          shorter <- timed(ClientOptions(handshakeTimeout = sevenSeconds), 7000)
        yield
          assert(negotiate._1 && socket._1 && shorter._1)
          assert(negotiate._3.isEmpty && socket._3.isEmpty && shorter._3.isEmpty)
          assert(shorter._2.ordinal == negotiate._2.ordinal)
          negotiate._2 match
            case ClientError.NegotiateFailed(detail) =>
              assert(detail.contains("access token function") && detail.endsWith(TimedOut))
            case other => fail(s"The failure names another step: $other")
          socket._2 match
            case ClientError.WebSocketFailed(status, detail) =>
              assert(status.isEmpty)
              assert(detail.contains("access token function") && detail.endsWith(TimedOut))
            case other => fail(s"The failure names another step: $other")
        end for
      }
    }

  "R142 a token function that fails gives a failure that names the step and its error type, without the text of the error" in {
    def failing(options: ClientOptions, ask: () => Option[AccessToken] < Async) =
      for
        transport <- ScriptedTransport.init(noWebSocket, firstConnection)
        error <- startFailure(ChatUrl, options.copy(accessToken = Some(ask)), transport)
        sent <- transport.sent
      yield (error, sent)
    val text = s"The vault refused $SecretToken"
    for
      atCall <- failing(ClientOptions(), () => throw new IllegalStateException(text))
      inside <- failing(
        ClientOptions(skipNegotiation = true),
        () => Sync.defer(throw new IllegalStateException(text))
      )
    yield
      assert(atCall._2.isEmpty && inside._2.isEmpty)
      atCall._1 match
        case ClientError.NegotiateFailed(detail) =>
          assert(detail == "The access token function failed with IllegalStateException.")
        case other => fail(s"The failure names another step: $other")
      inside._1 match
        case ClientError.WebSocketFailed(status, detail) =>
          assert(status.isEmpty)
          assert(detail == "The access token function failed with IllegalStateException.")
        case other => fail(s"The failure names another step: $other")
    end for
  }

  // ---- R143 -----------------------------------------------------------------------------------

  "R143 a Completion 64 levels deep is read, and one 65 levels deep closes with an error that names 64" in
    Scope.run {
      for
        client <- scripted()
        first <- Fiber.init(Abort.run[ClientError](client.connection.invoke(ChatSample.echo, "a")))
        one <- client.server.message
        _ <- client.server.sendText(deepCompletion(idOf(one), 64))
        atLimit <- first.get
        sum <- answered(client)
        second <- Fiber.init(Abort.run[ClientError](client.connection.invoke(ChatSample.echo, "b")))
        two <- client.server.message
        _ <- client.server.sendText(deepCompletion(idOf(two), 65))
        beyond <- second.get
        info <- client.connection.closed
      yield
        // The message was read: only the result does not fit the text that `echo` gives.
        assert(failed(atLimit).isInstanceOf[ClientError.DecodeFailed])
        assert(sum == 3)
        assert(violation(info).contains("limit of 64 levels"))
        assert(info.error.exists(_.contains("limit of 64 levels")))
        assert(failed(beyond) == ClientError.Disconnected(info))
    }

  "R143 a message 100000 levels deep closes the connection without a stack overflow" in
    Scope.run {
      for
        client <- scripted()
        _ <- client.server.sendText(deepCompletion(invocation("1"), 100000))
        info <- client.connection.closed
      yield assert(violation(info).contains("limit of 64 levels"))
    }

  "R143 a negotiate response and a handshake response 65 levels deep fail the start with an error that names 64" in {
    for
      negotiated <- failedStart(negotiate = (_, _) => ScriptedTransport.ok(deepJson(65)))
      link <- MemoryLink.init()
      _ <- link.serverSide.send(Framing.frame(deepJson(65)))
      shaken <- failedStart(open = (_, _) => Right(link))
    yield
      negotiated._1 match
        case ClientError.NegotiateFailed(detail) => assert(detail.contains("limit of 64 levels"))
        case other => fail(s"The failure names another step: $other")
      shaken._1 match
        case ClientError.HandshakeFailed(detail) => assert(detail.contains("limit of 64 levels"))
        case other => fail(s"The failure names another step: $other")
  }

  "R143 a client with a size limit of 128 bytes reads 128 bytes and closes at 129 with an error that names 128" in
    Scope.run {
      for
        unhandled <- AtomicRef.init(Vector.empty[String])
        client <- scripted(options =
          ClientOptions(
            maxMessageSize = Some(Limits.bytes(128)),
            onUnhandled = name => unhandled.updateAndGet(_ :+ name.value).unit
          )
        )
        _ <- client.server.sendText(note(128))
        read <- eventually(unhandled.get)(_.nonEmpty)
        _ <- client.server.sendText(note(129))
        info <- client.connection.closed
      yield
        assert(read == Vector("note"))
        assert(violation(info).contains("limit of 128 bytes"))
    }

  "R143 a client with no size limit reads a message of 100000 bytes" in
    Scope.run {
      for
        got <- Fiber.Promise.init[(String, String), Any]
        client <- scripted(
          ClientHandlers.empty.on(ChatSample.receiveMessage)(pair =>
            got.completeDiscard(Result.succeed(pair))
          )
        )
        _ <- client.server.send(
          Messages.post(
            ChatSample.receiveMessage.name,
            HubValue.Str("ana"),
            HubValue.Str("a" * 100000)
          )
        )
        message <- got.get
      yield assert(message._1 == "ana" && message._2.length == 100000)
    }

  // ---- R135 -----------------------------------------------------------------------------------

  "R135 a start failure of the client holds no access token and no connection token" in {
    val options = ClientOptions(accessToken = Tokens.always(Tokens.access(SecretToken)))
    val secrets = Vector(SecretToken, SecretConnectionToken)
    val leaking = s"No route to /chat?id=$SecretConnectionToken&access_token=$SecretToken"
    val connection: NegotiateStep =
      (_, _) => ScriptedTransport.connection("c1", SecretConnectionToken)
    for
      refused <- failedStart(
        negotiate =
          (_, _) => ScriptedTransport.ok(s"""{"error":"The token $SecretToken is unknown."}"""),
        options = options
      )
      // A negotiate request has no connection token yet, so its text can hold only the access token.
      unreachable <- failedStart(
        negotiate = (_, _) =>
          Left(TransportFailure.Unreachable(s"No route to /chat?access_token=$SecretToken")),
        options = options
      )
      noSocket <- failedStart(
        connection,
        (_, _) => Left(TransportFailure.Malformed(leaking)),
        options
      )
      link <- refusing(s"The connection $SecretConnectionToken with $SecretToken is not known.")
      noHandshake <- failedStart(connection, (_, _) => Right(link), options)
    yield
      val failures = Vector(refused._1, unreachable._1, noSocket._1, noHandshake._1)
      assert(failures.map(_.ordinal) == Vector(0, 0, 2, 3))
      assert(!failures.exists(error => secrets.exists(error.toString.contains)))
      assert(!failures.exists(error => secrets.exists(error.message.contains)))
      // The transport itself got the secrets, so the text had something to hide.
      assert(noHandshake._2.exists(_.toString.contains(SecretToken)))
      assert(noHandshake._2.exists(_.toString.contains(SecretConnectionToken)))
    end for
  }

  /** A client whose access token and connection token are the two secrets of this contract. */
  private def secretClient(using AssertScope): Scripted < (Scope & Async) =
    scripted(
      options = ClientOptions(accessToken = Tokens.always(Tokens.access(SecretToken))),
      negotiate = (_, _) => ScriptedTransport.connection("c1", SecretConnectionToken)
    )

  "R135 an error, a value that does not decode, and a Close message of the server after the handshake reach the program with each token replaced" in
    Scope.run {
      val secrets = Vector(SecretToken, SecretConnectionToken)
      val leaking = s"The connection $SecretConnectionToken with $SecretToken is not known."
      val hidden = "The connection [REDACTED] with [REDACTED] is not known."
      val stamp: HubMethod[String, Timestamp] = HubMethod.call(
        Names.method("stamp"),
        Arguments.args1(moonrockz.lander.signalr.Codec.string),
        moonrockz.lander.signalr.Codec.timestamp
      )
      // A codec whose error holds the text of the value in its cause, and a codec that throws.
      val owner: HubMethod[String, UserId] = HubMethod.call(
        Names.method("owner"),
        Arguments.args1(moonrockz.lander.signalr.Codec.string),
        moonrockz.lander.signalr.Codec.string.parse(UserId.parse, (id: UserId) => id.value)
      )
      val broken: HubMethod[String, String] = HubMethod.call(
        Names.method("broken"),
        Arguments.args1(moonrockz.lander.signalr.Codec.string),
        moonrockz.lander.signalr.Codec.make[String](
          (text, _) => Result.succeed(HubValue.Str(text)),
          (value, _) => throw new IllegalArgumentException(s"cannot read $value")
        )
      )

      /** Start `work`, complete its invocation with `outcome`, and give the failure of `work`. */
      def answer[A](
          client: Scripted,
          work: A < (Async & Abort[ClientError]),
          outcome: Outcome
      ): ClientError < (Scope & Async) =
        for
          pending <- Fiber.init(Abort.run[ClientError](work))
          request <- client.server.message
          _ <- client.server.send(HubMessage.Completion(idOf(request), outcome))
          result <- pending.get
        yield failed[ClientError, A](result)
      for
        client <- secretClient
        connection = client.connection
        hubError <- answer(client, connection.invoke(ChatSample.echo, "a"), Outcome.Error(leaking))
        streamError <- answer(
          client,
          connection.stream(ChatSample.countTo, 3).run,
          Outcome.Error(leaking)
        )
        notDecoded <- answer(
          client,
          connection.invoke(stamp, "now"),
          Outcome.Result(HubValue.Str(leaking))
        )
        // 300 characters and more are too long for a user ID, so the cause holds the text.
        causeHeld <- answer(
          client,
          connection.invoke(owner, "who"),
          Outcome.Result(HubValue.Str(leaking * 6))
        )
        thrown <- answer(
          client,
          connection.invoke(broken, "x"),
          Outcome.Result(HubValue.Str(leaking))
        )
        pending <- Fiber.init(Abort.run[ClientError](connection.invoke(ChatSample.echo, "open")))
        _ <- client.server.message
        _ <- client.server.send(HubMessage.Close(Some(leaking), allowReconnect = true))
        outcome <- pending.get
        info <- connection.closed
        sent <- client.transport.sent
      yield
        val failures =
          Vector(hubError, streamError, notDecoded, causeHeld, thrown, failed(outcome))
        assert(hubError == ClientError.HubError(hidden))
        assert(streamError == ClientError.HubError(hidden))
        Vector(notDecoded, causeHeld, thrown).foreach {
          case ClientError.DecodeFailed(_) => ()
          case other => fail(s"The value decoded, or the call failed in another way: $other")
        }
        assert(thrown.message.contains(s"cannot read") && thrown.message.contains(hidden))
        assert(info == CloseInfo(CloseCause.ServerClosed, Some(hidden), allowReconnect = true))
        assert(failed(outcome) == ClientError.Disconnected(info))
        assert(!failures.exists(error => secrets.exists(error.toString.contains)))
        assert(!failures.exists(error => secrets.exists(error.message.contains)))
        // The transport itself got the secrets, so the texts had something to hide.
        assert(sent.exists(_.toString.contains(SecretToken)))
        assert(sent.exists(_.toString.contains(SecretConnectionToken)))
      end for
    }

  "R135 a protocol violation whose text holds what the server sent ends the connection with each token replaced" in
    Scope.run {
      for
        client <- secretClient
        _ <- client.server.sendText(
          Framing.frame(s"""{"type":6,"$SecretConnectionToken/$SecretToken":1}""")
        )
        info <- client.connection.closed
      yield
        assert(violation(info) == "Unknown field '[REDACTED]/[REDACTED]'")
        assert(info.error == Some("Unknown field '[REDACTED]/[REDACTED]'"))
    }
end SignalRClientContract
