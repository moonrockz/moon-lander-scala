package moonrockz.lander.signalr.server.wire

import kyo.{Hub as _, *}
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.{Codec, HttpRequest, HttpResponse}
import moonrockz.lander.signalr.server.*
import moonrockz.lander.signalr.testkit.{Limits, Messages, Names}
import moonrockz.lander.signalr.wire.{CloseCode, WebSocketWire}
import moonrockz.lander.testkit.Waits.{ends, eventually, settle}
import moonrockz.lander.testkit.must

/** The listener loop of one connection over an in-memory link (`R129`, `R130`, `R603`): requests
  * one after another, the WebSocket of an upgrade, and every time limit on a virtual clock, one
  * millisecond before the limit and at it. It runs on JVM, Scala.js, and Scala Native.
  */
class ConnectionLoopTest extends Test[Async]:
  import WebSocketWire.{Decoded, encode}

  private val chat: EndpointPath = Names.path("/chat")
  private val limit: TimeLimit = SignalRTimeDefaults.HandshakeTimeout
  private val Key: Chunk[Byte] = Chunk.from(Array[Byte](0x37, 0xfa.toByte, 0x21, 0x3d))
  private val Big: Int = 64 * 1024 * 1024
  private val Kib = 1024
  private val Mib = 1024 * 1024
  private val HeadEnd = "\r\n\r\n"

  private val add: HubMethod[(Int, Int), Int] =
    HubMethod.call(Names.method("add"), Arguments.args2(Codec.int, Codec.int), Codec.int)

  private def hub(gone: AtomicRef[Vector[DisconnectCause]]): Hub = must(
    for
      contract <- HubContract.create(Names.hub("chat")).server(add)
      bound <- Hub.bind(contract).on(add)((_, numbers) => numbers._1 + numbers._2)
      built <- bound.onDisconnected((_, cause) => gone.updateAndGet(_ :+ cause).unit).build
    yield built
  )

  /** A fallback that answers `/bytes/<count>` with that many bytes. */
  private val pages: HttpRequest => HttpResponse < (Async & Abort[Throwable]) = request =>
    val size = request.path.stripPrefix("/bytes/").toIntOption.getOrElse(0)
    must[HttpResponseError, HttpResponse](
      HttpResponse.make(
        200,
        Vector("Content-Type" -> "application/octet-stream"),
        Chunk.from(new Array[Byte](size))
      )
    )

  /** One served connection: the client side of its link, the fiber of its loop, and the disconnects
    * the hub saw.
    */
  final private class Served(
      val link: MemoryByteLink,
      val loop: Fiber[Unit, Any],
      val gone: AtomicRef[Vector[DisconnectCause]],
      val endpoint: HubEndpoint
  )

  private def serve(
      configure: ServerOptions => ServerOptions = identity,
      listener: ListenerOptions = ListenerOptions()
  ): Served < (Scope & Async) =
    for
      gone <- AtomicRef.init(Vector.empty[DisconnectCause])
      options = configure(ServerOptions(chat, fallback = Some(pages)))
      endpoint <- HubEndpoint.start(
        hub(gone),
        options,
        Entropy.fixed(Chunk.from(Array.fill[Byte](16)(7)))
      )
      link <- MemoryByteLink.init
      loop <- Fiber.init(ConnectionLoop.run(link, endpoint, listener, limit))
    yield new Served(link, loop, gone, endpoint)

  private def text(bytes: Chunk[Byte]): String = new String(
    bytes.toArray.map(b => (b & 0xff).toChar)
  )

  private def get(path: String, connection: String = "keep-alive"): String =
    s"GET $path HTTP/1.1\r\nHost: hub.test\r\nConnection: $connection$HeadEnd"

  private val Upgrade: String =
    "GET /chat HTTP/1.1\r\nHost: hub.test\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
      "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"

  private def clientText(
      value: String,
      fin: Boolean = true,
      opcode: Int = WebSocketWire.Text
  ): Chunk[Byte] =
    encode(opcode, Utf8.encode(value), fin, Present(Key))

  private def invoke(id: String, a: Int, b: Int): String =
    Messages
      .invoke(Names.invocation(id), add.name, HubValue.Int64(a), HubValue.Int64(b))
      .toFrame
      .text

  /** The frames the listener wrote after the `101` response. */
  private def frames(output: Chunk[Byte]): Vector[Decoded.Frame] =
    val head = text(output).indexOf(HeadEnd)
    def loop(rest: Chunk[Byte], seen: Vector[Decoded.Frame]): Vector[Decoded.Frame] =
      WebSocketWire.decode(rest, Big, expectMasked = false) match
        case frame: Decoded.Frame => loop(rest.drop(frame.length), seen :+ frame)
        case _ => seen
    if head < 0 then Vector.empty else loop(output.drop(head + HeadEnd.length), Vector.empty)

  /** The hub protocol texts in the text frames of the listener, with no record separator. */
  private def hubTexts(output: Chunk[Byte]): Vector[String] =
    frames(output)
      .filter(_.opcode == WebSocketWire.Text)
      .flatMap(frame => Utf8.decode(frame.payload).toVector)
      .flatMap(_.split(Framing.RecordSeparator).toVector)
      .filter(_.nonEmpty)

  private def closeCode(output: Chunk[Byte]): Option[Int] =
    frames(output).collectFirst {
      case frame if frame.opcode == WebSocketWire.Close && frame.payload.length >= 2 =>
        ((frame.payload(0) & 0xff) << 8) | (frame.payload(1) & 0xff)
    }

  /** Upgrade the connection and complete the hub handshake. */
  private def attach(served: Served): Unit < Async =
    for
      _ <- served.link.send(Upgrade)
      _ <- served.link.send(clientText(HandshakeRequest.JsonV1.toFrame.text))
      _ <- eventually(served.link.output)(output => hubTexts(output).contains("{}"))
    yield ()

  private def completion(id: String, sum: Int): String =
    Messages.result(Names.invocation(id), HubValue.Int64(sum)).toJsonText

  // ---- R129: requests -------------------------------------------------------------------------

  "R129 a writer that is interrupted while it waits lets the next writer in only after the first one ended" in {
    for
      lock <- WriteLock.init
      order <- AtomicRef.init(Vector.empty[String])
      started <- Fiber.Promise.init[Unit, Any]
      gate <- Fiber.Promise.init[Unit, Any]
      first <- Fiber.initUnscoped(
        lock.run(
          started.completeUnitDiscard
            .andThen(gate.get)
            .andThen(order.updateAndGet(_ :+ "first").unit)
        )
      )
      _ <- started.get
      second <- Fiber.initUnscoped(lock.run(order.updateAndGet(_ :+ "second").unit))
      _ <- settle()
      third <- Fiber.initUnscoped(lock.run(order.updateAndGet(_ :+ "third").unit))
      _ <- settle()
      _ <- second.interruptAwait
      _ <- settle()
      early <- order.get
      _ <- gate.completeUnitDiscard
      _ <- first.get
      _ <- third.get
      all <- order.get
    yield
      assert(early.isEmpty)
      assert(all == Vector("first", "third"))
    end for
  }

  "R129 one connection serves its requests in order, also when they arrive in one read, and close ends it" in
    Scope.run {
      for
        served <- serve()
        _ <- served.link.send(get("/bytes/3") + get("/bytes/5"))
        _ <- served.link.send(get("/bytes/7", connection = "close"))
        _ <- served.loop.get
        output <- served.link.output
        closed <- served.link.isClosed
      yield
        val lengths =
          text(output).split("\r\n").toVector.filter(_.startsWith("content-length")).map(_.drop(16))
        assert(lengths == Vector("3", "5", "7"))
        assert(text(output).split("HTTP/1.1 200 OK").length == 4)
        assert(text(output).contains("connection: close"))
        assert(closed)
    }

  "R129 a HEAD response has the head of the GET response and no body" in
    Scope.run {
      for
        served <- serve()
        _ <- served.link.send(s"HEAD /bytes/9 HTTP/1.1\r\nHost: hub.test\r\n\r\n")
        _ <- served.link.send(get("/bytes/9", connection = "close"))
        _ <- served.loop.get
        output <- served.link.output
      yield
        val responses = text(output).split("HTTP/1.1 200 OK").toVector.drop(1)
        assert(responses.length == 2)
        assert(responses.forall(_.contains("content-length: 9\r\n")))
        assert(responses(0).endsWith(HeadEnd))
        assert(
          responses(1).length == responses(0).length - "keep-alive".length + "close".length + 9
        )
    }

  "R129 a request body is read and dropped, and the next request is served" in
    Scope.run {
      for
        served <- serve()
        _ <- served.link.send(
          "POST /bytes/2 HTTP/1.1\r\nHost: hub.test\r\nContent-Length: 5\r\n\r\nhel"
        )
        _ <- served.link.send("lo" + get("/bytes/4", connection = "close"))
        _ <- served.loop.get
        output <- served.link.output
      yield
        val lengths =
          text(output).split("\r\n").toVector.filter(_.startsWith("content-length")).map(_.drop(16))
        assert(lengths == Vector("2", "4"))
    }

  "R129 a malformed request gets 400 and its connection is closed" in
    Scope.run {
      def refused(request: String): (String, Boolean) < (Scope & Async) =
        for
          served <- serve()
          _ <- served.link.send(request + get("/bytes/1"))
          _ <- served.link.endInput
          _ <- served.loop.get
          output <- served.link.output
          closed <- served.link.isClosed
        yield (text(output), closed)
      for
        noVersion <- refused("GET /chat\r\nHost: hub.test\r\n\r\n")
        folded <- refused("GET /chat HTTP/1.1\r\nHost: hub.test\r\nX-A: 1\r\n folded\r\n\r\n")
        lengths <- refused(
          "POST /chat HTTP/1.1\r\nHost: hub.test\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n"
        )
      yield
        val expected = text(Http1.refusal(400))
        assert(noVersion == (expected, true))
        assert(folded == (expected, true))
        assert(lengths == (expected, true))
    }

  "R129 a body beyond the bound gets 413 from the head alone, and the connection is closed" in
    Scope.run {
      for
        served <- serve()
        _ <- served.link.send(
          "POST /bytes/1 HTTP/1.1\r\nHost: hub.test\r\nContent-Length: 1000000\r\n\r\n"
        )
        // The answer comes while the input is still open.
        output <- eventually(served.link.output)(_.nonEmpty)
        _ <- served.link.endInput
        _ <- served.loop.get
        closed <- served.link.isClosed
      yield
        assert(text(output) == text(Http1.refusal(413)))
        assert(closed)
    }

  "R129 a client that ends its input ends the connection with no response" in
    Scope.run {
      for
        served <- serve()
        _ <- served.link.send("GET /bytes/1 HTTP/1.1\r\nHost: hub")
        _ <- served.link.endInput
        _ <- served.loop.get
        written <- served.link.outputLength
        closed <- served.link.isClosed
      yield assert(written == 0L && closed)
    }

  // ---- R129: the WebSocket --------------------------------------------------------------------

  "R129 an upgrade gets 101 with the accept key, and an invocation gets its Completion" in
    Scope.run {
      for
        served <- serve()
        _ <- attach(served)
        _ <- served.link.send(clientText(invoke("1", 1, 2)))
        output <- eventually(served.link.output)(output => hubTexts(output).length >= 2)
      yield
        assert(text(output).startsWith(text(Http1.switchingProtocols("dGhlIHNhbXBsZSBub25jZQ=="))))
        assert(hubTexts(output) == Vector("{}", completion("1", 3)))
    }

  "R129 a message in three fragments with a Ping between them gets a Pong and is handled once" in
    Scope.run {
      for
        served <- serve()
        _ <- attach(served)
        message = invoke("1", 20, 22)
        _ <- served.link.send(clientText(message.take(10), fin = false))
        _ <- served.link.send(
          encode(WebSocketWire.Ping, Utf8.encode("are you there"), maskKey = Present(Key))
        )
        _ <- served.link.send(
          clientText(message.slice(10, 25), fin = false, opcode = WebSocketWire.Continuation)
        )
        _ <- served.link.send(clientText(message.drop(25), opcode = WebSocketWire.Continuation))
        _ <- served.link.send(clientText(invoke("2", 1, 1)))
        output <- eventually(served.link.output)(output => hubTexts(output).length >= 3)
      yield
        val pongs = frames(output).filter(_.opcode == WebSocketWire.Pong)
        assert(pongs.map(_.payload) == Vector(Utf8.encode("are you there")))
        assert(hubTexts(output) == Vector("{}", completion("1", 42), completion("2", 2)))
    }

  "R129 two hub messages in one WebSocket message are handled in order" in
    Scope.run {
      for
        served <- serve()
        _ <- attach(served)
        _ <- served.link.send(clientText(invoke("1", 1, 2) + invoke("2", 3, 4)))
        output <- eventually(served.link.output)(output => hubTexts(output).length >= 3)
      yield assert(hubTexts(output) == Vector("{}", completion("1", 3), completion("2", 7)))
    }

  "R129 an unmasked frame closes the connection with the close code 1002, and the hub gets a disconnect" in
    Scope.run {
      for
        served <- serve()
        _ <- attach(served)
        _ <- served.link.send(encode(WebSocketWire.Text, Utf8.encode(invoke("1", 1, 2))))
        // The client answers the Close frame of the listener, which ends the connection.
        _ <- eventually(served.link.output)(output => closeCode(output).isDefined)
        _ <- served.link.send(
          encode(
            WebSocketWire.Close,
            WebSocketWire.closePayload(CloseCode.ProtocolError, ""),
            maskKey = Present(Key)
          )
        )
        _ <- served.link.endInput
        _ <- served.loop.get
        output <- served.link.output
        gone <- eventually(served.gone.get)(_.nonEmpty)
      yield
        assert(closeCode(output) == Some(WebSocketWire.ProtocolError))
        assert(hubTexts(output) == Vector("{}"))
        assert(gone.length == 1)
    }

  "R129 fragments that pass the WebSocket message bound close the connection with the close code 1009" in
    Scope.run {
      val bound = ListenerOptions(maxWebSocketMessage = Limits.bytes(40 * Kib))
      for
        served <- serve(listener = bound)
        _ <- attach(served)
        _ <- served.link.send(clientText("a" * (30 * Kib), fin = false))
        _ <- served.link.send(clientText("a" * (10 * Kib + 1), opcode = WebSocketWire.Continuation))
        output <- eventually(served.link.output)(output => closeCode(output).isDefined)
        _ <- served.link.endInput
        _ <- served.loop.get
      yield assert(closeCode(output) == Some(WebSocketWire.MessageTooBig))
    }

  "R129 a Close frame of the client is echoed with its code, and the connection ends" in
    Scope.run {
      for
        served <- serve()
        _ <- attach(served)
        _ <- served.link.send(
          encode(
            WebSocketWire.Close,
            WebSocketWire.closePayload(CloseCode.Normal, "bye"),
            maskKey = Present(Key)
          )
        )
        _ <- served.loop.get
        output <- served.link.output
        closed <- served.link.isClosed
        gone <- eventually(served.gone.get)(_.nonEmpty)
      yield
        assert(closeCode(output) == Some(1000))
        assert(closed)
        assert(gone.length == 1)
    }

  // ---- R130: time limits ----------------------------------------------------------------------

  "R130 a client that does not send its body is closed at the handshake timeout, also when admission denies it" in
    Clock.withTimeControl { control =>
      Scope.run {
        def stalled(
            configure: ServerOptions => ServerOptions
        ): (Boolean, Boolean, Long) < (Scope & Async) =
          for
            served <- serve(configure)
            _ <- served.link.send(
              "POST /chat/negotiate HTTP/1.1\r\nHost: hub.test\r\nContent-Length: 1000\r\n\r\n"
            )
            // The bound on a request is armed before its first read, so a wait for input proves it.
            _ <- eventually(served.link.waitsForInput)(_ >= 1)
            _ <- settle()
            _ <- control.advance(14999.millis, Duration.Zero)
            _ <- settle()
            early <- served.link.isClosed
            _ <- control.advance(1.millis, Duration.Zero)
            _ <- served.loop.get
            closed <- served.link.isClosed
            written <- served.link.outputLength
          yield (early, closed, written)
        for
          admitted <- stalled(identity)
          denied <- stalled(_.copy(admit = _ => RequestAdmission.Deny("no")))
        yield
          assert(admitted == (false, true, 0L))
          assert(denied == (false, true, 0L))
      }
    }

  "R130 a connection that sends nothing is closed at the handshake timeout, not one millisecond before" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          served <- serve()
          _ <- eventually(served.link.waitsForInput)(_ >= 1)
          _ <- settle()
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- settle()
          early <- served.link.isClosed
          _ <- control.advance(1.millis, Duration.Zero)
          _ <- served.loop.get
          closed <- served.link.isClosed
        yield assert(!early && closed)
      }
    }

  "R130 a connection that sends nothing after a response is closed one handshake timeout after that response" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          served <- serve()
          _ <- eventually(served.link.waitsForInput)(_ >= 1)
          _ <- control.advance(5.seconds, Duration.Zero)
          _ <- served.link.send(get("/bytes/3"))
          _ <- eventually(served.link.outputLength)(_ > 0L)
          // The second wait for input is the wait for the next request, with a bound of its own.
          _ <- eventually(served.link.waitsForInput)(_ >= 2)
          _ <- settle()
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- settle()
          early <- served.link.isClosed
          _ <- control.advance(1.millis, Duration.Zero)
          _ <- served.loop.get
          closed <- served.link.isClosed
        yield assert(!early && closed)
      }
    }

  "R130 a client that does not take the next 64 KiB of a response is closed at the handshake timeout" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          served <- serve()
          _ <- served.link.stall
          _ <- served.link.send(get("/bytes/" + (4 * Mib)))
          // The bound on a write is armed before the write starts.
          _ <- eventually(served.link.waitsForOutput)(_ >= 1)
          _ <- settle()
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- settle()
          early <- served.link.isClosed
          _ <- control.advance(1.millis, Duration.Zero)
          _ <- served.loop.get
          closed <- served.link.isClosed
          written <- served.link.outputLength
        yield
          assert(!early && closed)
          assert(written < 4L * Mib)
      }
    }

  "R130 a client that starts to read one millisecond before the handshake timeout reads the full 8 MiB" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          served <- serve()
          _ <- served.link.stall
          _ <- served.link.send(get("/bytes/" + (8 * Mib), connection = "close"))
          _ <- eventually(served.link.waitsForOutput)(_ >= 1)
          _ <- settle()
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- served.link.resume
          _ <- served.loop.get
          output <- served.link.output
        yield
          val head = text(output.take(512)).indexOf(HeadEnd) + HeadEnd.length
          assert(text(output.take(512)).startsWith("HTTP/1.1 200 OK"))
          assert(output.length - head == 8 * Mib)
      }
    }

  "R130 a WebSocket client that does not read is closed at the handshake timeout, and the hub gets a disconnect" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          served <- serve()
          _ <- attach(served)
          _ <- served.link.stall
          _ <- served.link.send(clientText(invoke("1", 1, 2)))
          _ <- eventually(served.link.waitsForOutput)(_ >= 1)
          _ <- settle()
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- settle()
          early <- served.link.isClosed
          before <- served.gone.get
          _ <- control.advance(1.millis, Duration.Zero)
          _ <- eventually(served.link.isClosed)(identity)
          closed <- served.link.isClosed
          gone <- eventually(served.gone.get)(_.nonEmpty)
          output <- served.link.output
          // The loop ends with no failure: the write that passed its limit left the link usable
          // for the close that follows.
          _ <- served.loop.get
        yield
          assert(!early && before.isEmpty)
          assert(closed)
          assert(gone.length == 1)
          assert(hubTexts(output) == Vector("{}"))
      }
    }

  "R125 a stop ends the socket of a client that does not read at the close grace, with no wait for the handshake timeout" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          // The write that waits for the client has the handshake timeout of fifteen seconds. The
          // close grace is five seconds, so only the grace can end the socket this early.
          served <- serve()
          _ <- attach(served)
          _ <- served.link.stall
          _ <- served.link.send(clientText(invoke("1", 1, 2)))
          _ <- eventually(served.link.waitsForOutput)(_ >= 1)
          _ <- settle()
          stop <- Fiber.init(served.endpoint.stop(Limits.seconds(1)))
          _ <- eventually(served.endpoint.draining)(identity)
          // The timer of the grace is set before the stop waits for the session.
          _ <- eventually(served.endpoint.closeWaits)(_ >= 1)
          _ <- control.advance(4999.millis, Duration.Zero)
          _ <- settle()
          early <- stop.done
          _ <- control.advance(1.millis, Duration.Zero)
          onTime <- ends(stop)
          closed <- eventually(served.link.isClosed)(identity)
          _ <- served.loop.get
          gone <- served.gone.get
        yield
          assert(gone.length == 1 && !early)
          assert(onTime)
          assert(closed)
      }
    }

  "R129 after its own Close frame the listener waits for the Close frame of the client, for the handshake timeout at most" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          served <- serve()
          _ <- attach(served)
          _ <- settle()
          waits <- served.link.waitsForInput
          // A binary message breaks the hub protocol, so the server closes the WebSocket.
          _ <- served.link.send(
            encode(WebSocketWire.Binary, Chunk.from(Array[Byte](1, 2, 3)), maskKey = Present(Key))
          )
          output <- eventually(served.link.output)(output => closeCode(output).isDefined)
          _ <- eventually(served.gone.get)(_.nonEmpty)
          // After the binary message the session reads once more, and the wait for the Close frame
          // of the client is the read after that. Its time limit is set before that read starts.
          _ <- eventually(served.link.waitsForInput)(_ >= waits + 2)
          _ <- settle()
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- settle()
          early <- served.link.isClosed
          _ <- control.advance(1.millis, Duration.Zero)
          _ <- served.loop.get
          closed <- served.link.isClosed
        yield
          assert(hubTexts(output).lastOption.exists(_.contains("\"type\":7")))
          assert(!early)
          assert(closed)
        end for
      }
    }

  /** Refuse the client that `refuse` makes break a rule, let it send more, and give whether its
    * connection was closed at each step: as it still sends, one millisecond before the linger time,
    * and at it.
    */
  private def lingers(listener: ListenerOptions)(
      refuse: Served => Unit < Async
  ): (Boolean, Boolean, Boolean) < (Scope & Async) =
    Clock.withTimeControl { control =>
      for
        served <- serve(listener = listener)
        _ <- refuse(served)
        _ <- settle()
        waits <- served.link.waitsForInput
        _ <- served.link.send(Chunk.from(new Array[Byte](64 * Kib)))
        // The listener took those bytes and waits for more.
        _ <- eventually(served.link.waitsForInput)(_ > waits)
        sending <- served.link.isClosed
        _ <- control.advance(1999.millis, Duration.Zero)
        _ <- settle()
        early <- served.link.isClosed
        _ <- control.advance(1.millis, Duration.Zero)
        _ <- served.loop.get
        closed <- served.link.isClosed
      yield (sending, early, closed)
    }

  private val twoSeconds: ListenerOptions = ListenerOptions(
    maxWebSocketMessage = Limits.bytes(40 * Kib),
    linger = Limits.seconds(2)
  )

  "R603 after a refused request or frame the listener drops what the client still sends, for the linger time at most" in
    Scope.run {
      for
        body <- lingers(twoSeconds) { served =>
          served.link
            .send("POST /bytes/1 HTTP/1.1\r\nHost: hub.test\r\nContent-Length: 1000000\r\n\r\n")
            .andThen(eventually(served.link.output)(_.nonEmpty).unit)
        }
        message <- lingers(twoSeconds) { served =>
          attach(served)
            .andThen(served.link.send(clientText("a" * (40 * Kib + 1))))
            .andThen(eventually(served.link.output)(closeCode(_).isDefined))
            .andThen(eventually(served.gone.get)(_.nonEmpty).unit)
        }
      yield
        assert(body == (false, false, true))
        assert(message == (false, false, true))
    }

  "R603 a refused client that ends its side ends the connection before the linger time" in
    Clock.withTimeControl { _ =>
      Scope.run {
        for
          served <- serve(listener = twoSeconds)
          _ <- attach(served)
          _ <- served.link.send(clientText("a" * (40 * Kib + 1)))
          _ <- eventually(served.link.output)(closeCode(_).isDefined)
          _ <- served.link.send(Chunk.from(new Array[Byte](Kib)))
          _ <- served.link.endInput
          _ <- served.loop.get
          closed <- served.link.isClosed
        yield assert(closed)
      }
    }
end ConnectionLoopTest
