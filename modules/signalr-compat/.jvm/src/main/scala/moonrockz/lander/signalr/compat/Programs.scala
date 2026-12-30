package moonrockz.lander.signalr.compat

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.HubOptions
import moonrockz.lander.signalr.{HubUrl, PeerProfile}
import moonrockz.lander.signalr.client.{ClientTransport, KyoNetTransport}
import moonrockz.lander.signalr.server.{BindAddress, HubServer, ServerError, ServerOptions}

/** Writes the lines that the runner reads. Each line is flushed, because the runner waits for it.
  */
private object Lines:
  def write(line: ReportLine): Unit < Sync =
    Sync.defer {
      java.lang.System.out.println(ReportLine.render(line))
      java.lang.System.out.flush()
    }

  def exit(code: Int): Unit < Sync = Sync.defer(java.lang.System.exit(code))

/** The hub of this port as a program: it serves the scenario hub on two ports of the loopback
  * address, writes `ready <port> <short port>`, and ends when its standard input ends.
  *
  * The second port serves the same hub with a client timeout of three seconds, for the scenarios
  * that wait for a timeout.
  */
object HubProgram extends KyoApp:
  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The hub program has a value that is not valid: $result"))

  private val loopback: BindAddress = must(BindAddress.of("127.0.0.1", 0))

  /** Client timeout of the short hub. */
  val ShortClientTimeout: TimeLimit = must(TimeLimit.ofSeconds(3))

  private def port(server: HubServer): Port =
    Port.parse(server.address.port.toString).getOrElse(sys.error("The bound port is not a port."))

  run {
    val served =
      for
        hub <- HubServer.bind(loopback, ScenarioHub.hub, ServerOptions(ScenarioHub.endpoint))
        short <- HubServer.bind(
          loopback,
          ScenarioHub.hub,
          ServerOptions(ScenarioHub.endpoint, hub = HubOptions(clientTimeout = ShortClientTimeout))
        )
        _ <- Lines.write(ReportLine.Ready(port(hub), port(short)))
        // The runner holds the other end of the standard input. Its end, also the end of a runner
        // that was killed, ends this program.
        _ <- Sync.defer {
          while java.lang.System.in.read() >= 0 do ()
        }
      yield ()
    Abort.run[ServerError](served).map {
      case Result.Success(_) => Lines.exit(0)
      case Result.Failure(error) =>
        Sync.defer(java.lang.System.err.println(error.message)).andThen(Lines.exit(1))
      case Result.Panic(error) =>
        Sync.defer(java.lang.System.err.println(error.toString)).andThen(Lines.exit(1))
    }
  }
end HubProgram

/** The client of this port as a program. Its arguments are `<hub URL> <short hub URL> <peer> <run
  * key> <scenario>…`, as for each client of the suite, and it writes one result line for each
  * scenario.
  */
object ClientProgram extends KyoApp:
  private def peer(text: String): Option[PeerProfile] = text match
    case "moon-lander" => Some(PeerProfile.MoonLander)
    case "net10" => Some(PeerProfile.DotNet10)
    case "net11" => Some(PeerProfile.DotNet11)
    case _ => None

  /** The target and the scenarios of the arguments, or the text of what is wrong with them. */
  def parse(arguments: Vector[String]): Either[String, (Target, Vector[Scenario])] =
    arguments match
      case hub +: shortHub +: profile +: key +: names =>
        for
          hubUrl <- HubUrl.parse(hub).toEither.left.map(_ => "The hub URL is not valid.")
          shortUrl <- HubUrl.parse(shortHub).toEither.left.map(_ => "The short hub URL is not valid.")
          server <- peer(profile).toRight(s"The peer '$profile' is not known.")
          runKey <- RunKey.parse(key).toRight("The run key is not valid.")
          scenarios <- names.foldLeft[Either[String, Vector[Scenario]]](Right(Vector.empty)) {
            (found, name) =>
              found.flatMap(list =>
                Scenario.named(name).toRight(s"The scenario '$name' is not known.").map(list :+ _)
              )
          }
        yield (Target(hubUrl, shortUrl, server, runKey), scenarios)
      case _ => Left("Usage: <hub URL> <short hub URL> <peer> <run key> <scenario>...")

  run {
    parse(args.toVector) match
      case Left(problem) =>
        Sync.defer(java.lang.System.err.println(problem)).andThen(Lines.exit(2))
      case Right((target, scenarios)) =>
        given ClientTransport = new KyoNetTransport()
        Driver.runAll(scenarios, target)(Lines.write).map { lines =>
          val failed = lines.exists {
            case _: ReportLine.Failed => true
            case _ => false
          }
          Lines.exit(if failed then 1 else 0)
        }
  }
end ClientProgram
