package moonrockz.lander.actors

import scala.util.control.NonFatal

/** Pure checked retry progression (`Initial -> Retrying(1) -> ... -> Retrying(maxRetries)`),
  * eliminating raw integer counters (`J216-A15`).
  */
private[actors] enum RetryProgress derives CanEqual:
  case Initial
  case Retrying(attempt: RetryCount)

private[actors] object RetryProgress:
  def nextAttempt(current: RetryProgress, budget: RetryBudget): Option[RetryCount] =
    current match
      case Initial => Some(RetryCount.first)
      case Retrying(attempt) =>
        if attempt.value < budget.maxRetries.value then Some(attempt.next)
        else None

/** Non-empty recipient collection making empty `Queued`, `Reserved`, and `Running` recipient sets
  * impossible to construct at compile time (`J216-A3`, `J216-C10`).
  */
final private[actors] case class NonEmptyRecipients[+R](head: R, tail: Vector[R]) derives CanEqual:
  def size: Int = 1 + tail.size
  def toVector: Vector[R] = head +: tail
  def append[R2 >: R](recipient: R2): NonEmptyRecipients[R2] =
    NonEmptyRecipients(head, tail :+ recipient)
  def find(p: R => Boolean): Option[R] =
    if p(head) then Some(head) else tail.find(p)
  def exists(p: R => Boolean): Boolean =
    p(head) || tail.exists(p)
  def forall(p: R => Boolean): Boolean =
    p(head) && tail.forall(p)
  def foreach(f: R => Unit): Unit =
    f(head)
    tail.foreach(f)
  def partition(p: R => Boolean): (Vector[R], Option[NonEmptyRecipients[R]]) =
    val (yes, no) = toVector.partition(p)
    (yes, NonEmptyRecipients.fromVector(no))
  def removeMatching(p: R => Boolean): (Boolean, Option[NonEmptyRecipients[R]]) =
    val remaining = toVector.filterNot(p)
    val removed = remaining.size != size
    (removed, NonEmptyRecipients.fromVector(remaining))
end NonEmptyRecipients

private[actors] object NonEmptyRecipients:
  def one[R](recipient: R): NonEmptyRecipients[R] = NonEmptyRecipients(recipient, Vector.empty)

  def fromVector[R](items: Vector[R]): Option[NonEmptyRecipients[R]] =
    items.headOption.map(h => NonEmptyRecipients(h, items.tail))

/** Typed reason a recipient is removed from a work entry (`J216-C10`, replaces raw `Boolean`). */
private[actors] enum RemovalCause derives CanEqual:
  case Cancelled
  case Expired

/** Pure execution-expiry tracker on a running shared work item with at least one live recipient
  * (`J216-A5`, `J216-C10`).
  *   - `Clean`: no dispatched recipient has expired during execution; if all recipients cancel,
  *     cancellation alone transitions to `DetachedRunning` without aborting the worker (`R617`).
  *   - `ExpiryObserved`: at least one dispatched recipient expired during execution; if the last
  *     live recipient leaves (by expiry OR cancellation), the orphaned invocation must be aborted.
  */
private[actors] enum SharedExpiryState derives CanEqual:
  case Clean
  case ExpiryObserved

/** Typed settlement count returned by per-recipient settlement loops (`J216-C10`, replaces raw
  * `(Int, Int)` tuple).
  */
final private[actors] case class SettlementSummary(
    liveSettled: ActorCount,
    expiredSettled: ActorCount
) derives CanEqual

/** Pure phase-indexed recipient container for one `WorkEntry` (`J216-A3`, `J216-A4`, `J216-A5`,
  * `J216-C10`). Impossible states made unrepresentable:
  *   - `Queued` and `Reserved` carry ONLY non-empty `pending` recipients (never `dispatched`);
  *   - `Running` carries ONLY non-empty `dispatched` recipients;
  *   - `DetachedRunning` represents a running invocation whose callers all cancelled with zero
  *     observed expiry (`R617`), making `Running(empty, ExpiryObserved)` unrepresentable;
  *   - `Settled` carries NO recipients;
  *   - Logical routing ownership (`Option[SlotId]`) is separated from physical reservation slot.
  */
private[actors] enum CoalescedWorkPhase[+R] derives CanEqual:
  case Queued(
      logicalOwner: Option[SlotId],
      submittedAt: WorkerTime,
      pending: NonEmptyRecipients[R]
  )
  case Reserved(
      reservationId: ReservationId,
      logicalOwner: Option[SlotId],
      submittedAt: WorkerTime,
      pending: NonEmptyRecipients[R]
  )
  case Running(
      slot: SlotId,
      startedAt: WorkerTime,
      dispatched: NonEmptyRecipients[R],
      expiryState: SharedExpiryState
  )
  case DetachedRunning(
      slot: SlotId,
      startedAt: WorkerTime
  ) extends CoalescedWorkPhase[Nothing]
  case Settled

  def pendingCount: Int = this match
    case Queued(_, _, pending) => pending.size
    case Reserved(_, _, _, pending) => pending.size
    case Running(_, _, _, _) | DetachedRunning(_, _) | Settled => 0

  def isQueuedOrReserved: Boolean = this match
    case Queued(_, _, _) | Reserved(_, _, _, _) => true
    case Running(_, _, _, _) | DetachedRunning(_, _) | Settled => false
end CoalescedWorkPhase

private[actors] enum RecipientRemoveOutcome[+R] derives CanEqual:
  case Unchanged
  case StillQueued(next: CoalescedWorkPhase[R])
  case BecameEmpty(cancelledReservation: Option[ReservationId])
  case RunningStillLive(next: CoalescedWorkPhase.Running[R])
  case RunningBecameDetached(next: CoalescedWorkPhase.DetachedRunning)
  case RunningOrphanAbort(slot: SlotId)

private[actors] object CoalescedWorkPhase:
  def attachPending[R](
      phase: CoalescedWorkPhase[R],
      recipient: R
  ): Option[CoalescedWorkPhase[R]] =
    phase match
      case Queued(owner, sub, pending) =>
        Some(Queued(owner, sub, pending.append(recipient)))
      case Reserved(resId, owner, sub, pending) =>
        Some(Reserved(resId, owner, sub, pending.append(recipient)))
      case _ => None

  def removeRecipient[R](
      phase: CoalescedWorkPhase[R],
      matches: R => Boolean,
      cause: RemovalCause
  ): RecipientRemoveOutcome[R] =
    phase match
      case Queued(owner, sub, pending) =>
        val (removed, remainingOpt) = pending.removeMatching(matches)
        if !removed then RecipientRemoveOutcome.Unchanged
        else
          remainingOpt match
            case None => RecipientRemoveOutcome.BecameEmpty(None)
            case Some(rem) => RecipientRemoveOutcome.StillQueued(Queued(owner, sub, rem))
      case Reserved(resId, owner, sub, pending) =>
        val (removed, remainingOpt) = pending.removeMatching(matches)
        if !removed then RecipientRemoveOutcome.Unchanged
        else
          remainingOpt match
            case None => RecipientRemoveOutcome.BecameEmpty(Some(resId))
            case Some(rem) =>
              RecipientRemoveOutcome.StillQueued(Reserved(resId, owner, sub, rem))
      case Running(slot, startedAt, dispatched, expiryState) =>
        val (removed, remainingOpt) = dispatched.removeMatching(matches)
        if !removed then RecipientRemoveOutcome.Unchanged
        else
          val nextExpiry = cause match
            case RemovalCause.Expired => SharedExpiryState.ExpiryObserved
            case RemovalCause.Cancelled => expiryState
          remainingOpt match
            case Some(rem) =>
              RecipientRemoveOutcome.RunningStillLive(Running(slot, startedAt, rem, nextExpiry))
            case None =>
              nextExpiry match
                case SharedExpiryState.ExpiryObserved =>
                  RecipientRemoveOutcome.RunningOrphanAbort(slot)
                case SharedExpiryState.Clean =>
                  RecipientRemoveOutcome.RunningBecameDetached(DetachedRunning(slot, startedAt))
      case DetachedRunning(_, _) | Settled => RecipientRemoveOutcome.Unchanged

  def acceptDispatch[R](
      phase: CoalescedWorkPhase[R],
      slot: SlotId,
      startedAt: WorkerTime,
      isExpired: R => Boolean
  ): (Vector[R], CoalescedWorkPhase[R]) =
    phase match
      case Reserved(_, _, _, pending) =>
        val (expired, liveOpt) = pending.partition(isExpired)
        liveOpt match
          case None => (expired, Settled)
          case Some(live) => (expired, Running(slot, startedAt, live, SharedExpiryState.Clean))
      case Queued(_, _, pending) =>
        val (expired, liveOpt) = pending.partition(isExpired)
        liveOpt match
          case None => (expired, Settled)
          case Some(live) => (expired, Running(slot, startedAt, live, SharedExpiryState.Clean))
      case other => (Vector.empty, other)
end CoalescedWorkPhase

/** Authoritative gate state for progressive partial updates (`R621`, `J216-A6`, zero boolean
  * flags).
  */
private[actors] enum PartialGateState derives CanEqual:
  case Open, Closed

/** Synchronized per-attempt partial-update gate (`R621`). Callbacks MUST be nonblocking; `NonFatal`
  * exceptions from user sinks are isolated so pool settlement and teardown never abort.
  */
final private[actors] class PartialGate[P](onPartial: P => Unit):
  private var state: PartialGateState = PartialGateState.Open

  def isOpen: Boolean = synchronized(state == PartialGateState.Open)

  def emit(partial: P): Unit = synchronized {
    state match
      case PartialGateState.Open =>
        try onPartial(partial)
        catch case NonFatal(_) => ()
      case PartialGateState.Closed => ()
  }

  def close(): Unit = synchronized {
    state = PartialGateState.Closed
  }
end PartialGate

/** Pure lifecycle of a `ProgressiveSession` adapter's active emission gate (`J216-A6`). */
private[actors] enum SessionEmitState derives CanEqual:
  case Idle
  case Active(gate: PartialGate[?])
  case Closed

/** Typed heartbeat probe outcome (`J216-C10`, replaces raw `Boolean`). */
private[actors] enum ProbeOutcome derives CanEqual:
  case HealthyOrUnderLimit
  case LimitReached

/** Pure lifecycle model of one idle-period heartbeat probe (`R623`, `J216-A11`, `J216-C10`).
  * Ensures a probe can never overlap a `Busy` invocation and that cancellation/completion are
  * terminal.
  */
private[actors] enum HeartbeatLifecycleState derives CanEqual:
  case Scheduled(order: CreditOrder)
  case Probing(order: CreditOrder)
  case Cancelled
  case Completed

private[actors] enum HeartbeatTransition derives CanEqual:
  case EnterProbing
  case ReturnScheduled
  case TriggerKill
  case CancelScheduled
  case CancelProbing
  case Ignored

private[actors] object HeartbeatLifecycleState:
  def onIntervalElapsed(
      current: HeartbeatLifecycleState,
      activeOrder: CreditOrder
  ): (HeartbeatLifecycleState, HeartbeatTransition) =
    current match
      case Scheduled(order) if order == activeOrder =>
        (Probing(order), HeartbeatTransition.EnterProbing)
      case _ => (current, HeartbeatTransition.Ignored)

  def onProbeFinished(
      current: HeartbeatLifecycleState,
      activeOrder: CreditOrder,
      outcome: ProbeOutcome
  ): (HeartbeatLifecycleState, HeartbeatTransition) =
    current match
      case Probing(order) if order == activeOrder =>
        outcome match
          case ProbeOutcome.LimitReached => (Completed, HeartbeatTransition.TriggerKill)
          case ProbeOutcome.HealthyOrUnderLimit =>
            (Scheduled(order), HeartbeatTransition.ReturnScheduled)
      case _ => (current, HeartbeatTransition.Ignored)

  def onRevoke(current: HeartbeatLifecycleState): (HeartbeatLifecycleState, HeartbeatTransition) =
    current match
      case Scheduled(_) => (Cancelled, HeartbeatTransition.CancelScheduled)
      case Probing(_) => (Cancelled, HeartbeatTransition.CancelProbing)
      case Cancelled | Completed => (current, HeartbeatTransition.Ignored)
end HeartbeatLifecycleState
