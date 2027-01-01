package moonrockz.lander.signalr.client.wire

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.{
  AccessToken,
  Base64,
  HandshakeResponse,
  HubMessage,
  HubUrl,
  SizeLimit,
  Utf8
}
import moonrockz.lander.signalr.client.{
  ClientOptions,
  ClientSocket,
  ClientSocketEvent,
  ClientTransport,
  CloseCause,
  CloseInfo,
  HubConnection,
  NegotiateHttpResponse,
  TransportFailure
}
import moonrockz.lander.signalr.testkit.{Limits, Names, Tokens}
import moonrockz.lander.signalr.wire.{CloseCode, WebSocketWire}
import moonrockz.lander.signalr.wire.WebSocketWire.Decoded
import moonrockz.lander.testkit.must
import moonrockz.lander.testkit.Waits.{ends, eventually}

/** The client WebSocket over a link that the test holds the server side of (`R141`, `R152`). */
class WireSocketTest extends Test[Async]:
  private val url: HubUrl = Names.url("http://hub.test:5000/chat?id=abc")
  private val closeWait: TimeLimit = Limits.seconds(5)
  private val Big: SizeLimit = Limits.bytes(1 << 16)

  /** A source that gives the same byte each time, so a test knows the handshake key. */
  private object Sevens extends WireEntropy:
    def bytes(count: Int): Chunk[Byte] < Sync = Chunk.from(Array.fill[Byte](count)(7))

  private val keyText: String = Base64.encode(Chunk.from(Array.fill[Byte](16)(7)))

  private def ascii(text: String): Chunk[Byte] = Chunk.from(text.map(_.toByte).toArray)

  private val switched: Chunk[Byte] = ascii(
    "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
      s"Sec-WebSocket-Accept: ${WebSocketWire.acceptKey(keyText)}\r\n\r\n"
  )

  private def frame(opcode: Int, payload: Chunk[Byte], fin: Boolean = true): Chunk[Byte] =
    WebSocketWire.encode(opcode, payload, fin)

  private def text(value: String, fin: Boolean = true): Chunk[Byte] =
    frame(WebSocketWire.Text, Utf8.encode(value), fin)

  private def closeFrame(code: CloseCode): Chunk[Byte] =
    frame(WebSocketWire.Close, WebSocketWire.closePayload(code, ""))

  /** The frames the client wrote after its upgrade request, unmasked: opcode and payload. */
  private def clientFrames(link: MemoryLink): Vector[(Int, Chunk[Byte])] < Sync =
    link.written.map { writes =>
      writes.drop(1).map { bytes =>
        WebSocketWire.decode(bytes, 1 << 20, expectMasked = true) match
          case frame: Decoded.Frame => frame.opcode -> frame.payload
          case other => sys.error(s"The client wrote no whole masked frame: $other")
      }
    }

  private def start(
      link: MemoryLink,
      bearer: Option[AccessToken] = None,
      maxMessage: SizeLimit = Big
  ): Result[TransportFailure, ClientSocket] < (Scope & Async) =
    Abort.run[TransportFailure](
      WireSocket.open(link, url, bearer, Sevens, closeWait, maxMessage)
    )

  /** An open socket on a link whose server already answered the upgrade. */
  private def opened(maxMessage: SizeLimit = Big): (MemoryLink, ClientSocket) < (Scope & Async) =
    for
      link <- MemoryLink.init
      _ <- link.serverSends(switched)
      socket <- start(link, maxMessage = maxMessage)
    yield (link, must(socket))

  "R142 the upgrade request names the target, the host with its port, the key and the bearer token" in {
    for
      link <- MemoryLink.init
      _ <- link.serverSends(switched)
      _ <- start(link, bearer = Some(Tokens.access("t-ana")))
      writes <- link.written
    yield assert(
      new String(writes.head.toArray.map(b => (b & 0xff).toChar)) ==
        "GET /chat?id=abc HTTP/1.1\r\nHost: hub.test:5000\r\nUpgrade: websocket\r\n" +
        s"Connection: Upgrade\r\nSec-WebSocket-Key: $keyText\r\nSec-WebSocket-Version: 13\r\n" +
        "Authorization: Bearer t-ana\r\n\r\n"
    )
  }

  "R152 a message in two fragments is one text, and the next message follows it" in {
    for
      (link, socket) <- opened()
      _ <- link.serverSends(text("hel", fin = false))
      _ <- link.serverSends(frame(WebSocketWire.Continuation, Utf8.encode("lo")))
      _ <- link.serverSends(text("next"))
      first <- socket.receive
      second <- socket.receive
      closed <- link.isClosed
    yield
      assert(first == ClientSocketEvent.Text("hello"))
      assert(second == ClientSocketEvent.Text("next"))
      assert(!closed)
  }

  "R152 frames that arrive one byte at a time, also with the upgrade answer, read the same" in {
    val frames = text("ana é ", fin = false)
      .concat(frame(WebSocketWire.Continuation, Utf8.encode("😀")))
      .concat(text("next"))
    for
      link <- MemoryLink.init
      _ <- Kyo.foreachDiscard(switched.concat(frames).toSeq)(byte => link.serverSends(Chunk(byte)))
      socket <- start(link)
      first <- must(socket).receive
      second <- must(socket).receive
    yield
      assert(first == ClientSocketEvent.Text("ana é 😀"))
      assert(second == ClientSocketEvent.Text("next"))
  }

  "R152 a Ping between two fragments gets a Pong with its payload, and the message is whole" in {
    for
      (link, socket) <- opened()
      _ <- link.serverSends(text("hel", fin = false))
      _ <- link.serverSends(frame(WebSocketWire.Ping, Utf8.encode("p1")))
      _ <- link.serverSends(frame(WebSocketWire.Continuation, Utf8.encode("lo")))
      event <- socket.receive
      frames <- clientFrames(link)
    yield
      assert(event == ClientSocketEvent.Text("hello"))
      assert(frames == Vector(WebSocketWire.Pong -> Utf8.encode("p1")))
  }

  "R138 a text goes out as one masked text frame" in {
    for
      (link, socket) <- opened()
      sent <- socket.send("ana é 😀")
      frames <- clientFrames(link)
    yield
      assert(sent)
      assert(frames == Vector(WebSocketWire.Text -> Utf8.encode("ana é 😀")))
  }

  "R141 a Close frame of the server gets the same code back, ends the socket and frees the link" in {
    for
      (link, socket) <- opened()
      _ <- link.serverSends(closeFrame(CloseCode.GoingAway))
      event <- socket.receive
      again <- socket.receive
      sent <- socket.send("late")
      frames <- clientFrames(link)
      closed <- link.isClosed
    yield
      assert(event == ClientSocketEvent.Closed(Some(1001)))
      assert(again == ClientSocketEvent.Closed(Some(1001)))
      assert(!sent)
      assert(
        frames == Vector(WebSocketWire.Close -> WebSocketWire.closePayload(CloseCode.GoingAway, ""))
      )
      assert(closed)
  }

  "R141 a close sends the Close frame and ends when the server answers, before the close wait" in
    Clock.withTimeControl { control =>
      for
        (link, socket) <- opened()
        reader <- Fiber.initUnscoped(socket.receive)
        closer <- Fiber.initUnscoped(socket.close)
        frames <- eventually(clientFrames(link))(_.nonEmpty)
        _ <- control.awaitPendingSleepers(1)
        early <- closer.done
        _ <- link.serverSends(closeFrame(CloseCode.Normal))
        _ <- closer.get
        event <- reader.get
        closed <- link.isClosed
      yield
        assert(
          frames == Vector(WebSocketWire.Close -> WebSocketWire.closePayload(CloseCode.Normal, ""))
        )
        assert(!early)
        assert(event == ClientSocketEvent.Closed(Some(1000)))
        assert(closed)
    }

  "R152 a close whose server never answers ends at the close wait, and the socket reports its end to each reader" in
    Clock.withTimeControl { control =>
      for
        (link, socket) <- opened()
        reader <- Fiber.initUnscoped(socket.receive)
        closer <- Fiber.initUnscoped(socket.close)
        _ <- control.awaitPendingSleepers(1)
        _ <- control.advance(4999.millis, Duration.Zero)
        before <- closer.done
        _ <- control.advance(1.millis, Duration.Zero)
        _ <- closer.get
        event <- reader.get
        again <- socket.receive
        _ <- socket.close
        closed <- link.isClosed
      yield
        assert(!before)
        assert(event == ClientSocketEvent.Closed(None))
        assert(again == ClientSocketEvent.Closed(None))
        assert(closed)
    }

  "R141 a close toward a server that reads nothing ends at the close wait and frees the link" in
    Clock.withTimeControl { control =>
      for
        (link, socket) <- opened()
        _ <- link.stall
        closer <- Fiber.initUnscoped(socket.close)
        _ <- control.awaitPendingSleepers(1)
        _ <- control.advance(5.seconds, Duration.Zero)
        _ <- closer.get
        event <- socket.receive
        closed <- link.isClosed
      yield
        assert(event == ClientSocketEvent.Closed(None))
        assert(closed)
    }

  "R141 a connection that ends with no Close frame ends the socket with no code" in {
    for
      (link, socket) <- opened()
      _ <- link.serverSends(text("hel", fin = false))
      _ <- link.serverDrops
      event <- socket.receive
      closed <- link.isClosed
    yield
      assert(event == ClientSocketEvent.Closed(None))
      assert(closed)
  }

  "R143 a binary message ends the socket with the close code 1003" in {
    for
      (link, socket) <- opened()
      _ <- link.serverSends(frame(WebSocketWire.Binary, Chunk[Byte](1, 2, 3)))
      event <- socket.receive
      frames <- clientFrames(link)
      closed <- link.isClosed
    yield
      assert(event == ClientSocketEvent.Closed(Some(1003)))
      assert(
        frames == Vector(
          WebSocketWire.Close -> WebSocketWire.closePayload(CloseCode.UnsupportedData, "")
        )
      )
      assert(closed)
  }

  "R152 fragments that pass the message bound together end the socket with the close code 1009" in {
    for
      (link, socket) <- opened(maxMessage = Limits.bytes(8))
      _ <- link.serverSends(text("12345", fin = false))
      _ <- link.serverSends(frame(WebSocketWire.Continuation, Utf8.encode("6789")))
      event <- socket.receive
      frames <- clientFrames(link)
    yield
      assert(event == ClientSocketEvent.Closed(Some(1009)))
      assert(
        frames == Vector(
          WebSocketWire.Close -> WebSocketWire.closePayload(CloseCode.MessageTooBig, "")
        )
      )
  }

  "R141 a masked frame from the server ends the socket with the close code 1002" in {
    for
      (link, socket) <- opened()
      _ <- link.serverSends(
        WebSocketWire.encode(
          WebSocketWire.Text,
          Utf8.encode("x"),
          maskKey = Present(Chunk[Byte](1, 2, 3, 4))
        )
      )
      event <- socket.receive
    yield assert(event == ClientSocketEvent.Closed(Some(1002)))
  }

  "R136 an answer with another status than 101 is a rejected upgrade with that status, and the link is freed" in {
    for
      link <- MemoryLink.init
      _ <- link.serverSends(ascii("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n"))
      result <- start(link)
      closed <- link.isClosed
    yield
      assert(result == Result.fail(TransportFailure.Rejected(Some(404))))
      assert(closed)
  }

  "R135 an answer with a wrong accept key fails with the name of the rule and no byte of the request" in {
    val wrong = ascii(
      "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
        "Sec-WebSocket-Accept: AAAAAAAAAAAAAAAAAAAAAAAAAAA=\r\n\r\n"
    )
    for
      link <- MemoryLink.init
      _ <- link.serverSends(wrong)
      result <- start(link, bearer = Some(Tokens.access("t-ana")))
      closed <- link.isClosed
    yield
      assert(result == Result.fail(TransportFailure.Malformed("Upgrade.AcceptKey")))
      assert(closed)
  }

  "R136 a connection that ends before the answer is an unreachable server" in {
    for
      link <- MemoryLink.init
      _ <- link.serverSends(ascii("HTTP/1.1 101 Switching"))
      _ <- link.serverDrops
      result <- start(link)
      closed <- link.isClosed
    yield
      assert(result == Result.fail(TransportFailure.Unreachable("ConnectionClosed")))
      assert(closed)
  }

  "R136 an interrupt of the fiber that waits for the answer frees the link" in {
    for
      link <- MemoryLink.init
      opening <- Fiber.initUnscoped(start(link))
      _ <- eventually(link.written)(_.nonEmpty)
      _ <- opening.interruptAwait
      closed <- link.isClosed
    yield assert(closed)
  }
  "R135 a token with a character beyond ASCII fails the open before any byte is written, and frees the link" in {
    for
      link <- MemoryLink.init
      result <- start(link, bearer = Some(Tokens.access("a\u010d\u010aX-Evil:\u0120b")))
      writes <- link.written
      closed <- link.isClosed
    yield
      assert(result == Result.fail(TransportFailure.Malformed("Upgrade.RequestText")))
      assert(writes.isEmpty)
      assert(closed)
  }

  "R152 a read that is interrupted between two fragments ends the socket for the next read" in {
    for
      (link, socket) <- opened()
      before <- link.takeCount
      _ <- link.serverSends(text("hel", fin = false))
      reader <- Fiber.initUnscoped(socket.receive)
      // The reader took the first fragment and waits for more.
      _ <- eventually(link.takeCount)(_ >= before + 2)
      _ <- reader.interruptAwait
      _ <- link.serverSends(frame(WebSocketWire.Continuation, Utf8.encode("lo")))
      event <- socket.receive
      closed <- link.isClosed
    yield
      assert(event == ClientSocketEvent.Closed(None))
      assert(closed)
  }

  "R138 each frame of the client has a masking key of its own, from the random source" in {
    for
      calls <- AtomicInt.init(0)
      counting = new WireEntropy:
        def bytes(count: Int): Chunk[Byte] < Sync =
          calls.incrementAndGet.map(call => Chunk.from(Array.fill[Byte](count)(call.toByte)))
      link <- MemoryLink.init
      nonce = Base64.encode(Chunk.from(Array.fill[Byte](16)(1)))
      _ <- link.serverSends(
        ascii(
          "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            s"Sec-WebSocket-Accept: ${WebSocketWire.acceptKey(nonce)}\r\n\r\n"
        )
      )
      socket <- Abort.run[TransportFailure](
        WireSocket.open(link, url, None, counting, closeWait, Big)
      )
      _ <- must(socket).send("a")
      _ <- must(socket).send("b")
      writes <- link.written
    yield
      // Bytes 2 to 5 of a short masked frame are its key. The handshake took the first call.
      val keys = writes.drop(1).map(bytes => bytes.slice(2, 6))
      assert(keys == Vector(Chunk.from(Array.fill[Byte](4)(2)), Chunk.from(Array.fill[Byte](4)(3))))
  }

  "R138 a random source that gives a key of another length writes no frame" in {
    val short = new WireEntropy:
      def bytes(count: Int): Chunk[Byte] < Sync =
        if count == 16 then Chunk.from(Array.fill[Byte](16)(7))
        else Chunk.from(Array.fill[Byte](3)(7))
    for
      link <- MemoryLink.init
      _ <- link.serverSends(switched)
      socket <- Abort.run[TransportFailure](WireSocket.open(link, url, None, short, closeWait, Big))
      sent <- must(socket).send("a")
      writes <- link.written
    yield
      assert(!sent)
      assert(writes.length == 1)
  }

  "R141 a Close frame with no code ends the socket with the code 1005 and gets a Close frame with no code back" in {
    for
      (link, socket) <- opened()
      _ <- link.serverSends(frame(WebSocketWire.Close, Chunk.empty))
      event <- socket.receive
      frames <- clientFrames(link)
    yield
      assert(event == ClientSocketEvent.Closed(Some(1005)))
      assert(frames == Vector(WebSocketWire.Close -> Chunk.empty[Byte]))
  }

  "R141 two closes at once send one Close frame and both end at the close wait" in
    Clock.withTimeControl { control =>
      for
        (link, socket) <- opened()
        first <- Fiber.initUnscoped(socket.close)
        second <- Fiber.initUnscoped(socket.close)
        // The timer of a close is set before its work starts, so the frame is waited for too.
        _ <- eventually(clientFrames(link))(_.nonEmpty)
        _ <- control.awaitPendingSleepers(2)
        _ <- control.advance(5.seconds, Duration.Zero)
        _ <- first.get
        _ <- second.get
        frames <- clientFrames(link)
        closed <- link.isClosed
      yield
        assert(
          frames == Vector(WebSocketWire.Close -> WebSocketWire.closePayload(CloseCode.Normal, ""))
        )
        assert(closed)
    }

  "R141 an interrupt of a close frees the link, and the socket reports its end" in
    Clock.withTimeControl { control =>
      for
        (link, socket) <- opened()
        closer <- Fiber.initUnscoped(socket.close)
        _ <- control.awaitPendingSleepers(1)
        _ <- closer.interruptAwait
        event <- socket.receive
        sent <- socket.send("late")
        closed <- link.isClosed
      yield
        assert(event == ClientSocketEvent.Closed(None))
        assert(!sent)
        assert(closed)
    }

  "R141 a scope that ends with an open socket frees the link at once, with no Close frame" in
    Clock.withTimeControl { _ =>
      for
        link <- Scope.run(opened().map((link, _) => link))
        frames <- clientFrames(link)
        closed <- link.isClosed
      yield
        assert(frames.isEmpty)
        assert(closed)
    }

  "R141 a close after the Close frame of the server waits for nothing" in
    Clock.withTimeControl { _ =>
      for
        (link, socket) <- opened()
        _ <- link.serverSends(closeFrame(CloseCode.Normal))
        _ <- socket.receive
        _ <- socket.close
        closed <- link.isClosed
      yield assert(closed)
    }

  /** A hub connection over `link`, whose server accepted the handshake. */
  private def connected(link: MemoryLink): HubConnection < (Scope & Async) =
    val transport = new ClientTransport:
      val headerAuthorization: Boolean = true
      def negotiate(
          url: HubUrl,
          bearer: Option[AccessToken]
      ): NegotiateHttpResponse < (Async & Abort[TransportFailure]) =
        Abort.fail(TransportFailure.NotOpened)
      def open(
          url: HubUrl,
          bearer: Option[AccessToken]
      ): ClientSocket < (Scope & Async & Abort[TransportFailure]) =
        WireSocket.open(link, url, bearer, Sevens, closeWait, Big)
    for
      _ <- link.serverSends(switched)
      _ <- link.serverSends(text(HandshakeResponse.Accepted.toFrame.text))
      started <- Abort.run(
        HubConnection.connect(url, options = ClientOptions(skipNegotiation = true))(using transport)
      )
      connection = must(started)
    yield connection
  end connected

  "R141 a connection that the server ends with a Close message reports its end when the Close frame of the server comes, before the close wait" in
    Clock.withTimeControl { control =>
      val restart = HubMessage.Close(Some("restart"), allowReconnect = true)
      for
        link <- MemoryLink.init
        connection <- connected(link)
        waiter <- Fiber.init(connection.closed)
        _ <- link.serverSends(text(restart.toFrame.text))
        // The client writes its handshake request and then its Close frame.
        frames <- eventually(clientFrames(link))(_.exists(_._1 == WebSocketWire.Close))
        early <- waiter.done
        _ <- link.serverSends(closeFrame(CloseCode.Normal))
        // The clock stands still, so a connection that sits out the close wait does not end here.
        ended <- ends(waiter)
        // Such a connection ends now, and the test fails and does not hang.
        _ <- control.advance(closeWait.toKyoDuration, Duration.Zero)
        info <- waiter.get
        freed <- link.isClosed
      yield
        assert(frames.lastOption.exists(_._1 == WebSocketWire.Close))
        assert(!early)
        assert(ended)
        assert(info == CloseInfo(CloseCause.ServerClosed, Some("restart"), allowReconnect = true))
        assert(freed)
      end for
    }

  "R141 a close code is a number that a Close frame may hold, so an opcode and the no-status mark are none" in {
    assert(CloseCode.of(WebSocketWire.Close).isEmpty)
    assert(CloseCode.of(WebSocketWire.NoStatus).isEmpty)
    assert(CloseCode.of(1006).isEmpty)
    assert(CloseCode.of(1000) == Present(CloseCode.Normal))
    assert(CloseCode.of(4000).map(_.value) == Present(4000))
    assert(CloseStatus.ofFrame(Absent) == CloseStatus.NoCode)
    assert(
      CloseStatus.ofFrame(CloseCode.of(1009)) == CloseStatus.Code(CloseCode.MessageTooBig)
    )
  }
end WireSocketTest
