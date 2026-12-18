package moonrockz.lander.hosting

import kyo.*
import moonrockz.lander.config.{KeyPath, Origin}
import moonrockz.lander.core.{AppName, TimeLimit}

enum ReportingError:
  case Failed

type Finalize = ExitCode => ExitCode < (Async & Abort[ReportingError])
type Complete = (Outcome, ExitCode) => Unit < (Async & Abort[ReportingError])
final case class RunResult(outcome: Outcome, selected: ExitCode)

final case class Reporting(
    report: Outcome => Unit < (Async & Abort[ReportingError]) = _ => (),
    finalizeRun: Finalize = code => code,
    complete: Complete = (_, _) => ()
):
  private[lander] def finish(control: RunState, outcome: Outcome): RunResult < Async =
    def attempt(code: ExitCode)(body: => ExitCode < (Async & Abort[ReportingError])) =
      Abort.run[ReportingError](Async.defer(body)).map {
        case Result.Success(value) => value
        case _ => if code.value == 0 then Enclosing.code(1) else code
      }
    for
      initial <- Enclosing.select(control, Enclosing.code(outcome.status))
      reported <- attempt(initial)(report(outcome).map(_ => initial))
      current <- Enclosing.select(control, reported)
      finalized <- attempt(current)(finalizeRun(current))
      entry <- Enclosing.select(control, finalized)
      returned <- attempt(entry)(complete(outcome, entry).map(_ => entry))
    yield RunResult(outcome, returned)
end Reporting

/** Interrupting a wait requests shutdown. The owning scope still joins the coordinator. */
final class Execution private[hosting] (control: RunState, fiber: Fiber[RunResult, Any]):
  def await: RunResult < Async =
    Sync.ensure(control.requestStop())(fiber.uninterruptible.map(_.get))

trait Enclosing[S]:
  def start(
      app: AppName,
      state: S,
      source: SignalSource = SignalSource.Quiet,
      reporting: Reporting = Reporting()
  )(
      observe: HostEvent => Unit < Async
  )(command: RunContext[S] => Work): Execution < (Scope & Sync)

  final def run(
      app: AppName,
      state: S,
      source: SignalSource = SignalSource.Quiet,
      reporting: Reporting = Reporting()
  )(
      observe: HostEvent => Unit < Async
  )(command: RunContext[S] => Work): RunResult < Async =
    Scope.run(start(app, state, source, reporting)(observe)(command).map(_.await))
end Enclosing

final class EnclosingRunner[S] private[hosting] (
    services: Vector[Service[S]],
    origins: Map[KeyPath, Origin],
    timeout: TimeLimit
) extends Enclosing[S]:
  def start(app: AppName, state: S, source: SignalSource, reporting: Reporting)(
      observe: HostEvent => Unit < Async
  )(command: RunContext[S] => Work) =
    Enclosing.launch(source) { (control, wake) =>
      Enclosing
        .lifecycle(control, wake, app, state, services, origins, timeout, source, observe, command)
        .map(outcome => reporting.finish(control, outcome))
    }

object Enclosing:
  private[lander] def code(n: Int): ExitCode =
    ExitCode.from(n).getOrElse(sys.error("invalid status"))
  private[lander] def select(control: RunState, current: ExitCode): ExitCode < Sync =
    control.outcome.map(_.signal.fold(current)(s => code(s.status)))

  private[lander] def launch(source: SignalSource, initial: Option[StopReason] = None)(
      body: (RunState, Fiber.Promise[Unit, Any]) => RunResult < (Scope & Async)
  ): Execution < (Scope & Sync) =
    val probe = source match
      case SignalSource.External(reader) => Some(reader)
      case _ => None
    for
      wake <- Fiber.Promise.init[Unit, Any]
      control = new RunState(wake, true, probe, initial)
      gate <- Fiber.Promise.init[Unit, Any]
      fiber <- Scope.acquireRelease(Fiber.initUnscoped {
        Sync.ensure(control.close) {
          gate.get
            .andThen(Scope.run {
              val watch: Unit < (Scope & Sync) =
                if probe.isDefined then Fiber.init(control.watch).unit else ()
              watch.andThen(body(control, wake))
            })
            .map(result =>
              control.seal.map(last =>
                result.copy(selected = last.signal.fold(result.selected)(s => code(s.status)))
              )
            )
        }
      }) { f =>
        gate.completeUnitDiscard.andThen(control.requestStop()).andThen(f.getResult.unit)
      }
      _ <- gate.completeUnitDiscard
    yield new Execution(control, fiber)
    end for
  end launch

  private[lander] def lifecycle[S](
      control: RunState,
      wake: Fiber.Promise[Unit, Any],
      app: AppName,
      state: S,
      services: Vector[Service[S]],
      origins: Map[KeyPath, Origin],
      timeout: TimeLimit,
      source: SignalSource,
      observe: HostEvent => Unit < Async,
      command: RunContext[S] => Work
  ): Outcome < (Scope & Async) =
    val installed: Boolean < (Scope & Sync) = source match
      case SignalSource.Installed(owner) =>
        owner.install(kind => control.finish(StopReason.Signal(kind)))
      case _ => true
    installed.map { ok =>
      if ok then
        control.sample.andThen(
          new Coordinator(state, wake, control)
            .run(app, services, origins, timeout, observe, command)
        )
      else control.finish(StopReason.StartFailed(Fault.SignalOwnership)).andThen(control.outcome)
    }
  end lifecycle
end Enclosing
