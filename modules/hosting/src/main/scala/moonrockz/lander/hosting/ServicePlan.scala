package moonrockz.lander.hosting

import kyo.{ExitCode as _, *}
import moonrockz.lander.config.{ConfigDecoder, ConfigError, KeyPath, LayeredSnapshot, Origin}
import moonrockz.lander.core.{AppName, TimeLimit}

enum Phase:
  case Starting, Start, Started, Stopping, Stop, Stopped

enum Lifetime:
  case Started, Stopping, Stopped

/** A signal that asks a process to stop.
  *
  * `haltStatus` is the status of a process that a second signal ends at once, in the middle of its
  * stop. A stop that completes does not use it: its status is `Outcome.status`.
  */
enum SignalKind(val haltStatus: Int):
  case Interrupt extends SignalKind(130)
  case Terminate extends SignalKind(143)
  case Quit extends SignalKind(131)

enum HostedCommandError:
  case Usage, Failed, StopRequested
  case Configuration(error: ConfigError)

enum Fault:
  case Hook(name: ServiceName, phase: Phase)
  case Worker(name: ServiceName)
  case Observer(event: Lifetime)
  case Command, Usage, Timeout, SignalOwnership, Source
  case Configuration(error: ConfigError)

enum StopReason:
  case Completed, Requested, Embedder
  case Signal(kind: SignalKind)
  case StartFailed(fault: Fault)
  case Failed(fault: Fault)

/** The first cause and the final process status answer different questions.
  *
  * `signal` is the first signal that the run saw. It says why the run stopped and never what its
  * status is: a run that a signal stopped with no fault has the status of its work, as a program of
  * ASP.NET Core ends with 0 after SIGTERM.
  */
final case class Outcome(
    reason: StopReason,
    faults: Vector[Fault],
    signal: Option[SignalKind],
    application: Option[ExitCode]
):
  /** Usage or configuration (2), any other fault (1), the status of the application, or 0. */
  def status: Int =
    val misuse = faults.exists {
      case Fault.Usage | Fault.Configuration(_) => true
      case _ => false
    }
    if misuse then 2
    else if faults.nonEmpty then 1
    else application.fold(0)(_.value)
end Outcome

type Operation = Unit < (Async & Abort[HostedCommandError])
type Work = Unit < (Scope & Async & Abort[HostedCommandError])
type Hook[S] = RunContext[S] => Work
final case class Service[S](name: ServiceName, hooks: Map[Phase, Hook[S]])

/** Each invocation owns its token, event handlers and supervised fibers. */
trait RunContext[S] extends StopToken:
  def control: RunControl

  /** Await the first stop decision without taking ownership of the shutdown signal. */
  def awaitStop: Unit < Async

  /** Report a terminal worker failure before releasing its resources, including during teardown. */
  def failWorker(name: ServiceName): Unit < Sync
  def stopRequested: Boolean < Sync = control.stopRequested
  def state: S
  def requestStop: Unit < Sync
  def reason: Option[StopReason] < Sync
  def cancelled: Boolean < Sync = reason.map(_.nonEmpty)
  def check: Unit < (Sync & Abort[HostedCommandError]) =
    cancelled.map(stop => if stop then Abort.fail(HostedCommandError.StopRequested) else ())
  def exit(code: ExitCode): Unit < Sync
  def on(event: Lifetime)(handler: => Operation): Unit < Async
  def fork(name: ServiceName)(body: => Work): Unit < (Scope & Async & Abort[HostedCommandError])
end RunContext

/** Installed for the enclosing run only. Installation failure prevents service startup. */
trait Signals:
  def install(receive: SignalKind => Unit < Sync): Boolean < (Sync & Scope)
object Signals:
  val none: Signals = _ => true

object Shutdown:
  val default: TimeLimit = TimeLimit.ofSeconds(30).getOrElse(sys.error("invalid default"))
  def bind(
      snapshot: LayeredSnapshot,
      key: KeyPath,
      fallback: TimeLimit = default
  ): Result[ConfigError, TimeLimit] =
    snapshot.section(key) match
      case None => Result.succeed(fallback)
      case Some(node) =>
        ConfigDecoder[TimeLimit]
          .decode(node)
          .mapFailure(e => ConfigError.Decode(key, e, node.sources))

/** Public execution boundary for adapters and the hosting contract suite. */
trait HostedRunner[S]:
  def run(
      app: AppName,
      state: S,
      origins: Map[KeyPath, Origin] = Map.empty,
      timeout: TimeLimit = Shutdown.default,
      signals: Signals = Signals.none
  )(
      observe: HostEvent => Unit < Async
  )(command: RunContext[S] => Work): Outcome < Async

/** Immutable, reusable registration order. All mutable state belongs to a single execution. */
final class ServicePlan[S] private (
    val services: Vector[Service[S]],
    private val index: Map[String, ServiceName]
) extends HostedRunner[S]:
  def add(service: Service[S]): Result[RegistrationError, ServicePlan[S]] =
    val key = ServiceName.folded(service.name)
    index.get(key) match
      case Some(previous) => Result.fail(RegistrationError.Duplicate(previous, service.name))
      case None =>
        Result.succeed(new ServicePlan(services :+ service, index.updated(key, service.name)))

  def run(
      app: AppName,
      state: S,
      origins: Map[KeyPath, Origin],
      timeout: TimeLimit,
      signals: Signals
  )(
      observe: HostEvent => Unit < Async
  )(command: RunContext[S] => Work): Outcome < Async =
    Fiber.Promise.init[Unit, Any].map { wake =>
      val control = new RunState(wake, false, None)
      Sync.ensure(control.close) {
        Scope
          .run {
            Enclosing.lifecycle(
              control,
              wake,
              app,
              state,
              services,
              origins,
              timeout,
              SignalSource.Installed(signals),
              observe,
              command
            )
          }
          .andThen(control.seal)
      }
    }

  def enclosing(
      origins: Map[KeyPath, Origin] = Map.empty,
      timeout: TimeLimit = Shutdown.default
  ): EnclosingRunner[S] =
    new EnclosingRunner[S](services, origins, timeout)
end ServicePlan
object ServicePlan:
  def empty[S]: ServicePlan[S] = new ServicePlan(Vector.empty, Map.empty)
