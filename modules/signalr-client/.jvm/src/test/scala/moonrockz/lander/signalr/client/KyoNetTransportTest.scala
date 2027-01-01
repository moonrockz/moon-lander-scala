package moonrockz.lander.signalr.client

import java.io.{ByteArrayOutputStream, InputStream, OutputStream}
import java.net.{InetAddress, ServerSocket}
import java.nio.file.{Files, Path}
import java.security.{KeyStore, MessageDigest}
import java.util.Base64
import java.util.concurrent.{CompletableFuture, TimeUnit}
import javax.net.ssl.{KeyManagerFactory, SSLContext}
import kyo.*
import kyo.net.{NetPlatform, NetTlsConfig}
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.{AccessToken, HubUrl, SizeLimit}
import moonrockz.lander.signalr.testkit.{Limits, Names, Tokens}
import moonrockz.lander.testkit.{OwnThread, must}

/** `KyoNetTransport` against a server on plain Java sockets (`R136`, `R152`, `R154`). The server
  * writes and reads frame bytes by hand and takes SHA-1 and Base64 from the JDK, so it shares no
  * code with the client it checks. The cases run one after another, because each one blocks a
  * thread in a socket read.
  */
class KyoNetTransportTest extends Test[Async]:
  import KyoNetTransportTest.*

  override def config: RunConfig = super.config.sequential

  private def url(scheme: String, port: Int): HubUrl =
    Names.url(s"$scheme://127.0.0.1:$port/chat?id=abc")

  private val token: AccessToken = Tokens.access("t-ana")

  private def tlsTransport(trust: NetTlsConfig): KyoNetTransport =
    new KyoNetTransport(PatientClose, SizeLimit.DefaultWebSocketMessage, trust)

  /** Open, read the fragmented message, close, and give what the server saw. */
  private def exchange(
      transport: ClientTransport,
      address: HubUrl,
      served: Served
  ): (ClientSocketEvent, ClientSocketEvent, Seen) < (Scope & Async & Abort[TransportFailure]) =
    for
      socket <- transport.open(address, Some(token))
      first <- socket.receive
      reader <- Fiber.initUnscoped(socket.receive)
      _ <- socket.close
      last <- reader.get
      seen <- OwnThread.run(served.seen.get())
    yield (first, last, seen)

  "R152 a message that a real socket carries in two fragments is one text, and the close handshake completes" in
    serve(plainListener())(fragmentedSession).map { served =>
      Abort
        .run[TransportFailure](
          exchange(new KyoNetTransport(PatientClose), url("http", served.port), served)
        )
        .map { result =>
          val (first, last, seen) = must(result)
          assert(first == ClientSocketEvent.Text("hello"))
          assert(last == ClientSocketEvent.Closed(Some(1000)))
          assert(seen.head.startsWith("GET /chat?id=abc HTTP/1.1\r\n"))
          assert(seen.head.contains(s"\r\nHost: 127.0.0.1:${served.port}\r\n"))
          assert(seen.head.contains("\r\nAuthorization: Bearer t-ana\r\n"))
          // One Close frame (opcode 8) with the code 1000.
          assert(seen.frames == Vector(8 -> Chunk[Byte](0x03, 0xe8.toByte)))
        }
    }

  "R136 an upgrade that the server refuses gives its status" in
    serve(plainListener()) { (_, _, out) =>
      out.write(
        "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(
          "US-ASCII"
        )
      )
      out.flush()
      Vector.empty
    }.map { served =>
      Abort
        .run[TransportFailure](
          new KyoNetTransport().open(url("http", served.port), Some(token))
        )
        .map { result =>
          assert(result == Result.fail(TransportFailure.Rejected(Some(403))))
        }
    }

  "R136 a port with no listener is an unreachable server, named by the class of the error only" in {
    val server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress)
    val port = server.getLocalPort
    server.close()
    Abort.run[TransportFailure](new KyoNetTransport().open(url("http", port), Some(token))).map {
      case Result.Failure(TransportFailure.Unreachable(detail)) =>
        assert(detail.nonEmpty && detail.forall(_.isLetterOrDigit))
      case other => assert(false, s"The open gave $other.")
    }
  }

  "R154 a wss URL connects with TLS to a server whose certificate the client trusts" in {
    val material = TlsMaterial.make()
    serve(tlsListener(material))(fragmentedSession).map { served =>
      val trust = NetTlsConfig.default.copy(caCertPath = Present(material.certificate.toString))
      Abort
        .run[TransportFailure](
          exchange(tlsTransport(trust), url("https", served.port), served)
        )
        .map { result =>
          val (first, last, seen) = must(result)
          assert(first == ClientSocketEvent.Text("hello"))
          assert(last == ClientSocketEvent.Closed(Some(1000)))
          assert(seen.head.contains("\r\nAuthorization: Bearer t-ana\r\n"))
        }
    }
  }

  "R154 a wss URL fails at the WebSocket step when the trust store of the platform does not hold the certificate" in {
    val material = TlsMaterial.make()
    serve(tlsListener(material), silence = 10.seconds)(fragmentedSession).map { served =>
      Abort
        .run[TransportFailure](
          new KyoNetTransport().open(url("https", served.port), Some(token))
        )
        .map(result => OwnThread.run(scala.util.Try(served.seen.get())).map((result, _)))
        .map { (result, seen) =>
          // The server never saw a request head: the handshake of TLS failed first.
          assert(result.isFailure)
          assert(result.failure.exists(_.isInstanceOf[TransportFailure.Unreachable]))
          assert(!result.toString.contains("t-ana"))
          assert(seen.isFailure)
        }
    }
  }

  "R154 a wss URL fails when the trusted certificate names another host" in {
    val material = TlsMaterial.make(subject = "dns:other.test")
    serve(tlsListener(material), silence = 10.seconds)(fragmentedSession).map { served =>
      val trust = NetTlsConfig.default.copy(caCertPath = Present(material.certificate.toString))
      Abort
        .run[TransportFailure](
          tlsTransport(trust).open(url("https", served.port), Some(token))
        )
        .map(result => OwnThread.run(scala.util.Try(served.seen.get())).map((result, _)))
        .map { (result, seen) =>
          assert(result.failure.exists(_.isInstanceOf[TransportFailure.Unreachable]))
          assert(seen.isFailure)
        }
    }
  }

  "R154 the WebSocket runs on the NIO backend of kyo-net, and another backend is refused unless it is forced by name" in {
    val nio = KyoNetTransport.NioTransportClass
    val refused = Present(TransportFailure.Unreachable("UnsupportedNetBackend"))
    assert(NetPlatform.transport.getClass.getName == nio)
    assert(acceptKey("dGhlIHNhbXBsZSBub25jZQ==") == "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=")
    assert(KyoNetTransport.checkBackend(nio, None).isEmpty)
    assert(KyoNetTransport.checkBackend("kyo.net.internal.IoUringTransport", None) == refused)
    assert(
      KyoNetTransport.checkBackend("kyo.net.internal.IoUringTransport", Some("io_uring")) == refused
    )
    assert(KyoNetTransport.checkBackend("kyo.net.internal.EpollTransport", Some(" EPOLL ")).isEmpty)
    assert(KyoNetTransport.checkBackend("kyo.net.internal.EpollTransport", Some("nio")).isEmpty)
  }
  "R136 an interrupt of an open whose server answers nothing frees the connection" in {
    val gotHead = new CompletableFuture[String]
    serve(plainListener()) { (head, in, _) =>
      val _ = gotHead.complete(head)
      // The server answers nothing. Its read ends when the client frees the connection.
      Vector(EndOfInput -> Chunk.from(Array(in.read().toByte)))
    }.map { served =>
      for
        opening <- Fiber.initUnscoped(
          Abort.run[TransportFailure](
            new KyoNetTransport().open(url("http", served.port), Some(token))
          )
        )
        _ <- OwnThread.run(gotHead.get())
        _ <- opening.interruptAwait
        seen <- OwnThread.run(served.seen.get())
      yield assert(seen.frames == Vector(EndOfInput -> Chunk[Byte](-1)))
    }
  }

  "R152 a close whose server sends no Close frame frees the connection at the close wait" in
    serve(plainListener()) { (head, in, out) =>
      out.write(switching(head).getBytes("US-ASCII"))
      out.flush()
      val closing = readFrame(in)
      // No answer. The next read ends when the client frees the connection.
      Vector(closing, EndOfInput -> Chunk.from(Array(in.read().toByte)))
    }.map { served =>
      val oneSecond = new KyoNetTransport(
        Limits.seconds(1),
        SizeLimit.DefaultWebSocketMessage,
        NetTlsConfig.default
      )
      for
        opened <- Abort.run[TransportFailure](
          oneSecond.open(url("http", served.port), Some(token))
        )
        socket = must(opened)
        reader <- Fiber.initUnscoped(socket.receive)
        _ <- socket.close
        last <- reader.get
        seen <- OwnThread.run(served.seen.get())
      yield
        assert(last == ClientSocketEvent.Closed(None))
        assert(
          seen.frames == Vector(8 -> Chunk[Byte](0x03, 0xe8.toByte), EndOfInput -> Chunk[Byte](-1))
        )
    }

  "R141 a text and a Close frame that a server writes just before it ends the connection are both read, fifty times" in {
    def once: (ClientSocketEvent, ClientSocketEvent) < Async =
      val session = (head: String, _: InputStream, out: OutputStream) =>
        out.write(switching(head).getBytes("US-ASCII"))
        // A final text frame with "last", then a Close frame with the code 1000, in one write.
        out.write(
          Array[Byte](0x81.toByte, 0x04, 'l', 'a', 's', 't', 0x88.toByte, 0x02, 0x03, 0xe8.toByte)
        )
        out.flush()
        Vector.empty
      Scope.run {
        for
          served <- serve(plainListener())(session)
          opened <- Abort.run[TransportFailure](
            new KyoNetTransport().open(url("http", served.port), None)
          )
          socket = must(opened)
          first <- socket.receive
          second <- socket.receive
          _ <- socket.close
        yield (first, second)
      }
    end once
    Kyo.foreach(1 to 50)(_ => once).map { results =>
      val whole = (ClientSocketEvent.Text("last"), ClientSocketEvent.Closed(Some(1000)))
      assert(results.count(_ == whole) == 50)
    }
  }

  "a fake server whose client never comes ends with the scope of its test" in {
    val listener = plainListener()
    for
      served <- Scope.run(serve(listener)(fragmentedSession))
      seen <- OwnThread.run(scala.util.Try(served.seen.get()))
    yield
      assert(listener.isClosed)
      assert(seen.isFailure)
  }
end KyoNetTransportTest

object KyoNetTransportTest:
  /** The close wait of a case that is not about that wait. A busy machine with few processors can
    * need more than the 5 seconds of the default before the client writes its Close frame.
    */
  private val PatientClose: TimeLimit = Limits.seconds(60)

  /** Marks the end of the input of the client in what a session saw. It is no opcode. */
  val EndOfInput: Int = -1

  /** What the server saw of one connection: the request head and the frames of the client. */
  final case class Seen(head: String, frames: Vector[(Int, Chunk[Byte])])

  /** A fake server that runs: its port, and what it saw once its one connection ended. */
  final case class Served(port: Int, seen: CompletableFuture[Seen])

  def plainListener(): ServerSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress)

  def tlsListener(material: TlsMaterial): ServerSocket =
    material.context.getServerSocketFactory.createServerSocket(
      0,
      1,
      InetAddress.getLoopbackAddress
    )

  private def readHead(in: InputStream): String =
    val out = new ByteArrayOutputStream
    while !out.toString("US-ASCII").endsWith("\r\n\r\n") do
      val next = in.read()
      if next < 0 then throw new java.io.EOFException("The request head did not end.")
      out.write(next)
    out.toString("US-ASCII")

  private def key(head: String): String =
    head.linesIterator.find(_.toLowerCase.startsWith("sec-websocket-key:")).get.split(":")(1).trim

  /** The `Sec-WebSocket-Accept` value of RFC 6455, with the digest and the Base64 of the JDK. */
  def acceptKey(key: String): String =
    val digest = MessageDigest.getInstance("SHA-1")
    Base64.getEncoder.encodeToString(
      digest.digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes("US-ASCII"))
    )

  /** The `101` answer to the upgrade request with `head`. */
  def switching(head: String): String =
    "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
      s"Sec-WebSocket-Accept: ${acceptKey(key(head))}\r\n\r\n"

  private def readByte(in: InputStream): Int =
    val next = in.read()
    if next < 0 then throw new java.io.EOFException("The client ended the connection.")
    next

  /** Read one frame of the client with a payload below 126 bytes: it must be final and masked. */
  def readFrame(in: InputStream): (Int, Chunk[Byte]) =
    val first = readByte(in)
    val second = readByte(in)
    val length = second & 0x7f
    if (first & 0x80) == 0 || (second & 0x80) == 0 || length > 125 then
      throw new IllegalStateException(f"The client wrote the frame head $first%02x $second%02x.")
    val mask = Array.fill(4)(readByte(in))
    val payload = Array.tabulate(length)(index => (readByte(in) ^ mask(index % 4)).toByte)
    (first & 0x0f, Chunk.from(payload))

  /** Answer the upgrade, send "hello" as two fragments, and answer the Close frame of the client.
    */
  def fragmentedSession(
      head: String,
      in: InputStream,
      out: OutputStream
  ): Vector[(Int, Chunk[Byte])] =
    out.write(switching(head).getBytes("US-ASCII"))
    // A text frame that is not final with "hel", then a final continuation frame with "lo".
    out.write(Array[Byte](0x01, 0x03, 'h', 'e', 'l'))
    out.write(Array[Byte](0x80.toByte, 0x02, 'l', 'o'))
    out.flush()
    val closing = readFrame(in)
    // A Close frame with the code 1000.
    out.write(Array[Byte](0x88.toByte, 0x02, 0x03, 0xe8.toByte))
    out.flush()
    Vector(closing)
  end fragmentedSession

  /** Serve one connection of `listener` on a thread of its own. It waits for the client without a
    * limit, because a busy machine can start the client late. The scope owns the listener: its end
    * closes the listener, which also ends that wait. A client that connected and then sends nothing
    * for `silence` ends the session with an error.
    */
  def serve(listener: => ServerSocket, silence: Duration = 1.minute)(
      session: (String, InputStream, OutputStream) => Vector[(Int, Chunk[Byte])]
  ): Served < (Scope & Sync) =
    Scope.acquireRelease(Sync.defer(listener))(server => Sync.defer(server.close())).map { server =>
      Sync.defer {
        val seen = new CompletableFuture[Seen]
        val work: Runnable = () =>
          try
            val socket = server.accept()
            try
              socket.setSoTimeout(silence.toMillis.toInt)
              val head = readHead(socket.getInputStream)
              val frames = session(head, socket.getInputStream, socket.getOutputStream)
              val _ = seen.complete(Seen(head, frames))
            finally socket.close()
          catch
            case error: Exception =>
              val _ = seen.completeExceptionally(error)
        val thread = new Thread(work)
        thread.setDaemon(true)
        thread.start()
        Served(server.getLocalPort, seen)
      }
    }
  end serve

  /** A certificate for `127.0.0.1` that signs itself, made by `keytool` of the running JDK for one
    * test: the server context that holds its key, and the certificate as a PEM file.
    */
  final case class TlsMaterial(context: SSLContext, certificate: Path)

  object TlsMaterial:
    private val password = "test-only".toCharArray

    private def keytool(arguments: String*): Unit =
      val tool = Path.of(java.lang.System.getProperty("java.home"), "bin", "keytool").toString
      val process = new ProcessBuilder((tool +: arguments)*).redirectErrorStream(true).start()
      if !process.waitFor(60, TimeUnit.SECONDS) then
        val _ = process.destroyForcibly()
        throw new IllegalStateException("keytool did not end in 60 seconds.")
      else if process.exitValue() != 0 then
        val output = new String(process.getInputStream.readAllBytes())
        throw new IllegalStateException(s"keytool failed: $output")

    /** `subject` is the one name of the certificate, in the form of a `keytool` extension. */
    def make(subject: String = "ip:127.0.0.1"): TlsMaterial =
      val directory = Files.createTempDirectory("signalr-client-tls")
      directory.toFile.deleteOnExit()
      val store = directory.resolve("server.p12")
      val certificate = directory.resolve("server.pem")
      keytool(
        "-genkeypair",
        "-alias",
        "hub",
        "-keyalg",
        "RSA",
        "-keysize",
        "2048",
        "-dname",
        "CN=127.0.0.1",
        "-ext",
        s"san=$subject",
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        store.toString,
        "-storepass",
        new String(password),
        "-keypass",
        new String(password)
      )
      keytool(
        "-exportcert",
        "-rfc",
        "-alias",
        "hub",
        "-keystore",
        store.toString,
        "-storepass",
        new String(password),
        "-file",
        certificate.toString
      )
      val keys = KeyStore.getInstance("PKCS12")
      val input = Files.newInputStream(store)
      try keys.load(input, password)
      finally input.close()
      // The key is in memory now. The certificate stays for the client until the tests end.
      Files.delete(store)
      certificate.toFile.deleteOnExit()
      val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
      managers.init(keys, password)
      val context = SSLContext.getInstance("TLS")
      context.init(managers.getKeyManagers, null, null)
      TlsMaterial(context, certificate)
    end make
  end TlsMaterial
end KyoNetTransportTest
