package moonrockz.lander.hosting.logging

import kyo.{ExitCode as _, Stream as _, *}
import moonrockz.lander.config.{Bound, ConfigError, DiscoveryOptions}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.{ConsoleIo, Delivery, LoggingSettings, Session, Stream}

/** What a run takes from its configuration.
  *
  * @tparam P
  *   the log directory of a target
  */
final case class Configured[A, P](
    settings: Bound[A],
    timeout: TimeLimit,
    logging: LoggingSettings[P]
)

/** What the factory of a run gets.
  *
  * @param arguments
  *   the options and the command that the arguments select
  */
final case class Startup[A](settings: A, session: Session, arguments: Parsed)

/** Receives the result of a run and the final report of its log session. A run that ended before it
  * opened a session has no report.
  */
type ConfiguredComplete =
  (Outcome, ExitCode, Option[Delivery]) => Unit < (Async & Abort[ReportingError])

/** Runs a host whose settings and log session come from its configuration, on each target.
  *
  * The arguments are parsed first. `--help`, `--version` and wrong arguments end the run before
  * `load`, and a refused configuration ends it before the log session opens. So such a run writes
  * no log file.
  */
object ConfiguredHost:
  /** @param discovery
    *   the options of a run whose arguments select nothing
    * @param console
    *   the streams for the help and for the problems that come before the session opens
    * @param line
    *   the options and commands of the program
    * @param load
    *   reads the configuration and binds it, such as with `ConfigFiles.discover`
    * @param log
    *   the log session for the settings, such as `HostLog.of`
    */
  def run[A, P, S](
      app: AppName,
      invocation: Invocation,
      discovery: DiscoveryOptions,
      console: ConsoleIo,
      line: CommandLine = CommandLine.standard,
      format: DirectFormat = DirectFormat.Text,
      source: SignalSource = SignalSource.Quiet,
      observe: HostEvent => Unit < Async = _ => (),
      finalizeRun: Finalize = code => code,
      complete: ConfiguredComplete = (_, _, _) => ()
  )(load: DiscoveryOptions => Configured[A, P] < (Async & Abort[ConfigError]))(
      log: LoggingSettings[P] => HostLog
  )(factory: Startup[A] => Child[S] < Build): RunResult < Async =
    def say(stream: Stream, text: String): Unit < Async =
      Abort
        .run[Timeout](
          Async.timeout(HostLog.DirectLimit)(console.write(stream, text).unit)
        )
        .unit

    /** End a run that no log session has. */
    def refused(exit: Exit): Execution < (Scope & Sync) =
      val reporting = Reporting(
        _ =>
          Kyo.foreachDiscard(Preflight.notice(exit, format).toVector)(notice =>
            say(notice.stream, notice.output)
          ),
        finalizeRun,
        (outcome, code) => complete(outcome, code, None)
      )
      Enclosing.launch(source, Some(reason(exit)))((control, _) =>
        control.outcome.map(reporting.finish)
      )

    def hosted(ready: Configured[A, P], arguments: Parsed): Execution < (Scope & Sync) =
      LoggedHost.start(
        app,
        log(ready.logging),
        source,
        ready.settings.origins,
        ready.timeout,
        observe,
        finalizeRun,
        (outcome, code, delivery) => complete(outcome, code, Some(delivery))
      )(session => factory(Startup(ready.settings.value, session, arguments)))

    Scope.run {
      val started: Execution < (Scope & Async) =
        Host.select(app, invocation, discovery, line) match
          case Left(exit) => refused(exit)
          case Right(Selected(options, arguments, warning)) =>
            val noted = Kyo.foreachDiscard(
              warning.filter(_ => format == DirectFormat.Text).toVector
            )(text => say(Stream.Stderr, text + "\n"))
            noted.andThen(Abort.run[ConfigError](load(options))).map {
              case Result.Success(ready) => hosted(ready, arguments)
              case Result.Failure(error) => refused(Exit.ConfigurationFailed(error))
              case Result.Panic(error) => throw error
            }
      started.map(_.await)
    }
  end run

  private def reason(exit: Exit): StopReason = exit match
    case Exit.Success => StopReason.Completed
    case Exit.Help(_) | Exit.Version(_) => StopReason.Requested
    case Exit.Usage(UsageError(UsageProblem.Configuration(error), _)) =>
      StopReason.StartFailed(Fault.Configuration(error))
    case Exit.Usage(UsageError(problem, _)) =>
      StopReason.StartFailed(Fault.Usage(Some(PublicText(problem.message))))
    case Exit.ConfigurationFailed(error) => StopReason.StartFailed(Fault.Configuration(error))
    case Exit.CommandFailed => StopReason.StartFailed(Fault.Command())
end ConfiguredHost
