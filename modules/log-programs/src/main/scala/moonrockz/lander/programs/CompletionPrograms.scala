package moonrockz.lander.programs

import kyo.{ExitCode as _, *}
import moonrockz.lander.config.ConfigError
import moonrockz.lander.hosting.*
import moonrockz.lander.hosting.logging.{Child, HostLog, LoggedComplete, LoggedHost}
import moonrockz.lander.logging.*

/** The programs of `completion.mbt` of `moonrockz/moon-lander`: the completion function prints one
  * JSON record after the session closed, and nothing else goes to standard output.
  */
final private class CompletionPrograms[P](machine: Machine[P]):
  import CompletionPrograms.*
  import CompletionScenario.*
  import HostPrograms.*
  import machine.{file, say}

  def run(scenario: CompletionScenario, directory: LogDirectory): ExitCode < Async =
    val limit = if scenario == ShutdownTimeout then millis(20) else Shutdown.default
    val log = HostLog(
      Vector(file(directory, FileSet(Stems.completion, FileFormat.Text, RollingPolicy.default))),
      machine.console,
      limits = LogPrograms.patient
    )
    for
      tally <- AtomicRef.init(Tally.empty)
      progress <- AtomicRef.init(Progress.Before)
      pending <- PendingSignal.of(early(scenario))
      result <- LoggedHost.run(
        app("completion"),
        log,
        SignalSource.External(pending),
        timeout = limit,
        complete = complete(scenario, tally, progress)
      ) { open =>
        val logger = open.logger
        val telemetry = service(
          "telemetry",
          Phase.Start -> (_ =>
            tally.updateAndGet(_.hook).andThen(logger.info("telemetry.start")).andThen {
              if scenario == Startup then
                pending.raise(SignalKind.Terminate).andThen(Async.sleep(100.millis))
              else ()
            }
          ),
          Phase.Stop -> (_ =>
            for
              before <- progress.getAndSet(Progress.TelemetryStopped)
              report <- open.status
            yield hold(before == Progress.Before || report.phase == SessionPhase.Closed, report)
          )
        )
        val diagnostic = service(
          "diagnostic",
          Phase.Start -> (_ =>
            tally
              .updateAndGet(_.hook)
              .andThen(progress.set(Progress.DiagnosticStarted))
              .andThen(logger.info("diagnostic.start"))
          ),
          Phase.Stop -> (_ =>
            for
              _ <- if scenario == ShutdownTimeout then Async.sleep(LongWait) else Kyo.unit
              _ <- logger.info("diagnostic.last")
              first <- open.close
              second <- open.close
            yield hold(first == second, second)
          )
        )
        val command: RunContext[Unit] => Work = _ =>
          tally.updateAndGet(_.command).andThen(logger.info("command")).andThen {
            scenario match
              case Running =>
                Sync.ensure(logger.info("command.cleanup")) {
                  pending.raise(SignalKind.Interrupt).andThen(Async.sleep(LongWait))
                }
              case CommandFailure => Abort.fail(HostedCommandError.Failed())
              case AlreadyClosed => open.close.unit
              case _ => ()
          }
        logger.info("factory.accepted").andThen {
          if scenario == ConfigurationFailure then
            Abort.fail(Fault.Configuration(ConfigError.LoadFailed))
          else Child((), plan(telemetry, diagnostic), command)
        }
      }
    yield result.selected
    end for
  end run

  private def complete(
      scenario: CompletionScenario,
      tally: AtomicRef[Tally],
      progress: AtomicRef[Progress]
  ): LoggedComplete = scenario match
    case UnreportedInterrupt | UnreportedTerminate => (_, _, _) => ()
    case _ =>
      (outcome, code, report) =>
        for
          ran <- tally.get
          end <- progress.get
          _ = hold(report.phase == SessionPhase.Closed && report.failures.isEmpty, report)
          _ = hold(report.destinations.forall(_.counts.confirmed == report.accepted), report)
          _ = hold(end != Progress.DiagnosticStarted || scenario == ShutdownTimeout, report)
          _ <- say(record(outcome, code, ran, Some(report.phase)))
          _ <- scenario match
            case ReporterFailure | ReporterFailureInterrupt | ReporterFailureTerminate =>
              Abort.fail(ReportingError.Failed)
            case _ => Kyo.unit
        yield ()
end CompletionPrograms

private object CompletionPrograms:
  import CompletionScenario.*

  /** How far the two services of a run came. */
  enum Progress derives CanEqual:
    case Before, DiagnosticStarted, TelemetryStopped

  /** The signal that waits before the run starts. */
  def early(scenario: CompletionScenario): Option[SignalKind] = scenario match
    case EarlyInterrupt | ReporterFailureInterrupt | UnreportedInterrupt =>
      Some(SignalKind.Interrupt)
    case EarlyTerminate | ReporterFailureTerminate | UnreportedTerminate =>
      Some(SignalKind.Terminate)
    case _ => None

  /** The hooks and the commands that a run started. It counts up from nothing, so a count is never
    * below zero, and one count cannot be given in place of the other.
    */
  final class Tally private (val hooks: Int, val commands: Int):
    def hook: Tally = new Tally(hooks + 1, commands)
    def command: Tally = new Tally(hooks, commands + 1)

  object Tally:
    val empty: Tally = new Tally(0, 0)

  /** The line that a completion function prints.
    *
    * @param session
    *   the last phase of the log session that the program saw
    */
  def record(
      outcome: Outcome,
      code: ExitCode,
      ran: Tally,
      session: Option[SessionPhase]
  ): String =
    s"""{"reason":"${reason(outcome)}","exit_code":${code.value},"hooks":${ran.hooks},""" +
      s""""commands":${ran.commands},"closed":${session.contains(SessionPhase.Closed)}}"""

  private def reason(outcome: Outcome): String = outcome.reason match
    case StopReason.Completed => "completed"
    case StopReason.Requested => "requested"
    case StopReason.Embedder => "embedder"
    case StopReason.Signal(_) => "signal"
    case StopReason.StartFailed(_) => "start-failed"
    case StopReason.Failed(_) => "failed"
end CompletionPrograms
