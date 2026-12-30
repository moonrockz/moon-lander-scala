package moonrockz.lander.signalr.client

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.testkit.{Names, Tokens}
import moonrockz.lander.testkit.Assertions
import moonrockz.lander.testkit.Waits.{eventually, settle}
import scala.collection.mutable.ArrayBuffer
// A test class has a member `js`, so the package gets another name here.
import scala.scalajs.js as sjs

/** `FetchTransport` over a host that the test holds (`R151`, `R157`). The host is written in Scala
  * and fires each event when the test says so. JavaScript has one thread, so its plain fields need
  * no guard.
  */
class FetchTransportTest extends Test[Async] with Assertions:
  import FetchTransportTest.*

  private val url: HubUrl = Names.url("http://hub.test/chat")
  private val token: AccessToken = Tokens.access("tok-1")

  private def opening(
      host: TestHost
  ): (Fiber[Result[TransportFailure, ClientSocket], Any], TestSocket) < Async =
    for
      open <- Fiber.initUnscoped(
        Abort.run[TransportFailure](new FetchTransport(host).open(url, None))
      )
      _ <- eventually(host.sockets.size)(_ == 1)
    yield (open, host.sockets.head)

  private def opened(host: TestHost)(using AssertScope): (ClientSocket, TestSocket) < Async =
    opening(host).map { (open, socket) =>
      socket.events.opened()
      open.get.map(result => (succeeded(result), socket))
    }

  "R151 R157 a connection starts through a host of the test while the globals fail, with the bearer token for negotiate and the token in the WebSocket URL" in {
    val host = new TestHost
    val calls = ArrayBuffer.empty[String]
    // The object of the globals is a member of the global scope, which Scala.js gives no value.
    val global = sjs.Dynamic.global.globalThis
    val fetch = global.fetch
    val webSocket = global.WebSocket
    val failing: String => sjs.Function = name =>
      (() =>
        calls += name; throw new IllegalStateException(name)
      ): sjs.Function0[Nothing]
    val restore: Unit < Sync = Sync.defer { global.fetch = fetch; global.WebSocket = webSocket }
    Sync.ensure(restore) {
      Scope.run {
        for
          _ <- Sync.defer {
            global.fetch = failing("fetch"); global.WebSocket = failing("WebSocket")
          }
          start <- Fiber.initUnscoped(
            Abort.run[ClientError](
              HubConnection.connect(
                url,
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
          assert(host.posts.map(_._2).toVector == Vector(Some(token)))
          assert(socket.url.queryValue("access_token") == Some(token.expose))
      }
    }
  }

  "R157 a WebSocket that does not open fails the start with no status and no part of the URL" in {
    val host = new TestHost
    for
      (open, socket) <- opening(host)
      // A refused upgrade and a server that is not there both give an error and then a close.
      _ = socket.events.failed()
      _ = socket.events.closed(Some(1006))
      result <- open.get
      start <- Abort.run[ClientError](
        Scope.run(
          HubConnection.connect(url, ClientHandlers.empty, ClientOptions(skipNegotiation = true))(
            using new FetchTransport(new TestHost(refuseSockets = true))
          )
        )
      )
    yield
      assert(result == Result.fail(TransportFailure.NotOpened))
      assert(
        start.failure == Present(ClientError.WebSocketFailed(None, "The WebSocket did not open."))
      )
    end for
  }

  "R157 a negotiate that is rejected fails with the name of the error and no part of the URL" in {
    val error = sjs.Dynamic.literal(
      name = "TypeError",
      message = "fetch failed for http://hub.test/chat/negotiate?access_token=tok-1",
      path = "http://hub.test/chat/negotiate?access_token=tok-1"
    )
    val host = new TestHost(negotiate = () => sjs.Promise.reject(error))
    Abort.run[TransportFailure](new FetchTransport(host).negotiate(url, Some(token))).map { result =>
      assert(result.failure == Present(TransportFailure.Unreachable("TypeError")))
    }
  }

  "R157 a negotiate that is interrupted drops the response that comes later" in {
    val host = new TestHost(negotiate = () => new sjs.Promise[NegotiateHttpResponse]((_, _) => ()))
    val later = ArrayBuffer
      .empty[sjs.Function1[NegotiateHttpResponse | sjs.Thenable[NegotiateHttpResponse], Any]]
    val pending = new TestHost(negotiate =
      () => new sjs.Promise[NegotiateHttpResponse]((resolve, _) => later += resolve)
    )
    for
      never <- Fiber.initUnscoped(
        Abort.run[TransportFailure](new FetchTransport(host).negotiate(url, None))
      )
      waiting <- Fiber.initUnscoped(
        Abort.run[TransportFailure](new FetchTransport(pending).negotiate(url, None))
      )
      _ <- eventually(later.size)(_ == 1)
      _ <- waiting.interrupt
      _ <- never.interrupt
      _ = later.head(new NegotiateHttpResponse(200, "{}"))
      _ <- settle()
      result <- waiting.getResult
    yield assert(result.isPanic)
  }

  "R157 a socket that the server closed gives the end to each read and refuses a write" in {
    val host = new TestHost
    for
      (socket, hosted) <- opened(host)
      _ = hosted.events.text("first")
      _ = hosted.events.closed(Some(1000))
      text <- socket.receive
      end <- socket.receive
      again <- socket.receive
      written <- socket.send("late")
    yield
      assert(text == ClientSocketEvent.Text("first"))
      assert(end == ClientSocketEvent.Closed(Some(1000)) && again == end)
      assert(!written && hosted.sent.isEmpty)
  }

  "R157 an open that is interrupted closes the WebSocket one time, also when the host answers inside the close" in {
    val host = new TestHost(eventsInClose = true)
    for
      (open, socket) <- opening(host)
      _ <- open.interrupt
      _ <- eventually(socket.closes)(_ >= 1)
      // The host opens the socket after all: nobody has it, and nothing more happens.
      _ = socket.events.opened()
      _ <- settle()
    yield assert(socket.closes == 1)
  }

  "R157 a message that is not text closes the WebSocket and gives the end to the reader" in {
    val host = new TestHost
    for
      (socket, hosted) <- opened(host)
      _ = hosted.events.notText()
      end <- socket.receive
      written <- socket.send("late")
    yield
      assert(end == ClientSocketEvent.Closed(None))
      assert(hosted.closes == 1 && !written)
  }

  "R157 a close gives the end to the reader at once, toward a server that answers nothing" in {
    val host = new TestHost
    for
      (socket, hosted) <- opened(host)
      _ <- socket.close
      end <- socket.receive
      // A late event of the host changes nothing, and a second close is no second close.
      _ = hosted.events.closed(Some(1005))
      _ <- socket.close
      again <- socket.receive
    yield
      assert(end == ClientSocketEvent.Closed(None) && again == end)
      assert(hosted.closes == 1)
  }

  "R157 a write waits while more than 1 MiB waits unsent, and is refused at once when the socket ends meanwhile" in
    Clock.withTimeControl { control =>
      val host = new TestHost
      for
        (socket, hosted) <- opened(host)
        _ = hosted.waiting = FetchTransport.WaitingLimit + 1
        slowed <- Fiber.initUnscoped(socket.send("item"))
        _ <- control.awaitPendingSleepers(1)
        _ <- control.advance(FetchTransport.WaitingLook, Duration.Zero)
        _ <- control.awaitPendingSleepers(1)
        early <- slowed.done
        heldBack = hosted.sent.toVector
        _ = hosted.waiting = FetchTransport.WaitingLimit
        _ <- control.advance(FetchTransport.WaitingLook, Duration.Zero)
        written <- slowed.get
        // Bun keeps the unsent amount of a socket that ended, so the life decides.
        _ = hosted.waiting = FetchTransport.WaitingLimit + 1
        stuck <- Fiber.initUnscoped(socket.send("never"))
        _ <- control.awaitPendingSleepers(1)
        _ = hosted.events.closed(Some(1006))
        _ <- control.advance(FetchTransport.WaitingLook, Duration.Zero)
        refused <- stuck.get
      yield
        assert(!early && heldBack.isEmpty)
        assert(written && hosted.sent.toVector == Vector("item"))
        assert(!refused)
      end for
    }
end FetchTransportTest

object FetchTransportTest:
  /** One WebSocket of the test host. */
  final class TestSocket(val url: HubUrl, val events: WebSocketEvents, eventsInClose: Boolean)
      extends WebSocketHandle:
    val sent: ArrayBuffer[String] = ArrayBuffer.empty
    var waiting: Double = 0
    var closes: Int = 0

    def waitingBytes: Double = waiting
    def send(text: String): Unit = sent += text

    /** Node.js fires the error and the close of a socket that was connecting inside `close`. */
    def close(): Unit =
      closes += 1
      if eventsInClose then
        events.failed()
        events.closed(Some(1006))
  end TestSocket

  /** A host of the test. It keeps each request and each socket that the transport asked for. */
  final class TestHost(
      negotiate: () => sjs.Promise[NegotiateHttpResponse] = () =>
        sjs.Promise.resolve[NegotiateHttpResponse](
          new NegotiateHttpResponse(
            200,
            """{"negotiateVersion":1,"connectionId":"c1","connectionToken":"t1",""" +
              """"availableTransports":[{"transport":"WebSockets","transferFormats":["Text"]}]}"""
          )
        ),
      eventsInClose: Boolean = false,
      refuseSockets: Boolean = false
  ) extends WebHost:
    val posts: ArrayBuffer[(HubUrl, Option[AccessToken])] = ArrayBuffer.empty
    val sockets: ArrayBuffer[TestSocket] = ArrayBuffer.empty

    def post(url: HubUrl, bearer: Option[AccessToken]): sjs.Promise[NegotiateHttpResponse] =
      posts += ((url, bearer))
      negotiate()

    def webSocket(url: HubUrl, events: WebSocketEvents): WebSocketHandle =
      val socket = new TestSocket(url, events, eventsInClose)
      sockets += socket
      // A host fires no event before it gave the socket, so the refusal comes in a later turn.
      if refuseSockets then
        val _ = sjs.Promise.resolve[Unit](()).`then`[Unit] { _ =>
          events.failed()
          events.closed(Some(1006))
        }
      socket
  end TestHost
end FetchTransportTest
