package moonrockz.lander.hosting

import kyo.*
import moonrockz.lander.config.{ConfigDecoder, ConfigError, KeyPath, LayeredSnapshot, Origin}
import moonrockz.lander.core.{AppName, TimeLimit}

enum Phase:
  case Starting, Start, Started, Stopping, Stop, Stopped

enum Lifetime:
  case Started, Stopping, Stopped

enum SignalKind(val status: Int):
  case Interrupt extends SignalKind(130)
  case Terminate extends SignalKind(143)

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

/** The first cause and the final process status answer different questions. */
final case class Outcome(
    reason: StopReason,
    faults: Vector[Fault],
    signal: Option[SignalKind],
    application: Option[ExitCode]
):
  def status: Int = signal match
    case Some(kind) => kind.status
    case None if faults.exists {
          case Fault.Usage | Fault.Configuration(_) => true
          case _ => false
        } =>
      2
    case None if faults.nonEmpty => 1
    case None => application.fold(0)(_.value)
end Outcome

type Operation = Unit < (Async & Abort[HostedCommandError])
type Work = Unit < (Scope & Async & Abort[HostedCommandError])
type Hook[S] = RunContext[S] => Operation
final case class Service[S](name: ServiceName, hooks: Map[Phase, Hook[S]])

/** Each invocation owns its token, event handlers and supervised fibers. */
trait RunContext[S] extends StopToken:
  def control: RunControl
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
    runFinalized[Unit](app, state, origins, timeout, signals)(observe)(command)(_ => ()).map(_._1)

  private[lander] def runFinalized[A](
      app: AppName,
      state: S,
      origins: Map[KeyPath, Origin],
      timeout: TimeLimit,
      signals: Signals
  )(
      observe: HostEvent => Unit < Async
  )(command: RunContext[S] => Work)(after: Vector[Fault] => A < Async): (Outcome, A) < Async =
    Fiber.Promise.init[Unit, Any].map { wake =>
      val control = new RunState(wake, false, None)
      Sync.ensure(control.close) {
        Scope
          .run {
            Enclosing
              .lifecycle(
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
              .map(o => after(o.faults))
          }
          .map(a => control.outcome.map(o => (o, a)))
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
