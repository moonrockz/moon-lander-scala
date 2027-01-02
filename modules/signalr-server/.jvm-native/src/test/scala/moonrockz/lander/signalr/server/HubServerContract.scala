package moonrockz.lander.signalr.server

import java.net.{InetSocketAddress, ServerSocket}
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import kyo.{Hub as _, *}
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec
// The tests on Scala Native have `kyo-http` on their class path, which brings its own
// `kyo.HttpRequest` and `kyo.HttpResponse`, so the hub values are imported by name.
import moonrockz.lander.signalr.{HttpRequest, HttpResponse}
import moonrockz.lander.signalr.testkit.{Limits, Names}
import moonrockz.lander.signalr.wire.{CloseCode, WebSocketWire}
import moonrockz.lander.testkit.{OwnThread, Waits, must}

/** The listener on real loopback sockets, on the JVM and on Scala Native (`R129`, `R130`): what
  * reaches a client around a close, and what a close frees. Each client is a plain
  * `java.net.Socket`, so a test sees the bytes of the wire. These cases use real time, because a
  * socket does not follow a virtual clock.
  */
abstract class HubServerContract extends Test[Async]:
  // These cases block on sockets and wait on real time limits of one second. Run one at a time,
  // they do not take the processor from each other inside a limit.
  override def config: RunConfig = super.config.sequential

  private val loopback: BindAddress = must(BindAddress.of("127.0.0.1", 0))
  private val chat: EndpointPath = Names.path("/chat")
  private val oneSecond: TimeLimit = Limits.seconds(1)

  private val add: HubMethod[(Int, Int), Int] =
    HubMethod.call(Names.method("add"), Arguments.args2(Codec.int, Codec.int), Codec.int)

  /** `size(text)` gives the length of the text. */
  private val size: HubMethod[String, Int] =
    HubMethod.call(Names.method("size"), Arguments.args1(Codec.string), Codec.int)

  /** `blob(count)` gives a text of that many characters. */
  private val blob: HubMethod[Int, String] =
    HubMethod.call(Names.method("blob"), Arguments.args1(Codec.int), Codec.string)

  /** The hub of the tests. It counts its disconnects in `gone`. */
  private def hubOf(gone: AtomicInteger): Hub = must(
    for
      c1 <- HubContract.create(Names.hub("chat")).server(add)
      c2 <- c1.server(size)
      contract <- c2.server(blob)
      b1 <- Hub.bind(contract).on(add)((_, numbers) => numbers._1 + numbers._2)
      b2 <- b1.on(size)((_, text) => text.length)
      bound <- b2.on(blob)((_, count) => "a" * count)
      built <- bound.onDisconnected((_, _) => Sync.defer(gone.incrementAndGet()).unit).build
    yield built
  )

  private val hub: Hub = hubOf(new AtomicInteger(0))
  private val Record = "\u001e"

  private val Kib = 1024
  private val Mib = 1024 * 1024

  /** A fallback that answers `/bytes/<count>` with that many bytes. */
  private val pages: HttpRequest => HttpResponse < (Async & Abort[Throwable]) = request =>
    val size = request.path.stripPrefix("/bytes/").toIntOption.getOrElse(0)
    val headers = Vector("Content-Type" -> "application/octet-stream")
    must[HttpResponseError, HttpResponse](
      HttpResponse.make(200, headers, Chunk.from(new Array[Byte](size)))
    )

  private def serve(
      hubOptions: HubOptions = HubOptions.Default,
      listener: ListenerOptions = ListenerOptions(),
      configure: ServerOptions => ServerOptions = identity,
      served: Hub = hub
  )(using AssertScope): HubServer < (Scope & Async) =
    val options = configure(ServerOptions(chat, hub = hubOptions, fallback = Some(pages)))
    Abort.run[ServerError](HubServer.bind(loopback, served, options, listener)).map {
      case Result.Success(server) => server
      case other => fail(s"The server did not start: $other")
    }

  /** Wait until the listener serves `count` connections. Gives `false` after about ten seconds. */
  private def awaitConnections(server: HubServer, count: Int, tries: Int = 400): Boolean < Async =
    server.connections.map { open =>
      if open == count then true
      else if tries <= 0 then false
      else Async.sleep(25.millis).andThen(awaitConnections(server, count, tries - 1))
    }

  /** A server whose time limits follow `control`, so a limit ends nothing before the test says so.
    * With the real clock a limit of one second would also end a request that a busy machine serves
    * late.
    */
  private def serveControlled(
      hubOptions: HubOptions,
      listener: ListenerOptions = ListenerOptions(),
      served: Hub = hub
  )(using AssertScope): (HubServer, Clock.TimeControl) < (Scope & Async) =
    Clock.withTimeControl(control =>
      serve(hubOptions, listener, served = served).map(server => (server, control))
    )

  /** Move the clock of the server on by `limit`, again and again, until it serves no connection.
    * More than one limit can pass, because each slice of a response has its own.
    */
  private def expire(server: HubServer, control: Clock.TimeControl, limit: TimeLimit) =
    Waits
      .poll(control.advance(limit.millis.millis, Duration.Zero).andThen(server.connections))(_ == 0)

  /** Wait until bytes of the server are with `client`, which does not read them. */
  private def awaitArrival(client: RawClient): Boolean < Async =
    Waits.poll(Sync.defer(client.arrived))(_ > 0).map(_ > 0)

  /** Open descriptors of this process, where the operating system counts them. */
  protected def descriptors: Option[Long] < Sync

  /** Read the descriptor count until it is below `limit`, for about two seconds. Gives the last
    * count, or `None` where the system does not count descriptors.
    */
  private def descriptorsBelow(limit: Option[Long], tries: Int = 80): Option[Long] < Async =
    descriptors.map { count =>
      val fell = (for now <- count; bound <- limit yield now < bound).getOrElse(true)
      if fell || tries <= 0 then count
      else Async.sleep(25.millis).andThen(descriptorsBelow(limit, tries - 1))
    }

  private def get(path: String, connection: String): String =
    s"GET $path HTTP/1.1\r\nHost: ${RawClient.Host}\r\nConnection: $connection\r\n\r\n"

  /** One request on a connection of its own, read to the end. */
  private def fetch(server: HubServer, path: String): (RawResponse, ReadEnd) < Async =
    OwnThread.run {
      val client = RawClient.connect(server.address.port)
      try
        client.send(get(path, "close"))
        val head = client.readHead()
        (head, client.readToEnd())
      finally client.close()
    }

  private def utf8(text: String): Array[Byte] = text.getBytes(StandardCharsets.UTF_8)

  private def invoke(id: String, target: String, arguments: String): String =
    s"""{"type":1,"invocationId":"$id","target":"$target","arguments":[$arguments]}$Record"""

  private def completion(id: String, result: String): String =
    s"""{"type":3,"invocationId":"$id","result":$result}$Record"""

  /** Connect, upgrade at `/chat`, and complete the hub handshake. */
  private def attach(server: HubServer): RawClient =
    val client = RawClient.connect(server.address.port)
    val upgraded = client.upgrade("/chat")
    if upgraded.status != 101 then
      throw new IllegalStateException(s"The upgrade got ${upgraded.status}.")
    client.sendText(s"""{"protocol":"json","version":1}$Record""")
    val handshake = client.readText()
    if handshake != s"{}$Record" then
      throw new IllegalStateException(s"The handshake got $handshake.")
    client

  /** Read frames up to the Close frame of the server. Gives the texts before it and its code. */
  private def readToClose(client: RawClient): (Vector[String], Int) =
    var texts = Vector.empty[String]
    var code = -1
    while code < 0 do
      val frame = client.readFrame()
      if frame.opcode == WebSocketWire.Close then
        code =
          if frame.payload.length >= 2 then
            ((frame.payload(0) & 0xff) << 8) | (frame.payload(1) & 0xff)
          else WebSocketWire.NoStatus
      else if frame.opcode == WebSocketWire.Text then
        texts = texts :+ new String(frame.payload.toArray, StandardCharsets.UTF_8)
    (texts, code)

  /** Run `work` with a client and close the client afterwards. */
  private def using[A](client: => RawClient)(work: RawClient => A): A < Async =
    OwnThread.run {
      val opened = client
      try work(opened)
      finally opened.close()
    }

  /** Send `request` on a connection of its own and read the answer to the end of the connection. */
  private def answer(server: HubServer, request: String): (RawResponse, ReadEnd) < Async =
    using(RawClient.connect(server.address.port)) { client =>
      client.send(request)
      val response = client.readResponse()
      (response, client.readToEnd())
    }

  private val Ended = ReadEnd(0L, endOfStream = true, "end of stream")

  /** Bounds of a listener that soon closes the connection of a refused client that stays open. */
  private val shortLinger = ListenerOptions(linger = Limits.millis(100))

  /** Fetch `path` again until the listener serves the request, for about ten seconds. A listener
    * with no free place ends a connection with no response, which the client sees as an error.
    */
  private def fetchWhenFree(server: HubServer, path: String): (RawResponse, ReadEnd) < Async =
    OwnThread.run {
      var tries = 400
      var served: Option[(RawResponse, ReadEnd)] = None
      while served.isEmpty do
        val client = RawClient.connect(server.address.port)
        try
          client.send(get(path, "close"))
          val head = client.readHead()
          served = Some((head, client.readToEnd()))
        catch
          case _: java.io.IOException if tries > 0 =>
            tries -= 1
            Thread.sleep(25)
        finally client.close()
      served.getOrElse(throw new IllegalStateException("The listener never served the request."))
    }

  /** The cases that need a listener. A target declares them on each system that has one. */
  protected def overTheNetwork(): Unit =
    "R129 a port that is in use fails the start and names the address" in
      Scope.run {
        for
          first <- serve()
          second <- Abort.run[ServerError](
            HubServer.bind(first.address, hub, ServerOptions(chat))
          )
        yield second match
          case Result.Failure(error @ ServerError.BindFailed(address, _)) =>
            assert(address == first.address)
            assert(error.message.contains(first.address.toString))
          case result => fail(s"Expected a bind failure, got $result")
      }

    "R129 a 64 KiB response is written whole before the close reaches a client that reads afterwards" in
      Scope.run {
        for
          server <- serve()
          client <- OwnThread.run(RawClient.connect(server.address.port))
          _ <- OwnThread.run(client.send(get(s"/bytes/${64 * Kib}", "close")))
          // The server ended the connection before the client read one byte.
          closed <- awaitConnections(server, 0)
          head <- OwnThread.run(client.readHead())
          rest <- OwnThread.run(client.readToEnd())
          _ <- OwnThread.run(client.close())
        yield
          assert(closed)
          assert(head.status == 200)
          assert(head.header("content-length") == Some((64 * Kib).toString))
          assert(head.header("connection") == Some("close"))
          assert(rest == ReadEnd(64L * Kib, endOfStream = true, "end of stream"))
      }

    "R129 an 8 MiB response arrives whole at a client that starts to read late" in
      Scope.run {
        for
          server <- serve()
          client <- OwnThread.run(RawClient.connect(server.address.port))
          _ <- OwnThread.run(client.send(get(s"/bytes/${8 * Mib}", "close")))
          _ <- Async.sleep(300.millis)
          head <- OwnThread.run(client.readHead())
          rest <- OwnThread.run(client.readToEnd())
          _ <- OwnThread.run(client.close())
          closed <- awaitConnections(server, 0)
        yield
          assert(head.status == 200)
          assert(rest == ReadEnd(8L * Mib, endOfStream = true, "end of stream"))
          assert(closed)
      }

    "R129 R130 a client that reads nothing is closed after the time limit, gets less than the response, and frees its place" in {
      val size = 64 * Mib
      val one = Limits.count(1)
      Scope.run {
        for
          (server, control) <- serveControlled(
            HubOptions(handshakeTimeout = oneSecond),
            ListenerOptions(maxConnections = one)
          )
          warm <- fetch(server, "/bytes/10")
          idle <- awaitConnections(server, 0)
          silent <- OwnThread.run(RawClient.connect(server.address.port))
          _ <- OwnThread.run(silent.send(get(s"/bytes/$size", "close")))
          started <- awaitArrival(silent)
          held <- server.connections
          whileOpen <- descriptors
          // The one place is taken, so the listener ends a second connection at once.
          refused <- OwnThread.run {
            val second = RawClient.connect(server.address.port)
            try second.readToEnd()
            finally second.close()
          }
          // The silent client never reads. The server ends it after the time limit.
          left <- expire(server, control, oneSecond)
          afterClose <- descriptorsBelow(whileOpen)
          served <- fetch(server, "/bytes/10")
          head <- OwnThread.run(silent.readHead())
          rest <- OwnThread.run(silent.readToEnd())
          _ <- OwnThread.run(silent.close())
        yield
          assert(warm._1.status == 200 && idle)
          assert(started && held == 1)
          assert(refused.bytes == 0L)
          assert(left == 0)
          assert(served._1.status == 200)
          assert(served._2 == ReadEnd(10L, endOfStream = true, "end of stream"))
          assert(head.status == 200)
          assert(rest.bytes < size.toLong)
          // Where the system counts descriptors, the close gave one back while the client was
          // still connected and silent.
          (whileOpen, afterClose) match
            case (Some(open), Some(closed)) => assert(closed < open)
            case _ => assert(whileOpen.isEmpty && afterClose.isEmpty)
      }
    }

    "R129 closed connections give their descriptors back" in {
      val rounds = 30
      Scope.run {
        for
          server <- serve()
          _ <- fetch(server, "/bytes/10")
          _ <- awaitConnections(server, 0)
          before <- descriptors
          answers <- Kyo.foreach(0 until rounds)(_ => fetch(server, "/bytes/1000"))
          idle <- awaitConnections(server, 0)
          after <- descriptors
        yield
          assert(answers.forall { case (head, rest) => head.status == 200 && rest.bytes == 1000L })
          assert(idle)
          // The count can move by a descriptor of the runtime itself, and never by one for each round.
          (before, after) match
            case (Some(start), Some(end)) => assert(end < start + rounds / 2)
            case _ => assert(before.isEmpty && after.isEmpty)
      }
    }

    "R129 one connection serves negotiate, the upgrade, the handshake, an invocation, and the close handshake" in {
      val record = "\u001e"
      Scope.run {
        for
          server <- serve()
          result <- OwnThread.run {
            val client = RawClient.connect(server.address.port)
            try
              client.send(
                s"POST /chat/negotiate?negotiateVersion=1 HTTP/1.1\r\nHost: ${RawClient.Host}\r\n" +
                  "Content-Length: 0\r\n\r\n"
              )
              val negotiated = client.readResponse()
              val token = """"connectionToken":"([^"]+)"""".r
                .findFirstMatchIn(negotiated.text)
                .map(_.group(1))
                .getOrElse("")
              val upgraded = client.upgrade(s"/chat?id=$token")
              client.sendText(s"""{"protocol":"json","version":1}$record""")
              val handshake = client.readText()
              client.sendText(
                s"""{"type":1,"invocationId":"1","target":"add","arguments":[1,2]}$record"""
              )
              val completion = client.readText()
              client.sendFrame(
                WebSocketWire.Close,
                WebSocketWire.closePayload(CloseCode.Normal, "").toArray
              )
              val echo = client.readFrame()
              (negotiated, token, upgraded, handshake, completion, echo, client.readToEnd())
            finally client.close()
            end try
          }
          closed <- awaitConnections(server, 0)
        yield
          val (negotiated, token, upgraded, handshake, completion, echo, end) = result
          assert(negotiated.status == 200)
          assert(negotiated.header("connection") == Some("keep-alive"))
          assert(token.nonEmpty)
          assert(upgraded.status == 101)
          assert(upgraded.header("sec-websocket-accept") == Some(RawClient.SocketAccept))
          assert(handshake == s"{}$record")
          assert(completion == s"""{"type":3,"invocationId":"1","result":3}$record""")
          assert(echo.opcode == WebSocketWire.Close)
          assert(echo.payload == WebSocketWire.closePayload(CloseCode.Normal, ""))
          assert(end == ReadEnd(0L, endOfStream = true, "end of stream"))
          assert(closed)
      }
    }

    "R129 a message in three masked fragments with a Ping between them gets a Pong and is handled once" in
      Scope.run {
        for
          server <- serve()
          result <- using(attach(server)) { client =>
            val message = utf8(invoke("1", "add", "20,22"))
            client.sendFrame(WebSocketWire.Text, message.slice(0, 10), fin = false)
            client.sendFrame(WebSocketWire.Ping, utf8("are you there"))
            client.sendFrame(WebSocketWire.Continuation, message.slice(10, 25), fin = false)
            client.sendFrame(WebSocketWire.Continuation, message.drop(25))
            val pong = client.readFrame()
            val first = client.readText()
            client.sendText(invoke("2", "add", "1,1"))
            (pong, first, client.readText())
          }
        yield
          val (pong, first, second) = result
          assert(pong.opcode == WebSocketWire.Pong)
          assert(pong.payload == Chunk.from(utf8("are you there")))
          assert(first == completion("1", "42"))
          assert(second == completion("2", "2"))
      }

    "R129 two hub invocations in one WebSocket message are handled in order" in
      Scope.run {
        for
          server <- serve()
          result <- using(attach(server)) { client =>
            client.sendText(invoke("1", "add", "1,2") + invoke("2", "add", "3,4"))
            (client.readText(), client.readText())
          }
        yield assert(result == (completion("1", "3"), completion("2", "7")))
      }

    "R129 an unmasked frame closes the connection with the close code 1002" in
      Scope.run {
        for
          server <- serve(listener = shortLinger)
          result <- using(attach(server)) { client =>
            client.sendFrame(WebSocketWire.Text, utf8(invoke("1", "add", "1,2")), masked = false)
            val closed = readToClose(client)
            client.sendFrame(
              WebSocketWire.Close,
              WebSocketWire.closePayload(CloseCode.ProtocolError, "").toArray
            )
            (closed, client.readToEnd())
          }
          idle <- awaitConnections(server, 0)
        yield
          assert(result._1 == (Vector.empty[String], WebSocketWire.ProtocolError))
          assert(result._2 == Ended)
          assert(idle)
      }

    "R129 a hub message of 32768 bytes is read on the wire, and one byte more closes with an error that names 32768" in {
      val start = """{"type":1,"invocationId":"1","target":"size","arguments":[""""
      val end = "\"]}"
      def sized(bytes: Int): String =
        start + "a" * (bytes - start.length - end.length) + end + Record
      Scope.run {
        for
          server <- serve()
          result <- using(attach(server)) { client =>
            client.sendText(sized(32768))
            val atLimit = client.readText()
            client.sendText(invoke("2", "add", "1,2"))
            val next = client.readText()
            client.sendText(sized(32769))
            (atLimit, next, readToClose(client))
          }
        yield
          val (atLimit, next, closed) = result
          assert(atLimit == completion("1", (32768 - start.length - end.length).toString))
          assert(next == completion("2", "3"))
          assert(closed._1.lastOption.exists(_.contains("limit of 32768 bytes")))
          assert(closed._2 == WebSocketWire.NormalClosure)
      }
    }

    "R129 fragments that pass the WebSocket message bound close the connection with the close code 1009" in
      Scope.run {
        for
          server <- serve(listener = ListenerOptions(maxWebSocketMessage = Limits.bytes(64 * Kib)))
          result <- using(attach(server)) { client =>
            client.sendFrame(WebSocketWire.Text, new Array[Byte](40 * Kib), fin = false)
            client.sendFrame(WebSocketWire.Continuation, new Array[Byte](40 * Kib))
            readToClose(client)
          }
        yield assert(result == (Vector.empty[String], WebSocketWire.MessageTooBig))
      }

    "R603 a refused client that still sends, and reads only later, gets the close code or the status" in {
      val patient = ListenerOptions(
        maxWebSocketMessage = Limits.bytes(64 * Kib),
        linger = Limits.seconds(60)
      )
      // The answer is with the client and unread. Time passes, in which a listener that closes with
      // unread input would reset the connection. Gives whether the listener still holds it.
      def held(server: HubServer, client: RawClient): Boolean < Async =
        awaitArrival(client).map { arrived =>
          Async.sleep(100.millis).andThen(server.connections).map(open => arrived && open == 1)
        }
      def late[A](server: HubServer, opened: => RawClient)(send: RawClient => Unit)(
          read: RawClient => A
      ): (Boolean, A) < (Scope & Async) =
        for
          client <- Scope.acquireRelease(OwnThread.run(opened))(c => Sync.defer(c.close()))
          _ <- OwnThread.run(send(client))
          stays <- held(server, client)
          result <- OwnThread.run(read(client))
        yield (stays, result)
      for
        server <- serve(listener = patient)
        message <- Scope.run(
          late(server, attach(server))(
            _.sendFrame(WebSocketWire.Text, new Array[Byte](256 * Kib))
          )(readToClose)
        )
        between <- awaitConnections(server, 0)
        body <- Scope.run(
          late(server, RawClient.connect(server.address.port)) { client =>
            client.send(
              s"POST /chat/negotiate HTTP/1.1\r\nHost: ${RawClient.Host}\r\nContent-Length: 262144\r\n\r\n"
            )
            client.write(new Array[Byte](256 * Kib))
          }(_.readResponse().status)
        )
        // Each client ended its side, which ends the connection long before the linger time.
        after <- awaitConnections(server, 0)
      yield
        assert(message == (true, (Vector.empty[String], WebSocketWire.MessageTooBig)))
        assert(body == (true, 413))
        assert(between && after)
      end for
    }

    "R129 a malformed request gets 400 and its connection is closed" in
      Scope.run {
        for
          server <- serve(listener = shortLinger)
          noVersion <- answer(server, s"GET /chat\r\nHost: ${RawClient.Host}\r\n\r\n")
          folded <- answer(
            server,
            s"GET /chat HTTP/1.1\r\nHost: ${RawClient.Host}\r\nX-A: 1\r\n folded\r\n\r\n"
          )
          lengths <- answer(
            server,
            s"POST /chat HTTP/1.1\r\nHost: ${RawClient.Host}\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n"
          )
          idle <- awaitConnections(server, 0)
        yield
          val answers = Vector(noVersion, folded, lengths)
          assert(answers.map(_._1.status) == Vector(400, 400, 400))
          assert(answers.forall(_._1.header("connection") == Some("close")))
          assert(answers.forall(_._2 == Ended))
          assert(idle)
      }

    "R129 a Content-Length of 1000000 gets 413 with no body sent, and the connection is closed" in
      Scope.run {
        for
          server <- serve(listener = shortLinger)
          refused <- answer(
            server,
            s"POST /chat/negotiate HTTP/1.1\r\nHost: ${RawClient.Host}\r\nContent-Length: 1000000\r\n\r\n"
          )
          idle <- awaitConnections(server, 0)
        yield
          assert(refused._1.status == 413)
          assert(refused._2 == Ended)
          assert(idle)
      }

    "R129 a HEAD request gets the head of the GET response and no body, and the next request is served" in
      Scope.run {
        for
          server <- serve()
          result <- using(RawClient.connect(server.address.port)) { client =>
            client.send(s"HEAD /bytes/9 HTTP/1.1\r\nHost: ${RawClient.Host}\r\n\r\n")
            val head = client.readHead()
            client.send(get("/bytes/9", "close"))
            val page = client.readResponse()
            (head, page, client.readToEnd())
          }
        yield
          val (head, page, end) = result
          assert(head.status == 200 && head.header("content-length") == Some("9"))
          assert(page.status == 200 && page.body.length == 9)
          assert(end == Ended)
      }

    "R121 two negotiate requests get different connection IDs and tokens of 22 characters from the system random source" in {
      def field(name: String, text: String): String =
        s""""$name":"([^"]+)"""".r.findFirstMatchIn(text).map(_.group(1)).getOrElse("")
      val negotiate =
        s"POST /chat/negotiate?negotiateVersion=1 HTTP/1.1\r\nHost: ${RawClient.Host}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
      Scope.run {
        for
          server <- serve()
          first <- answer(server, negotiate)
          second <- answer(server, negotiate)
        yield
          val values = Vector(first, second).flatMap { case (response, _) =>
            Vector(field("connectionId", response.text), field("connectionToken", response.text))
          }
          assert(first._1.status == 200 && second._1.status == 200)
          assert(values.forall(_.length == 22))
          assert(values.distinct.length == 4)
      }
    }

    "R126 two Origin header lines reach the admission check as one joined value, and a denied origin gets 403 and no 101" in {
      val seen = new AtomicReference[Vector[Option[String]]](Vector.empty)
      val admit: HttpRequest => RequestAdmission = request =>
        val origin = request.header("origin")
        val _ = seen.updateAndGet(_ :+ origin)
        if origin.exists(_.contains("evil.test")) then
          RequestAdmission.Deny("The origin is not allowed.")
        else RequestAdmission.Admit
      Scope.run {
        for
          server <- serve(configure = _.copy(admit = admit))
          allowed <- answer(
            server,
            s"GET /bytes/1 HTTP/1.1\r\nHost: ${RawClient.Host}\r\nOrigin: https://a.test\r\nOrigin: https://b.test\r\nConnection: close\r\n\r\n"
          )
          denied <- using(RawClient.connect(server.address.port)) { client =>
            client.upgrade("/chat", Vector("Origin" -> "https://evil.test"))
          }
        yield
          assert(allowed._1.status == 200)
          assert(
            seen.get() == Vector(Some("https://a.test,https://b.test"), Some("https://evil.test"))
          )
          assert(denied.status == 403)
      }
    }

    "R129 the end of the server scope stops the listener and ends both TCP connections" in {
      for
        held <- Scope.run {
          for
            server <- serve()
            first <- OwnThread.run(attach(server))
            second <- OwnThread.run(attach(server))
            both <- awaitConnections(server, 2)
          yield (server.address.port, first, second, both)
        }
        (port, first, second, both) = held
        ends <- OwnThread.run {
          try (first.readToEnd(), second.readToEnd())
          finally
            first.close()
            second.close()
        }
        refused <- OwnThread.run(
          scala.util.Try(RawClient.connect(port, readTimeoutMillis = 2000).close()).isFailure
        )
      yield
        assert(both)
        // Each connection ended: by an end of stream or by a reset, and not by the read timeout.
        assert(
          ends._1.detail != "SocketTimeoutException" && ends._2.detail != "SocketTimeoutException"
        )
        assert(refused)
    }

    "R129 the port is free when the server scope has ended" in {
      // The system releases the port a moment after the close of the listener. One stop can miss that
      // moment, so this stops many servers.
      val stops = 200
      def takeAgain: Option[String] < Async =
        Scope.run(serve().map(_.address.port)).map { port =>
          scala.util
            .Using(new ServerSocket())(_.bind(new InetSocketAddress("127.0.0.1", port)))
            .failed
            .toOption
            .map(_.toString)
        }
      Kyo.foreach(Vector.fill(stops)(()))(_ => takeAgain).map { results =>
        val held = results.flatten
        assert(held.isEmpty, s"${held.size} of $stops: ${held.take(1)}")
      }
    }

    "R130 a connection beyond the limit is closed with no response, and the first connection keeps working" in
      Scope.run {
        for
          server <- serve(listener = ListenerOptions(maxConnections = Limits.count(1)))
          result <- using(attach(server)) { first =>
            val second = RawClient.connect(server.address.port)
            val started = java.lang.System.nanoTime()
            val refused =
              try second.readToEnd()
              finally second.close()
            val waitedMillis = (java.lang.System.nanoTime() - started) / 1000000L
            first.sendText(invoke("1", "add", "1,2"))
            (refused, waitedMillis, first.readText())
          }
          open <- server.connections
        yield
          assert(result._1.bytes == 0L)
          // The listener ended the second connection itself and at once. A connection that it had
          // accepted would stay open for the handshake timeout of fifteen seconds.
          assert(result._1.detail != "SocketTimeoutException")
          assert(result._2 < 5000L)
          assert(open <= 1)
          assert(result._3 == completion("1", "3"))
      }

    "R130 a client that sends nothing, or a head with no body, is closed after the handshake timeout, also when admission denies it" in {
      def timed(server: HubServer, request: String): (ReadEnd, Long) < Async =
        using(RawClient.connect(server.address.port)) { client =>
          val start = java.lang.System.nanoTime()
          if request.nonEmpty then client.send(request)
          val end = client.readToEnd()
          (end, (java.lang.System.nanoTime() - start) / 1000000L)
        }
      val noBody =
        s"POST /chat/negotiate HTTP/1.1\r\nHost: ${RawClient.Host}\r\nContent-Length: 1000\r\n\r\n"
      Scope.run {
        for
          open <- serve(HubOptions(handshakeTimeout = oneSecond))
          denying <- serve(
            HubOptions(handshakeTimeout = oneSecond),
            configure = _.copy(admit = _ => RequestAdmission.Deny("no"))
          )
          silent <- timed(open, "")
          waiting <- timed(open, noBody)
          denied <- timed(denying, noBody)
        yield
          val all = Vector(silent, waiting, denied)
          assert(all.forall(_._1 == Ended))
          // Not before the timeout of one second, and long before the read timeout of the test.
          assert(all.forall { case (_, millis) => millis >= 900L && millis < 10000L })
      }
    }

    "R130 a page that was written before the close reaches a client that reads only after another client was served" in
      Scope.run {
        for
          server <- serve(listener = ListenerOptions(maxConnections = Limits.count(1)))
          first <- OwnThread.run(RawClient.connect(server.address.port))
          // A listener gives its place to the connection it accepts first, which need not be the
          // one that connected first. So the first client holds the place before it asks.
          held <- awaitConnections(server, 1)
          _ <- OwnThread.run(first.send(get(s"/bytes/${16 * Kib}", "close")))
          // The one place is free again once the listener wrote the page and closed the first
          // connection. Until then it ends a second connection at accept, so the client tries again.
          second <- fetchWhenFree(server, "/bytes/10")
          page <- OwnThread.run {
            try (first.readHead(), first.readToEnd())
            finally first.close()
          }
        yield
          assert(held)
          assert(second._1.status == 200 && second._2.bytes == 10L)
          assert(page._1.status == 200)
          assert(page._2 == ReadEnd(16L * Kib, endOfStream = true, "end of stream"))
      }

    "R130 a WebSocket client that does not read is closed after the handshake timeout, and the hub gets a disconnect" in {
      val gone = new AtomicInteger(0)
      val size = 32 * Mib
      def awaitGone(tries: Int = 400): Int < Async =
        Sync.defer(gone.get()).map { count =>
          if count > 0 || tries <= 0 then count
          else Async.sleep(25.millis).andThen(awaitGone(tries - 1))
        }
      Scope.run {
        for
          (server, control) <- serveControlled(
            HubOptions(handshakeTimeout = oneSecond),
            served = hubOf(gone)
          )
          client <- OwnThread.run(attach(server))
          _ <- OwnThread.run(client.sendText(invoke("1", "blob", size.toString)))
          // The client reads nothing. The listener cannot write the answer and ends the connection.
          started <- awaitArrival(client)
          before <- Sync.defer(gone.get())
          left <- expire(server, control, oneSecond)
          disconnects <- awaitGone()
          rest <- OwnThread.run {
            try client.readToEnd()
            finally client.close()
          }
        yield
          assert(started && before == 0)
          assert(disconnects == 1)
          assert(left == 0)
          assert(rest.bytes < size.toLong)
      }
    }
  end overTheNetwork
end HubServerContract
