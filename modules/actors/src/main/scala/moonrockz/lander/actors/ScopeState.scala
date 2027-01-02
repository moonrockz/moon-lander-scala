package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Typed startup failure for an `ActorScope`. */
enum StartError derives CanEqual:
  case ScopeClosed
  case NameInUse(name: ActorName)

/** Outcome of registering an independent cleanup callback on `ActorSetup`. */
enum RegistrationOutcome derives CanEqual:
  case Registered, AlreadyClosed

/** Encapsulated live actor registry ensuring `byName` and `members` stay in strict bijection.
  * Reservations always derive the name from `address.name`.
  */
final private[actors] class LiveRegistry[+Entry] private (
    private val members: Map[ActorAddress, Entry],
    private val byName: Map[ActorName, ActorAddress]
):
  def reserve[E >: Entry](
      address: ActorAddress,
      entry: E
  ): Either[StartError, LiveRegistry[E]] =
    address.name match
      case Some(name) if byName.contains(name) => Left(StartError.NameInUse(name))
      case Some(name) =>
        Right(new LiveRegistry(members.updated(address, entry), byName.updated(name, address)))
      case None =>
        Right(new LiveRegistry(members.updated(address, entry), byName))

  def release(address: ActorAddress): LiveRegistry[Entry] =
    val nextMembers = members - address
    val nextNames = address.name match
      case Some(name) if byName.get(name).contains(address) => byName - name
      case _ => byName
    new LiveRegistry(nextMembers, nextNames)

  def entries: Vector[Entry] = members.valuesIterator.toVector
  def size: ActorCount = ActorCount.sizeOf(members)
  def contains(address: ActorAddress): Boolean = members.contains(address)
  def ownerOf(name: ActorName): Option[ActorAddress] = byName.get(name)
  def addresses: Set[ActorAddress] = members.keySet
  def reservedNames: Map[ActorName, ActorAddress] = byName
end LiveRegistry

private[actors] object LiveRegistry:
  def empty[Entry]: LiveRegistry[Entry] = new LiveRegistry(Map.empty, Map.empty)

/** Terminal failure recorded by a structured `ActorScope`. */
private[actors] enum ScopeFailure derives CanEqual:
  case None
  case Failed(cause: Throwable)

/** Whether a failure transition recorded the first failure of a scope. */
private[actors] enum FailureTransition derives CanEqual:
  case FirstFailure, AlreadyRecorded

/** Action returned by `ScopeState.beginClose` so concurrent closers share one settlement. */
private[actors] enum ScopeCloseAction[+Entry, +Hook, +Settlement]:
  case StartClosing(entries: Vector[Entry], exits: Vector[Hook], settlement: Settlement)
  case JoinClosing(settlement: Settlement)
  case AlreadyClosed(failure: ScopeFailure)

/** Pure four-state lifecycle machine of one `ActorScope` (`Open`, `Failing`, `Closing`, `Closed`).
  * `Closing` owns the single shared `Settlement` handle so overlapping `close` callers wait until
  * all owned actors and exit hooks settle.
  */
private[actors] enum ScopeState[+Entry, +Hook, +Settlement]:
  case Open(registry: LiveRegistry[Entry], exits: Map[SubscriptionId, Hook])
  case Failing(cause: Throwable, registry: LiveRegistry[Entry], exits: Map[SubscriptionId, Hook])
  case Closing(failure: ScopeFailure, settlement: Settlement)
  case Closed(failure: ScopeFailure)

  def reserve[E >: Entry](
      address: ActorAddress,
      entry: E
  ): Either[StartError, ScopeState[E, Hook, Settlement]] = this match
    case Open(registry, exits) => registry.reserve(address, entry).map(Open(_, exits))
    case Failing(_, _, _) | Closing(_, _) | Closed(_) => Left(StartError.ScopeClosed)

  def release(address: ActorAddress): ScopeState[Entry, Hook, Settlement] = this match
    case Open(registry, exits) => Open(registry.release(address), exits)
    case Failing(cause, registry, exits) => Failing(cause, registry.release(address), exits)
    case other @ (Closing(_, _) | Closed(_)) => other

  def addExit[H >: Hook](
      id: SubscriptionId,
      hook: H
  ): Either[TopicError, ScopeState[Entry, H, Settlement]] = this match
    case Open(registry, exits) => Right(Open(registry, exits.updated(id, hook)))
    case Failing(_, _, _) | Closing(_, _) | Closed(_) => Left(TopicError.ScopeClosed)

  def removeExit(id: SubscriptionId): ScopeState[Entry, Hook, Settlement] = this match
    case Open(registry, exits) => Open(registry, exits - id)
    case Failing(cause, registry, exits) => Failing(cause, registry, exits - id)
    case other @ (Closing(_, _) | Closed(_)) => other

  def exitCount: ActorCount = this match
    case Open(_, exits) => ActorCount.sizeOf(exits)
    case Failing(_, _, exits) => ActorCount.sizeOf(exits)
    case Closing(_, _) | Closed(_) => ActorCount.zero

  /** Record an uncaught actor or cleanup failure. On `Open -> Failing`, returns all live entries
    * and exit hooks to stop/detach immediately while preserving the first failure cause.
    */
  def fail(
      cause: Throwable
  ): (ScopeState[Entry, Hook, Settlement], Vector[Entry], Vector[Hook], FailureTransition) =
    this match
      case Open(registry, exits) =>
        (
          Failing(cause, registry, Map.empty),
          registry.entries,
          exits.valuesIterator.toVector,
          FailureTransition.FirstFailure
        )
      case Failing(_, _, _) =>
        (this, Vector.empty, Vector.empty, FailureTransition.AlreadyRecorded)
      case Closing(ScopeFailure.None, settlement) =>
        (
          Closing(ScopeFailure.Failed(cause), settlement),
          Vector.empty,
          Vector.empty,
          FailureTransition.FirstFailure
        )
      case Closing(ScopeFailure.Failed(_), _) =>
        (this, Vector.empty, Vector.empty, FailureTransition.AlreadyRecorded)
      case Closed(_) =>
        (this, Vector.empty, Vector.empty, FailureTransition.AlreadyRecorded)

  /** Upgrade an already-recorded primary failure `P` in `Failing(P)` or `Closing(Failed(P))` when
    * cleanup of that same failing actor subsequently fails (`CleanupFailed(_, Some(P))`) or times
    * out (`CleanupTimedOut(_, Some(P))`). Terminal `Closed` states are immutable.
    */
  def upgradeCleanupFailure(
      wrapped: Throwable
  ): ScopeState[Entry, Hook, Settlement] =
    val primaryOpt: Option[Throwable] = wrapped match
      case CleanupFailed(_, p) => p
      case cto: CleanupTimedOut => cto.primary
      case _ => None
    primaryOpt match
      case None => this
      case Some(primary) =>
        this match
          case Failing(existing, registry, exits) if existing == primary =>
            Failing(wrapped, registry, exits)
          case Closing(ScopeFailure.Failed(existing), settlement) if existing == primary =>
            Closing(ScopeFailure.Failed(wrapped), settlement)
          case _ => this
  end upgradeCleanupFailure

  /** Transition `Open | Failing -> Closing(failure, settlement)` once, returning the entries and
    * exit hooks to settle. Later closers join the same `settlement` until `finishClose`.
    */
  def beginClose[S >: Settlement](
      newSettlement: => S
  ): (ScopeState[Entry, Hook, S], ScopeCloseAction[Entry, Hook, S]) = this match
    case Open(registry, exits) =>
      val settlement = newSettlement
      (
        Closing(ScopeFailure.None, settlement),
        ScopeCloseAction.StartClosing(registry.entries, exits.valuesIterator.toVector, settlement)
      )
    case Failing(cause, registry, exits) =>
      val settlement = newSettlement
      (
        Closing(ScopeFailure.Failed(cause), settlement),
        ScopeCloseAction.StartClosing(registry.entries, exits.valuesIterator.toVector, settlement)
      )
    case Closing(_, settlement) =>
      (this, ScopeCloseAction.JoinClosing(settlement))
    case Closed(failure) =>
      (this, ScopeCloseAction.AlreadyClosed(failure))

  /** Complete `Closing -> Closed(failure)` after all owned actors and exit hooks have settled.
    * Rejects invalid calls from `Open`, `Failing`, or `Closed` without modifying state (J214-C9).
    */
  def finishClose: Option[(ScopeState[Entry, Hook, Settlement], ScopeFailure)] = this match
    case Closing(failure, _) => Some((Closed(failure), failure))
    case Open(_, _) | Failing(_, _, _) | Closed(_) => None

  def recordedFailure: ScopeFailure = this match
    case Open(_, _) => ScopeFailure.None
    case Failing(cause, _, _) => ScopeFailure.Failed(cause)
    case Closing(failure, _) => failure
    case Closed(failure) => failure
end ScopeState

private[actors] object ScopeState:
  def open[Entry, Hook, Settlement]: ScopeState[Entry, Hook, Settlement] =
    Open(LiveRegistry.empty, Map.empty)

/** Outcome of running a structured actor's cleanup steps against its cumulative time budget. */
private[actors] enum CleanupResult derives CanEqual:
  case Succeeded
  case Failed(cause: Throwable)
  case TimedOut(limit: TimeLimit)

/** Pure precedence rules combining a processing/init outcome with a structured cleanup result. */
private[actors] object CleanupOutcome:
  def resolve[A](processing: ReceiveEnd[A], cleanup: CleanupResult): ReceiveEnd[A] =
    val primary = processing match
      case ReceiveEnd.Failed(cause) => Some(cause)
      case _ => None
    cleanup match
      case CleanupResult.Succeeded => processing
      case CleanupResult.Failed(cause) => ReceiveEnd.Failed(CleanupFailed(cause, primary))
      case CleanupResult.TimedOut(limit) => ReceiveEnd.Failed(CleanupTimedOut(limit, primary))

  def resolveInit(initError: Throwable, cleanup: CleanupResult): Throwable = cleanup match
    case CleanupResult.Succeeded => initError
    case CleanupResult.Failed(cause) => CleanupFailed(cause, Some(initError))
    case CleanupResult.TimedOut(limit) => CleanupTimedOut(limit, Some(initError))

/** Pure lifecycle state machine of `ActorSetup` cleanup registration and in-flight acquisitions. */
private[actors] enum SetupState[+Step, +Handle]:
  case Open(
      steps: Vector[Step],
      inFlight: Set[Handle @scala.annotation.unchecked.uncheckedVariance]
  )
  case Frozen

  def register[S >: Step, H >: Handle](step: S): (SetupState[S, H], RegistrationOutcome) =
    this match
      case Open(steps, inFlight) =>
        (Open(steps :+ step, inFlight.asInstanceOf[Set[H]]), RegistrationOutcome.Registered)
      case Frozen => (Frozen, RegistrationOutcome.AlreadyClosed)

  def beginAcquire[S >: Step, H >: Handle](handle: H): (SetupState[S, H], RegistrationOutcome) =
    this match
      case Open(steps, inFlight) =>
        (Open(steps, inFlight.asInstanceOf[Set[H]] + handle), RegistrationOutcome.Registered)
      case Frozen => (Frozen, RegistrationOutcome.AlreadyClosed)

  def endAcquire[S >: Step, H >: Handle](handle: H): SetupState[S, H] =
    this match
      case Open(steps, inFlight) => Open(steps, inFlight.asInstanceOf[Set[H]] - handle)
      case Frozen => Frozen

  /** Freeze once and return registered steps in reverse (LIFO) order plus any in-flight handles, or
    * `None` if already frozen.
    */
  def freeze: (
      SetupState[Step, Handle],
      Option[(Vector[Step], Set[Handle @scala.annotation.unchecked.uncheckedVariance])]
  ) =
    this match
      case Open(steps, inFlight) => (Frozen, Some((steps.reverse, inFlight)))
      case Frozen => (Frozen, None)
end SetupState

private[actors] object SetupState:
  def empty[Step, Handle]: SetupState[Step, Handle] = Open(Vector.empty, Set.empty)

/** Why an in-flight startup was aborted before handoff. */
private[actors] enum AbortOrigin derives CanEqual:
  case ScopeClosed, CallerCancelled

/** Publication action produced by a single authoritative lifecycle transition. */
private[actors] enum EventAction derives CanEqual:
  case EmitStarted, EmitEnded, NoEvent

/** Whether an abort request may also cancel an already-announced actor. */
private[actors] enum CancelPolicy derives CanEqual:
  case StartupOnly, Always

/** Outcome of requesting startup abort before handoff. */
private[actors] enum AbortResult derives CanEqual:
  case AbortedBeforeStart, AlreadyAnnounced, AlreadyAborted

/** Single authoritative state machine for startup handoff and `Started`/`Ended` publication. Owned
  * strictly by `Mailbox` under `EventHub -> Mailbox` lock order.
  */
private[actors] enum Announcement derives CanEqual:
  case Starting
  case Announced
  case Aborted(origin: AbortOrigin)

  /** Transition `Starting -> Announced` when the mailbox is open for handoff. */
  def commitStart: (Announcement, EventAction) = this match
    case Starting => (Announced, EventAction.EmitStarted)
    case other => (other, EventAction.NoEvent)

  /** Abort startup before handoff; once `Announced`, handoff cannot be undone. */
  def abort(origin: AbortOrigin): (Announcement, AbortResult) = this match
    case Starting => (Aborted(origin), AbortResult.AbortedBeforeStart)
    case Announced => (Announced, AbortResult.AlreadyAnnounced)
    case already @ Aborted(_) => (already, AbortResult.AlreadyAborted)

  /** Transition at terminal completion: emit `Ended` only if `Started` was committed. */
  def complete: (Announcement, EventAction) = this match
    case Announced => (Announced, EventAction.EmitEnded)
    case Starting => (Aborted(AbortOrigin.CallerCancelled), EventAction.NoEvent)
    case already @ Aborted(_) => (already, EventAction.NoEvent)
end Announcement

/** One-shot shared completion signal with deregistrable per-waiter promises. Interrupting or
  * cancelling a waiter removes it from the registry immediately so it never poisons the signal or
  * accumulates callbacks on long-lived actors (J214-C15).
  */
final private[actors] class SharedSignal[A]:
  private enum State:
    case Pending(waiters: Set[Fiber.Promise[A, Any]])
    case Done(value: A)

  private var state: State = State.Pending(Set.empty)

  def complete(value: A)(using AllowUnsafe): Boolean =
    val toWake = synchronized {
      state match
        case State.Done(_) => None
        case State.Pending(waiters) =>
          state = State.Done(value)
          Some(waiters)
    }
    toWake match
      case None => false
      case Some(waiters) =>
        val res = Result.succeed[Nothing, A < Any](value)
        waiters.foreach(_.unsafe.completeDiscard(res))
        true

  def completeDiscard(value: A)(using AllowUnsafe): Unit =
    val _ = complete(value)

  def isCompleted: Boolean = synchronized {
    state match
      case State.Done(_) => true
      case State.Pending(_) => false
  }

  def await: A < Async =
    Sync
      .acquireReleaseWith(Sync.Unsafe.defer {
        synchronized {
          state match
            case State.Done(value) => Right(value)
            case State.Pending(waiters) =>
              val waiter = Fiber.Promise.Unsafe.init[A, Any]().safe
              state = State.Pending(waiters + waiter)
              Left(waiter)
        }
      }) {
        case Right(_) => ()
        case Left(waiter) =>
          Sync.defer(synchronized {
            state match
              case State.Pending(waiters) => state = State.Pending(waiters - waiter)
              case State.Done(_) => ()
          })
      } {
        case Right(value) => value
        case Left(waiter) => waiter.get
      }

  private[actors] def isDone: Boolean = synchronized {
    state match
      case State.Done(_) => true
      case State.Pending(_) => false
  }

  private[actors] def waiterCount: ActorCount = synchronized {
    state match
      case State.Pending(waiters) => ActorCount.sizeOf(waiters)
      case State.Done(_) => ActorCount.zero
  }
end SharedSignal

/** Package-private test inspection hook verifying cancelled `join` waiters do not accumulate. */
private[actors] trait HasJoinWaiters:
  private[actors] def joinWaiterCount: ActorCount
