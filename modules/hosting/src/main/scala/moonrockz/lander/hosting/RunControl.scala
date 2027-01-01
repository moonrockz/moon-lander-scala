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

final private[hosting] case class Decision(
    chronological: Boolean,
    first: Option[StopReason] = None,
    signal: Option[SignalKind] = None,
    application: Option[ExitCode] = None,
    faults: Vector[Fault] = Vector.empty
):
  def exit(code: ExitCode): Decision =
    if chronological || application.isEmpty then copy(application = Some(code)) else this

  def finish(cause: StopReason, code: Option[ExitCode] = None): Decision =
    val next = if first.isEmpty then code.fold(this)(exit).copy(first = Some(cause)) else this
    cause match
      case StopReason.Signal(kind) if signal.isEmpty => next.copy(signal = Some(kind))
      case StopReason.StartFailed(fault) => next.copy(faults = faults :+ fault)
      case StopReason.Failed(fault) => next.copy(faults = faults :+ fault)
      case _ => next

  def outcome: Outcome = Outcome(first.get, faults, signal, application)
end Decision

/** A retained control holds neither the service plan nor application state. */
final private[lander] class RunState(
    initial: Fiber.Promise[Unit, Any],
    chronological: Boolean,
    reader: Option[SignalProbe],
    initialCause: Option[StopReason] = None
) extends RunControl:
  private val sampling = new Object
  private var probe = reader
  private var wake = Some(initial): Option[Fiber.Promise[Unit, Any]]
  private var decision =
    initialCause.fold(Decision(chronological))(cause => Decision(chronological).finish(cause))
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
