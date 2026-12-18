package moonrockz.lander

import java.nio.file.Path
import kyo.{ExitCode as _, System as _, *}
import moonrockz.lander.config.{Bound, ConfigError, DiscoveryOptions, LayeredSnapshot}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.{Destination, Logger, LoggingSettings, LogClose, Session}

final case class Configured[A](
    settings: Bound[A],
    timeout: TimeLimit,
    logging: LoggingSettings[Path]
)
final case class Child[S](state: S, plan: ServicePlan[S], command: RunContext[S] => Work)
type ConfiguredComplete = (Outcome, ExitCode, LogClose) => Unit < (Async & Abort[ReportingError])

/** JVM selection and reporting for a child whose process belongs to the caller. */
object ConfiguredHost:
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

  def run[A, S](
      app: AppName,
      args: Vector[String],
      base: Path,
      discovery: DiscoveryOptions,
      env: Map[String, String] = sys.env,
      source: SignalSource = SignalSource.Quiet,
      finalizeRun: Finalize = code => code,
      complete: ConfiguredComplete = (_, _, _) => (),
      destinations: LoggingSettings[Path] => Vector[Destination] = settings =>
        JvmLogging.outputs(settings, Reports.machine)
  )(bind: LayeredSnapshot => Result[ConfigError, Configured[A]])(
      factory: (A, Session) => Result[Fault, Child[S]]
  ): RunResult < Async = Scope.run {
    def preflight(exit: Exit): Execution < (Scope & Sync) =
      val cause = exit match
        case Exit.Help => StopReason.Requested
        case Exit.Usage => StopReason.StartFailed(Fault.Usage)
        case Exit.InvalidOption(error) => StopReason.StartFailed(Fault.Configuration(error))
        case Exit.ConfigurationFailed(error) => StopReason.StartFailed(Fault.Configuration(error))
        case Exit.CommandFailed => StopReason.StartFailed(Fault.Command)
        case Exit.Success => StopReason.Completed
      val reporting = Reporting(
        _ => Sync.defer { val _ = Launcher.finish(app, true, exit) },
        finalizeRun,
        (o, c) => complete(o, c, LogClose.NoSession)
      )
      Enclosing.launch(source, Some(cause)) { (control, _) =>
        control.outcome.map(o => reporting.finish(control, o))
      }
    end preflight

    def hosted(ready: Configured[A]): Execution < (Scope & Sync) =
      Enclosing.launch(source) { (control, wake) =>
        val settings = ready.logging
        val trace = !Reports.machine && env.get("MOON_LANDER_TRACE").contains("1")
        Session.open(destinations(settings), settings.rules, settings.limits).map { session =>
          val reporting = Reporting(
            report = o => Kyo.foreachDiscard(o.faults)(fault => report(fault, session.logger)),
            finalizeRun = code =>
              session.closeSnapshot.map { close =>
                if !close.successful then
                  Reports.report(
                    "Log delivery failed",
                    Vector(Reports.diagnostic("logging.delivery", "Log delivery failed"))
                  )
                finalizeRun(if !close.successful && code.value == 0 then Enclosing.code(1)
                else code)
              },
            complete = (o, c) => session.closeSnapshot.map(snapshot => complete(o, c, snapshot))
          )
          val outcome: Outcome < (Scope & Async) = factory(ready.settings.value, session) match
            case Result.Success(child) =>
              Enclosing.lifecycle(
                control,
                wake,
                app,
                child.state,
                child.plan.services,
                ready.settings.origins,
                ready.timeout,
                source,
                event => Launcher.record(session.logger, trace, event),
                child.command
              )
            case Result.Failure(fault) =>
              control.finish(StopReason.StartFailed(fault)).andThen(control.outcome)
            case Result.Panic(error) => throw error
          outcome.map(o => reporting.finish(control, o))
        }
      }

    Sync
      .defer {
        Host.select(args, discovery) match
          case Left(exit) => preflight(exit)
          case Right((options, warning)) =>
            if !Reports.machine then warning.foreach(message => System.err.println(message))
            TomlConfig.discover(base, app, options, env) match
              case Result.Success(snapshot) =>
                bind(snapshot) match
                  case Result.Success(ready) => hosted(ready)
                  case Result.Failure(error) => preflight(Exit.ConfigurationFailed(error))
                  case Result.Panic(error) => throw error
              case Result.Failure(error) => preflight(Exit.ConfigurationFailed(error))
              case Result.Panic(error) => throw error
      }
      .map(_.await)
  }
end ConfiguredHost
