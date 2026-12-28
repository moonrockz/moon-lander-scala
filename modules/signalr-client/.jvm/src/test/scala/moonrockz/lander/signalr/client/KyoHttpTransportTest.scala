package moonrockz.lander.signalr.client

import java.io.IOException
import java.net.{InetAddress, ServerSocket, Socket}
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.{AccessToken, HubUrl}
import scala.jdk.CollectionConverters.*

/** A loopback server for one test: it reads the head of one request on each connection, answers
  * with the same fixed bytes, and ends the connection. It records each request head.
  */
final private class CannedServer(response: String):
  private val listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress)
  private val heads = new CopyOnWriteArrayList[String]()
  private val thread = new Thread(() => serve(), "canned-server")
  thread.setDaemon(true)
  thread.start()

  /** The port the server listens on. */
  def port: Int = listener.getLocalPort

  /** The request heads so far, oldest first. */
  def requests: Vector[String] = heads.asScala.toVector

  def close(): Unit = listener.close()

  private def serve(): Unit =
    try while true do answer(listener.accept())
    catch case _: IOException => ()

  private def answer(socket: Socket): Unit =
    try
      socket.setSoTimeout(CannedServer.ReadTimeoutMillis)
      val in = socket.getInputStream
      val head = new StringBuilder
      var done = false
      while !done do
        val byte = in.read()
        if byte < 0 then done = true
        else
          head.append(byte.toChar)
          done = head.length >= 4 && head.substring(head.length - 4) == "\r\n\r\n"
      val _ = heads.add(head.toString)
      val out = socket.getOutputStream
      out.write(response.getBytes(StandardCharsets.ISO_8859_1))
      out.flush()
    catch case _: IOException => ()
    finally socket.close()
end CannedServer

private object CannedServer:
  private val ReadTimeoutMillis = 5000

/** What `AbruptSocketServer` does at the first byte of the client. */
private enum Ending derives CanEqual:
  /** End the connection. */
  case Fin

  /** End the connection with a TCP reset. */
  case Reset

  /** Keep the connection open and send nothing, until the client ends it. */
  case Hold

/** A loopback server that upgrades each connection to a WebSocket and never sends a Close frame. At
  * the first byte of the client it does what `ending` says.
  */
final private class AbruptSocketServer(ending: Ending):
  private val listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress)
  private val thread = new Thread(() => serve(), "abrupt-socket-server")
  thread.setDaemon(true)
  thread.start()

  def port: Int = listener.getLocalPort

  def close(): Unit = listener.close()

  private def serve(): Unit =
    try while true do answer(listener.accept())
    catch case _: IOException => ()

  private def answer(socket: Socket): Unit =
    try
      socket.setSoTimeout(5000)
      val in = socket.getInputStream
      val head = new StringBuilder
      var done = false
      while !done do
        val byte = in.read()
        if byte < 0 then done = true
        else
          head.append(byte.toChar)
          done = head.length >= 4 && head.substring(head.length - 4) == "\r\n\r\n"
      val key = head.toString
        .split("\r\n")
        .collectFirst {
          case line if line.toLowerCase.startsWith("sec-websocket-key:") => line.drop(18).trim
        }
        .getOrElse("")
      val digest = java.security.MessageDigest
        .getInstance("SHA-1")
        .digest(
          (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1)
        )
      val accept = java.util.Base64.getEncoder.encodeToString(digest)
      val out = socket.getOutputStream
      out.write(
        s"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n"
          .getBytes(StandardCharsets.ISO_8859_1)
      )
      out.flush()
      // The first byte of the client is its Close frame. The server answers with the end of the
      // connection and no frame.
      val _ = in.read()
      ending match
        case Ending.Fin => ()
        case Ending.Reset => socket.setSoLinger(true, 0)
        case Ending.Hold => while in.read() >= 0 do ()
    catch case _: IOException => ()
    finally socket.close()
end AbruptSocketServer

/** Tests of `KyoHttpTransport` against fixed responses (`R135`, `R136`, `R137`, `R142`). They pin
  * what the transport reads from `kyo-http`: the text of a refused upgrade, the status of a
  * negotiate response, and the rule that no failure holds a URL or a token. The network contract in
  * `signalr-tck` runs the transport against a real hub server.
  */
class KyoHttpTransportTest extends Test[Async]:
  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The test value is not valid: $result"))

  private val SecretToken = "access-token-0123456789"
  private val SecretConnectionToken = "connection-token-0123456789"
  private val bearer: Option[AccessToken] = Some(must(AccessToken.parse(SecretToken)))
  private val transport = new KyoHttpTransport()

  private def served(response: String): CannedServer < (Scope & Sync) =
    Scope.acquireRelease(Sync.defer(new CannedServer(response)))(server =>
      Sync.defer(server.close())
    )

  private def answer(status: Int, reason: String, body: String = "", headers: String = ""): String =
    s"HTTP/1.1 $status $reason\r\nContent-Length: ${body.length}\r\nConnection: close\r\n$headers\r\n$body"

  private def hubUrl(port: Int, tail: String = ""): HubUrl =
    must(HubUrl.parse(s"http://127.0.0.1:$port/chat$tail"))

  private def failureOf[A](result: Result[TransportFailure, A]): Option[TransportFailure] =
    result match
      case Result.Failure(failure) => Some(failure)
      case _ => None

  /** A loopback port with no listener. */
  private def closedPort: Int < Sync =
    Sync.defer {
      val socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress)
      val port = socket.getLocalPort
      socket.close()
      port
    }

  private def hasHeader(head: String, name: String, value: String): Boolean =
    head.split("\r\n").exists { line =>
      val colon = line.indexOf(':')
      colon > 0 && line.take(colon).equalsIgnoreCase(name) && line.drop(colon + 1).trim == value
    }

  "R136 the status of a refused upgrade is read from an HTTP/1.1 and an HTTP/1.0 status line, and from no other text" in {
    val prefix = KyoHttpTransport.UpgradeFailedPrefix
    assert(
      KyoHttpTransport.refusedStatus(
        s"$prefix: expected 101, got: HTTP/1.1 503 Service Unavailable"
      ) == Some(503)
    )
    assert(
      KyoHttpTransport.refusedStatus(s"$prefix: expected 101, got: HTTP/1.0 404 Not Found") == Some(
        404
      )
    )
    assert(KyoHttpTransport.refusedStatus(s"$prefix: expected 101, got: HTTP/1.1 OK") == None)
    assert(KyoHttpTransport.refusedStatus(s"$prefix: invalid Sec-WebSocket-Accept") == None)
  }

  "R136 kyo-http reports a refused upgrade as a protocol error whose text holds the status line" in
    Scope.run {
      for
        server <- served(answer(401, "Unauthorized"))
        result <- Abort.run[HttpException](
          HttpClient.webSocket(s"ws://127.0.0.1:${server.port}/chat")(_ => ())
        )
      yield result match
        case Result.Failure(error: HttpProtocolException) =>
          assert(
            error.detail.startsWith(
              s"${KyoHttpTransport.UpgradeFailedPrefix}: expected 101, got: HTTP/1.1 401"
            )
          )
          assert(KyoHttpTransport.failure(error) == TransportFailure.Rejected(Some(401)))
        case other =>
          fail(s"kyo-http no longer reports a refused upgrade as a protocol error: $other")
    }

  "R136 open gives the status of each refused upgrade" in {
    val refusals = Seq(
      400 -> "Bad Request",
      401 -> "Unauthorized",
      403 -> "Forbidden",
      404 -> "Not Found",
      409 -> "Conflict",
      503 -> "Service Unavailable"
    )
    Kyo
      .foreach(refusals) { case (status, reason) =>
        Scope.run {
          served(answer(status, reason)).map { server =>
            Abort.run[TransportFailure](transport.open(hubUrl(server.port), None)).map(failureOf)
          }
        }
      }
      .map { failures =>
        assert(failures == refusals.map { case (status, _) =>
          Some(TransportFailure.Rejected(Some(status)))
        })
      }
  }

  "R135 R142 open sends the token as a bearer header, and the failure of a refused upgrade holds no secret" in
    Scope.run {
      for
        server <- served(answer(401, "Unauthorized"))
        result <- Abort.run[TransportFailure](
          transport.open(hubUrl(server.port, s"?id=$SecretConnectionToken"), bearer)
        )
        heads <- Sync.defer(server.requests)
      yield
        assert(failureOf(result) == Some(TransportFailure.Rejected(Some(401))))
        assert(
          !result.toString.contains(SecretToken) && !result.toString.contains(SecretConnectionToken)
        )
        assert(heads.length == 1)
        assert(heads.exists(_.startsWith(s"GET /chat?id=$SecretConnectionToken HTTP/1.1\r\n")))
        assert(heads.exists(hasHeader(_, "authorization", s"Bearer $SecretToken")))
        assert(heads.forall(!_.contains("access_token")))
    }

  "R136 R142 negotiate posts to the URL with the bearer header, and gives a refused status as a response" in
    Scope.run {
      for
        server <- served(answer(401, "Unauthorized"))
        result <- Abort.run[TransportFailure](
          transport.negotiate(hubUrl(server.port).negotiate, bearer)
        )
        heads <- Sync.defer(server.requests)
      yield
        assert(
          result.map(response => (response.status, response.body)) == Result.succeed((401, ""))
        )
        assert(heads.length == 1)
        assert(heads.exists(_.startsWith("POST /chat/negotiate?negotiateVersion=1 HTTP/1.1\r\n")))
        assert(heads.exists(hasHeader(_, "authorization", s"Bearer $SecretToken")))
    }

  "R136 negotiate gives the body of a 200 response as text" in {
    val body =
      """{"negotiateVersion":1,"connectionId":"c1","connectionToken":"t1","availableTransports":[]}"""
    Scope.run {
      for
        server <- served(answer(200, "OK", body, "Content-Type: application/json\r\n"))
        result <- Abort.run[TransportFailure](
          transport.negotiate(hubUrl(server.port).negotiate, None)
        )
        heads <- Sync.defer(server.requests)
      yield
        assert(
          result.map(response => (response.status, response.body)) == Result.succeed((200, body))
        )
        assert(heads.forall(head => !head.toLowerCase.contains("authorization:")))
    }
  }

  "R137 negotiate does not follow an HTTP redirect: the connection core follows a SignalR redirect itself" in
    Scope.run {
      for
        port <- closedPort
        server <- served(
          answer(302, "Found", headers = s"Location: http://127.0.0.1:$port/elsewhere\r\n")
        )
        result <- Abort.run[TransportFailure](
          transport.negotiate(hubUrl(server.port).negotiate, None)
        )
        heads <- Sync.defer(server.requests)
      yield
        assert(result.map(_.status) == Result.succeed(302))
        assert(heads.length == 1)
    }

  "R141 close ends with no failure when the server ends the connection with no Close frame" in
    // `kyo-http` can end the wait for the close of the server with an interrupt of its own, so the
    // case runs many times: a failure of `close` would also fail `HubConnection.stop`.
    Kyo
      .foreach((1 to 20).flatMap(_ => Seq(Ending.Fin, Ending.Reset))) { ending =>
        Scope.run {
          for
            server <- Scope.acquireRelease(Sync.defer(new AbruptSocketServer(ending)))(server =>
              Sync.defer(server.close())
            )
            opened <- Abort.run[TransportFailure](transport.open(hubUrl(server.port), None))
            socket = opened.getOrElse(sys.error(s"The WebSocket did not open: $opened"))
            closed <- Abort.run[Throwable](socket.close)
            again <- Abort.run[Throwable](socket.close)
            sent <- socket.send("late")
          yield (closed.isSuccess, again.isSuccess, sent)
        }
      }
      .map(results => assert(results.forall(_ == (true, true, false))))

  "R141 an interrupted close ends the socket, and the next close ends with no failure and no wait" in
    Scope.run {
      for
        server <- Scope.acquireRelease(Sync.defer(new AbruptSocketServer(Ending.Hold)))(server =>
          Sync.defer(server.close())
        )
        opened <- Abort.run[TransportFailure](transport.open(hubUrl(server.port), None))
        socket = opened.getOrElse(sys.error(s"The WebSocket did not open: $opened"))
        // The server never ends the connection, so the close waits for it when the interrupt comes.
        closer <- Fiber.initUnscoped(socket.close)
        _ <- Async.sleep(100.millis)
        waiting <- closer.done
        _ <- closer.interruptAwait
        before <- Clock.now.map(_.toJava.toEpochMilli)
        again <- Abort.run[Throwable](socket.close)
        after <- Clock.now.map(_.toJava.toEpochMilli)
        sent <- socket.send("late")
      yield
        assert(!waiting)
        assert(again.isSuccess)
        assert(after - before < 2000L)
        assert(!sent)
    }

  "R135 a server that is not there fails as unreachable, with the class name of the error and no URL or token" in
    Scope.run {
      for
        port <- closedPort
        url = hubUrl(port, s"?id=$SecretConnectionToken")
        negotiated <- Abort.run[TransportFailure](transport.negotiate(url.negotiate, bearer))
        opened <- Abort.run[TransportFailure](transport.open(url, bearer))
      yield
        val details = Seq(failureOf(negotiated), failureOf(opened)).map {
          case Some(TransportFailure.Unreachable(detail)) => detail
          case other => fail(s"The step did not fail as unreachable: $other")
        }
        assert(details.forall(detail => detail.nonEmpty && detail.forall(_.isLetterOrDigit)))
        assert(
          details.forall(detail =>
            !detail.contains(SecretToken) && !detail.contains(SecretConnectionToken)
          )
        )
    }
end KyoHttpTransportTest
