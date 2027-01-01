package moonrockz.lander

import java.nio.file.Path
import kyo.{ExitCode as _, System as _, *}
import moonrockz.lander.config.{Bound, ConfigError, DiscoveryOptions, LayeredSnapshot}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.hosting.logging.{HostLog, LoggedHost}
import moonrockz.lander.logging.{Delivery, Destination, LoggingSettings, Session}

final case class Configured[A](
    settings: Bound[A],
    timeout: TimeLimit,
    logging: LoggingSettings[Path]
)

/** The program that the factory of `ConfiguredHost.run` builds. */
type Child[S] = moonrockz.lander.hosting.logging.Child[S]
val Child: moonrockz.lander.hosting.logging.Child.type = moonrockz.lander.hosting.logging.Child

/** Receives the result of a run and the final report of its log session. A run that ended before it
  * opened a session has no report.
  */
type ConfiguredComplete =
  (Outcome, ExitCode, Option[Delivery]) => Unit < (Async & Abort[ReportingError])

/** JVM selection and reporting for a child whose process belongs to the caller. */
object ConfiguredHost:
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
        (o, c) => complete(o, c, None)
      )
      Enclosing.launch(source, Some(cause)) { (control, _) =>
        control.outcome.map(o => reporting.finish(o))
      }
    end preflight

    def hosted(ready: Configured[A]): Execution < (Scope & Sync) =
      val settings = ready.logging
      val trace = !Reports.machine && env.get("MOON_LANDER_TRACE").contains("1")
      LoggedHost.start(
        app,
        HostLog(
          destinations(settings),
          JvmLogging.consoleIo,
          Reports.format,
          settings.rules,
          settings.limits
        ),
        source,
        ready.settings.origins,
        ready.timeout,
        event => Launcher.trace(trace, event),
        finalizeRun,
        (outcome, code, delivery) => complete(outcome, code, Some(delivery))
      )(session => Abort.get(factory(ready.settings.value, session)))
    end hosted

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
