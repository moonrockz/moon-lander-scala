package moonrockz.lander.signalr.compat

import java.nio.file.{Files, Path}
import kyo.*

/** Where the runner finds the fixtures of the suite. */
final case class Layout(root: Path, classpath: String, java: Path):
  def dotnet: Path = root.resolve("signalr-peers").resolve("dotnet")
  def globalJson: Path = root.resolve(Pins.GlobalJsonPath)
  def miseConfig: Path = root.resolve(Pins.MiseConfigPath)
  def js: Path = root.resolve("signalr-peers").resolve("js")

  /** The linked client of Scala.js: one script for Node.js, Bun and a page. */
  def scalaJsClient: Path =
    root.resolve("signalr-peers").resolve("scala-js").resolve("linked").resolve("main.js")

  /** The linked program of Scala Native. The build of the runner puts it there on Linux. */
  def nativeProgram: Path =
    root.resolve("signalr-peers").resolve("scala-native").resolve("linked").resolve("program")

object Layout:
  /** System property with the root directory of the repository. */
  val RootProperty = "signalr.compat.root"

  /** System property with the class path of the fixture programs of this port. */
  val ClasspathProperty = "signalr.compat.classpath"

  /** The layout from the system properties that the build sets for the runner. */
  def fromProperties: Either[String, Layout] =
    for
      root <- sys.props.get(RootProperty).toRight(s"The system property $RootProperty is not set.")
      classpath <- sys.props
        .get(ClasspathProperty)
        .toRight(s"The system property $ClasspathProperty is not set.")
    yield Layout(
      Path.of(root),
      classpath,
      Path.of(sys.props("java.home"), "bin", "java")
    )
end Layout

/** The two processes of one pair. The client is known when the server said where it listens. */
final case class PairLaunch(server: Launch, client: ReportLine.Ready => Launch)

/** The time limits of the run of one pair. */
final case class RunLimits(serverStart: Duration, clientRun: Duration, serverStop: Duration)

/** The processes of one signal run. The client is known when the server said where it listens, and
  * the program that sends the signal when the server has a process ID.
  */
final case class SignalLaunch(
    server: Launch,
    client: ReportLine.Ready => Launch,
    send: ProcessId => Launch
)

/** The time limits of a signal run: for the server to listen, for the client to complete its
  * invocation, for the program that sends the signal, for the client to end after the signal, and
  * for the server to end after its client.
  */
final case class SignalLimits(
    serverStart: Duration,
    connect: Duration,
    send: Duration,
    afterSignal: Duration,
    serverStop: Duration
)

/** A moment that a step of a run has to end by, on the clock of the JVM that never goes back. */
opaque type Until = Long

object Until:
  /** The moment that is `limit` from now. */
  def after(limit: Duration): Until = java.lang.System.nanoTime() + limit.toNanos

  extension (until: Until)
    /** The time that is left, and no time when the moment passed. */
    def remaining: Duration =
      Duration.fromNanos(math.max(0L, until - java.lang.System.nanoTime()))

/** How the read of the lines of a client ended. */
enum ClientRead derives CanEqual:
  /** The client ended. */
  case Ended(lines: Vector[ReportLine])

  /** The time limit came first. `lines` holds what the client wrote until then. */
  case TimedOut(lines: Vector[ReportLine])

  def lines: Vector[ReportLine]

/** How the wait for the invocation of the holding client ended. */
enum Held derives CanEqual:
  /** The client said that its invocation completed. */
  case Connected(lines: Vector[ReportLine])

  /** The client ended before that. */
  case Ended(lines: Vector[ReportLine])

  /** The time limit came first. */
  case TimedOut(lines: Vector[ReportLine])

/** The command of each side of a pair. Pure. */
object Launches:
  /** A .NET program runs on a patch of its own major and minor version and never on a later major
    * version, and it sends nothing home.
    */
  private val dotnetEnvironment: Map[String, String] = Map(
    "DOTNET_ROLL_FORWARD" -> "LatestPatch",
    "DOTNET_CLI_TELEMETRY_OPTOUT" -> "1",
    "DOTNET_NOLOGO" -> "1"
  )

  private def ours(layout: Layout, mainClass: String, arguments: Vector[String]): Launch =
    Launch(
      Program(layout.java.toString),
      mainClass +: arguments,
      layout.root,
      // The class path can pass the length that a command line may have on Windows.
      Map("CLASSPATH" -> layout.classpath)
    )

  /** The linked program of Scala Native in `role`. */
  private[compat] def native(layout: Layout, role: NativeRole, arguments: Vector[String]): Launch =
    Launch(
      Program(layout.nativeProgram.toString),
      role.word +: arguments,
      layout.root,
      Map.empty
    )

  /** The hub program of this port for the target of `server`. */
  private def ourHub(server: OurServer, layout: Layout, arguments: Vector[String]): Launch =
    server match
      case OurServer.Jvm => ours(layout, hubProgram, arguments)
      case OurServer.Native => native(layout, NativeRole.Hub, arguments)

  private def dotnet(
      layout: Layout,
      project: String,
      version: DotNet,
      arguments: Vector[String]
  ): Launch =
    val assembly = layout.dotnet
      .resolve(project)
      .resolve("bin")
      .resolve("Release")
      .resolve(s"net${version.major}.0")
      .resolve(s"$project.dll")
    Launch(Program("dotnet"), assembly.toString +: arguments, layout.dotnet, dotnetEnvironment)

  private val hubProgram = "moonrockz.lander.signalr.compat.HubProgram"

  /** The server of `pair`. For a page it also serves the page and the linked client, so page and
    * hub have one origin.
    */
  def server(pair: Pair, layout: Layout): Launch =
    pair match
      case Pair.OurClientWith(_, hub) => dotnet(layout, "Hub", hub, Vector.empty)
      case Pair.Ours(server, _) => ourHub(server, layout, Vector.empty)
      case Pair.OurServerWith(server, _) => ourHub(server, layout, Vector.empty)
      case Pair.OursInChromium(server) =>
        ourHub(server, layout, Vector("--page", layout.scalaJsClient.toString))

  /** The path of the hub with the short client timeout on the server of `pair`. Our program serves
    * it on a port of its own; the ASP.NET Core fixture serves it at another path.
    */
  def shortPath(pair: Pair): String = if pair.ourServer.nonEmpty then "/scenarios" else "/short"

  /** The arguments that every client program takes. */
  def clientArguments(
      pair: Pair,
      ready: ReportLine.Ready,
      runKey: RunKey,
      scenarios: Vector[Scenario]
  ): Vector[String] =
    val peer = pair match
      case Pair.OurClientWith(_, hub) => s"net${hub.major}"
      case Pair.Ours(_, _) | Pair.OurServerWith(_, _) | Pair.OursInChromium(_) => "moon-lander"
    Vector(
      s"http://127.0.0.1:${ready.port.number}/scenarios",
      s"http://127.0.0.1:${ready.shortPort.number}${shortPath(pair)}",
      peer,
      runKey.text
    ) ++ scenarios.map(_.id.text)
  end clientArguments

  /** A client of this port as a process. */
  def ourClient(client: OurClient, layout: Layout, arguments: Vector[String]): Launch =
    client match
      case OurClient.Jvm => ours(layout, "moonrockz.lander.signalr.compat.ClientProgram", arguments)
      case OurClient.Native => native(layout, NativeRole.Client, arguments)
      // The linked script of Scala.js, the same file for each host.
      case OurClient.Js(host) =>
        Launch(
          Program(host.command),
          layout.scalaJsClient.toString +: arguments,
          layout.root,
          Map.empty
        )

  /** The server of a silent run. */
  def silentServer(layout: Layout): Launch =
    ours(layout, "moonrockz.lander.signalr.compat.SilentProgram", Vector.empty)

  /** The arguments of a client of this port for a silent run. The silent server says its two ports
    * in the line that a hub program writes: first the one that sends nothing, and then the one that
    * answers the handshake.
    */
  def silentArguments(ready: ReportLine.Ready, checks: Vector[SilentCheck]): Vector[String] =
    Vector(
      ClientArguments.SilentWord,
      s"http://127.0.0.1:${ready.port.number}/silent",
      s"http://127.0.0.1:${ready.shortPort.number}/silent"
    ) ++ checks.map(_.id.text)

  /** The client of `pair`. `limit` is the time that the runner gives it; the program that runs the
    * page gets it, so it can say what the page did before the runner ends it.
    */
  def client(pair: Pair, layout: Layout, arguments: Vector[String], limit: Duration): Launch =
    def scala(client: OurClient): Launch = ourClient(client, layout, arguments)
    pair match
      case Pair.Ours(_, client) => scala(client)
      case Pair.OurClientWith(client, _) => scala(client)
      case Pair.OurServerWith(_, Partner.DotNetClient(version)) =>
        dotnet(layout, "Client", version, arguments)
      case Pair.OurServerWith(_, Partner.OfficialJs(version, host)) =>
        Launch(
          Program(host.command),
          Vector("client.mjs", s"signalr-${version.major}") ++ arguments,
          layout.js,
          Map.empty
        )
      case Pair.OursInChromium(_) =>
        // Five seconds before the limit of the runner, so the reason of the program is read.
        val millis = math.max(limit.toMillis - PageMargin.toMillis, PageMargin.toMillis)
        Launch(
          Program("node"),
          Vector("chromium.mjs", millis.toString) ++ arguments,
          layout.js,
          Map.empty
        )
    end match
  end client

  /** How long before the limit of the runner the program of a page gives up by itself. */
  val PageMargin: Duration = 5.seconds

  /** The hub program of this port that a host runs with the signals of its process. */
  val signalHubProgram = "signalrpeers.SignalHubProgram"

  /** The Perl program that puts SIGINT and SIGTERM back to their default action and then becomes
    * the program that its arguments name, with the same process ID.
    */
  val DefaultSignals: String =
    """$SIG{INT} = $SIG{TERM} = 'DEFAULT'; exec { $ARGV[0] } @ARGV or die "exec $ARGV[0]: $!\n";"""

  /** `launch` with SIGINT and SIGTERM at their default action, on Linux and macOS. A process that
    * the JVM starts, or a background job of a shell, can inherit an ignored SIGINT. Then a .NET
    * program ignores the signal, and a host of this port refuses to start. Perl does the step
    * because GNU `env --default-signal` does not exist on macOS, and a shell cannot do it.
    */
  def withDefaultSignals(launch: Launch): Launch =
    Launch(
      Program("perl"),
      Vector("-e", DefaultSignals, "--") ++ launch.command,
      launch.directory,
      launch.environment
    )

  /** The console program of Windows with these arguments, on the newest runtime of the suite. */
  private def consoleEvents(layout: Layout, arguments: Vector[String]): Launch =
    dotnet(layout, "ConsoleEvents", DotNet.V11, arguments)

  /** `launch` in a hidden console of its own, with Ctrl+C turned on, on Windows. A console event
    * goes to each process of a console, and a process inherits "ignore Ctrl+C" from its parent. The
    * console program is the process that the runner sees: it passes on the standard streams and the
    * exit code of `launch`.
    */
  def inOwnConsole(launch: Launch, layout: Layout): Launch =
    val host = consoleEvents(layout, "host" +: launch.command)
    Launch(host.program, host.arguments, launch.directory, host.environment ++ launch.environment)

  /** The server of a signal run, started for the way that its signal comes. */
  private[compat] def signalServer(server: SignalServer, way: SignalWay, layout: Layout): Launch =
    val plain = server match
      case SignalServer.Ours(OurServer.Jvm) => ours(layout, signalHubProgram, Vector.empty)
      case SignalServer.Ours(OurServer.Native) =>
        native(layout, NativeRole.SignalHub, Vector.empty)
      case SignalServer.AspNet(version) => dotnet(layout, "Hub", version, Vector.empty)
    way match
      case SignalWay.Kill(_) => withDefaultSignals(plain)
      case SignalWay.Console(_) => inOwnConsole(plain, layout)

  /** The official JavaScript client in Node.js that holds one connection to the hub. */
  def holdingClient(layout: Layout, ready: ReportLine.Ready): Launch =
    Launch(
      Program("node"),
      Vector(
        "hold.mjs",
        s"signalr-${Judge.HoldingClient.major}",
        s"http://127.0.0.1:${ready.port.number}/scenarios"
      ),
      layout.js,
      Map.empty
    )

  /** The program that sends a signal by `way` to the process `pid`, which is the server for `kill`
    * and the console program that hosts the server on Windows.
    */
  private[compat] def signalSender(way: SignalWay, pid: ProcessId, layout: Layout): Launch =
    way match
      case SignalWay.Kill(signal) =>
        Launch(
          Program("kill"),
          Vector(s"-${signal.flag}", pid.number.toString),
          layout.root,
          Map.empty
        )
      case SignalWay.Console(event) =>
        consoleEvents(layout, Vector("send", event.word, pid.number.toString))

  /** The processes of the signal run of `plan`. */
  def ofSignal(plan: SignalPlan, layout: Layout): SignalLaunch =
    SignalLaunch(
      signalServer(plan.asked.server, plan.way, layout),
      ready => holdingClient(layout, ready),
      pid => signalSender(plan.way, pid, layout)
    )

  /** The two processes of the run of `plan`. */
  def of(plan: ClientPlan, layout: Layout, runKey: RunKey, limit: Duration): PairLaunch =
    plan.asked match
      case Asked.OfPair(pair, scenarios) =>
        PairLaunch(
          server(pair, layout),
          ready => client(pair, layout, clientArguments(pair, ready, runKey, scenarios), limit)
        )
      case Asked.Silent(client, silent) =>
        PairLaunch(
          silentServer(layout),
          ready => ourClient(client, layout, silentArguments(ready, silent))
        )
end Launches

/** Starts each pair, reads its lines, and gives its verdict. */
object Runner extends KyoApp:
  /** Most time for a server to say that it listens. */
  val ServerStartLimit: Duration = 60.seconds

  /** Most time for a client beyond the limits of its scenarios. */
  val ClientStartLimit: Duration = 60.seconds

  /** Most time for a server to end after its standard input ended. */
  val ServerStopLimit: Duration = 10.seconds

  /** Most time for the program that sends a signal. */
  val SendLimit: Duration = 5.seconds

  /** Most time for the holding client to end after the signal. A stop of ASP.NET Core takes less
    * than a second, and our hub drains within two.
    */
  val SignalLimit: Duration = 15.seconds

  /** The limits of a signal run. */
  val signalLimits: SignalLimits =
    SignalLimits(
      serverStart = ServerStartLimit,
      connect = ClientStartLimit,
      send = SendLimit,
      afterSignal = SignalLimit,
      serverStop = ServerStopLimit
    )

  /** The limits of a run that asks its client for `asked`. */
  def limits(asked: Vector[RunCheck]): RunLimits =
    RunLimits(
      ServerStartLimit,
      ClientStartLimit + Driver.ScenarioLimit * asked.length,
      ServerStopLimit
    )

  /** Read the lines of a server until it says that it listens. */
  private def awaitReady(
      server: Child,
      until: Until,
      seen: Vector[ReportLine]
  ): (Vector[ReportLine], Either[Failure, ReportLine.Ready]) < Sync =
    server.next(until.remaining).map {
      case Absent => (seen, Left(Failure.TimedOut(Step.ServerStart)))
      case Present(Output.End) =>
        server.tail.map(tail => (seen, Left(Failure.ServerNotReady(tail))))
      case Present(Output.Line(text)) =>
        ReportLine.parse(text) match
          case ready: ReportLine.Ready => (seen, Right(ready))
          case line => awaitReady(server, until, seen :+ line)
    }

  /** Read the lines of a client until it ends, or until the time limit. */
  private def readClient(
      client: Child,
      until: Until,
      seen: Vector[ReportLine]
  ): ClientRead < Sync =
    client.next(until.remaining).map {
      case Absent => ClientRead.TimedOut(seen)
      case Present(Output.End) => ClientRead.Ended(seen)
      case Present(Output.Line(text)) =>
        readClient(client, until, seen :+ ReportLine.parse(text))
    }

  /** Read the lines of the holding client until it says that its invocation completed. */
  private def awaitConnected(
      client: Child,
      until: Until,
      seen: Vector[ReportLine]
  ): Held < Sync =
    client.next(until.remaining).map {
      case Absent => Held.TimedOut(seen)
      case Present(Output.End) => Held.Ended(seen)
      case Present(Output.Line(text)) =>
        val lines = seen :+ ReportLine.parse(text)
        if lines.last == ReportLine.Passed(SignalCheck.Connected) then Held.Connected(lines)
        else awaitConnected(client, until, lines)
    }

  /** The failure in the end of a client that closed its output after `lines`. A client that closed
    * its output ends at once, and its exit code is part of its result. What it wrote last can name
    * its reason, such as a page that threw.
    */
  private def clientEnd(
      client: Child,
      lines: Vector[ReportLine],
      until: Until
  ): Vector[Failure] < Sync =
    client.exitCode(until.remaining).map {
      case Present(code) =>
        client.tail.map(tail => Judge.clientExit(lines, code, ClientTail.of(tail)).toVector)
      case Absent => Vector(Failure.TimedOut(Step.ClientRun))
    }

  /** Start the server of `run`, wait until it listens, start the client, and give both to `body`.
    * Each process ends with the scope, whatever a step met.
    */
  private def started(
      run: Run,
      server: Launch,
      client: ReportLine.Ready => Launch,
      serverStart: Duration
  )(body: (Child, Vector[ReportLine], Child) => Verdict < Async): Verdict < Async =
    def failed(failure: Failure): Verdict = Verdict.of(run, Vector(failure))
    def notStarted(side: Side, fault: NotStarted): Verdict =
      failed(Failure.NotStarted(side, fault.program, fault.reason))
    Scope.run {
      Child.start(server).map {
        case Left(fault) => notStarted(Side.Server, fault)
        case Right(listening) =>
          awaitReady(listening, Until.after(serverStart), Vector.empty).map {
            case (_, Left(failure)) => failed(failure)
            case (serverLines, Right(ready)) =>
              Child.start(client(ready)).map {
                case Left(fault) => notStarted(Side.Client, fault)
                case Right(connecting) => body(listening, serverLines, connecting)
              }
          }
      }
    }
  end started

  /** Run the pair or the silent run of `plan`, with the fixtures of `layout`. */
  def run(plan: ClientPlan, layout: Layout, runKey: RunKey): Verdict < Async =
    val within = limits(plan.asked.checks)
    run(plan.asked, Launches.of(plan, layout, runKey, within.clientRun), within)

  /** Run the signal run of `plan`, with the fixtures of `layout`. */
  def run(plan: SignalPlan, layout: Layout): Verdict < Async =
    run(plan.asked, Launches.ofSignal(plan, layout), signalLimits)

  /** Run the signal run that `asked` asks for with the processes of `launch`.
    *
    * The steps follow one another in one fiber: the server listens, the client says that its
    * invocation completed, the signal goes to the server, the client ends, and the server ends with
    * the exit code 0. The standard input of the server stays open to the end: its end stops a hub
    * program too, and would hide a server that ignores the signal.
    */
  def run(asked: Asked.Signal, launch: SignalLaunch, limits: SignalLimits): Verdict < Async =
    def failed(failures: Vector[Failure]): Verdict = Verdict.of(asked.run, failures)

    /** Start the program that sends the signal, and wait for its end. */
    def send(pid: ProcessId): Option[SendFault] < Async =
      Scope.run {
        Child.start(launch.send(pid)).map {
          case Left(fault) => Some(SendFault.NotStarted(fault.program, fault.reason))
          case Right(sender) =>
            sender.exitCode(limits.send).map {
              case Present(code) => FaultCode.of(code).map(SendFault.Refused(_))
              case Absent => Some(SendFault.Slow)
            }
        }
      }

    /** The client ended after `lines`: its exit code, and then the exit code of the server. */
    def ended(
        server: Child,
        serverLines: Vector[ReportLine],
        client: Child,
        lines: Vector[ReportLine],
        until: Until
    ): Verdict < Sync =
      for
        exit <- clientEnd(client, lines, until)
        stopped <- server.exitCode(limits.serverStop).map {
          case Present(code) => Judge.serverExit(code).toVector
          case Absent => Vector(Failure.TimedOut(Step.ServerStop))
        }
      yield failed(exit ++ Judge.verdict(asked, serverLines, lines).failures ++ stopped)

    started(asked.run, launch.server, launch.client, limits.serverStart) {
      (server, serverLines, client) =>
        awaitConnected(client, Until.after(limits.connect), Vector.empty).map {
          // No signal is sent to a server whose client never held a connection.
          case Held.TimedOut(_) => failed(Vector(Failure.TimedOut(Step.ClientConnect)))
          case Held.Ended(lines) =>
            clientEnd(client, lines, Until.after(limits.connect)).map { exit =>
              failed(exit ++ Judge.verdict(asked, serverLines, lines).failures)
            }
          case Held.Connected(connected) =>
            send(server.pid).map {
              case Some(fault) => failed(Vector(Failure.SignalNotSent(fault)))
              case None =>
                val until = Until.after(limits.afterSignal)
                readClient(client, until, connected).map {
                  case ClientRead.Ended(lines) => ended(server, serverLines, client, lines, until)
                  case ClientRead.TimedOut(_) =>
                    // The failure says which side did not do its part.
                    server.running.map { still =>
                      if still then failed(Vector(Failure.SignalIgnored(asked.signal)))
                      else failed(Vector(Failure.TimedOut(Step.ClientRun)))
                    }
                }
            }
        }
    }
  end run

  /** Run what `asked` asks for with the processes of `launch`. Each process ends with the scope,
    * whatever a step met. The suite calls the `run` that takes a plan, and a test calls this one
    * with programs of its own.
    */
  private[compat] def run(
      asked: Asked.Listed,
      launch: PairLaunch,
      limits: RunLimits
  ): Verdict < Async =
    /** The server listens: run the client, and then end the server. */
    def withClient(
        server: Child,
        serverLines: Vector[ReportLine],
        client: Child
    ): Verdict < Sync =
      val until = Until.after(limits.clientRun)
      for
        read <- readClient(client, until, Vector.empty)
        exit <- (read match
          case ClientRead.Ended(lines) => clientEnd(client, lines, until)
          case ClientRead.TimedOut(_) => Vector(Failure.TimedOut(Step.ClientRun))
        ): Vector[Failure] < Sync
        stopped = read.lines.contains(ReportLine.Passed(Scenario.ServerStop))
        _ <- server.closeInput
        // A server that a scenario stopped ends by itself, with the exit code 0.
        ended <- (if stopped then
                    server.exitCode(limits.serverStop).map {
                      case Present(code) => Judge.serverExit(code).toVector
                      case Absent => Vector(Failure.TimedOut(Step.ServerStop))
                    }
                  else Vector.empty): Vector[Failure] < Sync
      yield Verdict.of(
        asked.run,
        exit ++ Judge.verdict(asked, serverLines, read.lines).failures ++ ended
      )
      end for
    end withClient

    started(asked.run, launch.server, launch.client, limits.serverStart)(withClient)
  end run

  /** What the arguments ask for. */
  enum Request derives CanEqual:
    /** Compare the SDK pins and run nothing. The task asks for this before it builds a fixture. */
    case Pins

    /** Run what each of `asked` asks for. `required` holds the system that the task read, when it
      * told one.
      */
    case Runs(asked: Vector[Asked], required: RequiredRuns = RequiredRuns.WhereSupported)

  /** The argument with the system that the task read: `linux`, `macos` or `windows`. */
  val RequireRuns = "--require-runs"

  private val systemWords: String = SuiteSystem.values.map(_.word).mkString(", ")

  /** Read `--pair <name>` and `--scenario <name>`, each any number of times. `--pair` names a pair,
    * a silent run or a signal run. No `--pair` means every run, and with `--scenario` every pair.
    * `--require-runs <system>` fails each signal run and each run of the Scala Native program when
    * the runner reads another system. `--pins` stands alone.
    */
  def parse(arguments: Vector[String]): Either[String, Request] =
    def loop(
        rest: List[String],
        pairs: Vector[Run],
        scenarios: Vector[Scenario],
        required: RequiredRuns
    ): Either[String, Request] =
      rest match
        case "--pins" :: tail =>
          // The task adds the system that it read to the arguments of its caller, and
          // `--pins` can be one of them. The pins start no run, so the system changes nothing
          // for them, but it has to be one that the suite knows.
          val alone = pairs.isEmpty && scenarios.isEmpty
          val system = tail match
            case Nil => true
            case RequireRuns :: word :: Nil => SuiteSystem.named(word).nonEmpty
            case _ => false
          if alone && system then Right(Request.Pins)
          else Left("The argument --pins stands alone.")
        case RequireRuns :: word :: tail =>
          SuiteSystem.named(word) match
            case Some(system) => loop(tail, pairs, scenarios, RequiredRuns.Required(system))
            case None =>
              Left(s"The system '$word' of $RequireRuns is not one of $systemWords.")
        case RequireRuns :: Nil =>
          Left(s"The argument $RequireRuns takes one of $systemWords.")
        case "--pair" :: name :: tail =>
          Run.named(name) match
            case Some(run) => loop(tail, pairs :+ run, scenarios, required)
            case None =>
              Left(s"The pair '$name' is not one of ${Run.all.map(_.name).mkString(", ")}.")
        case "--scenario" :: name :: tail =>
          Scenario.named(name) match
            case Some(scenario) => loop(tail, pairs, scenarios :+ scenario, required)
            case None =>
              Left(
                s"The scenario '$name' is not one of ${Scenario.values.map(_.id.text).mkString(", ")}."
              )
        case Nil =>
          val only = if scenarios.isEmpty then None else Some(scenarios.distinct)
          val ownChecks = pairs.collectFirst {
            case Run.Silent(_) => "silent"
            case Run.Signal(_, _) => "signal"
          }
          // A scenario is of the list of the pairs, so it limits no silent run and no signal run.
          ownChecks.filter(_ => only.nonEmpty) match
            case Some(kind) => Left(s"A $kind run takes no --scenario: it runs its own checks.")
            case None =>
              val runs =
                if pairs.nonEmpty then pairs.distinct
                else if only.isEmpty then Run.all
                else Run.pairs
              Right(Request.Runs(runs.map(Asked.of(_, only)), required))
        case other :: _ =>
          Left(
            s"The argument '$other' is not known. Use --pair, --scenario, " +
              s"$RequireRuns with one of $systemWords, or --pins alone."
          )
    loop(arguments.toList, Vector.empty, Vector.empty, RequiredRuns.WhereSupported)
  end parse

  /** Compare the SDK of `global.json` with the first `dotnet` pin of mise, and the Playwright of
    * the JavaScript peers with the one of the browser tests. A file that is not there names no
    * version.
    */
  def pins(layout: Layout): Either[PinFault, SdkVersion] < Sync =
    def read(path: Path): String =
      if Files.isRegularFile(path) then Files.readString(path) else ""
    Sync.defer {
      for
        sdk <- Pins.check(GlobalJson(read(layout.globalJson)), MiseConfig(read(layout.miseConfig)))
        _ <- Pins.browser(
          PackageJson(read(layout.root.resolve(Pins.PeersPackagePath))),
          PackageJson(read(layout.root.resolve(Pins.BrowserTestsPackagePath)))
        )
      yield sdk
    }

  /** The result of `asked` on `host` under `rule`. `listed` runs the plan of a pair or of a silent
    * run, and `signal` the plan of a signal run. A run with no plan starts no process: neither of
    * the two is looked at for it.
    */
  def result(host: SuiteHost, rule: RequiredRuns, asked: Asked)(
      listed: ClientPlan => Verdict < Async,
      signal: SignalPlan => Verdict < Async
  ): SuiteResult < Async =
    def ran(verdict: Verdict < Async): SuiteResult < Async = verdict.map(SuiteResult.Ran(asked, _))
    def planned(run: Asked.Listed): SuiteResult < Async =
      ClientPlan.of(host, rule, run) match
        case Left(notRun) => SuiteResult.NativeDidNotRun(notRun)
        case Right(plan) => ran(listed(plan))
    asked match
      case pair: Asked.OfPair => planned(pair)
      case silent: Asked.Silent => planned(silent)
      case run: Asked.Signal =>
        SignalPlan.of(host, rule, run) match
          case Left(notRun: NotRun) => SuiteResult.SignalNotRun(notRun)
          case Left(notRun: NativeNotRun) => SuiteResult.NativeDidNotRun(notRun)
          case Right(plan) => ran(signal(plan))
  end result

  private def exit(code: Int): Unit < Sync = Sync.defer(java.lang.System.exit(code))

  private def say(line: String): Unit < Sync =
    Sync.defer {
      java.lang.System.out.println(line)
      java.lang.System.out.flush()
    }

  run {
    val prepared =
      for
        request <- parse(args.toVector)
        layout <- Layout.fromProperties
        _ <- Either.cond(Files.isDirectory(layout.root), (), s"${layout.root} is not a directory.")
      yield (request, layout)
    prepared match
      case Left(problem) => say(problem).andThen(exit(2))
      case Right((request, layout)) =>
        // Every run checks the pins first, so a run that skips the task cannot use another SDK
        // without a word.
        pins(layout).map {
          case Left(fault) => say(s"FAIL pins: ${fault.text}").andThen(exit(1))
          case Right(sdk) =>
            request match
              case Request.Pins =>
                say(
                  s"pass pins: global.json and mise name the .NET SDK ${sdk.text}, and both " +
                    "package files pin one Playwright"
                )
                  .andThen(exit(0))
              case Request.Runs(asked, required) =>
                val stamp = java.lang.System.currentTimeMillis()
                // The system is read one time, before any process starts.
                val host = SuiteHost.named(sys.props.getOrElse("os.name", ""))
                Kyo
                  .foreach(asked.zipWithIndex) { case (each, index) =>
                    val key = RunKey.parse(s"run-$stamp-$index").getOrElse(sys.error("run key"))
                    result(host, required, each)(run(_, layout, key), run(_, layout)).map { known =>
                      Kyo.foreachDiscard(Judge.reportOf(known))(say).andThen(known)
                    }
                  }
                  .map { results =>
                    say(Judge.summaryOf(results.toVector))
                      .andThen(exit(Judge.exitOf(results.toVector)))
                  }
        }
    end match
  }
end Runner
