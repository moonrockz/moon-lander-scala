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
  ): (Fiber[Result[TransportFailure, ClientSocket], Scope], TestSocket) < (Scope & Async) =
    for
      open <- Fiber.initUnscoped(
        Abort.run[TransportFailure](new FetchTransport(host).open(url, None))
      )
      _ <- eventually(host.sockets.size)(_ == 1)
    yield (open, host.sockets.head)

  private def opened(
      host: TestHost
  )(using AssertScope): (ClientSocket, TestSocket) < (Scope & Async) =
    opening(host).map { (open, socket) =>
      socket.events.opened()
      open.get.map(result => (succeeded(result), socket))
    }

  "R157 a WebSocket that does not open fails the start with no status and no part of the URL" in {
    val host = new TestHost
    for
      (open, socket) <- opening(host)
      // A refused upgrade and a server that is not there both give an error and then a close.
      _ = socket.events.failed()
      _ = socket.events.closed(EndCode.of(1006))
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
      _ = hosted.events.closed(EndCode.of(1000))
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

  "R157 an open that is interrupted after the host opened the WebSocket closes it, because nobody has it" in {
    val host = new TestHost
    for
      (open, socket) <- opening(host)
      // The host opens the socket, and the interrupt comes before the fiber that waits ran again.
      _ = socket.events.opened()
      _ <- open.interrupt
      result <- open.getResult
      _ <- settle()
    yield
      assert(result.isPanic)
      assert(socket.closes == 1)
  }

  "R157 a socket that its caller took and did not close ends with the scope of the caller" in {
    val host = new TestHost
    for
      open <- Scope.run {
        opened(host).map((_, hosted) => (hosted, hosted.closes))
      }
      (hosted, before) = open
    yield assert(before == 0 && hosted.closes == 1)
  }

  "R157 an interrupt that comes after the caller took the socket, and before it kept it, closes the WebSocket" in {
    val host = new TestHost
    for
      taken <- Fiber.Promise.init[Unit, Any]
      losing <- Fiber.initUnscoped(
        Scope.run(
          Abort.run[TransportFailure](
            new FetchTransport(host)
              .open(url, None)
              .map(_ => taken.completeUnitDiscard.andThen(Async.never[Unit]))
          )
        )
      )
      _ <- eventually(host.sockets.size)(_ == 1)
      socket = host.sockets.head
      _ = socket.events.opened()
      _ <- taken.get
      before = socket.closes
      _ <- losing.interruptAwait
      after <- eventually(socket.closes)(_ >= 1)
    yield assert(before == 0 && after == 1)
    end for
  }

  "R157 a host that makes no WebSocket fails the open, with nothing of what the host threw" in {
    val host = new TestHost(makesNoSocket = true)
    Abort.run[TransportFailure](new FetchTransport(host).open(url, None)).map { result =>
      assert(result == Result.fail(TransportFailure.NotOpened))
      assert(host.sockets.isEmpty)
    }
  }

  "R157 a write that the host refuses gives false and ends nothing" in {
    val host = new TestHost
    for
      (socket, hosted) <- opened(host)
      _ = hosted.sendFails = true
      refused <- socket.send("first")
      _ = hosted.sendFails = false
      written <- socket.send("second")
    yield
      assert(!refused && written)
      assert(hosted.sent.toVector == Vector("second") && hosted.closes == 0)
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
      _ = hosted.events.closed(EndCode.of(1005))
      _ <- socket.close
      again <- socket.receive
    yield
      assert(end == ClientSocketEvent.Closed(None) && again == end)
      assert(hosted.closes == 1)
  }

  "R157 a write waits while more than 1 MiB waits unsent, and is refused when the socket ends meanwhile" in
    Clock.withTimeControl { control =>
      val host = new TestHost
      for
        (socket, hosted) <- opened(host)
        _ = hosted.waiting = FetchTransport.WaitingLimit.count + 1
        slowed <- Fiber.initUnscoped(socket.send("item"))
        _ <- control.awaitPendingSleepers(1)
        _ <- control.advance(FetchTransport.WaitingLook, Duration.Zero)
        _ <- control.awaitPendingSleepers(1)
        early <- slowed.done
        heldBack = hosted.sent.toVector
        _ = hosted.waiting = FetchTransport.WaitingLimit.count
        _ <- control.advance(FetchTransport.WaitingLook, Duration.Zero)
        written <- slowed.get
        // Bun keeps the unsent amount of a socket that ended, so the life decides.
        _ = hosted.waiting = FetchTransport.WaitingLimit.count + 1
        stuck <- Fiber.initUnscoped(socket.send("never"))
        _ <- control.awaitPendingSleepers(1)
        _ = hosted.events.closed(EndCode.of(1006))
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

    var sendFails: Boolean = false

    def unsent: UnsentBytes = UnsentBytes.of(waiting)
    def send(text: String): Unit =
      if sendFails then throw new IllegalStateException("the host refused the write")
      else sent += text

    /** Node.js fires the error and the close of a socket that was connecting inside `close`. */
    def close(): Unit =
      closes += 1
      if eventsInClose then
        events.failed()
        events.closed(EndCode.of(1006))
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
      refuseSockets: Boolean = false,
      makesNoSocket: Boolean = false
  ) extends WebHost:
    val posts: ArrayBuffer[(HubUrl, Option[AccessToken])] = ArrayBuffer.empty
    val sockets: ArrayBuffer[TestSocket] = ArrayBuffer.empty

    def post(url: HubUrl, bearer: Option[AccessToken]): sjs.Promise[NegotiateHttpResponse] =
      posts += ((url, bearer))
      negotiate()

    def webSocket(url: HubUrl, events: WebSocketEvents): WebSocketHandle =
      // A host throws for a URL that it does not take.
      if makesNoSocket then
        throw new IllegalArgumentException("http://hub.test/chat?access_token=t")
      val socket = new TestSocket(url, events, eventsInClose)
      sockets += socket
      // A host fires no event before it gave the socket, so the refusal comes in a later turn.
      if refuseSockets then
        val _ = sjs.Promise.resolve[Unit](()).`then`[Unit] { _ =>
          events.failed()
          events.closed(EndCode.of(1006))
        }
      socket
  end TestHost
end FetchTransportTest
