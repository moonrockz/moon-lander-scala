package moonrockz.lander.signalr.compat

import java.net.{InetAddress, ServerSocket}
import java.nio.file.{Files, Path}
import java.util.concurrent.atomic.AtomicInteger
import kyo.*
import kyo.net.NetPlatform
import moonrockz.lander.signalr.HubUrl
import moonrockz.lander.signalr.client.{KyoNetTransport, TransportFailure}
import scala.jdk.CollectionConverters.*
import scala.scalanative.unsafe.*

/** Whether `io_uring` can run in a process on this machine. */
private enum Ring(val word: String) derives CanEqual:
  case Ready extends Ring("ready")
  case Missing extends Ring("missing")

/** What a connection has to do. */
private enum Outcome derives CanEqual:
  /** It reaches the server, and the process has no `io_uring`. */
  case OnEpoll

  /** It fails with the cause `UnsupportedNetBackend`, and the server sees no connection. */
  case Refused

/** One case of the self-check. `kyo-net` chooses its backend one time for a process, so each case
  * has a process of its own. The outcomes are written down here and do not come from the rule of the
  * client, which is what the check is about.
  */
private enum BackendCase(
    val word: String,
    val named: Option[String],
    val httpFirst: Boolean,
    val ready: Outcome,
    val missing: Outcome
) derives CanEqual:
  /** The program names no backend. */
  case NoName extends BackendCase("no-name", None, false, Outcome.OnEpoll, Outcome.OnEpoll)

  /** The program names no backend and used `kyo-http` before. */
  case AfterHttp extends BackendCase("after-http", None, true, Outcome.Refused, Outcome.OnEpoll)

  /** The caller set `KYO_NET_BACKEND=io_uring`. */
  case NamedRing
      extends BackendCase("io-uring", Some("io_uring"), false, Outcome.Refused, Outcome.Refused)

/** The self-check of the network backend on Linux: `<case> [--ring ready|missing]`. With `--ring`
  * the machine has to be the one that the caller names, so a case cannot pass by the absence of
  * `io_uring`. It ends with 0 when the case holds, with 1 when it does not, and with 2 for arguments
  * that are not valid.
  */
object BackendCheck extends KyoApp:
  private val usage =
    s"Usage: ${NativeClientProgram.CheckWord} ${BackendCase.values.map(_.word).mkString("|")} " +
      "[--ring ready|missing]"

  private def parse(arguments: Vector[String]): Either[String, (BackendCase, Option[Ring])] =
    def caseOf(word: String) = BackendCase.values.find(_.word == word).toRight(usage)
    arguments match
      case Vector(word) => caseOf(word).map(_ -> None)
      case Vector(word, "--ring", ring) =>
        for
          found <- caseOf(word)
          expected <- Ring.values.find(_.word == ring).toRight(usage)
        yield found -> Some(expected)
      case _ => Left(usage)

  /** A server that answers each request with the status 403 and counts its connections. */
  final private class Refuser(socket: ServerSocket, count: AtomicInteger):
    def port: Int = socket.getLocalPort
    def connections: Int = count.get()

  private def startRefuser(): Refuser =
    val socket = new ServerSocket(0, 8, InetAddress.getLoopbackAddress)
    val count = new AtomicInteger
    val answer = "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
    val work: Runnable = () =>
      while true do
        val client = socket.accept()
        val _ = count.incrementAndGet()
        client.setSoTimeout(5000)
        // Read to the empty line that ends the request head.
        val in = client.getInputStream
        var last = 0
        while last != 0x0d0a0d0a && { val next = in.read(); last = (last << 8) | next; next >= 0 }
        do ()
        client.getOutputStream.write(answer.getBytes("US-ASCII"))
        client.close()
    val thread = new Thread(work, "refuser")
    thread.setDaemon(true)
    thread.start()
    new Refuser(socket, count)
  end startRefuser

  /** Whether this process holds an `io_uring`. The operating system says it, not `kyo-net`. */
  private def holdsRing(): Boolean =
    val entries = Files.list(Path.of("/proc/self/fd"))
    try
      entries.iterator.asScala.exists { entry =>
        try Files.readSymbolicLink(entry).toString.contains("io_uring")
        catch case _: java.io.IOException => false
      }
    finally entries.close()

  private def machine(): Ring =
    if RingProbe.kyo_uring_probe_available(256) != 0 then Ring.Ready else Ring.Missing

  private def check(asked: BackendCase, ring: Ring): Either[String, String] < Async =
    val server = startRefuser()
    val url = HubUrl
      .parse(s"http://127.0.0.1:${server.port}/hub")
      .getOrElse(sys.error("The address of the check is no hub URL."))
    val transport = new KyoNetTransport()
    val before =
      if asked.httpFirst then
        Abort
          .run[HttpException](HttpClient.getText(s"http://127.0.0.1:${server.port}/"))
          .unit
      else Kyo.unit
    for
      _ <- before
      earlier = server.connections
      negotiated <- Abort.run[TransportFailure](transport.negotiate(url, None))
      opened <- Abort.run[TransportFailure](Scope.run(transport.open(url, None).unit))
      connections = server.connections - earlier
      // A backend that the client refused can still run for the HTTP call of the program.
      ringHeld = holdsRing()
    yield
      val seen =
        s"negotiate gave $negotiated, open gave $opened, the server saw $connections " +
          s"connections, and the process ${if ringHeld then "holds" else "holds no"} io_uring"
      val refusal = TransportFailure.Unreachable("UnsupportedNetBackend")
      val expected = ring match
        case Ring.Ready => asked.ready
        case Ring.Missing => asked.missing
      val holds = expected match
        case Outcome.OnEpoll =>
          negotiated.map(_.status) == Result.succeed(403) &&
          opened == Result.fail(TransportFailure.Rejected(Some(403))) &&
          connections == 2 && !ringHeld
        case Outcome.Refused =>
          negotiated == Result.fail(refusal) && opened == Result.fail(refusal) && connections == 0
      // With a name the process never loads `kyo-net`. Load it now: where a ring is there, the
      // reading above has to find it, or it could not find one in the other cases.
      val reading = asked.named.isEmpty || ring == Ring.Missing || {
        val _ = NetPlatform.transport
        holdsRing()
      }
      if !holds then Left(s"expected $expected: $seen")
      else if !reading then Left("io_uring runs by name, and /proc/self/fd does not show it")
      else Right(seen)
    end for
  end check

  private def end(code: Int, line: String): Unit < Sync =
    Sync.defer {
      java.lang.System.out.println(line)
      java.lang.System.out.flush()
      java.lang.System.exit(code)
    }

  run {
    parse(args.toVector) match
      case Left(problem) => end(2, problem)
      case Right((asked, required)) =>
        val ring = machine()
        val name = sys.env.get("KYO_NET_BACKEND").filter(_.nonEmpty)
        val clue = s"backend-check ${asked.word} (io_uring ${ring.word})"
        if name != asked.named then
          end(2, s"$clue: KYO_NET_BACKEND has to be ${asked.named.getOrElse("not set")}")
        else if required.exists(_ != ring) then
          end(1, s"FAIL $clue: the caller says ${required.fold("")(_.word)}")
        else
          check(asked, ring).map {
            case Left(problem) => end(1, s"FAIL $clue: $problem")
            case Right(seen) => end(0, s"pass $clue: $seen")
          }
  }
end BackendCheck

/** The C function that `kyo-net` asks for its own choice. */
@extern
private object RingProbe:
  def kyo_uring_probe_available(depth: CInt): CInt = extern
