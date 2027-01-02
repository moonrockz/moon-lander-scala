package moonrockz.lander.signalr.compat

import java.io.IOException
import java.net.{InetAddress, ServerSocket, Socket}
import java.nio.file.{Files, Path}
import java.util.concurrent.atomic.AtomicInteger
import kyo.*
import kyo.net.NetPlatform
import moonrockz.lander.signalr.{HubUrl, PeerProfile}
import moonrockz.lander.signalr.client.{ClientTransport, KyoNetTransport, TransportFailure}
import moonrockz.lander.signalr.server.{BindAddress, HubServer, ServerError, ServerOptions}
import scala.jdk.CollectionConverters.*
import scala.scalanative.unsafe.*

/** Whether `io_uring` can run in a process on this machine. */
private enum Ring(val word: String) derives CanEqual:
  case Ready extends Ring("ready")
  case Missing extends Ring("missing")

/** What the client and the hub server have to do. */
private enum Outcome derives CanEqual:
  /** A connection reaches its server, a hub server serves a client, and the process has no
    * `io_uring`.
    */
  case OnEpoll

  /** A connection fails with the cause `UnsupportedNetBackend`, and its server sees none. A bind
    * fails with the error for a backend that is not supported, and its port stays free.
    */
  case Refused

/** What the program does before the check looks at it. */
private enum Before derives CanEqual:
  /** The client connects, and then the program binds a hub server. */
  case ClientFirst

  /** The program binds a hub server, and then the client connects. */
  case ServerFirst

  /** The program uses `kyo-http`, and then it does as in `ClientFirst`. */
  case HttpFirst

/** One case of the self-check. `kyo-net` chooses its backend one time for a process, so each case
  * has a process of its own. The outcomes are written down here and do not come from the rule of
  * the port, which is what the check is about.
  */
private enum BackendCase(
    val word: String,
    val named: Option[String],
    val before: Before,
    val ready: Outcome,
    val missing: Outcome
) derives CanEqual:
  /** The program names no backend. */
  case NoName
      extends BackendCase("no-name", None, Before.ClientFirst, Outcome.OnEpoll, Outcome.OnEpoll)

  /** The program names no backend, and its hub server comes before its client. */
  case ServerFirst
      extends BackendCase(
        "server-first",
        None,
        Before.ServerFirst,
        Outcome.OnEpoll,
        Outcome.OnEpoll
      )

  /** The program names no backend and used `kyo-http` before. */
  case AfterHttp
      extends BackendCase("after-http", None, Before.HttpFirst, Outcome.Refused, Outcome.OnEpoll)

  /** The caller set `KYO_NET_BACKEND=io_uring`. */
  case NamedRing
      extends BackendCase(
        "io-uring",
        Some("io_uring"),
        Before.ClientFirst,
        Outcome.Refused,
        Outcome.Refused
      )
end BackendCase

/** The self-check of the network backend on Linux: `<case> [--ring ready|missing]`. With `--ring`
  * the machine has to be the one that the caller names, so a case cannot pass by the absence of
  * `io_uring`. It ends with 0 when the case holds, with 1 when it does not, and with 2 for
  * arguments that are not valid.
  */
object BackendCheck extends KyoApp:
  private val usage =
    s"Usage: ${NativeRole.BackendCheck.word} ${BackendCase.values.map(_.word).mkString("|")} " +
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

  /** Most time that one case takes. */
  private val Limit = 60.seconds

  /** A server that answers each request with the status 403 and counts its connections. */
  final private class Refuser(socket: ServerSocket, count: AtomicInteger):
    def port: Int = socket.getLocalPort

    /** The connections before this call. The server takes them in their order, so a connection of
      * this call that got its answer comes after each of them.
      */
    def connections(): Int =
      val marker = new Socket(InetAddress.getLoopbackAddress, port)
      try
        marker.setSoTimeout(5000)
        marker.getOutputStream.write("GET / HTTP/1.1\r\n\r\n".getBytes("US-ASCII"))
        val _ = marker.getInputStream.read()
        count.getAndSet(0) - 1
      finally marker.close()

  private def startRefuser(): Refuser =
    val socket = new ServerSocket(0, 8, InetAddress.getLoopbackAddress)
    val count = new AtomicInteger
    val answer = "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
    val work: Runnable = () =>
      while true do
        val client = socket.accept()
        val _ = count.incrementAndGet()
        // A client that leaves early ends its own connection only.
        try
          client.setSoTimeout(5000)
          // Read to the empty line that ends the request head.
          val in = client.getInputStream
          var last = 0
          while last != 0x0d0a0d0a && {
              val next = in.read(); last = (last << 8) | next; next >= 0
            }
          do ()
          client.getOutputStream.write(answer.getBytes("US-ASCII"))
        catch case _: IOException => ()
        finally client.close()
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
        catch case _: IOException => false
      }
    finally entries.close()

  private def machine(): Ring =
    if RingProbe.kyo_uring_probe_available(256) != 0 then Ring.Ready else Ring.Missing

  private def outcome(asked: BackendCase, ring: Ring): Outcome = ring match
    case Ring.Ready => asked.ready
    case Ring.Missing => asked.missing

  /** Both checks of a case, in its order. `Left` names the first one that does not hold. */
  private def check(asked: BackendCase, ring: Ring): Either[String, String] < Async =
    def both(
        first: => Either[String, String] < Async,
        second: => Either[String, String] < Async
    ): Either[String, String] < Async =
      first.map {
        case Left(problem) => Left(problem)
        case Right(seen) => second.map(_.map(more => s"$seen; $more"))
      }
    asked.before match
      case Before.ClientFirst | Before.HttpFirst =>
        both(connections(asked, ring), binding(outcome(asked, ring)))
      case Before.ServerFirst => both(binding(outcome(asked, ring)), connections(asked, ring))

  /** Bind a hub server to a port that is free, and let a client of this port invoke a method. */
  private def binding(expected: Outcome): Either[String, String] < Async =
    val port =
      val free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress)
      try free.getLocalPort
      finally free.close()
    def must[E, A](result: Result[E, A]): A =
      result.getOrElse(sys.error(s"The check has a value that is not valid: $result"))
    val address = must(BindAddress.of("127.0.0.1", port))
    val hub = must(HubUrl.parse(s"http://127.0.0.1:$port/scenarios"))
    val key = RunKey.parse("backend-check").getOrElse(sys.error("The run key is not valid."))
    val target = Target(hub, hub, PeerProfile.MoonLander, key)
    val served =
      for
        memory <- HubMemory.init
        _ <- HubServer.bind(address, ScenarioHub.hub(memory), ServerOptions(ScenarioHub.endpoint))
        lines <-
          given ClientTransport = new KyoNetTransport()
          Driver.runAll(Vector(Scenario.Invoke), target)(_ => ())
      yield lines
    Abort.run[ServerError](Scope.run(served)).map { result =>
      val seen = s"the bind gave ${result.map(_.map(ReportLine.render).mkString(", "))}"
      val holds = expected match
        case Outcome.OnEpoll =>
          result == Result.succeed(Vector(ReportLine.Passed(Scenario.Invoke))) && !holdsRing()
        case Outcome.Refused =>
          val refused = result match
            case Result.Failure(ServerError.UnsupportedBackend(_)) => true
            case _ => false
          refused && isFree(port)
      if holds then Right(seen) else Left(s"expected $expected: $seen")
    }
  end binding

  private def isFree(port: Int): Boolean =
    try
      new ServerSocket(port, 1, InetAddress.getLoopbackAddress).close()
      true
    catch case _: IOException => false

  private def connections(asked: BackendCase, ring: Ring): Either[String, String] < Async =
    val server = startRefuser()
    val url = HubUrl
      .parse(s"http://127.0.0.1:${server.port}/hub")
      .getOrElse(sys.error("The address of the check is no hub URL."))
    // The case is about a program whose HTTP call loaded `kyo-net` with no name. Without that call
    // the client would choose by itself, and the case would show nothing.
    val before: Maybe[String] < Async =
      if asked.before == Before.HttpFirst then
        Abort.run[HttpException](HttpClient.getText(s"http://127.0.0.1:${server.port}/")).map {
          result =>
            val requests = server.connections()
            val read =
              Flag.get("kyo.net.backend").collect { case flag: StaticFlag[?] => flag.value }
            if requests == 1 && read == Some("") then Absent
            else
              Present(
                s"the HTTP call gave $result, the server saw $requests connections, and kyo-net " +
                  s"read ${read.fold("no name yet")(name => s"the name '$name'")}"
              )
        }
      else Absent
    before.map {
      case Present(problem) => Left(problem)
      case Absent => connecting(asked, ring, server, url)
    }
  end connections

  private def connecting(
      asked: BackendCase,
      ring: Ring,
      server: Refuser,
      url: HubUrl
  ): Either[String, String] < Async =
    val transport = new KyoNetTransport()
    for
      negotiated <- Abort.run[TransportFailure](transport.negotiate(url, None))
      opened <- Abort.run[TransportFailure](Scope.run(transport.open(url, None).unit))
      connections = server.connections()
      // A backend that the client refused can still run for the HTTP call of the program.
      ringHeld = holdsRing()
    yield
      val seen =
        s"negotiate gave $negotiated, open gave $opened, the server saw $connections " +
          s"connections, and the process ${if ringHeld then "holds" else "holds no"} io_uring"
      val refusal = TransportFailure.Unreachable("UnsupportedNetBackend")
      val expected = outcome(asked, ring)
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
  end connecting

  private def end(how: ProgramEnd, line: String): Unit < Sync =
    Sync
      .defer {
        java.lang.System.out.println(line)
        java.lang.System.out.flush()
      }
      .andThen(Lines.exit(how))

  /** The end of a case, and the word of its line. */
  private def report(clue: String, result: Either[String, String]): Unit < Sync = result match
    case Left(problem) => end(ProgramEnd.Failed, s"FAIL $clue: $problem")
    case Right(seen) => end(ProgramEnd.Passed, s"pass $clue: $seen")

  run {
    parse(args.toVector) match
      case Left(problem) => end(ProgramEnd.BadArguments, problem)
      case Right((asked, required)) =>
        val ring = machine()
        val name = sys.env.get("KYO_NET_BACKEND").filter(_.nonEmpty)
        val clue = s"backend-check ${asked.word} (io_uring ${ring.word})"
        if name != asked.named then
          end(
            ProgramEnd.BadArguments,
            s"$clue: KYO_NET_BACKEND has to be ${asked.named.getOrElse("not set")}"
          )
        else if required.exists(_ != ring) then
          report(clue, Left(s"the caller says ${required.fold("")(_.word)}"))
        else
          Abort.run[Timeout](Async.timeout(Limit)(check(asked, ring))).map {
            case Result.Success(result) => report(clue, result)
            case Result.Failure(_) => report(clue, Left(s"no end in ${Limit.show}"))
            case Result.Panic(error) => report(clue, Left(error.toString))
          }
  }
end BackendCheck

/** The C function that `kyo-net` asks for its own choice. */
@extern
private object RingProbe:
  def kyo_uring_probe_available(depth: CInt): CInt = extern
