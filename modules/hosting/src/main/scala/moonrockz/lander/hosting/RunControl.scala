package moonrockz.lander.hosting

import kyo.{ExitCode as _, *}

trait StopToken:
  def stopRequested: Boolean < Sync
  final def stopRequestedNow(): Boolean = Callbacks.evaluate(stopRequested)

trait RunControl extends StopToken:
  def token: StopToken
  def reason: Option[StopReason] < Sync
  def requestStop(code: Option[ExitCode] = None): Unit < Sync
  def stopFromEmbedder(code: Option[ExitCode] = None): Unit < Sync
  final def callbacks: Callbacks = new Callbacks(this)

/** Synchronous boundary for foreign threads and callbacks with no current Kyo task. */
final class Callbacks private[hosting] (control: RunControl):
  def stopRequested(): Boolean = control.stopRequestedNow()
  def requestStop(code: Option[ExitCode] = None): Unit =
    Callbacks.evaluate(control.requestStop(code))
  def stopFromEmbedder(code: Option[ExitCode] = None): Unit =
    Callbacks.evaluate(control.stopFromEmbedder(code))
object Callbacks:
  private[hosting] def evaluate[A](value: A < Sync): A =
    import kyo.AllowUnsafe.embrace.danger
    Sync.Unsafe.evalOrThrow(value)

/** A cheap, thread-safe, non-throwing read. Must not call back into the host. */
trait SignalProbe:
  def read: Option[SignalKind] < Sync

enum SignalSource:
  case Quiet
  case Installed(owner: Signals)
  case External(reader: SignalProbe)

/** How far the decision to stop is. The reason of a run is its first cause. A cause that is a stop
  * request can also give an exit code, and only the first request can, also when the work ended
  * before it.
  */
private[hosting] enum Progress derives CanEqual:
  /** Nothing ends the run yet. */
  case Running

  /** The work ended or failed, and no stop request came. */
  case Ended(reason: StopReason.Completed.type | StopReason.StartFailed | StopReason.Failed)

  /** The first stop request came. Its code, if it has one, is in the decision. */
  case Asked(reason: StopReason)

  def first: Option[StopReason] = this match
    case Running => None
    case Ended(reason) => Some(reason)
    case Asked(reason) => Some(reason)

final private[hosting] case class Decision(
    progress: Progress = Progress.Running,
    signal: Option[SignalKind] = None,
    application: Option[ExitCode] = None,
    faults: Vector[Fault] = Vector.empty
):
  def first: Option[StopReason] = progress.first

  /** The last code is the one that counts. */
  def exit(code: ExitCode): Decision = copy(application = Some(code))

  def finish(cause: StopReason, code: Option[ExitCode] = None): Decision =
    cause match
      case StopReason.Requested | StopReason.Embedder => ask(cause, code)
      case StopReason.Signal(kind) =>
        ask(cause, code).copy(signal = signal.orElse(Some(kind)))
      case ended: StopReason.Completed.type => end(ended)
      case ended: StopReason.StartFailed => end(ended).copy(faults = faults :+ ended.fault)
      case ended: StopReason.Failed => end(ended).copy(faults = faults :+ ended.fault)

  private def ask(cause: StopReason, code: Option[ExitCode]): Decision = progress match
    case Progress.Asked(_) => this
    case _ => code.fold(this)(exit).copy(progress = Progress.Asked(first.getOrElse(cause)))

  private def end(
      cause: StopReason.Completed.type | StopReason.StartFailed | StopReason.Failed
  ): Decision = progress match
    case Progress.Running => copy(progress = Progress.Ended(cause))
    case _ => this

  def outcome: Outcome = Outcome(first.get, faults, signal, application)
end Decision

/** A retained control holds neither the service plan nor application state. */
final private[lander] class RunState(
    initial: Fiber.Promise[Unit, Any],
    reader: Option[SignalProbe],
    initialCause: Option[StopReason] = None
) extends RunControl:
  private val sampling = new Object
  private var probe = reader
  private var wake = Some(initial): Option[Fiber.Promise[Unit, Any]]
  private var decision =
    initialCause.fold(Decision())(cause => Decision().finish(cause))
  val token: StopToken = new StopToken:
    def stopRequested = RunState.this.stopRequested

  private def accept(cause: StopReason, code: Option[ExitCode]): Unit < Sync = Sync.defer {
    val notify = synchronized {
      val first = decision.first.isEmpty
      if wake.nonEmpty then decision = decision.finish(cause, code)
      if first then wake else None
    }
    notify match
      case Some(p) => p.completeUnitDiscard
      case None => ()
  }

  // Serialize consuming readers, never invoke parent code under the decision lock.
  def sample: Unit < Sync = Sync.defer {
    sampling.synchronized {
      probe.foreach { p =>
        Callbacks.evaluate(p.read).foreach { kind =>
          probe = None
          Callbacks.evaluate(accept(StopReason.Signal(kind), None))
        }
      }
    }
  }
  def watch: Unit < Async = Async.defer {
    if sampling.synchronized(probe.isEmpty) then ()
    else Async.sleep(50.millis).andThen(sample).andThen(watch)
  }
  def close: Unit < Sync = Sync.defer {
    sampling.synchronized {
      probe = None
      synchronized { wake = None }
    }
  }

  /** Join observation first, then close admission to decisions before reading the outcome. */
  def seal: Outcome < Sync = sample.andThen(close).andThen(outcome)

  /** Make the outcome of the run: read the probe one last time, and then give it back to its owner.
    * A signal that the owner publishes later stays with the owner, because this run has no place
    * left to show it.
    */
  def outcome: Outcome < Sync = sample.map { _ =>
    sampling.synchronized { probe = None }
    synchronized(decision.outcome)
  }
  def reason = sample.map(_ => synchronized(decision.first))
  def stopRequested = reason.map(_.isDefined)
  def exit(code: ExitCode): Unit < Sync = Sync.defer {
    synchronized { if wake.nonEmpty then decision = decision.exit(code) }
  }
  def finish(cause: StopReason): Unit < Sync = sample.andThen(accept(cause, None))
  def requestStop(code: Option[ExitCode]) = sample.andThen(accept(StopReason.Requested, code))
  def stopFromEmbedder(code: Option[ExitCode]) = sample.andThen(accept(StopReason.Embedder, code))
end RunState
