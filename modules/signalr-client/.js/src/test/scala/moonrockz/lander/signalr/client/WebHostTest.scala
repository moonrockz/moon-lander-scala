package moonrockz.lander.signalr.client

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.testkit.{Names, Tokens}
import moonrockz.lander.testkit.Waits.eventually
import scala.collection.mutable.ArrayBuffer
// A test class has a member `js`, so the package gets another name here.
import scala.scalajs.js as sjs

/** The globals `fetch` and `WebSocket` (`R151`, `R157`): the transport reads them only in
  * `WebHost.global`, and this is what it asks of them and what it reads of their answers.
  *
  * The tests of a class run at the same time, and a global is one for all of them. So every check
  * that puts something in place of a global is a step of one test, and no other test of this module
  * touches a global.
  */
class WebHostTest extends Test[Async]:
  private val url: HubUrl = Names.url("http://hub.test/chat?id=c1")
  private val token: AccessToken = Tokens.access("tok-1")

  /** Run `body` with these two globals, and put the real ones back. */
  private def withGlobals[A](fetch: sjs.Any, webSocket: sjs.Any)(body: => A < Async): A < Async =
    // The object of the globals is a member of the global scope, which Scala.js gives no value.
    val global = sjs.Dynamic.global.globalThis
    val realFetch = global.fetch
    val realSocket = global.WebSocket
    Sync.ensure(Sync.defer { global.fetch = realFetch; global.WebSocket = realSocket }) {
      Sync.defer { global.fetch = fetch; global.WebSocket = webSocket }.andThen(body)
    }

  private val unused: sjs.Function0[Nothing] = () => throw new IllegalStateException("not used")

  /** A field of an object of JavaScript as a text, and none when it is no text. A cast of a value
    * that is no text would end the whole process of the tests, and not only this test.
    */
  private def text(value: sjs.Dynamic): Option[String] =
    if sjs.typeOf(value) == "string" then Some(value.asInstanceOf[String]) else None

  private def response(status: Int, body: sjs.Promise[String]): sjs.Dynamic =
    sjs.Dynamic.literal(status = status, text = (() => body): sjs.Function0[sjs.Promise[String]])

  /** A start through a host of the test, while each call of a global fails. */
  private def startsWithoutGlobals(using AssertScope): Unit < Async =
    val host = new FetchTransportTest.TestHost
    val calls = ArrayBuffer.empty[String]
    val failing: String => sjs.Function0[Nothing] = name =>
      () =>
        calls += name
        throw new IllegalStateException(name)
    withGlobals(failing("fetch"), failing("WebSocket")) {
      Scope.run {
        for
          start <- Fiber.initUnscoped(
            Abort.run[ClientError](
              HubConnection.connect(
                Names.url("http://hub.test/chat"),
                ClientHandlers.empty,
                ClientOptions(accessToken = Tokens.always(token))
              )(using new FetchTransport(host))
            )
          )
          _ <- eventually(host.sockets.size)(_ == 1)
          socket = host.sockets.head
          _ = socket.events.opened()
          _ <- eventually(socket.sent.size)(_ >= 1)
          _ = socket.events.text(HandshakeResponse.Accepted.toFrame.text)
          started <- start.get
        yield
          assert(started.isSuccess)
          assert(calls.isEmpty)
          // The bearer token goes with negotiate, and the token of the WebSocket in its URL.
          assert(host.posts.map(_._2).toVector == Vector(Some(token)))
          assert(socket.url.queryValue("access_token") == Some(token.expose))
      }
    }
  end startsWithoutGlobals

  /** Negotiate is a POST with an empty body and the bearer token, which follows no redirect and
    * reads no cache.
    */
  private def negotiates(using AssertScope): Unit < Async =
    val calls = ArrayBuffer.empty[(String, sjs.Dynamic)]
    val fetch: sjs.Function2[String, sjs.Dynamic, sjs.Promise[sjs.Dynamic]] = (target, init) =>
      calls += ((target, init))
      sjs.Promise.resolve[sjs.Dynamic](response(302, sjs.Promise.resolve[String]("moved")))
    withGlobals(fetch, unused) {
      val transport = new FetchTransport()
      for
        withToken <- Abort.run[TransportFailure](transport.negotiate(url, Some(token)))
        without <- Abort.run[TransportFailure](transport.negotiate(url, None))
      yield
        val (target, init) = calls.head
        assert(target == "http://hub.test/chat?id=c1")
        assert(calls.size == 2)
        assert(text(init.method) == Some("POST") && text(init.body) == Some(""))
        assert(text(init.redirect) == Some("manual"))
        assert(text(init.cache) == Some("no-store"))
        assert(text(init.headers.Authorization) == Some("Bearer tok-1"))
        assert(calls.lastOption.exists(call => text(call._2.headers.Authorization).isEmpty))
        // A redirect of HTTP is an answer with its status, and the body comes as it is.
        assert(withToken.map(r => (r.status, r.body)) == Result.succeed((302, "moved")))
        assert(without.isSuccess)
      end for
    }
  end negotiates

  /** A response whose body cannot be read fails negotiate with the name of the error and no part of
    * the URL.
    */
  private def failsOnBody(using AssertScope): Unit < Async =
    val error = sjs.Dynamic.literal(name = "AbortError", message = "http://hub.test/chat?id=c1")
    val fetch: sjs.Function2[String, sjs.Dynamic, sjs.Promise[sjs.Dynamic]] = (_, _) =>
      sjs.Promise.resolve[sjs.Dynamic](response(200, sjs.Promise.reject(error)))
    withGlobals(fetch, unused) {
      Abort.run[TransportFailure](new FetchTransport().negotiate(url, None)).map { result =>
        assert(result == Result.fail(TransportFailure.Unreachable("AbortError")))
      }
    }

  "R157 the name of an error is its `name`, and a value with none has the name Error" in {
    def name(value: Any): String = ErrorName.of(value).text
    assert(
      name(sjs.Dynamic.literal(name = "TypeError", message = "http://hub.test")) == "TypeError"
    )
    assert(
      name(sjs.JavaScriptException(sjs.Dynamic.literal(name = "SyntaxError"))) == "SyntaxError"
    )
    assert(name("http://hub.test/chat?access_token=t") == "Error")
    assert(name(null) == "Error" && name(sjs.undefined) == "Error" && name(7) == "Error")
    assert(name(sjs.Dynamic.literal(name = 7, message = "http://hub.test")) == "Error")
    // A name that is no word could hold a URL, so it is no name.
    assert(name(sjs.Dynamic.literal(name = "http://hub.test/chat?access_token=t")) == "Error")
    assert(
      name(sjs.Dynamic.literal(name = "")) == "Error" && name(
        new IllegalStateException("x")
      ) == "Error"
    )
  }

  /** The events that a host gave, as texts. */
  final private class Seen extends WebSocketEvents:
    val events: ArrayBuffer[String] = ArrayBuffer.empty
    def opened(): Unit = events += "opened"
    def text(text: String): Unit = events += s"text $text"
    def notText(): Unit = events += "not text"
    def failed(): Unit = events += "failed"
    def closed(code: Option[EndCode]): Unit = events += s"closed ${code.map(_.value)}"

  /** A WebSocket of the host opens at the ws URL, gives text, other data, an error and its end as
    * events, and closes with the code 1000.
    */
  private def adaptsWebSocket(using AssertScope): Unit < Async =
    val made = ArrayBuffer.empty[String]
    val sent = ArrayBuffer.empty[String]
    val closes = ArrayBuffer.empty[Int]
    val socket = sjs.Dynamic.literal(
      bufferedAmount = 5,
      send = ((text: String) => sent += text): sjs.Function1[String, Any],
      close = ((code: Int) => closes += code): sjs.Function1[Int, Any]
    )
    // A function with `this` can be called with `new`, and what it returns is the new object.
    val constructor: sjs.ThisFunction1[sjs.Dynamic, String, sjs.Dynamic] = (_, target) =>
      made += target
      socket
    withGlobals(unused, constructor) {
      Sync.defer {
        val seen = new Seen
        val handle = WebHost.global.webSocket(url, seen)
        val _ = socket.onopen(sjs.Dynamic.literal())
        val _ = socket.onmessage(sjs.Dynamic.literal(data = "hello"))
        val _ = socket.onmessage(sjs.Dynamic.literal(data = new sjs.typedarray.Uint8Array(2)))
        val _ = socket.onerror(sjs.Dynamic.literal(message = "ws://hub.test/chat?access_token=t"))
        val _ = socket.onclose(sjs.Dynamic.literal(code = 1006))
        val _ = socket.onclose(sjs.Dynamic.literal(code = 200))
        val _ = socket.onclose(sjs.Dynamic.literal())
        handle.send("frame")
        val unsent = handle.unsent
        socket.bufferedAmount = sjs.undefined
        val none = handle.unsent
        handle.close()
        assert(made.toVector == Vector("ws://hub.test/chat?id=c1"))
        assert(
          seen.events.toVector == Vector(
            "opened",
            "text hello",
            "not text",
            "failed",
            "closed Some(1006)",
            "closed None",
            "closed None"
          )
        )
        assert(sent.toVector == Vector("frame") && closes.toVector == Vector(1000))
        assert(unsent == UnsentBytes.of(5) && none == UnsentBytes.of(0))
      }
    }
  end adaptsWebSocket

  "R151 R157 a connection starts through a host of the test while the globals fail, and the host of the globals sends negotiate as a POST with the bearer token, names a failure without the URL, and gives each event of a WebSocket" in
    startsWithoutGlobals.andThen(negotiates).andThen(failsOnBody).andThen(adaptsWebSocket)
end WebHostTest
