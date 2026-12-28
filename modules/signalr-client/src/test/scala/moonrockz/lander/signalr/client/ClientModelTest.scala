package moonrockz.lander.signalr.client

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec

/** Unit tests for the values of the client model: handler sets, options, failures, and the
  * negotiate response (`R135`, `R136`, `R139`, `R141`, `R143`).
  */
class ClientModelTest extends Test[Async]:
  private def method(text: String): MethodName = MethodName.parse(text).getOrElse(sys.error(text))

  private val receiveMessage: ClientMethod[(String, String)] =
    ClientMethod(method("receiveMessage"), Arguments.args2(Codec.string, Codec.string))
  private val confirm: ClientCall[String, Boolean] =
    ClientCall(method("confirm"), Arguments.args1(Codec.string), Codec.bool)

  private def run(
      handlers: ClientHandlers,
      name: MethodName,
      values: HubValue*
  ): Result[String, Option[HubValue]] < Async =
    Abort.run[String](handlers.bound(name)(values.toVector))

  "R139 a handler set starts empty, names each method once, and shows only names" in {
    val one = ClientHandlers.empty.on(receiveMessage)(_ => ())
    val two = one.onCall(confirm)(_ => true)
    val replaced = two.on(receiveMessage)(_ => ())
    assert(ClientHandlers.empty.methods.isEmpty)
    assert(one.methods == Set(method("receiveMessage")))
    assert(two.methods == Set(method("receiveMessage"), method("confirm")))
    assert(replaced.methods == two.methods)
    assert(two.toString == "ClientHandlers(confirm, receiveMessage)")
  }

  "R139 a handler with no result gets the decoded arguments and gives no value" in {
    for
      seen <- AtomicRef.init(Vector.empty[(String, String)])
      handlers = ClientHandlers.empty.on(receiveMessage)(pair => seen.updateAndGet(_ :+ pair).unit)
      outcome <- run(handlers, method("receiveMessage"), HubValue.Str("ana"), HubValue.Str("hi"))
      got <- seen.get
    yield
      assert(outcome == Result.succeed(None))
      assert(got == Vector("ana" -> "hi"))
  }

  "R139 a later handler for the same method replaces the earlier one" in {
    for
      seen <- AtomicRef.init(Vector.empty[String])
      handlers = ClientHandlers.empty
        .on(receiveMessage)(_ => seen.updateAndGet(_ :+ "first").unit)
        .on(receiveMessage)(_ => seen.updateAndGet(_ :+ "second").unit)
      _ <- run(handlers, method("receiveMessage"), HubValue.Str("ana"), HubValue.Str("hi"))
      got <- seen.get
    yield assert(got == Vector("second"))
  }

  "R139 a client call handler gives its encoded result, and its failure text as it is" in {
    val handlers = ClientHandlers.empty.onCall(confirm) { text =>
      if text == "fail" then Abort.fail("not now") else text == "sure?"
    }
    for
      yes <- run(handlers, method("confirm"), HubValue.Str("sure?"))
      no <- run(handlers, method("confirm"), HubValue.Str("really?"))
      failed <- run(handlers, method("confirm"), HubValue.Str("fail"))
    yield
      assert(yes == Result.succeed(Some(HubValue.Bool(true))))
      assert(no == Result.succeed(Some(HubValue.Bool(false))))
      assert(failed == Result.fail("not now"))
  }

  "R139 arguments that do not decode fail with a text that names the method and runs no handler" in {
    for
      ran <- AtomicBoolean.init(false)
      handlers = ClientHandlers.empty.onCall(confirm)(_ => ran.set(true).andThen(true))
      wrongKind <- run(handlers, method("confirm"), HubValue.Int64(1))
      wrongCount <- run(handlers, method("confirm"))
      touched <- ran.get
    yield
      assert(wrongKind.failure.exists(_.startsWith("Failed to invoke 'confirm': ")))
      assert(wrongCount.failure.exists(_.startsWith("Failed to invoke 'confirm': ")))
      assert(!touched)
  }

  "R136 R141 R143 the default options hold the SignalR defaults" in {
    val options = ClientOptions()
    assert(!options.skipNegotiation)
    assert(options.accessToken.isEmpty)
    assert(options.server == PeerProfile.MoonLander)
    assert(options.handshakeTimeout.millis == 15000)
    assert(options.keepAliveInterval.millis == 15000)
    assert(options.serverTimeout.millis == 30000)
    assert(options.maxMessageDepth == DepthLimit.DefaultMessageDepth)
    assert(options.maxMessageSize.isEmpty)
  }

  "R136 each failure has a text that names its step" in {
    val stopped = CloseInfo(CloseCause.Stopped, None, allowReconnect = false)
    val closed = CloseInfo(CloseCause.ServerClosed, Some("restart"), allowReconnect = true)
    assert(ClientError.NegotiateFailed("no").message == "The negotiate step failed: no")
    assert(
      ClientError.TooManyRedirects(100).message ==
        "The server redirected the negotiate request more than 100 times."
    )
    assert(
      ClientError
        .WebSocketFailed(Some(401), "no")
        .message == "The WebSocket did not open (status 401): no"
    )
    assert(ClientError.WebSocketFailed(None, "no").message == "The WebSocket did not open: no")
    assert(ClientError.HandshakeFailed("no").message == "The handshake failed: no")
    assert(ClientError.HubError("denied").message == "denied")
    assert(
      ClientError.Disconnected(stopped).message == "The connection ended before the call completed."
    )
    assert(
      ClientError
        .Disconnected(closed)
        .message == "The connection ended before the call completed: restart."
    )
  }

  "R135 the text of a negotiate response shows its status and its length, and not its body" in {
    val response =
      new NegotiateHttpResponse(200, """{"connectionToken":"secret-token-0123456789"}""")
    assert(response.toString == "NegotiateHttpResponse(200, 45 body characters)")
  }
end ClientModelTest
