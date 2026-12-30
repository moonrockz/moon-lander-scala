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
      case Pair.Ours(_) | Pair.OurServerWith(_) => ours(layout, hubProgram, Vector.empty)
      case Pair.OursInChromium =>
        ours(layout, hubProgram, Vector("--page", layout.scalaJsClient.toString))

  /** The path of the hub with the short client timeout on the server of `pair`. Our program serves
    * it on a port of its own; the ASP.NET Core fixture serves it at another path.
    */
  def shortPath(pair: Pair): String = if pair.ourServer then "/scenarios" else "/short"

  /** The arguments that every client program takes. */
  def clientArguments(
      pair: Pair,
      ready: ReportLine.Ready,
      runKey: RunKey,
      scenarios: Vector[RunCheck]
  ): Vector[String] =
    val peer = pair match
      case Pair.OurClientWith(_, hub) => s"net${hub.major}"
      case Pair.Ours(_) | Pair.OurServerWith(_) | Pair.OursInChromium => "moon-lander"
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
  def silentArguments(ready: ReportLine.Ready, checks: Vector[RunCheck]): Vector[String] =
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
      case Pair.Ours(client) => scala(client)
      case Pair.OurClientWith(client, _) => scala(client)
      case Pair.OurServerWith(Partner.DotNetClient(version)) =>
        dotnet(layout, "Client", version, arguments)
      case Pair.OurServerWith(Partner.OfficialJs(version, host)) =>
        Launch(
          Program(host.command),
          Vector("client.mjs", s"signalr-${version.major}") ++ arguments,
          layout.js,
          Map.empty
        )
      case Pair.OursInChromium =>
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

  /** The two processes of `pair` for a client that is asked for `asked`. */
  def of(
      pair: Pair,
      asked: Vector[RunCheck],
      layout: Layout,
      runKey: RunKey,
      limit: Duration
  ): PairLaunch =
    PairLaunch(
      server(pair, layout),
      ready => client(pair, layout, clientArguments(pair, ready, runKey, asked), limit)
    )

  /** The two processes of `run` for a client that is asked for `asked`. */
  def of(
      run: Run,
      asked: Vector[RunCheck],
      layout: Layout,
      runKey: RunKey,
      limit: Duration
  ): PairLaunch =
    run match
      case Run.OfPair(pair) => of(pair, asked, layout, runKey, limit)
      case Run.Silent(client) =>
        PairLaunch(
          silentServer(layout),
          ready => ourClient(client, layout, silentArguments(ready, asked))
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

  /** Run `asked` on `run`, with the fixtures of `layout`. */
  def run(run: Run, asked: Vector[RunCheck], layout: Layout, runKey: RunKey): Verdict < Async =
    val within = limits(asked)
    this.run(run, asked, Launches.of(run, asked, layout, runKey, within.clientRun), within)

  /** Run `asked` on `run` with the processes of `launch`. Each process ends with the scope,
    * whatever a step met.
    */
  def run(
      run: Run,
      asked: Vector[RunCheck],
      launch: PairLaunch,
      limits: RunLimits
  ): Verdict < Async =
    def failed(failure: Failure): Verdict = Verdict.of(run, Vector(failure))
    def notStarted(side: Side, fault: NotStarted): Verdict =
      failed(Failure.NotStarted(side, fault.program, fault.reason))

    /** The server listens: run the client, and then end the server. */
    def withClient(
        server: Child,
        serverLines: Vector[ReportLine],
        client: Child
    ): Verdict < Sync =
      val until = Until.after(limits.clientRun)
      for
        read <- readClient(client, until, Vector.empty)
        // A client that closed its output ends at once. Its exit code is part of its result.
        exit <- (read match
          case ClientRead.Ended(lines) =>
            client.exitCode(until.remaining).map {
              case Present(code) => Judge.clientExit(lines, code).toVector
              case Absent => Vector(Failure.TimedOut(Step.ClientRun))
            }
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
        run,
        exit ++ Judge.verdict(run, asked, serverLines, read.lines).failures ++ ended
      )
      end for
    end withClient

    Scope.run {
      Child.start(launch.server).map {
        case Left(fault) => notStarted(Side.Server, fault)
        case Right(server) =>
          awaitReady(server, Until.after(limits.serverStart), Vector.empty).map {
            case (_, Left(failure)) => failed(failure)
            case (serverLines, Right(ready)) =>
              Child.start(launch.client(ready)).map {
                case Left(fault) => notStarted(Side.Client, fault)
                case Right(client) => withClient(server, serverLines, client)
              }
          }
      }
    }
  end run

  /** What the arguments ask for. */
  enum Request derives CanEqual:
    /** Compare the SDK pins and run nothing. The task asks for this before it builds a fixture. */
    case Pins

    /** Run the pairs and the silent runs of `runs`. `scenarios` limits the pairs to some scenarios.
      */
    case Runs(runs: Vector[Run], scenarios: Option[Vector[Scenario]])

  /** Read `--pair <name>` and `--scenario <name>`, each any number of times. `--pair` names a pair
    * or a silent run. No `--pair` means every pair and every silent run, and with `--scenario`
    * every pair. `--pins` stands alone.
    */
  def parse(arguments: Vector[String]): Either[String, Request] =
    def loop(
        rest: List[String],
        pairs: Vector[Run],
        scenarios: Vector[Scenario]
    ): Either[String, Request] =
      rest match
        case "--pins" :: tail =>
          if tail.isEmpty && pairs.isEmpty && scenarios.isEmpty then Right(Request.Pins)
          else Left("The argument --pins stands alone.")
        case "--pair" :: name :: tail =>
          Run.named(name) match
            case Some(run) => loop(tail, pairs :+ run, scenarios)
            case None =>
              Left(s"The pair '$name' is not one of ${Run.all.map(_.name).mkString(", ")}.")
        case "--scenario" :: name :: tail =>
          Scenario.named(name) match
            case Some(scenario) => loop(tail, pairs, scenarios :+ scenario)
            case None =>
              Left(
                s"The scenario '$name' is not one of ${Scenario.values.map(_.id.text).mkString(", ")}."
              )
        case Nil =>
          val only = if scenarios.isEmpty then None else Some(scenarios.distinct)
          val silentNamed = pairs.exists {
            case Run.Silent(_) => true
            case Run.OfPair(_) => false
          }
          // A scenario is of the list of the pairs, so it limits no silent run.
          if only.nonEmpty && silentNamed then
            Left("A silent run takes no --scenario: it runs its own checks.")
          else if pairs.nonEmpty then Right(Request.Runs(pairs.distinct, only))
          else Right(Request.Runs(if only.isEmpty then Run.all else Run.pairs, only))
        case other :: _ =>
          Left(s"The argument '$other' is not known. Use --pair, --scenario, or --pins alone.")
    loop(arguments.toList, Vector.empty, Vector.empty)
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
              case Request.Runs(runs, scenarios) =>
                val stamp = java.lang.System.currentTimeMillis()
                Kyo
                  .foreach(runs.zipWithIndex) { case (each, index) =>
                    val expected = each.expected
                    val asked = scenarios.fold(expected)(only => expected.filter(only.contains))
                    val key = RunKey.parse(s"run-$stamp-$index").getOrElse(sys.error("run key"))
                    run(each, asked, layout, key).map { verdict =>
                      Kyo
                        .foreachDiscard(Judge.report(each, asked, verdict))(say)
                        .andThen(each -> verdict)
                    }
                  }
                  .map { results =>
                    val verdicts = results.toVector.map(_._2)
                    say(Judge.summaryOf(results.toVector, scenarios))
                      .andThen(exit(Judge.exitCode(verdicts)))
                  }
        }
    end match
  }
end Runner
