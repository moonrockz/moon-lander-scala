package moonrockz.lander.actors

import moonrockz.lander.core.TimeLimit
import scala.collection.immutable.Queue

/** One call entry held inside `PriorityCallQueue`. */
final case class QueuedCall(callId: CallId, priority: CallPriority) derives CanEqual

/** Immutable two-tier FIFO priority queue (`Interactive` ahead of `Batch`). */
final class PriorityCallQueue private (
    private val interactive: Queue[CallId],
    private val batch: Queue[CallId]
) derives CanEqual:
  def isEmpty: Boolean = interactive.isEmpty && batch.isEmpty

  def length: Int = interactive.length + batch.length

  def enqueue(callId: CallId, priority: CallPriority): PriorityCallQueue = priority match
    case CallPriority.Interactive => new PriorityCallQueue(interactive.enqueue(callId), batch)
    case CallPriority.Batch => new PriorityCallQueue(interactive, batch.enqueue(callId))

  def dequeue: (Option[QueuedCall], PriorityCallQueue) =
    interactive.dequeueOption match
      case Some((id, rest)) =>
        (Some(QueuedCall(id, CallPriority.Interactive)), new PriorityCallQueue(rest, batch))
      case None =>
        batch.dequeueOption match
          case Some((id, rest)) =>
            (Some(QueuedCall(id, CallPriority.Batch)), new PriorityCallQueue(interactive, rest))
          case None => (None, this)

  /** Remove the first queued occurrence of `callId`, preserving FIFO order of all other entries. */
  def remove(callId: CallId): (Boolean, PriorityCallQueue) =
    def removeFirst(q: Queue[CallId]): (Boolean, Queue[CallId]) =
      val idx = q.indexOf(callId)
      if idx < 0 then (false, q)
      else (true, q.take(idx) ++ q.drop(idx + 1))

    val (foundI, nextI) = removeFirst(interactive)
    if foundI then (true, new PriorityCallQueue(nextI, batch))
    else
      val (foundB, nextB) = removeFirst(batch)
      if foundB then (true, new PriorityCallQueue(interactive, nextB))
      else (false, this)

  def drainAll: (Vector[QueuedCall], PriorityCallQueue) =
    val items =
      interactive.view.map(QueuedCall(_, CallPriority.Interactive)).toVector ++
        batch.view.map(QueuedCall(_, CallPriority.Batch)).toVector
    (items, PriorityCallQueue.empty)

  override def equals(other: Any): Boolean = other match
    case that: PriorityCallQueue =>
      this.interactive == that.interactive && this.batch == that.batch
    case _ => false

  override def hashCode(): Int = 31 * interactive.hashCode + batch.hashCode

  override def toString: String = s"PriorityCallQueue(interactive=$interactive, batch=$batch)"
end PriorityCallQueue

object PriorityCallQueue:
  val empty: PriorityCallQueue = new PriorityCallQueue(Queue.empty, Queue.empty)

/** Authoritative lifecycle state of one supervised worker slot. */
enum SupervisorState derives CanEqual:
  case Idle
  case Starting
  case Ready(idleSince: WorkerTime)
  case Busy(activeCall: CallId, startedAt: WorkerTime)
  case Backoff(until: WorkerTime)
  case Escalated
  case IdleRetiring
  case ShuttingDown(activeCall: Option[CallId])
  case Stopped

/** Input events delivered to `WorkerSupervisor.step`. */
enum SupervisorEvent derives CanEqual:
  case CallArrived(callId: CallId, priority: CallPriority, now: WorkerTime)
  case CancelQueued(callId: CallId)
  case HandshakeOk(now: WorkerTime)
  case SpawnOrHandshakeFailed(reason: String, now: WorkerTime)
  case CallFinished(callId: CallId, now: WorkerTime)
  case FinalReply(callId: CallId, now: WorkerTime)
  case WorkerExitedUnexpectedly(reason: String, now: WorkerTime)
  case WorkerCrashedOrTimedOut(reason: String, timedOut: Boolean, now: WorkerTime)
  case BackoffElapsed(now: WorkerTime)
  case IdleExpired(now: WorkerTime)
  case StopRequested(now: WorkerTime)
  case ChildExitedOrKilled(now: WorkerTime)
  case HeartbeatOk
  case HeartbeatMissed(reason: String, now: WorkerTime)
end SupervisorEvent

/** Ordered effects returned by `WorkerSupervisor.step` for the async shell to execute. */
enum SupervisorAction derives CanEqual:
  case SpawnWorker
  case DispatchCall(callId: CallId)
  case FailCall(callId: CallId, reason: String)
  case FailRestartBudgetExhausted(callId: CallId)
  case FailStopping(callId: CallId)
  case CloseWorkerInput
  case KillWorker
  case RecordUnexpectedExit(reason: String)
  case ScheduleBackoffRetry(until: WorkerTime)
  case ScheduleIdleCheck(until: WorkerTime)

/** Pure deterministic state machine for one supervised worker slot. Total over every
  * `(SupervisorState, SupervisorEvent)` pair.
  */
final class WorkerSupervisor private (
    val spec: WorkerSpec,
    val state: SupervisorState,
    val queue: PriorityCallQueue,
    val restartTimestamps: Vector[WorkerTime],
    val missedHeartbeats: ActorCount
) derives CanEqual:

  private def withState(
      nextState: SupervisorState = state,
      nextQueue: PriorityCallQueue = queue,
      nextRestarts: Vector[WorkerTime] = restartTimestamps,
      nextMissed: ActorCount = missedHeartbeats
  ): WorkerSupervisor =
    val normalizedMissed = nextState match
      case SupervisorState.Ready(_) => nextMissed
      case _ => ActorCount.zero
    new WorkerSupervisor(spec, nextState, nextQueue, nextRestarts, normalizedMissed)

  private def recordFailure(
      reason: String,
      now: WorkerTime,
      initialActions: Vector[SupervisorAction],
      failQueuedOnBackoff: Boolean
  ): (WorkerSupervisor, Vector[SupervisorAction]) =
    val budget = spec.restartBudget
    val nextRestarts = WorkerSupervisor.pruneRestarts(restartTimestamps, budget.window, now) :+ now
    spec.restartPolicy match
      case RestartPolicy.Temporary =>
        val (drained, emptyQ) = queue.drainAll
        val failActions = drained.map(item => SupervisorAction.FailCall(item.callId, reason))
        (
          withState(
            nextState = SupervisorState.Idle,
            nextQueue = emptyQ,
            nextRestarts = nextRestarts
          ),
          initialActions ++ failActions
        )
      case RestartPolicy.Permanent | RestartPolicy.Transient =>
        if nextRestarts.length >= budget.maxRestarts.value then
          val (drained, emptyQ) = queue.drainAll
          val failActions =
            drained.map(item => SupervisorAction.FailRestartBudgetExhausted(item.callId))
          (
            withState(
              nextState = SupervisorState.Escalated,
              nextQueue = emptyQ,
              nextRestarts = nextRestarts
            ),
            initialActions ++ failActions
          )
        else
          val count = RestartCount.positive(nextRestarts.length)
          val delay = budget.backoffFor(count)
          val until = now.plus(delay)
          if failQueuedOnBackoff then
            val (drained, emptyQ) = queue.drainAll
            val failActions = drained.map(item => SupervisorAction.FailCall(item.callId, reason))
            (
              withState(
                nextState = SupervisorState.Backoff(until),
                nextQueue = emptyQ,
                nextRestarts = nextRestarts
              ),
              initialActions ++ failActions
            )
          else
            val scheduleAction =
              if queue.isEmpty then Vector.empty
              else Vector(SupervisorAction.ScheduleBackoffRetry(until))
            (
              withState(
                nextState = SupervisorState.Backoff(until),
                nextQueue = queue,
                nextRestarts = nextRestarts
              ),
              initialActions ++ scheduleAction
            )
          end if
    end match
  end recordFailure

  /** Total transition function over all `(SupervisorState, SupervisorEvent)` pairs. */
  def step(event: SupervisorEvent): (WorkerSupervisor, Vector[SupervisorAction]) =
    event match
      case SupervisorEvent.CancelQueued(callId) =>
        val (_, nextQ) = queue.remove(callId)
        (withState(nextQueue = nextQ), Vector.empty)
      case _ =>
        (state, event) match
          // --- Idle ---
          case (SupervisorState.Idle, SupervisorEvent.CallArrived(callId, priority, _)) =>
            (
              withState(
                nextState = SupervisorState.Starting,
                nextQueue = queue.enqueue(callId, priority)
              ),
              Vector(SupervisorAction.SpawnWorker)
            )
          case (SupervisorState.Idle, SupervisorEvent.StopRequested(_)) =>
            (withState(nextState = SupervisorState.Stopped), Vector.empty)

          // --- Starting ---
          case (SupervisorState.Starting, SupervisorEvent.CallArrived(callId, priority, _)) =>
            (withState(nextQueue = queue.enqueue(callId, priority)), Vector.empty)
          case (SupervisorState.Starting, SupervisorEvent.HandshakeOk(now)) =>
            queue.dequeue match
              case (Some(next), rest) =>
                (
                  withState(
                    nextState = SupervisorState.Busy(next.callId, now),
                    nextQueue = rest
                  ),
                  Vector(SupervisorAction.DispatchCall(next.callId))
                )
              case (None, rest) =>
                (
                  withState(nextState = SupervisorState.Ready(now), nextQueue = rest),
                  Vector.empty
                )
          case (
                SupervisorState.Starting,
                SupervisorEvent.SpawnOrHandshakeFailed(reason, now)
              ) =>
            recordFailure(reason, now, Vector.empty, failQueuedOnBackoff = true)
          case (SupervisorState.Starting, SupervisorEvent.StopRequested(_)) =>
            val (drained, emptyQ) = queue.drainAll
            val actions =
              Vector(SupervisorAction.CloseWorkerInput) ++
                drained.map(item => SupervisorAction.FailStopping(item.callId))
            (
              withState(nextState = SupervisorState.ShuttingDown(None), nextQueue = emptyQ),
              actions
            )

          // --- Ready ---
          case (SupervisorState.Ready(_), SupervisorEvent.CallArrived(callId, _, now)) =>
            (
              withState(
                nextState = SupervisorState.Busy(callId, now),
                nextMissed = ActorCount.zero
              ),
              Vector(SupervisorAction.DispatchCall(callId))
            )
          case (SupervisorState.Ready(_), SupervisorEvent.HeartbeatOk) =>
            (withState(nextMissed = ActorCount.zero), Vector.empty)
          case (SupervisorState.Ready(_), SupervisorEvent.HeartbeatMissed(reason, now)) =>
            spec.heartbeat match
              case None => (this, Vector.empty)
              case Some(hb) =>
                val nextMissed = missedHeartbeats.increment
                if nextMissed.value >= hb.maxMissed.value then
                  recordFailure(
                    reason,
                    now,
                    Vector(
                      SupervisorAction.KillWorker,
                      SupervisorAction.RecordUnexpectedExit(reason)
                    ),
                    failQueuedOnBackoff = false
                  )
                else (withState(nextMissed = nextMissed), Vector.empty)
          case (
                SupervisorState.Ready(_),
                SupervisorEvent.WorkerExitedUnexpectedly(reason, now)
              ) =>
            recordFailure(
              reason,
              now,
              Vector(SupervisorAction.RecordUnexpectedExit(reason)),
              failQueuedOnBackoff = false
            )
          case (SupervisorState.Ready(idleSince), SupervisorEvent.IdleExpired(now)) =>
            val due = idleSince.plus(spec.idleTimeout)
            if now.isAtOrAfter(due) then
              (
                withState(nextState = SupervisorState.IdleRetiring),
                Vector(SupervisorAction.CloseWorkerInput)
              )
            else (this, Vector(SupervisorAction.ScheduleIdleCheck(due)))
          case (SupervisorState.Ready(_), SupervisorEvent.StopRequested(_)) =>
            (
              withState(nextState = SupervisorState.ShuttingDown(None)),
              Vector(SupervisorAction.CloseWorkerInput)
            )

          // --- Busy ---
          case (SupervisorState.Busy(_, _), SupervisorEvent.CallArrived(callId, priority, _)) =>
            (withState(nextQueue = queue.enqueue(callId, priority)), Vector.empty)
          case (SupervisorState.Busy(activeCall, _), SupervisorEvent.FinalReply(callId, now))
              if callId == activeCall =>
            val reason = "worker exited after its final reply"
            recordFailure(
              reason,
              now,
              Vector(SupervisorAction.RecordUnexpectedExit(reason)),
              failQueuedOnBackoff = false
            )
          case (SupervisorState.Busy(activeCall, _), SupervisorEvent.CallFinished(callId, now)) =>
            if callId != activeCall then (this, Vector.empty)
            else
              queue.dequeue match
                case (Some(next), rest) =>
                  (
                    withState(
                      nextState = SupervisorState.Busy(next.callId, now),
                      nextQueue = rest
                    ),
                    Vector(SupervisorAction.DispatchCall(next.callId))
                  )
                case (None, rest) =>
                  (
                    withState(nextState = SupervisorState.Ready(now), nextQueue = rest),
                    Vector.empty
                  )
          case (
                SupervisorState.Busy(activeCall, _),
                SupervisorEvent.WorkerCrashedOrTimedOut(reason, timedOut, now)
              ) =>
            val initial =
              (if timedOut then Vector(SupervisorAction.KillWorker) else Vector.empty) :+
                SupervisorAction.FailCall(activeCall, reason)
            recordFailure(reason, now, initial, failQueuedOnBackoff = false)
          case (SupervisorState.Busy(activeCall, _), SupervisorEvent.StopRequested(_)) =>
            val (drained, emptyQ) = queue.drainAll
            val actions =
              drained.map(item => SupervisorAction.FailStopping(item.callId)) :+
                SupervisorAction.CloseWorkerInput
            (
              withState(
                nextState = SupervisorState.ShuttingDown(Some(activeCall)),
                nextQueue = emptyQ
              ),
              actions
            )

          // --- Backoff ---
          case (
                SupervisorState.Backoff(until),
                SupervisorEvent.CallArrived(callId, priority, now)
              ) =>
            val nextQ = queue.enqueue(callId, priority)
            if now.isAtOrAfter(until) then
              (
                withState(nextState = SupervisorState.Starting, nextQueue = nextQ),
                Vector(SupervisorAction.SpawnWorker)
              )
            else
              (
                withState(nextQueue = nextQ),
                Vector(SupervisorAction.ScheduleBackoffRetry(until))
              )
          case (SupervisorState.Backoff(until), SupervisorEvent.BackoffElapsed(now)) =>
            if !now.isAtOrAfter(until) then
              if queue.isEmpty then (this, Vector.empty)
              else (this, Vector(SupervisorAction.ScheduleBackoffRetry(until)))
            else if queue.isEmpty then (withState(nextState = SupervisorState.Idle), Vector.empty)
            else
              (
                withState(nextState = SupervisorState.Starting),
                Vector(SupervisorAction.SpawnWorker)
              )
          case (SupervisorState.Backoff(_), SupervisorEvent.StopRequested(_)) =>
            val (drained, emptyQ) = queue.drainAll
            (
              withState(nextState = SupervisorState.Stopped, nextQueue = emptyQ),
              drained.map(item => SupervisorAction.FailStopping(item.callId))
            )

          // --- Escalated ---
          case (SupervisorState.Escalated, SupervisorEvent.CallArrived(callId, priority, now)) =>
            val budget = spec.restartBudget
            val nextRestarts = WorkerSupervisor.pruneRestarts(restartTimestamps, budget.window, now)
            if nextRestarts.length < budget.maxRestarts.value then
              (
                withState(
                  nextState = SupervisorState.Starting,
                  nextQueue = queue.enqueue(callId, priority),
                  nextRestarts = nextRestarts
                ),
                Vector(SupervisorAction.SpawnWorker)
              )
            else
              (
                withState(nextRestarts = nextRestarts),
                Vector(SupervisorAction.FailRestartBudgetExhausted(callId))
              )
          case (SupervisorState.Escalated, SupervisorEvent.StopRequested(_)) =>
            val (drained, emptyQ) = queue.drainAll
            (
              withState(nextState = SupervisorState.Stopped, nextQueue = emptyQ),
              drained.map(item => SupervisorAction.FailStopping(item.callId))
            )

          // --- IdleRetiring ---
          case (SupervisorState.IdleRetiring, SupervisorEvent.CallArrived(callId, priority, _)) =>
            (withState(nextQueue = queue.enqueue(callId, priority)), Vector.empty)
          case (SupervisorState.IdleRetiring, SupervisorEvent.StopRequested(_)) =>
            val (drained, emptyQ) = queue.drainAll
            (
              withState(nextState = SupervisorState.ShuttingDown(None), nextQueue = emptyQ),
              drained.map(item => SupervisorAction.FailStopping(item.callId))
            )
          case (SupervisorState.IdleRetiring, SupervisorEvent.ChildExitedOrKilled(_)) =>
            if queue.isEmpty then (withState(nextState = SupervisorState.Idle), Vector.empty)
            else
              (
                withState(nextState = SupervisorState.Starting),
                Vector(SupervisorAction.SpawnWorker)
              )

          // --- ShuttingDown ---
          case (SupervisorState.ShuttingDown(_), SupervisorEvent.CallArrived(callId, _, _)) =>
            (this, Vector(SupervisorAction.FailStopping(callId)))
          case (
                SupervisorState.ShuttingDown(activeCall),
                SupervisorEvent.ChildExitedOrKilled(_)
              ) =>
            val activeAction = activeCall.map(id =>
              SupervisorAction.FailCall(id, "Worker stopped before call completed")
            )
            val (drained, emptyQ) = queue.drainAll
            val actions =
              activeAction.toVector ++ drained.map(item =>
                SupervisorAction.FailStopping(item.callId)
              )
            (withState(nextState = SupervisorState.Stopped, nextQueue = emptyQ), actions)

          // --- Stopped ---
          case (SupervisorState.Stopped, SupervisorEvent.CallArrived(callId, _, _)) =>
            (this, Vector(SupervisorAction.FailStopping(callId)))

          // All other combinations are total no-ops.
          case _ => (this, Vector.empty)
  end step

  /** Earliest monotonic time at which this slot may next spawn a session, preserving failure
    * history across retirement.
    */
  def availableAt: Option[WorkerTime] = state match
    case SupervisorState.Backoff(until) => Some(until)
    case SupervisorState.Escalated =>
      restartTimestamps
        .reduceOption((a, b) => if b.isAtOrAfter(a) then a else b)
        .map(_.plus(spec.restartBudget.window))
    case _ => None

  /** Attempt to enter `Starting` for proactive preparation if eligible at `now`. */
  def prepare(now: WorkerTime): Option[WorkerSupervisor] =
    if availableAt.exists(at => !now.isAtOrAfter(at)) then None
    else
      state match
        case SupervisorState.Idle | SupervisorState.Backoff(_) | SupervisorState.Escalated =>
          val pruned =
            WorkerSupervisor.pruneRestarts(restartTimestamps, spec.restartBudget.window, now)
          Some(withState(nextState = SupervisorState.Starting, nextRestarts = pruned))
        case _ => None

  /** Explicit retirement request from an elastic controller when the slot is `Ready` and empty. */
  private[actors] def beginRetire: Option[WorkerSupervisor] = state match
    case SupervisorState.Ready(_) if queue.isEmpty =>
      Some(withState(nextState = SupervisorState.IdleRetiring))
    case _ => None

  override def equals(other: Any): Boolean = other match
    case that: WorkerSupervisor =>
      this.spec == that.spec &&
      this.state == that.state &&
      this.queue == that.queue &&
      this.restartTimestamps == that.restartTimestamps &&
      this.missedHeartbeats == that.missedHeartbeats
    case _ => false

  override def hashCode(): Int =
    ((((spec.hashCode * 31 + state.hashCode) * 31 + queue.hashCode) * 31) +
      restartTimestamps.hashCode) * 31 + missedHeartbeats.hashCode

  override def toString: String =
    s"WorkerSupervisor(state=$state, queued=${queue.length}, restarts=${restartTimestamps.length}, missedHeartbeats=${missedHeartbeats.value})"
end WorkerSupervisor

object WorkerSupervisor:
  def init(spec: WorkerSpec = WorkerSpec.default): WorkerSupervisor =
    new WorkerSupervisor(
      spec,
      SupervisorState.Idle,
      PriorityCallQueue.empty,
      Vector.empty,
      ActorCount.zero
    )

  /** Prune timestamps strictly older than the sliding window ending at `now`. Timestamps ahead of
    * `now` (e.g. backward wall-clock step) are retained so a clock adjustment cannot wipe an active
    * crash loop.
    */
  private[actors] def pruneRestarts(
      timestamps: Vector[WorkerTime],
      window: TimeLimit,
      now: WorkerTime
  ): Vector[WorkerTime] =
    val windowMs = BigInt(window.millis.toLong)
    val nowMs = BigInt(now.toMillis)
    timestamps.filter { ts =>
      val tsMs = BigInt(ts.toMillis)
      nowMs < tsMs || {
        val age = nowMs - tsMs
        age >= 0 && age < windowMs
      }
    }
end WorkerSupervisor
