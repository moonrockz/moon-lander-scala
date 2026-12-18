package moonrockz.lander

import java.nio.file.{DirectoryStream, Files, Path}
import kyo.{System as _, Check as _, *}
import moonrockz.lander.config.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.{Logger, LoggingSettings, Session}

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
  final private[lander] case class Ready(
      settings: Bound[Settings],
      timeout: TimeLimit,
      logging: LoggingSettings[Path]
  )

  private[lander] def bind(
      snapshot: LayeredSnapshot,
      base: Path,
      fallback: TimeLimit
  ): Result[ConfigError, Ready] =
    for
      settings <- binding.bind(snapshot.section(section), Some(Settings(false)))
      limit <- Shutdown.bind(snapshot, timeoutKey, fallback)
      logging <- JvmLogging.bind(snapshot.section(key("logging")), base)
    yield
      val origin = snapshot.section(timeoutKey).flatMap(_.origin).getOrElse(Origin.Defaults)
      Ready(Bound(settings.value, settings.origins.updated(timeoutKey, origin)), limit, logging)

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
            if ctx.state.settings.once && job.isEmpty then Abort.fail(HostedCommandError.Failed)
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

  private def report(fault: Fault, logger: Logger): Unit < Sync =
    def one(code: String, message: String) = Vector(Reports.diagnostic(code, message))
    val records = fault match
      case Fault.Usage => one("command.usage", "Invalid command usage")
      case Fault.Configuration(error) => Reports.configuration(error)
      case Fault.Timeout => one("host.timeout", "Shutdown timed out")
      case Fault.Command => one("command.failed", "Command failed")
      case Fault.Hook(service, phase) => one("host.hook", s"${service.value} $phase failed")
      case Fault.Worker(worker) => one("host.worker", s"${worker.value} failed")
      case Fault.SignalOwnership => one("host.signals", "Could not acquire signal handlers")
      case Fault.Observer(event) => one("host.observer", s"$event handler failed")
      case Fault.Source => one("host.source", "Source handler failed")
    Kyo.foreachDiscard(records) { d =>
      Sync.defer {
        Reports.report(d.message, Vector(d))
        logger.diagnostic(d)
      }
    }
  end report

  private def execute(
      ready: Ready,
      signals: Signals,
      plan: ServicePlan[State],
      command: Command
  ): Int =
    import kyo.AllowUnsafe.embrace.danger
    val trace = !Reports.machine && System.getenv("MOON_LANDER_TRACE") == "1"
    val run = Scope.run {
      val settings = ready.logging
      for
        session <- Session.open(
          JvmLogging.outputs(settings, Reports.machine),
          settings.rules,
          settings.limits
        )
        state = State(ready.settings.value, session.logger)
        result <- plan.runFinalized(app, state, ready.settings.origins, ready.timeout, signals)(
          event => Launcher.record(state.logger, trace, event)
        )(command) { faults =>
          Kyo
            .foreachDiscard(faults)(fault => report(fault, state.logger))
            .map(_ => session.close)
            .map { delivery =>
              if !delivery.successful then
                Reports.report(
                  "Log delivery failed",
                  Vector(Reports.diagnostic("logging.delivery", "Log delivery failed"))
                )
              delivery.successful
            }
        }
      yield
        val (outcome, delivered) = result
        if !delivered && outcome.status == 0 then 1 else outcome.status
      end for
    }
    Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(run).map(_.block(Duration.Infinity))).getOrElse(1)
  end execute

  private[lander] def launch(
      args: Vector[String],
      signals: Signals,
      plan: ServicePlan[State],
      command: Command,
      fallback: TimeLimit = Shutdown.default
  ): Int =
    val base = Path.of("").toAbsolutePath
    Host.select(args, Check.discovery) match
      case Left(exit) => Launcher.finish(app, true, exit)
      case Right((options, _)) =>
        TomlConfig.discover(base, app, options, sys.env).flatMap(bind(_, base, fallback)) match
          case Result.Success(ready) => execute(ready, signals, plan, command)
          case Result.Failure(error) => Launcher.finish(app, true, Exit.ConfigurationFailed(error))
          case _ => Launcher.finish(app, true, Exit.ConfigurationFailed(ConfigError.LoadFailed))
  end launch

  def main(args: Array[String]): Unit =
    val (plan, command) = example()
    sys.exit(launch(args.toVector, WorkerSignals.platform, plan, command))
end Worker
