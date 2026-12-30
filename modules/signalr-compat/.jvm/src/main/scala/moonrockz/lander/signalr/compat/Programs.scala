package moonrockz.lander.signalr.compat

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.HubOptions
import moonrockz.lander.signalr.{Identity, UserId}
import moonrockz.lander.signalr.client.{ClientTransport, KyoNetTransport}
import moonrockz.lander.signalr.server.{
  AuthRefused,
  Authenticator,
  BindAddress,
  HubServer,
  ServerError,
  ServerOptions
}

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
  * address, writes `ready <port> <short port>`, and ends when its standard input ends or a client
  * calls `shutdown`.
  *
  * The second port serves the same hub with a client timeout of three seconds and no Ping in the
  * first minute, for the scenarios that wait for a timeout. The access token of a request is its
  * user ID, as in the ASP.NET Core fixture.
  */
object HubProgram extends KyoApp:
  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The hub program has a value that is not valid: $result"))

  private val loopback: BindAddress = must(BindAddress.of("127.0.0.1", 0))

  /** Options of the hub with the short client timeout. */
  val shortHub: HubOptions = HubOptions(
    clientTimeout = must(TimeLimit.ofSeconds(3)),
    keepAliveInterval = must(TimeLimit.ofSeconds(60))
  )

  /** Most time that a stop waits for open invocations. */
  private val drainLimit: TimeLimit = must(TimeLimit.ofSeconds(2))

  /** The token of a request is the user ID. A request with no token is anonymous. */
  private val tokenAsUser: Authenticator = credentials =>
    credentials.token match
      case None => Identity.Anonymous
      case Some(token) =>
        UserId.parse(token.expose) match
          case Result.Success(user) => Identity.user(user)
          case _ => Abort.fail(AuthRefused("The token is no user ID."))

  private def options(hub: HubOptions, pages: Option[Pages] = None): ServerOptions =
    ServerOptions(
      ScenarioHub.endpoint,
      hub = hub,
      authenticate = Some(tokenAsUser),
      fallback = pages.map(found => request => found.respond(request))
    )

  /** The arguments of the program: nothing, or `--page <linked script>` to serve the page of the
    * browser pair and that script beside the hub.
    */
  def pagesOf(arguments: Vector[String]): Either[String, Option[Pages]] =
    arguments match
      case Vector() => Right(None)
      case Vector("--page", script) =>
        Pages.read(java.nio.file.Path.of(script)).map(Some(_))
      case _ => Left("Usage: [--page <linked script>]")

  private def port(server: HubServer): Port =
    Port.parse(server.address.port.toString).getOrElse(sys.error("The bound port is not a port."))

  /** Ask for a stop when the standard input ends. The runner holds its other end, so the end of a
    * runner that was killed ends this program too. The read blocks, so it has a thread of its own.
    */
  private def stopWithInput(memory: HubMemory): Unit < Sync =
    Sync.Unsafe.defer {
      val work: Runnable = () =>
        try while java.lang.System.in.read() >= 0 do ()
        catch case _: java.io.IOException => ()
        finally
          import AllowUnsafe.embrace.danger
          Sync.Unsafe.evalOrThrow(memory.requestStop)
      val thread = new Thread(work, "standard-input")
      thread.setDaemon(true)
      thread.start()
    }

  private def serve(pages: Option[Pages]): Unit < (Async & Scope) =
    val served =
      for
        memory <- HubMemory.init
        hub <- HubServer.bind(loopback, ScenarioHub.hub(memory), options(HubOptions.Default, pages))
        short <- HubServer.bind(loopback, ScenarioHub.hub(memory), options(shortHub))
        _ <- Lines.write(ReportLine.Ready(port(hub), port(short)))
        _ <- stopWithInput(memory)
        _ <- memory.awaitStop
        // Each client gets a Close message before the program ends.
        _ <- hub.stop(drainLimit)
        _ <- short.stop(drainLimit)
      yield ()
    Abort.run[ServerError](served).map {
      case Result.Success(_) => Lines.exit(0)
      case Result.Failure(error) =>
        Sync.defer(java.lang.System.err.println(error.message)).andThen(Lines.exit(1))
      case Result.Panic(error) =>
        Sync.defer(java.lang.System.err.println(error.toString)).andThen(Lines.exit(1))
    }
  end serve

  run {
    pagesOf(args.toVector) match
      case Left(problem) =>
        Sync.defer(java.lang.System.err.println(problem)).andThen(Lines.exit(2))
      case Right(pages) => serve(pages)
  }
end HubProgram

/** The client of this port as a program. Its arguments are `<hub URL> <short hub URL> <peer> <run
  * key> <scenario>…`, as for each client of the suite, and it writes one result line for each
  * scenario.
  */
object ClientProgram extends KyoApp:
  /** The socket of the JVM waits for the Close frame of the server before it ends. The silent
    * server sends none, so a silent run waits only this long.
    */
  private val SilentCloseWait: TimeLimit =
    TimeLimit.ofMillis(500).getOrElse(sys.error("The close wait is no time limit."))

  private def ended(lines: Vector[ReportLine]): Unit < Sync =
    val failed = lines.exists {
      case _: ReportLine.Failed => true
      case _ => false
    }
    Lines.exit(if failed then 1 else 0)

  run {
    ClientArguments.parse(args.toVector) match
      case Left(problem) =>
        Sync.defer(java.lang.System.err.println(problem)).andThen(Lines.exit(2))
      case Right(ClientTask.Scenarios(target, scenarios)) =>
        given ClientTransport = new KyoNetTransport()
        Driver.runAll(scenarios, target)(Lines.write).map(ended)
      case Right(ClientTask.Silent(mute, quiet, checks)) =>
        given ClientTransport = new KyoNetTransport(closeWait = SilentCloseWait)
        Driver.runSilent(checks, mute, quiet)(Lines.write).map(ended)
  }
end ClientProgram
