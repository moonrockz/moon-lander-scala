package moonrockz.lander.signalr.compat

import java.nio.file.{Files, Path}
import kyo.*

/** Where the runner finds the fixtures of the suite. */
final case class Layout(root: Path, classpath: String, java: Path):
  def dotnet: Path = root.resolve("signalr-peers").resolve("dotnet")
  def globalJson: Path = root.resolve(Pins.GlobalJsonPath)
  def miseConfig: Path = root.resolve(Pins.MiseConfigPath)
  def js: Path = root.resolve("signalr-peers").resolve("js")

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

/** One process to start. */
final case class Launch(command: Vector[String], directory: Path, environment: Map[String, String])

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
      Vector(layout.java.toString, mainClass) ++ arguments,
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
    Launch(Vector("dotnet", assembly.toString) ++ arguments, layout.dotnet, dotnetEnvironment)

  /** The server of `pair`. */
  def server(pair: Pair, layout: Layout): Launch =
    pair match
      case Pair.OurClientWith(_, hub) => dotnet(layout, "Hub", hub, Vector.empty)
      case _ => ours(layout, "moonrockz.lander.signalr.compat.HubProgram", Vector.empty)

  /** The path of the hub with the short client timeout on the server of `pair`. Our program serves
    * it on a port of its own; the ASP.NET Core fixture serves it at another path.
    */
  def shortPath(pair: Pair): String = if pair.ourServer then "/scenarios" else "/short"

  /** The arguments that every client program takes. */
  def clientArguments(
      pair: Pair,
      ready: ReportLine.Ready,
      runKey: RunKey,
      scenarios: Vector[Scenario]
  ): Vector[String] =
    val peer = pair match
      case Pair.OurClientWith(_, hub) => s"net${hub.major}"
      case _ => "moon-lander"
    Vector(
      s"http://127.0.0.1:${ready.port.number}/scenarios",
      s"http://127.0.0.1:${ready.shortPort.number}${shortPath(pair)}",
      peer,
      runKey.text
    ) ++ scenarios.map(_.id.text)
  end clientArguments

  /** The client of `pair`, or the reason why this stage cannot start it. */
  def client(pair: Pair, layout: Layout, arguments: Vector[String]): Either[String, Launch] =
    def scala(client: OurClient): Either[String, Launch] = client match
      case OurClient.Jvm =>
        Right(ours(layout, "moonrockz.lander.signalr.compat.ClientProgram", arguments))
      case OurClient.Js(_) => Left("The Scala.js client has no network transport yet.")
    pair match
      case Pair.Ours(client) => scala(client)
      case Pair.OurClientWith(client, _) => scala(client)
      case Pair.OurServerWith(Partner.DotNetClient(version)) =>
        Right(dotnet(layout, "Client", version, arguments))
      case Pair.OurServerWith(Partner.OfficialJs(version, host)) =>
        Right(
          Launch(
            Vector(host.command, "client.mjs", s"signalr-${version.major}") ++ arguments,
            layout.js,
            Map.empty
          )
        )
  end client
end Launches

/** Starts each pair, reads its lines, and gives its verdict. */
object Runner extends KyoApp:
  /** Most time for a server to say that it listens. */
  val ServerStartLimit: Duration = 60.seconds

  /** Most time for a client beyond the limits of its scenarios. */
  val ClientStartLimit: Duration = 60.seconds

  /** Most time for a server to end after its standard input ended. */
  val ServerStopLimit: Duration = 10.seconds

  private def remaining(deadline: Long): Duration =
    Duration.fromNanos(math.max(0L, deadline - java.lang.System.nanoTime()))

  private def deadlineAfter(limit: Duration): Long = java.lang.System.nanoTime() + limit.toNanos

  /** Read the lines of a server until it says that it listens. */
  private def awaitReady(
      server: Child,
      deadline: Long,
      seen: Vector[ReportLine]
  ): (Vector[ReportLine], Either[Failure, ReportLine.Ready]) < Sync =
    server.next(remaining(deadline)).map {
      case Absent => (seen, Left(Failure.TimedOut(Step.ServerStart)))
      case Present(Output.End) =>
        server.tail.map(tail => (seen, Left(Failure.ServerNotReady(tail))))
      case Present(Output.Line(text)) =>
        ReportLine.parse(text) match
          case ready: ReportLine.Ready => (seen, Right(ready))
          case line => awaitReady(server, deadline, seen :+ line)
    }

  /** Read the lines of a client until it ends. `false` says that the time limit came first. */
  private def readClient(
      client: Child,
      deadline: Long,
      seen: Vector[ReportLine]
  ): (Vector[ReportLine], Boolean) < Sync =
    client.next(remaining(deadline)).map {
      case Absent => (seen, false)
      case Present(Output.End) => (seen, true)
      case Present(Output.Line(text)) =>
        readClient(client, deadline, seen :+ ReportLine.parse(text))
    }

  /** Run `asked` on `pair`. Each process ends with the scope, whatever a step met. */
  def run(pair: Pair, asked: Vector[Scenario], layout: Layout, runKey: RunKey): Verdict < Async =
    Scope.run {
      val launch = Launches.server(pair, layout)
      for
        server <- Child.start(launch.command, launch.directory, launch.environment)
        started <- awaitReady(server, deadlineAfter(ServerStartLimit), Vector.empty)
        verdict <- (started match
          case (_, Left(failure)) => Verdict.of(pair, Vector(failure))
          case (serverLines, Right(ready)) =>
            val arguments = Launches.clientArguments(pair, ready, runKey, asked)
            Launches.client(pair, layout, arguments) match
              case Left(reason) => Verdict.of(pair, Vector(Failure.ServerNotReady(reason)))
              case Right(start) =>
                val limit = ClientStartLimit + Driver.ScenarioLimit * asked.length
                for
                  client <- Child.start(start.command, start.directory, start.environment)
                  read <- readClient(client, deadlineAfter(limit), Vector.empty)
                  stopped = read._1.contains(ReportLine.Passed(Scenario.ServerStop))
                  _ <- server.closeInput
                  // A server that a scenario stopped ends by itself, with the exit code 0.
                  ended <- (if stopped then
                              server.exitCode(ServerStopLimit).map {
                                case Present(0) => Vector.empty
                                case Present(code) => Vector(Failure.ServerExit(code))
                                case Absent => Vector(Failure.TimedOut(Step.ServerStop))
                              }
                            else Vector.empty): Vector[Failure] < Sync
                yield
                  val late =
                    if read._2 then Vector.empty else Vector(Failure.TimedOut(Step.ClientRun))
                  Verdict.of(
                    pair,
                    late ++ Judge.verdict(pair, asked, serverLines, read._1).failures ++ ended
                  )
                end for
            end match
        ): Verdict < (Scope & Sync)
      yield verdict
      end for
    }

  /** What the arguments ask for. */
  enum Request derives CanEqual:
    /** Compare the SDK pins and run nothing. The task asks for this before it builds a fixture. */
    case Pins

    /** Run the pairs, with the scenarios when the run is limited to some. */
    case Pairs(pairs: Vector[Pair], scenarios: Option[Vector[Scenario]])

  /** Read `--pair <name>` and `--scenario <name>`, each any number of times. No `--pair` means
    * every pair that this stage can run. `--pins` stands alone.
    */
  def parse(arguments: Vector[String]): Either[String, Request] =
    def loop(
        rest: List[String],
        pairs: Vector[Pair],
        scenarios: Vector[Scenario]
    ): Either[String, Request] =
      rest match
        case "--pins" :: tail =>
          if tail.isEmpty && pairs.isEmpty && scenarios.isEmpty then Right(Request.Pins)
          else Left("The argument --pins stands alone.")
        case "--pair" :: name :: tail =>
          Pair.runnable.find(_.name == name) match
            case Some(pair) => loop(tail, pairs :+ pair, scenarios)
            case None =>
              Left(s"The pair '$name' is not one of ${Pair.runnable.map(_.name).mkString(", ")}.")
        case "--scenario" :: name :: tail =>
          Scenario.named(name) match
            case Some(scenario) => loop(tail, pairs, scenarios :+ scenario)
            case None =>
              Left(
                s"The scenario '$name' is not one of ${Scenario.values.map(_.id.text).mkString(", ")}."
              )
        case Nil =>
          Right(
            Request.Pairs(
              if pairs.isEmpty then Pair.runnable else pairs.distinct,
              if scenarios.isEmpty then None else Some(scenarios.distinct)
            )
          )
        case other :: _ =>
          Left(s"The argument '$other' is not known. Use --pair, --scenario, or --pins alone.")
    loop(arguments.toList, Vector.empty, Vector.empty)
  end parse

  /** Compare the SDK of `global.json` with the first `dotnet` pin of mise. A file that is not there
    * names no version.
    */
  def pins(layout: Layout): Either[PinFault, SdkVersion] < Sync =
    def read(path: Path): String =
      if Files.isRegularFile(path) then Files.readString(path) else ""
    Sync.defer(Pins.check(GlobalJson(read(layout.globalJson)), MiseConfig(read(layout.miseConfig))))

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
                say(s"pass pins: global.json and mise name the .NET SDK ${sdk.text}")
                  .andThen(exit(0))
              case Request.Pairs(pairs, scenarios) =>
                val stamp = java.lang.System.currentTimeMillis()
                Kyo
                  .foreach(pairs.zipWithIndex) { case (pair, index) =>
                    val expected = Support.expected(pair)
                    val asked = scenarios.fold(expected)(only => expected.filter(only.contains))
                    val key = RunKey.parse(s"run-$stamp-$index").getOrElse(sys.error("run key"))
                    run(pair, asked, layout, key).map { verdict =>
                      Kyo.foreachDiscard(Judge.report(pair, asked, verdict))(say).andThen(verdict)
                    }
                  }
                  .map { verdicts =>
                    val failed = verdicts.count(_.failures.nonEmpty)
                    say(s"${verdicts.length - failed} of ${verdicts.length} pairs passed")
                      .andThen(exit(Judge.exitCode(verdicts.toVector)))
                  }
        }
    end match
  }
end Runner
