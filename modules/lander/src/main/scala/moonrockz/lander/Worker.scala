package moonrockz.lander

import java.nio.file.{DirectoryStream, Files, Path}
import kyo.{Check as _, *}
import moonrockz.lander.config.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.Logger

/** A process owning a directory of jobs. In once mode an empty inbox fails during consumer startup.
  */
object Worker:
  private val app = AppName.parse("worker").getOrElse(sys.error("worker"))
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))
  private val timeoutKey = key("server.shutdown_timeout")
  private val section = key("worker")
  final private[lander] case class Settings(once: Boolean)
  private val binding = new Binding(section, ConfigDecoder.derived[Settings])
  final private[lander] case class State(settings: Settings, logger: Logger)
  private[lander] type Command = RunContext[State] => Work
  private[lander] def bind(
      snapshot: LayeredSnapshot,
      base: Path,
      fallback: TimeLimit
  ): Result[ConfigError, Configured[Settings]] =
    for
      settings <- binding.bind(snapshot.section(section), Some(Settings(false)))
      limit <- Shutdown.bind(snapshot, timeoutKey, fallback)
      logging <- JvmLogging.bind(snapshot.section(key("logging")), base)
    yield
      val origin = snapshot.section(timeoutKey).flatMap(_.origin).getOrElse(Origin.Defaults)
      Configured(
        Bound(settings.value, settings.origins.updated(timeoutKey, origin)),
        limit,
        logging
      )

  private def name(s: String) = ServiceName.parse(s).getOrElse(sys.error("service"))

  private def example(): (ServicePlan[State], Command) =
    var inbox = Option.empty[DirectoryStream[Path]]
    var job = Option.empty[Path]
    val directory = Service[State](
      name("inbox"),
      Map(
        Phase.Start -> (ctx =>
          Sync.defer {
            inbox = Some(Files.newDirectoryStream(Path.of("."), "*.job"))
            ctx.state.logger.info("Opened")
          }
        ),
        Phase.Stop -> (ctx =>
          Sync.defer {
            inbox.foreach(_.close())
            inbox = None
            ctx.state.logger.info("Closed")
          }
        )
      )
    )
    val consumer = Service[State](
      name("consumer"),
      Map(
        Phase.Start -> (ctx =>
          Sync.defer {
            job = inbox.flatMap { stream =>
              val iterator = stream.iterator()
              Option.when(iterator.hasNext)(iterator.next())
            }
            if ctx.state.settings.once && job.isEmpty then Abort.fail(HostedCommandError.Failed())
            else ()
          }
        )
      )
    )
    val plan = ServicePlan
      .empty[State]
      .add(directory)
      .flatMap(_.add(consumer))
      .getOrElse(sys.error("registration"))
    val command: Command = ctx =>
      Sync.defer {
        println("Ready")
        ctx
          .fork(name("reader")) {
            Sync.defer {
              job match
                case Some(file) =>
                  val _ = Files.size(file)
                  ctx.state.logger
                    .info("Processed")
                    .map(_ => if ctx.state.settings.once then ctx.requestStop else ())
                case None => ()
            }
          }
          .map(_ => Fiber.never.map(_.get))
      }
    (plan, command)
  end example

  private[lander] def launch(
      args: Vector[String],
      signals: Signals,
      plan: ServicePlan[State],
      command: Command,
      fallback: TimeLimit = Shutdown.default
  ): Int =
    val base = Path.of("").toAbsolutePath
    import kyo.AllowUnsafe.embrace.danger
    val run = ConfiguredHost.run[Settings, State](
      app,
      args,
      base,
      Check.discovery,
      source = SignalSource.Installed(signals)
    )(
      bind(_, base, fallback)
    ) { startup =>
      Result.succeed(Child(State(startup.settings, startup.session.logger), plan, command))
    }
    Sync.Unsafe
      .evalOrThrow(Fiber.initUnscoped(run).map(_.block(Duration.Infinity)))
      .map(_.selected.value)
      .getOrElse(1)
  end launch

  def main(args: Array[String]): Unit =
    val (plan, command) = example()
    sys.exit(launch(args.toVector, ProcessSignals.platform, plan, command))
end Worker
