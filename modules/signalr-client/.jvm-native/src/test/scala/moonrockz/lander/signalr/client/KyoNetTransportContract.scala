package moonrockz.lander.signalr.client

import java.io.{ByteArrayOutputStream, InputStream, OutputStream}
import java.net.{InetAddress, ServerSocket}
import java.util.Base64
import java.util.concurrent.CompletableFuture
import kyo.*
import kyo.net.NetTlsConfig
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.{AccessToken, HubUrl, SizeLimit}
import moonrockz.lander.signalr.testkit.{Limits, Names, Tokens}
import moonrockz.lander.testkit.{OwnThread, must}

/** `KyoNetTransport` against a server on plain Java sockets (`R136`, `R141`, `R152`), on the JVM
  * and on Scala Native. The server writes and reads frame bytes by hand, so it shares no code with
  * the client it checks. The cases run one after another, because each one blocks a thread in a
  * socket read.
  */
abstract class KyoNetTransportContract extends Test[Async]:
  import RawServer.*

  /** SHA-1 of the target. It must not be the one of the client, which the handshake checks. */
  protected def sha1(bytes: Array[Byte]): Array[Byte]

  override def config: RunConfig = super.config.sequential

  /** The `Sec-WebSocket-Accept` value of RFC 6455. */
  protected def acceptKey(key: String): String =
    Base64.getEncoder.encodeToString(
      sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes("US-ASCII"))
    )

  /** The `101` answer to the upgrade request with `head`. */
  protected def switching(head: String): String =
    "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
      s"Sec-WebSocket-Accept: ${acceptKey(keyOf(head))}\r\n\r\n"

  /** Answer the upgrade, send "hello" as two fragments, and answer the Close frame of the client.
    */
  protected def fragmentedSession(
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

  protected def url(scheme: String, port: Int): HubUrl =
    Names.url(s"$scheme://127.0.0.1:$port/chat?id=abc")

  protected val token: AccessToken = Tokens.access("t-ana")

  /** Open, read the fragmented message, close, and give what the server saw. */
  protected def exchange(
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

  "the accept key of the server is the one of the example in RFC 6455" in
    assert(acceptKey("dGhlIHNhbXBsZSBub25jZQ==") == "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=")

  /** The cases in which the client opens a connection. A target registers them where the client has
    * a network.
    */
  protected def overTheNetwork(): Unit =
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
            seen.frames == Vector(
              8 -> Chunk[Byte](0x03, 0xe8.toByte),
              EndOfInput -> Chunk[Byte](-1)
            )
          )
        end for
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
  end overTheNetwork

  "a fake server whose client never comes ends with the scope of its test" in {
    val listener = plainListener()
    for
      served <- Scope.run(serve(listener)(fragmentedSession))
      seen <- OwnThread.run(scala.util.Try(served.seen.get()))
    yield
      assert(listener.isClosed)
      assert(seen.isFailure)
  }
end KyoNetTransportContract

/** A server for one connection on a plain Java socket, and the frames that it reads. */
object RawServer:
  /** The close wait of a case that is not about that wait. A busy machine with few processors can
    * need more than the 5 seconds of the default before the client writes its Close frame.
    */
  val PatientClose: TimeLimit = Limits.seconds(60)

  /** Marks the end of the input of the client in what a session saw. It is no opcode. */
  val EndOfInput: Int = -1

  /** What the server saw of one connection: the request head and the frames of the client. */
  final case class Seen(head: String, frames: Vector[(Int, Chunk[Byte])])

  /** A fake server that runs: its port, and what it saw once its one connection ended. */
  final case class Served(port: Int, seen: CompletableFuture[Seen])

  def plainListener(): ServerSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress)

  private def readHead(in: InputStream): String =
    val out = new ByteArrayOutputStream
    while !out.toString("US-ASCII").endsWith("\r\n\r\n") do
      val next = in.read()
      if next < 0 then throw new java.io.EOFException("The request head did not end.")
      out.write(next)
    out.toString("US-ASCII")

  /** The key of the upgrade request with `head`. */
  def keyOf(head: String): String =
    head.linesIterator.find(_.toLowerCase.startsWith("sec-websocket-key:")).get.split(":")(1).trim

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
end RawServer
