package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit
import scala.collection.immutable.Queue
import scala.util.control.NonFatal

/** Internal deterministic hooks for white-box gated race tests (`ManagedPoolBoundaryTest`). Zero
  * overhead when `ManagedPoolHooks.none` is used in production.
  */
final private[actors] class ManagedPoolHooks(
    val afterDriverAcquire: SlotId => Unit < Async = _ => (),
    val beforePublishLive: SlotId => Unit < Async = _ => (),
    val beforeTeardownComplete: SlotId => Unit < Async = _ => (),
    val beforeReserveAccept: ReservationId => Unit < Async = _ => (),
    val beforeNaturalExitCommit: SlotId => Unit < Async = _ => (),
    val beforeStartGate: SlotId => Unit < Async = _ => (),
    val beforeProbeInvoke: SlotId => Unit < Async = _ => (),
    val beforeProbeCommit: SlotId => Unit < Async = _ => (),
    val beforeRetryCompare: () => Unit < Async = () => (),
    val beforeRetrySchedule: () => Unit < Async = () => ()
)

private[actors] object ManagedPoolHooks:
  val none: ManagedPoolHooks = new ManagedPoolHooks()

private[actors] object ManagedWorkers:
  def scoped[Q, A](
      sizing: PoolSizing,
      dispatch: DispatchPolicy[Q],
      limits: QueueLimits,
      spec: WorkerSpec,
      measure: Option[PoolMetrics => Unit],
      observe: Option[WorkerEvent => Unit < Sync],
      hooks: ManagedPoolHooks = ManagedPoolHooks.none,
      coalesce: Option[(Q, Q) => Boolean] = None
  )(
      driver: SlotId => ManagedSession[Q, A] < (Async & Abort[Throwable])
  ): ManagedPool[Q, A] < (Scope & Sync) =
    ActorClock.current.map { clock =>
      Scope.acquireRelease(Sync.Unsafe.defer {
        new ManagedPoolImpl[Q, A](
          sizing,
          dispatch,
          limits,
          spec,
          measure,
          observe,
          hooks,
          clock,
          coalesce
        )(driver)
      })(_.shutdown)
    }
end ManagedWorkers

/** Live supervised fixed/elastic worker pool backed by single-owner slot lifetimes (`J215-2`,
  * `J215-C1`–`J215-C3`), derived membership (`J215-1`), key fencing across forced teardown
  * (`J215-C5`), cumulative startup timeout (`J215-C7`), gated invocation start (`J215-C8`),
  * single-authority `Clock.Deadline` checks (`J215-6`), atomic shutdown settlement (`J215-4`),
  * phase-indexed coalescing recipients (`J216-A3`–`J216-A5`), settlement-coupled progressive gate
  * revocation (`J216-A6`), immediate admission-seal retry cancellation & panic provenance
  * (`J216-A8`–`J216-A10`), and owned per-`Ready` heartbeat supervision (`J216-A11`, `J216-A12`).
  */
final private[actors] class ManagedPoolImpl[Q, A](
    val sizing: PoolSizing,
    val dispatch: DispatchPolicy[Q],
    val limits: QueueLimits,
    val spec: WorkerSpec,
    measure: Option[PoolMetrics => Unit],
    observe: Option[WorkerEvent => Unit < Sync],
    hooks: ManagedPoolHooks,
    clock: ActorClock,
    coalesce: Option[(Q, Q) => Boolean]
)(
    driver: SlotId => ManagedSession[Q, A] < (Async & Abort[Throwable])
)(using AllowUnsafe)
    extends ManagedPool[Q, A]:

  private enum TeardownMode derives CanEqual:
    case Graceful
    case ForcedKill(unexpectedExitReason: Option[String] = None)

  final private case class TeardownRequest(
      mode: TeardownMode,
      probeFence: Option[SharedSignal[Unit]] = None
  )

  private enum FailureProvenance:
    case TypedFailure(cause: Throwable)
    case WorkerPanic(cause: Throwable)

    def throwable: Throwable = this match
      case TypedFailure(cause) => cause
      case WorkerPanic(cause) => cause

    def toPoolResult[B]: Result[ManagedPoolError, B] = this match
      case TypedFailure(cause) => Result.fail(ManagedPoolError.Failed(cause))
      case WorkerPanic(cause) => Result.panic(cause)

  private enum NaturalExitOutcome:
    case NotNatural
    case HandledAsBusy
    case HandledAsIdle(probeFence: Option[SharedSignal[Unit]])
    case AlreadyTearingDown(committed: Option[TeardownRequest])

  private enum StartupRace:
    case Finished
    case TimedOut
    case Stopped(request: TeardownRequest)

  private enum LiveExit:
    case Natural
    case Requested(request: TeardownRequest)

  private enum InvokeRace derives CanEqual:
    case AbortedBeforeStart
    case Resulted(result: Result[Throwable, A])
    case CallTimedOut

  private enum ProbeRace derives CanEqual:
    case Finished(result: Result[Throwable, Unit])
    case TimedOut
    case Cancelled

  private enum RecipientSettlement derives CanEqual:
    case Active
    case Settled

  private enum WaiterLifecycle derives CanEqual:
    case Waiting
    case Promoted
    case Settled

  private enum RecipientLocation:
    case Blocked(waiter: WaiterEntry)
    case Attached(workId: WorkId)

  private enum LiveSlotActivity:
    case Cold
    case Warming
    case Ready(credit: ReadyCredit)
    case Reserved(reservationId: ReservationId)
    case Running(workId: WorkId, startedAt: WorkerTime)
    case Draining(fencedRequest: Q)

  private enum LiveLane:
    def supervisor: WorkerSupervisor
    case Outside(supervisor: WorkerSupervisor)
    case Member(supervisor: WorkerSupervisor, idleSince: WorkerTime, activity: LiveSlotActivity)

  final private class RecipientEntry(
      val id: RecipientId,
      val deadline: Option[Clock.Deadline],
      val answer: SharedSignal[Result[ManagedPoolError, A]],
      val onBeforeComplete: Option[() => Unit]
  ):
    var settlement: RecipientSettlement = RecipientSettlement.Active
    var alarm: Option[ScheduledAlarm] = None

  final private class WaiterEntry(
      val recipient: RecipientEntry,
      val request: Q,
      val priority: CallPriority,
      val cutoff: Option[Clock.Deadline]
  ):
    var state: WaiterLifecycle = WaiterLifecycle.Waiting

  final private class WorkEntry(
      val id: WorkId,
      val request: Q,
      val priority: CallPriority,
      initialPhase: CoalescedWorkPhase[RecipientEntry]
  ):
    var phase: CoalescedWorkPhase[RecipientEntry] = initialPhase

  /** Slot-scoped heartbeat ownership state (`J216-A11`, `J216-C1`, `J216-C2`). Every timer, probe
    * fiber, and cleanup fence lives solely inside its owning state; `Cancelling(done)` and
    * `AwaitingFenceToArm(order, done)` retain the active fence until the inner probe fiber's own
    * finalizers complete.
    */
  private enum SlotHeartbeatState:
    case Inactive
    case Armed(order: CreditOrder, var timer: Option[ScheduledAlarm])
    case AwaitingFenceToArm(order: CreditOrder, probeDone: SharedSignal[Unit])
    case Probing(
        order: CreditOrder,
        probeDone: SharedSignal[Unit],
        cancelSignal: SharedSignal[Unit]
    )
    case Cancelling(probeDone: SharedSignal[Unit])

  final private class ActiveInvocation(
      val callId: CallId,
      val work: WorkEntry,
      val startGate: SharedSignal[Boolean],
      val probeFence: Option[SharedSignal[Unit]],
      val detachedDeadline: Option[Clock.Deadline],
      var task: Option[Fiber[InvokeRace, Any]],
      var detachedWatcher: Option[ScheduledAlarm] = None
  ):
    def cancelDetachedWatcher()(using AllowUnsafe): Unit =
      detachedWatcher.foreach(_.cancel())
      detachedWatcher = None

  private enum SlotSessionState:
    case Empty(generation: SessionGeneration, consumed: CreditOrder)
    case PendingLaunch(
        generation: SessionGeneration,
        consumed: CreditOrder,
        stopTrigger: SharedSignal[TeardownRequest],
        exitComplete: SharedSignal[Unit]
    )
    case Spawning(
        generation: SessionGeneration,
        consumed: CreditOrder,
        stopTrigger: SharedSignal[TeardownRequest],
        exitComplete: SharedSignal[Unit],
        var task: Option[Fiber[Unit, Any]]
    )
    case Live(
        generation: SessionGeneration,
        consumed: CreditOrder,
        session: ManagedSession[Q, A],
        stopTrigger: SharedSignal[TeardownRequest],
        exitComplete: SharedSignal[Unit],
        active: Option[ActiveInvocation],
        var heartbeat: SlotHeartbeatState
    )
    case ExitedWhileBusy(
        generation: SessionGeneration,
        consumed: CreditOrder,
        active: ActiveInvocation
    )

    /** The idle session ended by itself, and the cleanup of its cancelled probe is still open. The
      * slot stays owned until `probeFence` completes, so shutdown waits and no replacement starts.
      */
    case ExitedWhileProbing(
        generation: SessionGeneration,
        consumed: CreditOrder,
        probeFence: SharedSignal[Unit]
    )
    case TearingDown(
        generation: SessionGeneration,
        consumed: CreditOrder,
        exitComplete: SharedSignal[Unit],
        committed: TeardownRequest
    )
    case Closed

    def currentGeneration: SessionGeneration = this match
      case Empty(g, _) => g
      case PendingLaunch(g, _, _, _) => g
      case Spawning(g, _, _, _, _) => g
      case Live(g, _, _, _, _, _, _) => g
      case ExitedWhileBusy(g, _, _) => g
      case ExitedWhileProbing(g, _, _) => g
      case TearingDown(g, _, _, _) => g
      case Closed => SessionGeneration.initial

    def lastConsumed: CreditOrder = this match
      case Empty(_, c) => c
      case PendingLaunch(_, c, _, _) => c
      case Spawning(_, c, _, _, _) => c
      case Live(_, c, _, _, _, _, _) => c
      case ExitedWhileBusy(_, c, _) => c
      case ExitedWhileProbing(_, c, _) => c
      case TearingDown(_, c, _, _) => c
      case Closed => CreditOrder.initial
  end SlotSessionState

  final private class SlotRuntime(val id: SlotId):
    var sessionState: SlotSessionState =
      SlotSessionState.Empty(SessionGeneration.initial, CreditOrder.initial)
    var nextCallId: CallId = CallId.first

    def isLive: Boolean = sessionState match
      case _: SlotSessionState.Live => true
      case _ => false

    def hasSessionOrSpawn: Boolean = sessionState match
      case _: SlotSessionState.PendingLaunch | _: SlotSessionState.Spawning |
          _: SlotSessionState.Live | _: SlotSessionState.ExitedWhileBusy |
          _: SlotSessionState.ExitedWhileProbing | _: SlotSessionState.TearingDown =>
        true
      case _ => false

    def hasReapableOwner: Boolean = sessionState match
      case _: SlotSessionState.Spawning | _: SlotSessionState.Live |
          _: SlotSessionState.ExitedWhileBusy | _: SlotSessionState.ExitedWhileProbing |
          _: SlotSessionState.TearingDown =>
        true
      case _ => false
  end SlotRuntime

  private enum LivePoolPhase:
    case Open(
        var revision: MembershipRevision,
        var resize: ResizePhase,
        var lanes: Vector[LiveLane],
        var work: Map[WorkId, WorkEntry],
        var recipients: Map[RecipientId, RecipientLocation],
        var reservations: Map[ReservationId, Reservation],
        var interactive: Queue[WorkId],
        var batch: Queue[WorkId],
        var blocked: Queue[WaiterEntry],
        var nextWorkId: WorkId,
        var nextRecipientId: RecipientId,
        var nextCreditOrder: CreditOrder,
        var nextReservationId: ReservationId,
        var timerGen: TimerGeneration,
        var wakeTimer: Option[ScheduledAlarm]
    )
    case Stopping(
        var pendingReap: Set[SlotId],
        done: SharedSignal[Unit]
    )
    case Stopped
  end LivePoolPhase

  /** Fires atomically inside `sealShutdownStep` (even when session exit is gated) so retrying
    * callers exit backoff immediately with `Stopping` (`J216-A8`).
    */
  private val admissionSealed: SharedSignal[Unit] = new SharedSignal[Unit]

  private[actors] def sealSignal: SharedSignal[Unit] = admissionSealed
  private[actors] def poolClock: ActorClock = clock
  private[actors] def beforeRetryCompareHook: () => Unit < Async = hooks.beforeRetryCompare
  private[actors] def beforeRetryScheduleHook: () => Unit < Async = hooks.beforeRetrySchedule

  private[actors] def recordQueuedDeadlineExpired: Unit < Sync =
    commitAndDispatch {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Queued))
      ((), out.toVector)
    }

  private val slotRuntimes: Vector[SlotRuntime] =
    Vector.tabulate(sizing.maximum.value)(i =>
      new SlotRuntime(SlotId.of(i).getOrElse(SlotId.first))
    )

  private var phase: LivePoolPhase =
    val now = clock.nowWorkerTime
    val minCount = sizing.minimum.value
    val maxCount = sizing.maximum.value
    val initialLanes = Vector.tabulate(maxCount) { i =>
      val sup = WorkerSupervisor.init(spec)
      if i < minCount then LiveLane.Member(sup, now, LiveSlotActivity.Cold)
      else LiveLane.Outside(sup)
    }
    LivePoolPhase.Open(
      revision = MembershipRevision.initial,
      resize = ResizePhase.Steady(None),
      lanes = initialLanes,
      work = Map.empty,
      recipients = Map.empty,
      reservations = Map.empty,
      interactive = Queue.empty,
      batch = Queue.empty,
      blocked = Queue.empty,
      nextWorkId = WorkId.first,
      nextRecipientId = RecipientId.first,
      nextCreditOrder = CreditOrder.initial,
      nextReservationId = ReservationId.first,
      timerGen = TimerGeneration.initial,
      wakeTimer = None
    )
  end phase

  private def atomic[B](op: AllowUnsafe ?=> B): B < Sync =
    Sync.Unsafe.defer(synchronized(op))

  /** Execute `CompleteRecipient` synchronously outside the pool monitor (uninterruptibly, before
    * completing `answer`) and hand all asynchronous controller effects to a standalone fiber in the
    * same `Sync.Unsafe.defer` step so caller interruption can never abandon committed obligations
    * (`J216-A6`, `J216-C7`).
    */
  private def dispatchEffectsUnsafe(
      effects: Vector[SideEffect]
  )(using AllowUnsafe): Option[Fiber[Unit, Any]] =
    if effects.isEmpty then None
    else
      val asyncEffects = Vector.newBuilder[SideEffect]
      effects.foreach {
        case SideEffect.CompleteRecipient(onBeforeComplete, answer, result) =>
          try onBeforeComplete()
          catch case NonFatal(_) => ()
          answer.completeDiscard(result)
        case other =>
          asyncEffects += other
      }
      val remaining = asyncEffects.result()
      if remaining.isEmpty then None
      else
        // Propagate the pool's `Clock` and `ActorTestClock` into the standalone controller fiber
        // so virtual-time `Async.sleep` and `Clock.deadline` inside driver/initialize/invoke work
        // identically under `ActorTestClock.run` (`J215-C7`, `J216-C5`).
        Some(
          Fiber.Unsafe
            .init(
              Clock.let(clock.underlying)(
                ActorTestClock.current.let(clock.control)(runEffects(remaining))
              )
            )
            .safe
        )

  private def commitAndDispatch[B](op: AllowUnsafe ?=> (B, Vector[SideEffect])): B < Sync =
    Sync.Unsafe.defer {
      val (result, effects) = synchronized(op)
      val _ = dispatchEffectsUnsafe(effects)
      result
    }

  private def commitAndDispatchAndAwaitEffects[B](
      op: AllowUnsafe ?=> (B, Vector[SideEffect])
  ): B < Async =
    Sync.Unsafe
      .defer {
        val (result, effects) = synchronized(op)
        val effFiber = dispatchEffectsUnsafe(effects)
        (result, effFiber)
      }
      .map { case (result, effFiber) =>
        effFiber.fold[B < Async](result)(_.getResult.andThen(result))
      }

  // --- Metrics & Observation (isolated from mandatory controller effects, J215-C12) ---

  private def pendingCountLocked(open: LivePoolPhase.Open): Int =
    open.work.values.iterator.map(_.phase.pendingCount).sum

  private def snapshotLocked(reason: PoolEvent): PoolMetrics =
    phase match
      case open: LivePoolPhase.Open =>
        val memberCount = open.lanes.count(_.isInstanceOf[LiveLane.Member])
        val liveCount = slotRuntimes.count(_.isLive)
        val readyCount = open.lanes.count {
          case LiveLane.Member(_, _, _: LiveSlotActivity.Ready) => true
          case _ => false
        }
        val pendingCount = pendingCountLocked(open)
        val waitingCount = open.blocked.length
        new PoolMetrics(
          slots = ActorCount.sizeOf(Vector.range(0, memberCount)),
          live = ActorCount.sizeOf(Vector.range(0, liveCount)),
          ready = ActorCount.sizeOf(Vector.range(0, readyCount)),
          pending = ActorCount.sizeOf(Vector.range(0, pendingCount)),
          waiting = ActorCount.sizeOf(Vector.range(0, waitingCount)),
          revision = open.revision,
          reason = reason
        )
      case _: LivePoolPhase.Stopping | LivePoolPhase.Stopped =>
        val liveCount = slotRuntimes.count(_.isLive)
        new PoolMetrics(
          slots = ActorCount.zero,
          live = ActorCount.sizeOf(Vector.range(0, liveCount)),
          ready = ActorCount.zero,
          pending = ActorCount.zero,
          waiting = ActorCount.zero,
          revision = MembershipRevision.initial,
          reason = reason
        )

  private def emitMeasure(snapshots: Vector[PoolMetrics]): Unit < Sync =
    measure match
      case None => ()
      case Some(fn) =>
        Kyo.foreachDiscard(snapshots) { snap =>
          Abort.run[Throwable](Sync.defer(fn(snap))).unit
        }

  private def emitEvents(events: Vector[WorkerEvent]): Unit < Sync =
    observe match
      case None => ()
      case Some(fn) =>
        Kyo.foreachDiscard(events) { ev =>
          Abort.run[Throwable](Sync.defer(fn(ev))).unit
        }

  def metrics: PoolMetrics < Sync = atomic(snapshotLocked(PoolEvent.Snapshot))

  // --- Derived Membership & Owner Routing ---

  private def derivedMembershipLocked(open: LivePoolPhase.Open): Membership =
    val members = open.lanes.zipWithIndex.collect { case (_: LiveLane.Member, idx) =>
      SlotId.of(idx).getOrElse(SlotId.first)
    }
    members.headOption match
      case Some(head) => Membership.fromNonEmpty(head, members.tail)
      case None => Membership.singleton(SlotId.first)

  private def ownerLocked(open: LivePoolPhase.Open, request: Q): Option[SlotId] =
    dispatch match
      case DispatchPolicy.FirstAvailable => None
      case DispatchPolicy.Keyed(hash, _) =>
        sizing match
          case PoolSizing.Fixed(size) => Some(SlotId.fromPoolSlot(size, hash(request)))
          case PoolSizing.Elastic(_) => Some(derivedMembershipLocked(open).select(hash(request)))

  private def isKeyFencedLocked(open: LivePoolPhase.Open, request: Q): Boolean =
    dispatch match
      case DispatchPolicy.Keyed(_, sameKey)
          if open.revision.value > MembershipRevision.initial.value =>
        open.lanes.exists {
          case LiveLane.Member(_, _, LiveSlotActivity.Reserved(resId)) =>
            open.reservations
              .get(resId)
              .flatMap(r => open.work.get(r.workId))
              .exists(w => sameKey(w.request, request))
          case LiveLane.Member(_, _, LiveSlotActivity.Running(workId, _)) =>
            open.work.get(workId).exists(w => sameKey(w.request, request))
          case LiveLane.Member(_, _, LiveSlotActivity.Draining(fencedReq)) =>
            sameKey(fencedReq, request)
          case _ => false
        }
      case _ => false

  private def enqueueTierLocked(
      open: LivePoolPhase.Open,
      id: WorkId,
      priority: CallPriority
  ): Unit =
    priority match
      case CallPriority.Interactive => open.interactive = open.interactive.enqueue(id)
      case CallPriority.Batch => open.batch = open.batch.enqueue(id)

  private def removeTierLocked(open: LivePoolPhase.Open, id: WorkId): Unit =
    open.interactive = open.interactive.filterNot(_ == id)
    open.batch = open.batch.filterNot(_ == id)

  private def touchIdleLocked(open: LivePoolPhase.Open, slot: SlotId, now: WorkerTime): Unit =
    open.lanes(slot.value) match
      case m: LiveLane.Member =>
        open.lanes = open.lanes.updated(slot.value, m.copy(idleSince = now))
      case _ => ()

  private def expiredDeadline(d: Option[Clock.Deadline])(using AllowUnsafe): Boolean =
    d.exists(_.unsafe.timeLeft() == Duration.Zero)

  private def remainingFor(
      cutoff: Option[Clock.Deadline],
      deadline: Option[Clock.Deadline],
      stillWaiting: Boolean
  )(using AllowUnsafe): Duration =
    val reqLeft = deadline.fold(Duration.Infinity)(_.unsafe.timeLeft())
    if stillWaiting then cutoff.fold(reqLeft)(c => reqLeft.min(c.unsafe.timeLeft()))
    else reqLeft

  private def safeCoalesce(pred: (Q, Q) => Boolean, existing: Q, incoming: Q): Boolean =
    try pred(existing, incoming)
    catch case NonFatal(_) => false

  // --- Controller Side-Effect Actions Produced Under Lock & Executed Outside Lock ---

  private enum SideEffect:
    case SpawnSlot(slot: SlotId, generation: SessionGeneration)
    case AcceptReservation(reservation: Reservation, work: WorkEntry)
    case RequestTeardown(slot: SlotId, generation: SessionGeneration, mode: TeardownMode)
    case ScheduleWake(gen: TimerGeneration, target: WorkerTime)
    case ScheduleHeartbeat(
        slot: SlotId,
        generation: SessionGeneration,
        order: CreditOrder,
        hb: HeartbeatSpec,
        probeFn: () => Unit < (Async & Abort[Throwable]),
        waitFence: Option[SharedSignal[Unit]]
    )
    case Measure(snapshot: PoolMetrics)
    case Observe(event: WorkerEvent)
    case StartWaiterWatcher(waiter: WaiterEntry)
    case StartRecipientWatcher(recipient: RecipientEntry)
    case WatchDetached(
        work: WorkEntry,
        slot: SlotId,
        generation: SessionGeneration,
        active: ActiveInvocation,
        deadline: Clock.Deadline
    )
    case CompleteRecipient(
        onBeforeComplete: () => Unit,
        answer: SharedSignal[Result[ManagedPoolError, A]],
        result: Result[ManagedPoolError, A]
    )
  end SideEffect

  private def recordMeasureLocked(
      out: scala.collection.mutable.ArrayBuffer[SideEffect],
      reason: PoolEvent
  ): Unit =
    if measure.isDefined then out += SideEffect.Measure(snapshotLocked(reason))

  // --- Authoritative Recipient Settlement (J216-A3, J216-A6) ---

  private def settleRecipientLocked(
      openOpt: Option[LivePoolPhase.Open],
      rec: RecipientEntry,
      result: Result[ManagedPoolError, A],
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Boolean =
    rec.settlement match
      case RecipientSettlement.Settled => false
      case RecipientSettlement.Active =>
        rec.settlement = RecipientSettlement.Settled
        rec.alarm.foreach(_.cancel())
        rec.alarm = None
        openOpt.foreach(o => o.recipients = o.recipients - rec.id)
        rec.onBeforeComplete match
          case Some(hook) =>
            // Close progressive gate strictly outside pool monitor BEFORE completing `answer` (`J216-A6`).
            out += SideEffect.CompleteRecipient(hook, rec.answer, result)
          case None =>
            rec.answer.completeDiscard(result)
        true

  private def settleAllRecipientsLocked(
      openOpt: Option[LivePoolPhase.Open],
      entry: WorkEntry,
      result: Result[ManagedPoolError, A],
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Boolean =
    val recs = entry.phase match
      case CoalescedWorkPhase.Queued(_, _, pending) => pending.toVector
      case CoalescedWorkPhase.Reserved(_, _, _, pending) => pending.toVector
      case CoalescedWorkPhase.Running(_, _, dispatched, _) => dispatched.toVector
      case CoalescedWorkPhase.DetachedRunning(_, _) | CoalescedWorkPhase.Settled => Vector.empty
    entry.phase = CoalescedWorkPhase.Settled
    var settledAny = false
    recs.foreach { r =>
      if settleRecipientLocked(openOpt, r, result, out) then settledAny = true
    }
    settledAny
  end settleAllRecipientsLocked

  // --- Ready Credit, Heartbeat Ownership, and Atomic Teardown Claim (J216-A11, J216-C1, J216-C2, J216-C3) ---

  private def clearCancellingFenceLocked(
      slotId: SlotId,
      gen: SessionGeneration,
      probeDone: SharedSignal[Unit]
  ): Unit =
    slotRuntimes(slotId.value).sessionState match
      case live: SlotSessionState.Live if live.generation == gen =>
        live.heartbeat match
          case SlotHeartbeatState.Cancelling(done) if done eq probeDone =>
            live.heartbeat = SlotHeartbeatState.Inactive
          case _ => ()
      case _ => ()

  private def revokeHeartbeatLocked(
      slotRt: SlotRuntime,
      expectedGen: Option[SessionGeneration] = None
  )(using AllowUnsafe): Option[SharedSignal[Unit]] =
    slotRt.sessionState match
      case live: SlotSessionState.Live if expectedGen.forall(_ == live.generation) =>
        live.heartbeat match
          case SlotHeartbeatState.Inactive => None
          case SlotHeartbeatState.Armed(_, timerOpt) =>
            timerOpt.foreach(_.cancel())
            live.heartbeat = SlotHeartbeatState.Inactive
            None
          case SlotHeartbeatState.AwaitingFenceToArm(_, done) =>
            if done.isCompleted then
              live.heartbeat = SlotHeartbeatState.Inactive
              None
            else
              live.heartbeat = SlotHeartbeatState.Cancelling(done)
              Some(done)
          case SlotHeartbeatState.Probing(_, done, cancelSig) =>
            // Signal cooperative cancellation so `onHeartbeatTick` runs `innerProbe.interruptAwait`
            // and closes its enclosing `Scope.run` before publishing `done` (`J216-C1`).
            cancelSig.completeDiscard(())
            if done.isCompleted then
              live.heartbeat = SlotHeartbeatState.Inactive
              None
            else
              live.heartbeat = SlotHeartbeatState.Cancelling(done)
              Some(done)
          case SlotHeartbeatState.Cancelling(done) =>
            if done.isCompleted then
              live.heartbeat = SlotHeartbeatState.Inactive
              None
            else Some(done)
      case _ => None

  /** Atomically claim teardown of `slotId` at `gen` under the pool monitor so competing shutdown,
    * natural exit, idle retirement, or heartbeat failure can never drop a forced kill, drop its
    * `UnexpectedExit` reason, or discard an active probe fence (`J216-C2`, `J216-C3`).
    */
  private def claimTeardownLocked(
      slotId: SlotId,
      gen: SessionGeneration,
      mode: TeardownMode,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    val slotRt = slotRuntimes(slotId.value)
    val probeFence = revokeHeartbeatLocked(slotRt, Some(gen))
    val req = TeardownRequest(mode, probeFence)
    slotRt.sessionState match
      case SlotSessionState.PendingLaunch(g, c, _, exitComplete) if g == gen =>
        slotRt.sessionState = SlotSessionState.Empty(g, c)
        exitComplete.completeDiscard(())
        onSlotTeardownFinishedLocked(slotId, gen, out)
      case SlotSessionState.Spawning(g, c, stopTrigger, exitComplete, taskOpt) if g == gen =>
        stopTrigger.completeDiscard(req)
        taskOpt.foreach { t =>
          val _ = t.unsafe.interrupt()
        }
        slotRt.sessionState = SlotSessionState.TearingDown(g, c, exitComplete, req)
      case SlotSessionState.Live(g, c, _, stopTrigger, exitComplete, activeOpt, _) if g == gen =>
        mode match
          case _: TeardownMode.ForcedKill =>
            activeOpt.foreach { a =>
              a.cancelDetachedWatcher()
              a.startGate.completeDiscard(false)
              a.task.foreach { f =>
                val _ = f.unsafe.interrupt()
              }
            }
          case TeardownMode.Graceful => ()
        stopTrigger.completeDiscard(req)
        slotRt.sessionState = SlotSessionState.TearingDown(g, c, exitComplete, req)
      case _ => ()
    end match
  end claimTeardownLocked

  private def armReadyLaneLocked(
      open: LivePoolPhase.Open,
      slotId: SlotId,
      gen: SessionGeneration,
      sup: WorkerSupervisor,
      idleSince: WorkerTime,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    val nextOrder = open.nextCreditOrder.next
    open.nextCreditOrder = nextOrder
    val credit = ReadyCredit(slotId, gen, nextOrder)
    open.lanes = open.lanes.updated(
      slotId.value,
      LiveLane.Member(sup, idleSince, LiveSlotActivity.Ready(credit))
    )
    val slotRt = slotRuntimes(slotId.value)
    slotRt.sessionState match
      case live: SlotSessionState.Live if live.generation == gen && live.active.isEmpty =>
        val existingFence = revokeHeartbeatLocked(slotRt, Some(gen))
        (spec.heartbeat, live.session.probe) match
          case (Some(hb), Some(probeFn)) =>
            existingFence match
              case Some(fence) =>
                live.heartbeat = SlotHeartbeatState.AwaitingFenceToArm(credit.order, fence)
                out += SideEffect.ScheduleHeartbeat(
                  slotId,
                  gen,
                  credit.order,
                  hb,
                  probeFn,
                  Some(fence)
                )
              case None =>
                live.heartbeat = SlotHeartbeatState.Armed(credit.order, None)
                out += SideEffect.ScheduleHeartbeat(slotId, gen, credit.order, hb, probeFn, None)
          case _ => ()
        end match
      case _ => ()
    end match
  end armReadyLaneLocked

  private def restoreReservedCreditLocked(
      open: LivePoolPhase.Open,
      resId: ReservationId,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    open.reservations.get(resId).foreach { res =>
      open.reservations = open.reservations - resId
      open.lanes(res.slot.value) match
        case m @ LiveLane.Member(sup, idleSince, LiveSlotActivity.Reserved(r)) if r == resId =>
          val slotRt = slotRuntimes(res.slot.value)
          slotRt.sessionState match
            case SlotSessionState.Live(gen, _, _, _, _, None, _)
                if sup.state.isInstanceOf[SupervisorState.Ready] =>
              armReadyLaneLocked(open, res.slot, gen, sup, idleSince, out)
            case _ =>
              open.lanes =
                open.lanes.updated(res.slot.value, m.copy(activity = LiveSlotActivity.Cold))
        case _ => ()
    }

  // --- Coalescing Attachment & Admission (R620, J216-A3, J216-A4, J216-A13) ---

  private def pruneCandidateExpiredLocked(
      open: LivePoolPhase.Open,
      entry: WorkEntry,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Boolean =
    val pending = entry.phase match
      case CoalescedWorkPhase.Queued(_, _, p) => p.toVector
      case CoalescedWorkPhase.Reserved(_, _, _, p) => p.toVector
      case _ => Vector.empty
    if pending.isEmpty then false
    else
      var prunedAny = false
      pending.foreach { rec =>
        if expiredDeadline(rec.deadline) then
          if settleRecipientLocked(
              Some(open),
              rec,
              Result.fail(ManagedPoolError.Expired(ExpiryPhase.Queued)),
              out
            )
          then
            recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Queued))
            prunedAny = true
            CoalescedWorkPhase.removeRecipient(
              entry.phase,
              _.id == rec.id,
              RemovalCause.Expired
            ) match
              case RecipientRemoveOutcome.StillQueued(nextPhase) =>
                entry.phase = nextPhase
              case RecipientRemoveOutcome.BecameEmpty(cancelledRes) =>
                entry.phase = CoalescedWorkPhase.Settled
                open.work = open.work - entry.id
                removeTierLocked(open, entry.id)
                cancelledRes.foreach(restoreReservedCreditLocked(open, _, out))
              case _ => ()
      }
      prunedAny
    end if
  end pruneCandidateExpiredLocked

  private def admitOrCoalesceLocked(
      open: LivePoolPhase.Open,
      request: Q,
      priority: CallPriority,
      recipient: RecipientEntry,
      now: WorkerTime,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    val incomingOwner = ownerLocked(open, request)

    val matchedEntry: Option[WorkEntry] = coalesce.flatMap { pred =>
      val tierQueue = priority match
        case CallPriority.Interactive => open.interactive
        case CallPriority.Batch => open.batch
      tierQueue.toVector.iterator
        .flatMap(open.work.get)
        .find { candidate =>
          val _ = pruneCandidateExpiredLocked(open, candidate, out)
          val eligiblePhase = candidate.phase match
            case CoalescedWorkPhase.Queued(logicalOwner, _, _) =>
              dispatch match
                case DispatchPolicy.FirstAvailable =>
                  incomingOwner.isEmpty && logicalOwner.isEmpty
                case DispatchPolicy.Keyed(_, sameKey) =>
                  sameKey(candidate.request, request) &&
                  ownerLocked(open, candidate.request) == incomingOwner
            case CoalescedWorkPhase.Reserved(resId, logicalOwner, _, _) =>
              dispatch match
                case DispatchPolicy.FirstAvailable =>
                  incomingOwner.isEmpty && logicalOwner.isEmpty
                case DispatchPolicy.Keyed(_, sameKey) =>
                  sameKey(candidate.request, request) &&
                  ownerLocked(open, candidate.request) == incomingOwner &&
                  open.reservations
                    .get(resId)
                    .exists(r => r.revision == open.revision && incomingOwner.contains(r.slot))
            case _ => false
          eligiblePhase && safeCoalesce(pred, candidate.request, request)
        }
    }

    matchedEntry match
      case Some(existing) =>
        CoalescedWorkPhase.attachPending(existing.phase, recipient).foreach { nextPhase =>
          existing.phase = nextPhase
          open.recipients =
            open.recipients.updated(recipient.id, RecipientLocation.Attached(existing.id))
          incomingOwner.foreach(touchIdleLocked(open, _, now))
          recordMeasureLocked(out, PoolEvent.Submitted)
          if recipient.deadline.isDefined then out += SideEffect.StartRecipientWatcher(recipient)
        }
      case None =>
        val wid = open.nextWorkId
        open.nextWorkId = wid.next
        val entry = new WorkEntry(
          id = wid,
          request = request,
          priority = priority,
          initialPhase =
            CoalescedWorkPhase.Queued(incomingOwner, now, NonEmptyRecipients.one(recipient))
        )
        open.work = open.work.updated(wid, entry)
        open.recipients = open.recipients.updated(recipient.id, RecipientLocation.Attached(wid))
        enqueueTierLocked(open, wid, priority)
        incomingOwner.foreach(touchIdleLocked(open, _, now))
        recordMeasureLocked(out, PoolEvent.Submitted)
        if recipient.deadline.isDefined then out += SideEffect.StartRecipientWatcher(recipient)
    end match
  end admitOrCoalesceLocked

  // --- Promotion & Admission ---

  private def promoteWaitersLocked(
      open: LivePoolPhase.Open,
      now: WorkerTime,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Boolean =
    var promotedAny = false
    while pendingCountLocked(open) < limits.pending && open.blocked.nonEmpty do
      val (head, rest) = open.blocked.dequeue
      open.blocked = rest
      if head.state == WaiterLifecycle.Waiting then
        val rec = head.recipient
        if expiredDeadline(head.cutoff) || expiredDeadline(rec.deadline) then
          head.state = WaiterLifecycle.Settled
          if settleRecipientLocked(
              Some(open),
              rec,
              Result.fail(ManagedPoolError.Expired(ExpiryPhase.Admission)),
              out
            )
          then recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Admission))
        else
          head.state = WaiterLifecycle.Promoted
          rec.alarm.foreach(_.cancel())
          rec.alarm = None
          admitOrCoalesceLocked(open, head.request, head.priority, rec, now, out)
          promotedAny = true
        end if
      end if
    end while
    promotedAny
  end promoteWaitersLocked

  // --- Public Call Entry Points (100% source-compatible + additive callWithRetry) ---

  def call(
      request: Q,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError]) =
    callWithSettlementHook(request, priority, admission, deadline, onBeforeComplete = None)

  override def callWithRetry(
      request: Q,
      retry: WorkerRetryPolicy,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError]) =
    RetryRunner.run(
      retry = retry,
      deadline = deadline,
      clock = clock,
      admissionSealed = Some(admissionSealed),
      onDeadlineExpired = () => recordQueuedDeadlineExpired,
      beforeCompare = hooks.beforeRetryCompare,
      beforeSchedule = hooks.beforeRetrySchedule
    )(call(request, priority, admission, deadline))

  private[actors] def callWithSettlementHook(
      request: Q,
      priority: CallPriority,
      admission: AdmissionPolicy,
      deadline: Option[Clock.Deadline],
      onBeforeComplete: Option[() => Unit]
  ): A < (Async & Abort[ManagedPoolError]) =
    val cutoff: Option[Clock.Deadline] = admission match
      case AdmissionPolicy.WaitUntil(limit) => Some(limit)
      case _ => None
    val allowWait = admission != AdmissionPolicy.Reject
    Sync.defer(new SharedSignal[Result[ManagedPoolError, A]]).map { answer =>
      val acquireStep: Option[RecipientId] < Sync = commitAndDispatch {
        val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
        phase match
          case _: LivePoolPhase.Stopping | LivePoolPhase.Stopped =>
            onBeforeComplete match
              case Some(hook) =>
                out += SideEffect.CompleteRecipient(
                  hook,
                  answer,
                  Result.fail(ManagedPoolError.Stopping)
                )
              case None =>
                answer.completeDiscard(Result.fail(ManagedPoolError.Stopping))
            (None, out.toVector)
          case open: LivePoolPhase.Open =>
            if expiredDeadline(cutoff) || expiredDeadline(deadline) then
              val err = Result.fail[ManagedPoolError, A](
                ManagedPoolError.Expired(ExpiryPhase.Admission)
              )
              onBeforeComplete match
                case Some(hook) => out += SideEffect.CompleteRecipient(hook, answer, err)
                case None => answer.completeDiscard(err)
              recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Admission))
              (None, out.toVector)
            else if pendingCountLocked(open) < limits.pending then
              val now = clock.nowWorkerTime
              val rid = open.nextRecipientId
              open.nextRecipientId = rid.next
              val rec = new RecipientEntry(rid, deadline, answer, onBeforeComplete)
              admitOrCoalesceLocked(open, request, priority, rec, now, out)
              reconcileLocked(open, now, out)
              (Some(rid), out.toVector)
            else if !allowWait || open.blocked.length >= limits.waiters then
              val err = Result.fail[ManagedPoolError, A](ManagedPoolError.Overloaded)
              onBeforeComplete match
                case Some(hook) => out += SideEffect.CompleteRecipient(hook, answer, err)
                case None => answer.completeDiscard(err)
              recordMeasureLocked(out, PoolEvent.Rejected)
              (None, out.toVector)
            else
              val rid = open.nextRecipientId
              open.nextRecipientId = rid.next
              val rec = new RecipientEntry(rid, deadline, answer, onBeforeComplete)
              val waiter = new WaiterEntry(rec, request, priority, cutoff)
              open.blocked = open.blocked.enqueue(waiter)
              open.recipients = open.recipients.updated(rid, RecipientLocation.Blocked(waiter))
              if cutoff.isDefined || deadline.isDefined then
                out += SideEffect.StartWaiterWatcher(waiter)
              (Some(rid), out.toVector)
        end match
      }

      // Interruption-safe acquire/release handoff (`J215-C12`, `J216-A3`, `J216-C7`): admission
      // effects dispatch inside `acquireStep` and `cancelRecipient` is guaranteed to run on exit.
      Sync.acquireReleaseWith(acquireStep)(maybeId =>
        maybeId.fold[Unit < Sync](())(rid => cancelRecipient(rid))
      )(_ => answer.await.map(r => Abort.get(r)))
    }
  end callWithSettlementHook

  private def triggerOrphanAbortLocked(
      open: LivePoolPhase.Open,
      entry: WorkEntry,
      slotId: SlotId,
      now: WorkerTime,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    entry.phase = CoalescedWorkPhase.Settled
    val slotRt = slotRuntimes(slotId.value)
    val needsDrainFence = slotRt.sessionState match
      case SlotSessionState.Live(gen, _, _, _, _, _, _) =>
        claimTeardownLocked(slotId, gen, TeardownMode.ForcedKill(), out)
        true
      case SlotSessionState.ExitedWhileBusy(_, _, active) =>
        active.cancelDetachedWatcher()
        active.startGate.completeDiscard(false)
        active.task.foreach { f =>
          val _ = f.unsafe.interrupt()
        }
        false
      case _ => false
    open.work = open.work - entry.id
    val lane = open.lanes(slotId.value)
    val (nextSup, _) = lane.supervisor.step(
      SupervisorEvent.WorkerCrashedOrTimedOut(
        "request deadline exceeded during execution",
        timedOut = true,
        now = now
      )
    )
    val nextAct: LiveSlotActivity =
      if needsDrainFence then LiveSlotActivity.Draining(entry.request)
      else LiveSlotActivity.Cold
    updateLaneSupervisorLocked(open, slotId, nextSup, nextAct)
    reconcileLocked(open, now, out)
  end triggerOrphanAbortLocked

  private def cancelRecipient(recipientId: RecipientId): Unit < Sync =
    commitAndDispatch {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      phase match
        case open: LivePoolPhase.Open =>
          val now = clock.nowWorkerTime
          open.recipients.get(recipientId) match
            case Some(RecipientLocation.Blocked(waiter)) =>
              if waiter.state == WaiterLifecycle.Waiting then
                waiter.state = WaiterLifecycle.Settled
                open.blocked = open.blocked.filterNot(_.recipient.id == recipientId)
                val _ = settleRecipientLocked(
                  Some(open),
                  waiter.recipient,
                  Result.fail(ManagedPoolError.Cancelled),
                  out
                )
            case Some(RecipientLocation.Attached(workId)) =>
              open.work.get(workId).foreach { entry =>
                val targetRecOpt = entry.phase match
                  case CoalescedWorkPhase.Queued(_, _, p) => p.find(_.id == recipientId)
                  case CoalescedWorkPhase.Reserved(_, _, _, p) => p.find(_.id == recipientId)
                  case CoalescedWorkPhase.Running(_, _, d, _) => d.find(_.id == recipientId)
                  case CoalescedWorkPhase.DetachedRunning(_, _) | CoalescedWorkPhase.Settled => None
                targetRecOpt.foreach { rec =>
                  if settleRecipientLocked(
                      Some(open),
                      rec,
                      Result.fail(ManagedPoolError.Cancelled),
                      out
                    )
                  then
                    CoalescedWorkPhase.removeRecipient(
                      entry.phase,
                      _.id == recipientId,
                      RemovalCause.Cancelled
                    ) match
                      case RecipientRemoveOutcome.StillQueued(nextPhase) =>
                        entry.phase = nextPhase
                        val _ = promoteWaitersLocked(open, now, out)
                        reconcileLocked(open, now, out)
                      case RecipientRemoveOutcome.BecameEmpty(cancelledRes) =>
                        entry.phase = CoalescedWorkPhase.Settled
                        open.work = open.work - workId
                        removeTierLocked(open, workId)
                        cancelledRes.foreach(restoreReservedCreditLocked(open, _, out))
                        val _ = promoteWaitersLocked(open, now, out)
                        reconcileLocked(open, now, out)
                      case RecipientRemoveOutcome.RunningStillLive(nextPhase) =>
                        entry.phase = nextPhase
                      case RecipientRemoveOutcome.RunningBecameDetached(detached) =>
                        // Cancellation alone detaches without aborting the running worker (R617).
                        // Preserve the detached invocation's latest caller deadline so an orphaned
                        // worker still dies on time (`R617`).
                        entry.phase = detached
                        slotRuntimes(detached.slot.value).sessionState match
                          case SlotSessionState.Live(gen, _, _, _, _, Some(active), _)
                              if active.work eq entry =>
                            active.detachedDeadline.foreach { dl =>
                              if remainingFor(
                                  None,
                                  Some(dl),
                                  stillWaiting = false
                                ) == Duration.Zero
                              then triggerOrphanAbortLocked(open, entry, detached.slot, now, out)
                              else
                                out += SideEffect.WatchDetached(
                                  entry,
                                  detached.slot,
                                  gen,
                                  active,
                                  dl
                                )
                            }
                          case _ => ()
                        end match
                      case RecipientRemoveOutcome.RunningOrphanAbort(slotId) =>
                        // Earlier recipient expired, and now the last live recipient cancelled (`J216-A5`)!
                        triggerOrphanAbortLocked(open, entry, slotId, now, out)
                      case RecipientRemoveOutcome.Unchanged => ()
                }
              }
            case None => ()
          end match
        case _ => ()
      end match
      ((), out.toVector)
    }

  // --- Deadline Watchers (Single-Authority Clock.Deadline, J215-6, J216-A3, J216-A5) ---

  private def watchWaiter(waiter: WaiterEntry): Unit < Async =
    commitAndDispatch {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      val rec = waiter.recipient
      val continueWait =
        if waiter.state != WaiterLifecycle.Waiting || rec.settlement == RecipientSettlement.Settled
        then false
        else
          val left = remainingFor(waiter.cutoff, rec.deadline, stillWaiting = true)
          if left == Duration.Zero then
            phase match
              case open: LivePoolPhase.Open =>
                waiter.state = WaiterLifecycle.Settled
                open.blocked = open.blocked.filterNot(_.recipient.id == rec.id)
                if settleRecipientLocked(
                    Some(open),
                    rec,
                    Result.fail(ManagedPoolError.Expired(ExpiryPhase.Admission)),
                    out
                  )
                then recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Admission))
              case _ => ()
            false
          else true
          end if
      (continueWait, out.toVector)
    }.map { continueWait =>
      if continueWait then
        clock
          .sleepUntilDeadlines(waiter.cutoff, waiter.recipient.deadline)
          .andThen(watchWaiter(waiter))
      else ()
    }

  private def watchRecipient(rec: RecipientEntry): Unit < Async =
    commitAndDispatch {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      val continueWait =
        if rec.settlement == RecipientSettlement.Settled then false
        else
          val left = remainingFor(None, rec.deadline, stillWaiting = false)
          if left == Duration.Zero then
            expireRecipientLocked(rec, out)
            false
          else true
      (continueWait, out.toVector)
    }.map { continueWait =>
      if continueWait then
        clock.sleepUntilDeadlines(rec.deadline, None).andThen(watchRecipient(rec))
      else ()
    }

  private def watchDetached(
      work: WorkEntry,
      slotId: SlotId,
      gen: SessionGeneration,
      active: ActiveInvocation,
      deadline: Clock.Deadline
  ): Unit < Async =
    commitAndDispatch {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      val continueWait = (phase, work.phase, slotRuntimes(slotId.value).sessionState) match
        case (
              open: LivePoolPhase.Open,
              CoalescedWorkPhase.DetachedRunning(s, _),
              SlotSessionState.Live(g, _, _, _, _, Some(a), _)
            ) if s == slotId && g == gen && (a eq active) =>
          if remainingFor(None, Some(deadline), stillWaiting = false) == Duration.Zero then
            triggerOrphanAbortLocked(open, work, slotId, clock.nowWorkerTime, out)
            false
          else true
        case _ => false
      (continueWait, out.toVector)
    }.map { continueWait =>
      if continueWait then
        clock
          .sleepUntilDeadlines(Some(deadline), None)
          .andThen(watchDetached(work, slotId, gen, active, deadline))
      else ()
    }

  private def expireRecipientLocked(
      rec: RecipientEntry,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    phase match
      case open: LivePoolPhase.Open =>
        val now = clock.nowWorkerTime
        open.recipients.get(rec.id) match
          case Some(RecipientLocation.Attached(workId)) =>
            open.work.get(workId).foreach { entry =>
              entry.phase match
                case _: CoalescedWorkPhase.Queued[?] | _: CoalescedWorkPhase.Reserved[?] =>
                  if settleRecipientLocked(
                      Some(open),
                      rec,
                      Result.fail(ManagedPoolError.Expired(ExpiryPhase.Queued)),
                      out
                    )
                  then
                    recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Queued))
                    CoalescedWorkPhase.removeRecipient(
                      entry.phase,
                      _.id == rec.id,
                      RemovalCause.Expired
                    ) match
                      case RecipientRemoveOutcome.StillQueued(nextPhase) =>
                        entry.phase = nextPhase
                        val _ = promoteWaitersLocked(open, now, out)
                        reconcileLocked(open, now, out)
                      case RecipientRemoveOutcome.BecameEmpty(cancelledRes) =>
                        entry.phase = CoalescedWorkPhase.Settled
                        open.work = open.work - workId
                        removeTierLocked(open, workId)
                        cancelledRes.foreach(restoreReservedCreditLocked(open, _, out))
                        val _ = promoteWaitersLocked(open, now, out)
                        reconcileLocked(open, now, out)
                      case _ => ()
                    end match
                case _: CoalescedWorkPhase.Running[?] =>
                  if settleRecipientLocked(
                      Some(open),
                      rec,
                      Result.fail(ManagedPoolError.Expired(ExpiryPhase.Execution)),
                      out
                    )
                  then
                    recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Execution))
                    CoalescedWorkPhase.removeRecipient(
                      entry.phase,
                      _.id == rec.id,
                      RemovalCause.Expired
                    ) match
                      case RecipientRemoveOutcome.RunningStillLive(nextPhase) =>
                        // Surviving recipient(s) remain live — keep session healthy (`J216-A5`, `J216-A16`)!
                        entry.phase = nextPhase
                      case RecipientRemoveOutcome.RunningOrphanAbort(slotId) =>
                        // Last live recipient expired — force-kill orphaned session with key fence (`J216-A5`)!
                        triggerOrphanAbortLocked(open, entry, slotId, now, out)
                      case _ => ()
                case CoalescedWorkPhase.DetachedRunning(_, _) | CoalescedWorkPhase.Settled => ()
            }
          case _ => ()
        end match
      case _ => ()
  end expireRecipientLocked

  // --- Core Reconcile Loop (Fixpoint Over Promotions, Exhaustion, Reservations, Elastic Resize) ---

  private def updateLaneSupervisorLocked(
      open: LivePoolPhase.Open,
      slotId: SlotId,
      nextSup: WorkerSupervisor,
      activityIfMember: LiveSlotActivity
  ): Unit =
    open.lanes(slotId.value) match
      case LiveLane.Member(_, idleSince, _) =>
        open.lanes = open.lanes.updated(
          slotId.value,
          LiveLane.Member(nextSup, idleSince, activityIfMember)
        )
      case LiveLane.Outside(_) =>
        open.lanes = open.lanes.updated(slotId.value, LiveLane.Outside(nextSup))

  private def prepareSlotLocked(
      open: LivePoolPhase.Open,
      slotId: SlotId,
      now: WorkerTime,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  ): Boolean =
    val slotRt = slotRuntimes(slotId.value)
    val lane = open.lanes(slotId.value)
    if slotRt.hasSessionOrSpawn || lane.supervisor.state == SupervisorState.IdleRetiring then false
    else
      lane.supervisor.prepare(now) match
        case None => false
        case Some(startingSup) =>
          val nextGen = slotRt.sessionState.currentGeneration.next
          val consumed = slotRt.sessionState.lastConsumed
          val stopTrigger = new SharedSignal[TeardownRequest]
          val exitComplete = new SharedSignal[Unit]
          slotRt.sessionState =
            SlotSessionState.PendingLaunch(nextGen, consumed, stopTrigger, exitComplete)
          lane match
            case LiveLane.Member(_, idleSince, _) =>
              open.lanes = open.lanes.updated(
                slotId.value,
                LiveLane.Member(startingSup, idleSince, LiveSlotActivity.Warming)
              )
            case LiveLane.Outside(_) =>
              open.lanes = open.lanes.updated(slotId.value, LiveLane.Outside(startingSup))
          out += SideEffect.SpawnSlot(slotId, nextGen)
          true
    end if
  end prepareSlotLocked

  private def reconcileLocked(
      open: LivePoolPhase.Open,
      now: WorkerTime,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    var earliestWake = Option.empty[WorkerTime]
    def noteWakeAt(target: WorkerTime): Unit =
      if !now.isAtOrAfter(target) && earliestWake.forall(prev => !target.isAtOrAfter(prev)) then
        earliestWake = Some(target)

    def runPass(): Boolean =
      var didChange = false

      // 1. Prune expired queued recipients (exact boundary check, zero restart budget spent).
      val queuedIds = open.interactive.toVector ++ open.batch.toVector
      queuedIds.foreach { wid =>
        open.work.get(wid).foreach { entry =>
          entry.phase match
            case _: CoalescedWorkPhase.Queued[?] =>
              if pruneCandidateExpiredLocked(open, entry, out) then didChange = true
            case _ => ()
        }
      }
      if promoteWaitersLocked(open, now, out) then didChange = true

      // 2. Offer reservations to ready member slots in priority order (Interactive then Batch).
      val ordered = open.interactive.toVector ++ open.batch.toVector
      ordered.foreach { wid =>
        open.work.get(wid).foreach { entry =>
          entry.phase match
            case CoalescedWorkPhase.Queued(ownerOpt, submittedAt, pending) =>
              selectReadyLaneLocked(open, entry, ownerOpt).foreach { (slotId, credit) =>
                val resId = open.nextReservationId
                open.nextReservationId = resId.next
                val reservation = Reservation(resId, wid, slotId, credit, open.revision)
                open.reservations = open.reservations.updated(resId, reservation)
                entry.phase = CoalescedWorkPhase.Reserved(resId, ownerOpt, submittedAt, pending)
                open.lanes(slotId.value) match
                  case m: LiveLane.Member =>
                    open.lanes = open.lanes.updated(
                      slotId.value,
                      m.copy(activity = LiveSlotActivity.Reserved(resId))
                    )
                  case _ => ()
                out += SideEffect.AcceptReservation(reservation, entry)
              }
            case _ => ()
        }
      }

      // 3. Prepare cold/backoff-ready slots for unmatched queued work (or fail when Escalated).
      var unmatchedFirstAvail = 0
      val remainingQueued = open.interactive.toVector ++ open.batch.toVector
      remainingQueued.foreach { wid =>
        open.work.get(wid).foreach { entry =>
          entry.phase match
            case CoalescedWorkPhase.Queued(Some(ownerId), _, _) =>
              val lane = open.lanes(ownerId.value)
              val delayOpt = lane.supervisor.availableAt
              delayOpt match
                case Some(at) if !now.isAtOrAfter(at) =>
                  if lane.supervisor.state == SupervisorState.Escalated then
                    if settleAllRecipientsLocked(
                        Some(open),
                        entry,
                        Result.fail(ManagedPoolError.RestartBudgetExhausted),
                        out
                      )
                    then
                      open.work = open.work - wid
                      removeTierLocked(open, wid)
                      didChange = true
                      if promoteWaitersLocked(open, now, out) then didChange = true
                  else noteWakeAt(at)
                case _ =>
                  val _ = prepareSlotLocked(open, ownerId, now, out)
              end match
            case CoalescedWorkPhase.Queued(None, _, _) =>
              unmatchedFirstAvail += 1
            case _ => ()
        }
      }

      if unmatchedFirstAvail > 0 then
        val memberIds = derivedMembershipLocked(open).slots
        val alreadyWarming = memberIds.count { id =>
          open.lanes(id.value) match
            case LiveLane.Member(_, _, LiveSlotActivity.Warming) => true
            case _ => false
        }
        var needed = math.max(0, unmatchedFirstAvail - alreadyWarming)
        var escalatedCount = 0
        memberIds.foreach { id =>
          val lane = open.lanes(id.value)
          val slotRt = slotRuntimes(id.value)
          val available = !slotRt.hasSessionOrSpawn &&
            lane.supervisor.state != SupervisorState.IdleRetiring &&
            (lane match
              case LiveLane.Member(_, _, LiveSlotActivity.Cold) => true
              case _ => false)
          if available then
            lane.supervisor.availableAt match
              case Some(at) if !now.isAtOrAfter(at) =>
                if lane.supervisor.state == SupervisorState.Escalated then escalatedCount += 1
                else noteWakeAt(at)
              case _ =>
                if needed > 0 && prepareSlotLocked(open, id, now, out) then needed -= 1
          else if lane.supervisor.state == SupervisorState.Escalated &&
            lane.supervisor.availableAt.exists(at => !now.isAtOrAfter(at))
          then escalatedCount += 1
        }
        if escalatedCount == memberIds.length then
          val toFail = (open.interactive.toVector ++ open.batch.toVector).flatMap(open.work.get)
          toFail.foreach { entry =>
            entry.phase match
              case _: CoalescedWorkPhase.Queued[?] =>
                if settleAllRecipientsLocked(
                    Some(open),
                    entry,
                    Result.fail(ManagedPoolError.RestartBudgetExhausted),
                    out
                  )
                then
                  open.work = open.work - entry.id
                  removeTierLocked(open, entry.id)
                  didChange = true
              case _ => ()
          }
          if promoteWaitersLocked(open, now, out) then didChange = true
        end if
      end if

      // 4. Per-slot session idleTimeout checks (WorkerSpec.idleTimeout) — preserves logical-slot idleSince (J215-8)!
      open.lanes.zipWithIndex.foreach {
        case (LiveLane.Member(sup, logicalIdleSince, _: LiveSlotActivity.Ready), idx) =>
          sup.state match
            case SupervisorState.Ready(sessionIdleSince) =>
              val due = sessionIdleSince.plus(spec.idleTimeout)
              if now.isAtOrAfter(due) then
                val slotId = SlotId.of(idx).getOrElse(SlotId.first)
                val (retiringSup, _) = sup.step(SupervisorEvent.IdleExpired(now))
                open.lanes = open.lanes.updated(
                  idx,
                  LiveLane.Member(retiringSup, logicalIdleSince, LiveSlotActivity.Cold)
                )
                val slotRt = slotRuntimes(idx)
                slotRt.sessionState match
                  case SlotSessionState.Live(gen, _, _, _, _, None, _) =>
                    claimTeardownLocked(slotId, gen, TeardownMode.Graceful, out)
                  case _ => ()
              else noteWakeAt(due)
            case _ => ()
        case _ => ()
      }
      didChange
    end runPass

    while runPass() do ()

    // 5. Elastic pool supervision (R614, R616, R617); if growth published, run fixpoint dispatch again.
    sizing match
      case PoolSizing.Elastic(policy) =>
        if reconcileElasticLocked(open, policy, now, noteWakeAt, out) then while runPass() do ()
      case PoolSizing.Fixed(_) => ()

    // 6. Replace single controller wakeup timer (bounded timers, tagged by TimerGeneration).
    open.wakeTimer.foreach(_.cancel())
    open.wakeTimer = None
    earliestWake.foreach { target =>
      val nextGen = open.timerGen.next
      open.timerGen = nextGen
      out += SideEffect.ScheduleWake(nextGen, target)
    }
  end reconcileLocked

  private def selectReadyLaneLocked(
      open: LivePoolPhase.Open,
      entry: WorkEntry,
      ownerOpt: Option[SlotId]
  ): Option[(SlotId, ReadyCredit)] =
    (dispatch, ownerOpt) match
      case (DispatchPolicy.Keyed(_, _), Some(owner)) =>
        if isKeyFencedLocked(open, entry.request) then None
        else
          open.lanes(owner.value) match
            case LiveLane.Member(_, _, LiveSlotActivity.Ready(credit)) => Some((owner, credit))
            case _ => None
      case (DispatchPolicy.FirstAvailable, _) =>
        open.lanes.zipWithIndex
          .collect { case (LiveLane.Member(_, _, LiveSlotActivity.Ready(credit)), idx) =>
            (SlotId.of(idx).getOrElse(SlotId.first), credit)
          }
          .minByOption(_._2.order.value)
      case _ => None

  // --- Elastic Pressure, Growth, Publication, and Retirement ---

  private def pressureLocked(
      open: LivePoolPhase.Open,
      policy: ElasticPolicy,
      candidate: SlotId
  ): Option[WorkerTime] =
    dispatch match
      case DispatchPolicy.FirstAvailable =>
        val allBusy = open.lanes.forall {
          case LiveLane.Member(
                _,
                _,
                LiveSlotActivity.Running(_, _) | LiveSlotActivity.Reserved(_) |
                LiveSlotActivity.Draining(_)
              ) =>
            true
          case LiveLane.Member(_, _, _) => false
          case LiveLane.Outside(_) => true
        }
        if !allBusy then None
        else
          (open.interactive.toVector ++ open.batch.toVector).iterator
            .flatMap(open.work.get)
            .collectFirst {
              case w if w.phase.isInstanceOf[CoalescedWorkPhase.Queued[?]] =>
                w.phase.asInstanceOf[CoalescedWorkPhase.Queued[RecipientEntry]].submittedAt
            }
      case DispatchPolicy.Keyed(hash, sameKey) =>
        val coldFirst = scala.collection.mutable.HashMap.empty[Int, WorkEntry]
        (open.interactive.toVector ++ open.batch.toVector).iterator
          .flatMap(open.work.get)
          .flatMap { entry =>
            entry.phase match
              case CoalescedWorkPhase.Queued(Some(owner), submittedAt, _) =>
                val otherRequestOpt: Option[Q] = open.lanes(owner.value) match
                  case LiveLane.Member(_, _, LiveSlotActivity.Running(activeId, _)) =>
                    open.work.get(activeId).map(_.request)
                  case LiveLane.Member(_, _, LiveSlotActivity.Reserved(resId)) =>
                    open.reservations
                      .get(resId)
                      .flatMap(r => open.work.get(r.workId))
                      .map(_.request)
                  case LiveLane.Member(_, _, LiveSlotActivity.Draining(fencedReq)) =>
                    Some(fencedReq)
                  case LiveLane.Member(_, _, LiveSlotActivity.Warming) =>
                    coldFirst.get(owner.value) match
                      case Some(first) => Some(first.request)
                      case None =>
                        coldFirst.update(owner.value, entry)
                        None
                  case _ => None
                otherRequestOpt.flatMap { otherReq =>
                  if !sameKey(entry.request, otherReq) &&
                    policy.separates(candidate, owner, hash(entry.request), hash(otherReq))
                  then Some(submittedAt)
                  else None
                }
              case _ => None
          }
          .nextOption()

  private def publishMembershipChangeLocked(
      open: LivePoolPhase.Open,
      event: PoolEvent,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  ): Unit =
    open.revision = open.revision.next
    val movedCount = open.work.values.count { entry =>
      entry.phase match
        case CoalescedWorkPhase.Queued(oldOwner, submittedAt, pending) =>
          val newOwner = ownerLocked(open, entry.request)
          if newOwner != oldOwner then
            entry.phase = CoalescedWorkPhase.Queued(newOwner, submittedAt, pending)
            true
          else false
        case _ => false
    }
    if movedCount > 0 then recordMeasureLocked(out, PoolEvent.Handoff)
    recordMeasureLocked(out, event)
  end publishMembershipChangeLocked

  private def reconcileElasticLocked(
      open: LivePoolPhase.Open,
      policy: ElasticPolicy,
      now: WorkerTime,
      noteWakeAt: WorkerTime => Unit,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Boolean =
    val memberCount = open.lanes.count(_.isInstanceOf[LiveLane.Member])
    val activeSize = PoolSize.of(memberCount).getOrElse(policy.minimum)
    open.resize match
      case ResizePhase.Retiring(_, _, _) =>
        false
      case ResizePhase.Growing(candidate, JoinPhase.ReadyForPublish(gen), lastResizedAt) =>
        val slotRt = slotRuntimes(candidate.value)
        val lane = open.lanes(candidate.value)
        if slotRt.isLive && lane.supervisor.state.isInstanceOf[SupervisorState.Ready] then
          if pressureLocked(open, policy, candidate).isDefined then
            armReadyLaneLocked(open, candidate, gen, lane.supervisor, now, out)
            open.resize = ResizePhase.Steady(Some(now))
            publishMembershipChangeLocked(open, PoolEvent.Grew(candidate), out)
            true
          else
            val retiringSup = lane.supervisor.beginRetire.getOrElse(lane.supervisor)
            open.lanes = open.lanes.updated(candidate.value, LiveLane.Outside(retiringSup))
            open.resize =
              ResizePhase.Retiring(candidate, RetirePhase.DrainingSession, lastResizedAt)
            claimTeardownLocked(candidate, gen, TeardownMode.Graceful, out)
            false
        else
          open.resize = ResizePhase.Steady(Some(now))
          false
        end if
      case ResizePhase.Growing(candidate, JoinPhase.Preparing, _) =>
        val slotRt = slotRuntimes(candidate.value)
        val lane = open.lanes(candidate.value)
        if !slotRt.hasSessionOrSpawn then
          lane.supervisor.availableAt match
            case Some(at) if !now.isAtOrAfter(at) =>
              open.resize = ResizePhase.Steady(Some(now))
            case _ =>
              if !prepareSlotLocked(open, candidate, now, out) then
                open.resize = ResizePhase.Steady(Some(now))
        false
      case ResizePhase.Steady(lastResizedAt) =>
        val startedGrowth =
          if memberCount >= policy.maximum.value then false
          else
            open.lanes.indices.exists { idx =>
              open.lanes(idx) match
                case LiveLane.Outside(sup) =>
                  val candidate = SlotId.of(idx).getOrElse(SlotId.first)
                  pressureLocked(open, policy, candidate) match
                    case None => false
                    case Some(waitingSince) =>
                      sup.availableAt match
                        case Some(at) if !now.isAtOrAfter(at) =>
                          noteWakeAt(at)
                          false
                        case _ =>
                          if policy.canGrow(activeSize, now, waitingSince, lastResizedAt) then
                            open.resize =
                              ResizePhase.Growing(candidate, JoinPhase.Preparing, lastResizedAt)
                            val _ = prepareSlotLocked(open, candidate, now, out)
                            true
                          else
                            val due =
                              policy.nextChange(waitingSince, lastResizedAt, ResizeDirection.Grow)
                            noteWakeAt(due)
                            false
                  end match
                case _ => false
            }

        if !startedGrowth && memberCount > policy.minimum.value then
          var longestOpt = Option.empty[(SlotId, WorkerTime, LiveLane.Member)]
          open.lanes.zipWithIndex.foreach {
            case (m @ LiveLane.Member(sup, idleSince, activity), idx) =>
              val slotId = SlotId.of(idx).getOrElse(SlotId.first)
              val busyOrStarting = activity match
                case LiveSlotActivity.Warming | _: LiveSlotActivity.Reserved |
                    _: LiveSlotActivity.Running | _: LiveSlotActivity.Draining =>
                  true
                case _ => sup.state == SupervisorState.IdleRetiring
              if !busyOrStarting then
                val hasQueuedForSlot = open.work.values.exists { w =>
                  w.phase match
                    case CoalescedWorkPhase.Queued(None, _, _) => true
                    case CoalescedWorkPhase.Queued(Some(owner), _, _) => owner == slotId
                    case _ => false
                }
                if hasQueuedForSlot then touchIdleLocked(open, slotId, now)
                else if longestOpt.forall((_, earlier, _) => !idleSince.isAtOrAfter(earlier)) then
                  longestOpt = Some((slotId, idleSince, m))
            case _ => ()
          }
          longestOpt.foreach { (slotId, idleSince, memberLane) =>
            if policy.canRetire(activeSize, now, idleSince, lastResizedAt) then
              val slotRt = slotRuntimes(slotId.value)
              slotRt.sessionState match
                case SlotSessionState.Live(gen, _, _, _, _, None, _) =>
                  val retiringSup =
                    memberLane.supervisor.beginRetire.getOrElse(memberLane.supervisor)
                  open.lanes = open.lanes.updated(slotId.value, LiveLane.Outside(retiringSup))
                  open.resize = ResizePhase.Retiring(slotId, RetirePhase.DrainingSession, Some(now))
                  publishMembershipChangeLocked(open, PoolEvent.Removed(slotId), out)
                  claimTeardownLocked(slotId, gen, TeardownMode.Graceful, out)
                case _ =>
                  open.lanes =
                    open.lanes.updated(slotId.value, LiveLane.Outside(memberLane.supervisor))
                  open.resize = ResizePhase.Steady(Some(now))
                  publishMembershipChangeLocked(open, PoolEvent.Removed(slotId), out)
            else
              val due = policy.nextChange(idleSince, lastResizedAt, ResizeDirection.Retire)
              noteWakeAt(due)
          }
        end if
        false
    end match
  end reconcileElasticLocked

  // --- Side-Effect Executor ---

  private def runEffects(effects: Vector[SideEffect]): Unit < Sync =
    if effects.isEmpty then ()
    else
      Kyo.foreachDiscard(effects) {
        case SideEffect.SpawnSlot(slotId, gen) =>
          launchSlotSession(slotId, gen)
        case SideEffect.AcceptReservation(res, work) =>
          Fiber.initUnscoped(executeReservation(res, work)).unit
        case SideEffect.RequestTeardown(slotId, gen, mode) =>
          triggerSlotTeardown(slotId, gen, mode)
        case SideEffect.ScheduleWake(gen, target) =>
          clock
            .scheduleAt(target)(onWakeTimer(gen))
            .map { f =>
              atomic {
                phase match
                  case open: LivePoolPhase.Open if open.timerGen == gen =>
                    open.wakeTimer = Some(f)
                  case _ =>
                    f.cancel()
              }
            }
        case SideEffect.ScheduleHeartbeat(slotId, gen, order, hb, probeFn, waitFence) =>
          def armTimer: Unit < Sync =
            clock
              .schedule(hb.interval.toKyoDuration)(
                onHeartbeatTick(slotId, gen, order, hb, probeFn)
              )
              .map { f =>
                atomic {
                  slotRuntimes(slotId.value).sessionState match
                    case live: SlotSessionState.Live
                        if live.generation == gen && live.active.isEmpty =>
                      live.heartbeat match
                        case armed @ SlotHeartbeatState.Armed(curOrder, _) if curOrder == order =>
                          armed.timer = Some(f)
                        case SlotHeartbeatState.AwaitingFenceToArm(curOrder, _)
                            if curOrder == order =>
                          live.heartbeat = SlotHeartbeatState.Armed(order, Some(f))
                        case _ => f.cancel()
                    case _ => f.cancel()
                }
              }

          waitFence match
            case None => armTimer
            case Some(fence) =>
              Fiber.initUnscoped(fence.await.andThen(armTimer)).unit
        case SideEffect.Measure(snap) => emitMeasure(Vector(snap))
        case SideEffect.Observe(ev) => emitEvents(Vector(ev))
        case SideEffect.StartWaiterWatcher(waiter) =>
          clock
            .scheduleDeadlines(waiter.cutoff, waiter.recipient.deadline)(watchWaiter(waiter))
            .map { f =>
              atomic {
                if waiter.state == WaiterLifecycle.Waiting &&
                  waiter.recipient.settlement == RecipientSettlement.Active
                then waiter.recipient.alarm = Some(f)
                else f.cancel()
              }
            }
        case SideEffect.StartRecipientWatcher(rec) =>
          clock
            .scheduleDeadlines(rec.deadline, None)(watchRecipient(rec))
            .map { f =>
              atomic {
                if rec.settlement == RecipientSettlement.Active then rec.alarm = Some(f)
                else f.cancel()
              }
            }
        case SideEffect.WatchDetached(work, slotId, gen, active, deadline) =>
          clock
            .scheduleDeadlines(Some(deadline), None)(
              watchDetached(work, slotId, gen, active, deadline)
            )
            .map { f =>
              atomic {
                val stillDetached =
                  (phase, work.phase, slotRuntimes(slotId.value).sessionState) match
                    case (
                          _: LivePoolPhase.Open,
                          CoalescedWorkPhase.DetachedRunning(s, _),
                          SlotSessionState.Live(g, _, _, _, _, Some(a), _)
                        ) if s == slotId && g == gen && (a eq active) =>
                      true
                    case _ => false
                if stillDetached then active.detachedWatcher = Some(f)
                else f.cancel()
              }
            }
        case SideEffect.CompleteRecipient(onBeforeComplete, answer, result) =>
          Sync.Unsafe.defer {
            try onBeforeComplete()
            catch case NonFatal(_) => ()
            answer.completeDiscard(result)
          }
      }

  private def onWakeTimer(gen: TimerGeneration): Unit < Sync =
    atomic {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      phase match
        case open: LivePoolPhase.Open if open.timerGen == gen =>
          open.wakeTimer = None
          reconcileLocked(open, clock.nowWorkerTime, out)
        case _ => ()
      out.toVector
    }.map(runEffects)

  // --- Owned Per-Ready Heartbeat Probe Execution (R623, J216-A11, J216-A12) ---

  private def onHeartbeatTick(
      slotId: SlotId,
      gen: SessionGeneration,
      order: CreditOrder,
      hb: HeartbeatSpec,
      probeFn: () => Unit < (Async & Abort[Throwable])
  ): Unit < Async =
    val enterStep: Option[(SharedSignal[Unit], SharedSignal[Unit])] < Sync = atomic {
      val slotRt = slotRuntimes(slotId.value)
      (phase, slotRt.sessionState) match
        case (
              open: LivePoolPhase.Open,
              live: SlotSessionState.Live
            ) if live.generation == gen && live.active.isEmpty =>
          (open.lanes(slotId.value), live.heartbeat) match
            case (
                  LiveLane.Member(_, _, LiveSlotActivity.Ready(credit)),
                  SlotHeartbeatState.Armed(curOrder, _)
                ) if credit.order == order && curOrder == order =>
              val probeDone = new SharedSignal[Unit]
              val cancelSignal = new SharedSignal[Unit]
              live.heartbeat = SlotHeartbeatState.Probing(order, probeDone, cancelSignal)
              Some((probeDone, cancelSignal))
            case _ => None
        case _ => None
      end match
    }

    enterStep.map {
      case None => ()
      case Some((probeDone, cancelSignal)) =>
        def finishProbeFence(): Unit < Sync =
          Sync.Unsafe.defer {
            probeDone.completeDiscard(())
            synchronized(clearCancellingFenceLocked(slotId, gen, probeDone))
          }

        // Run `beforeProbeInvoke`, then run `probeFn()` inside an enclosing `Scope.run` via
        // `Fiber.init`. Any nested `Scope.run` inside `probeFn()` attaches as a child `Finalizer`,
        // so `Scope.run` awaits both `innerProbe.interruptAwait` and all async probe finalizers
        // BEFORE `finishProbeFence()` publishes `probeDone` (`J216-C1`).
        val runProbe: ProbeRace < Async =
          hooks.beforeProbeInvoke(slotId).andThen {
            Sync.ensure(finishProbeFence()) {
              Scope.run {
                val shouldStart: Boolean < Sync = atomic {
                  slotRuntimes(slotId.value).sessionState match
                    case live: SlotSessionState.Live
                        if live.generation == gen && live.active.isEmpty =>
                      live.heartbeat match
                        case probing: SlotHeartbeatState.Probing
                            if (probing.probeDone eq probeDone) && !cancelSignal.isCompleted =>
                          true
                        case _ => false
                    case _ => false
                }
                shouldStart.map {
                  case false => ProbeRace.Cancelled
                  case true =>
                    Fiber
                      .init(
                        Clock.let(clock.underlying)(
                          ActorTestClock.current.let(clock.control)(
                            Abort.run[Throwable](probeFn())
                          )
                        )
                      )
                      .map { innerProbe =>
                        val probeTimedOut = new SharedSignal[Unit]
                        clock
                          .schedule(hb.interval.toKyoDuration)(
                            Sync.Unsafe.defer(probeTimedOut.completeDiscard(()))
                          )
                          .map { timeoutTimer =>
                            Sync
                              .ensure(Sync.Unsafe.defer(timeoutTimer.cancel())) {
                                Async.raceFirst(
                                  innerProbe.uninterruptible.map(_.getResult).map {
                                    case Result.Success(innerRes) => ProbeRace.Finished(innerRes)
                                    case Result.Panic(cause) =>
                                      ProbeRace.Finished(Result.Panic(cause))
                                    case Result.Failure(err) =>
                                      ProbeRace.Finished(Result.Failure(err))
                                  },
                                  probeTimedOut.await.andThen(ProbeRace.TimedOut),
                                  cancelSignal.await.andThen(ProbeRace.Cancelled)
                                )
                              }
                              .map {
                                case ProbeRace.TimedOut =>
                                  innerProbe.interruptAwait.andThen(ProbeRace.TimedOut)
                                case ProbeRace.Cancelled =>
                                  innerProbe.interruptAwait.andThen(ProbeRace.Cancelled)
                                case finished: ProbeRace.Finished =>
                                  finished
                              }
                          }
                      }
                }
              }
            }
          }

        runProbe.map { raceOutcome =>
          raceOutcome match
            case ProbeRace.Cancelled => ()
            case _ =>
              hooks.beforeProbeCommit(slotId).andThen {
                commitAndDispatch {
                  val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
                  val now = clock.nowWorkerTime
                  val slotRt = slotRuntimes(slotId.value)
                  (phase, slotRt.sessionState) match
                    case (
                          open: LivePoolPhase.Open,
                          live: SlotSessionState.Live
                        ) if live.generation == gen && live.active.isEmpty =>
                      (open.lanes(slotId.value), live.heartbeat) match
                        case (
                              m @ LiveLane.Member(sup, _, LiveSlotActivity.Ready(credit)),
                              SlotHeartbeatState.Probing(curOrder, curDone, _)
                            )
                            if credit.order == order && curOrder == order && (curDone eq probeDone) =>
                          val supEv: SupervisorEvent = raceOutcome match
                            case ProbeRace.Finished(Result.Success(())) =>
                              SupervisorEvent.HeartbeatOk
                            case ProbeRace.Finished(err) =>
                              val reason = err.failureOrPanic.toOption
                                .flatMap(t =>
                                  Option(t.getMessage).orElse(Some(t.getClass.getSimpleName))
                                )
                                .getOrElse("heartbeat probe failed")
                              SupervisorEvent.HeartbeatMissed(reason, now)
                            case ProbeRace.TimedOut =>
                              SupervisorEvent.HeartbeatMissed(
                                s"heartbeat probe timed out after ${hb.interval}",
                                now
                              )
                            case ProbeRace.Cancelled =>
                              SupervisorEvent.HeartbeatOk // unreachable due to outer match

                          val (nextSup, actions) = sup.step(supEv)
                          val killReasonOpt = actions.collectFirst {
                            case SupervisorAction.RecordUnexpectedExit(reason) => reason
                          }
                          val outcome =
                            if actions.contains(SupervisorAction.KillWorker) then
                              ProbeOutcome.LimitReached
                            else ProbeOutcome.HealthyOrUnderLimit
                          val (_, hbTrans) = HeartbeatLifecycleState.onProbeFinished(
                            HeartbeatLifecycleState.Probing(order),
                            credit.order,
                            outcome
                          )
                          hbTrans match
                            case HeartbeatTransition.TriggerKill =>
                              live.heartbeat = SlotHeartbeatState.Inactive
                              updateLaneSupervisorLocked(
                                open,
                                slotId,
                                nextSup,
                                LiveSlotActivity.Cold
                              )
                              // Atomically claim forced teardown + reason under monitor so
                              // competing shutdown or natural exit cannot lose kill or
                              // `UnexpectedExit` (`J216-A12`, `J216-C3`).
                              claimTeardownLocked(
                                slotId,
                                gen,
                                TeardownMode.ForcedKill(killReasonOpt),
                                out
                              )
                              reconcileLocked(open, now, out)
                            case HeartbeatTransition.ReturnScheduled =>
                              open.lanes = open.lanes.updated(
                                slotId.value,
                                m.copy(supervisor = nextSup)
                              )
                              live.heartbeat = SlotHeartbeatState.Armed(order, None)
                              out += SideEffect.ScheduleHeartbeat(
                                slotId,
                                gen,
                                order,
                                hb,
                                probeFn,
                                None
                              )
                            case _ => ()
                          end match
                        case _ => ()
                      end match
                    case _ => ()
                  end match
                  ((), out.toVector)
                }
              }
        }
    }
  end onHeartbeatTick

  // --- Single-Owner Slot Session Lifecycle (J215-2, J215-C1, J215-C2, J215-C3, J215-C7, J216-A9, J216-A12, J216-C1..C3, J216-C9) ---

  private def teardownGraceful(
      session: ManagedSession[Q, A],
      sessionExited: SharedSignal[Unit]
  ): Unit < Async =
    val graceExpired = new SharedSignal[Unit]
    clock
      .schedule(spec.stopGrace.toKyoDuration)(Sync.Unsafe.defer(graceExpired.completeDiscard(())))
      .map { timer =>
        Sync.ensure(Sync.Unsafe.defer(timer.cancel())) {
          Abort
            .run[Throwable](Sync.defer(session.close()))
            .unit
            .andThen(
              Async.raceFirst(
                sessionExited.await.map(_ => true),
                graceExpired.await.andThen(false)
              )
            )
            .map { exitedInTime =>
              if exitedInTime then ()
              else
                Abort
                  .run[Throwable](Sync.defer(session.kill()))
                  .unit
                  .andThen(sessionExited.await)
            }
        }
      }
  end teardownGraceful

  private def triggerSlotTeardown(
      slotId: SlotId,
      gen: SessionGeneration,
      mode: TeardownMode
  ): Unit < Sync =
    commitAndDispatch {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      claimTeardownLocked(slotId, gen, mode, out)
      ((), out.toVector)
    }

  private def launchSlotSession(slotId: SlotId, gen: SessionGeneration): Unit < Sync =
    val slotRt = slotRuntimes(slotId.value)
    val claimed: Option[(SharedSignal[TeardownRequest], SharedSignal[Unit])] = synchronized {
      slotRt.sessionState match
        case SlotSessionState.PendingLaunch(g, c, st, ex) if g == gen =>
          slotRt.sessionState = SlotSessionState.Spawning(g, c, st, ex, None)
          Some((st, ex))
        case _ => None
    }
    claimed match
      case None => ()
      case Some((stopTrigger, exitComplete)) =>
        val ownerProgram: Unit < Async =
          val startupTimedOut = new SharedSignal[Unit]
          for
            startupTimer <- clock.schedule(spec.callTimeout.toKyoDuration)(
              Sync.Unsafe.defer(startupTimedOut.completeDiscard(()))
            )
            _ <-
              var acquiredSession = Option.empty[ManagedSession[Q, A]]
              var startupFailure = Option.empty[FailureProvenance]
              var teardownReq: TeardownRequest = TeardownRequest(TeardownMode.Graceful, None)
              var naturalExit: NaturalExitOutcome = NaturalExitOutcome.NotNatural

              def registerChildTask(child: Fiber[Unit, Any]): Unit < Sync =
                atomic {
                  slotRt.sessionState match
                    case s @ SlotSessionState.Spawning(g, _, _, _, _) if g == gen =>
                      s.task = Some(child)
                    case _ =>
                      val _ = child.unsafe.interrupt()
                }

              def clearChildTask(): Unit < Sync =
                atomic {
                  slotRt.sessionState match
                    case s @ SlotSessionState.Spawning(g, _, _, _, _) if g == gen =>
                      s.task = None
                    case _ => ()
                }

              def runStepBounded(step: Unit < Async): StartupRace < Async =
                val stepDone = new SharedSignal[Unit]
                Fiber
                  .initUnscoped(
                    Sync.ensure(Sync.Unsafe.defer(stepDone.completeDiscard(())))(step)
                  )
                  .map { child =>
                    registerChildTask(child)
                      .andThen(
                        Async.raceFirst(
                          stepDone.await.andThen(StartupRace.Finished),
                          startupTimedOut.await.andThen(StartupRace.TimedOut),
                          stopTrigger.await.map(StartupRace.Stopped(_))
                        )
                      )
                      .map { outcome =>
                        val cancelIfNeeded: Unit < Sync = outcome match
                          case StartupRace.Finished => ()
                          case StartupRace.TimedOut =>
                            Sync.Unsafe.defer { val _ = child.unsafe.interrupt() }
                          case StartupRace.Stopped(req) =>
                            Sync.Unsafe.defer {
                              teardownReq = req
                              val _ = child.unsafe.interrupt()
                            }
                        cancelIfNeeded
                          .andThen(child.getResult.unit)
                          .andThen(clearChildTask())
                          .andThen(outcome)
                      }
                  }
              end runStepBounded

              val acquireStep: StartupRace < Async =
                runStepBounded(
                  Abort.run[Throwable](driver(slotId)).map {
                    case Result.Success(session) =>
                      Sync.Unsafe.defer(synchronized { acquiredSession = Some(session) })
                    case Result.Failure(cause) =>
                      Sync.Unsafe.defer(synchronized {
                        startupFailure = Some(FailureProvenance.TypedFailure(cause))
                      })
                    case Result.Panic(cause: Interrupted) =>
                      // Ignore only controller-originated interruption (`J216-C9`).
                      Sync.Unsafe.defer {
                        if !stopTrigger.isCompleted && !startupTimedOut.isCompleted then
                          synchronized {
                            startupFailure = Some(FailureProvenance.WorkerPanic(cause))
                          }
                      }
                    case Result.Panic(cause) =>
                      Sync.Unsafe.defer(synchronized {
                        startupFailure = Some(FailureProvenance.WorkerPanic(cause))
                      })
                  }
                )

              val bodyLifecycle: Unit < Async =
                acquireStep.map { acquireOutcome =>
                  val maybeSession = synchronized(acquiredSession)
                  maybeSession match
                    case None =>
                      Sync.Unsafe.defer {
                        startupTimer.cancel()
                        acquireOutcome match
                          case StartupRace.TimedOut =>
                            if startupFailure.isEmpty then
                              startupFailure = Some(
                                FailureProvenance.TypedFailure(
                                  new RuntimeException(
                                    s"worker startup timed out after ${spec.callTimeout}"
                                  )
                                )
                              )
                          case _ => ()
                      }
                    case Some(session) =>
                      val sessionExited = new SharedSignal[Unit]
                      Fiber
                        .initUnscoped(
                          Abort
                            .run[Throwable](Sync.defer(session.waitExit()))
                            .unit
                            .andThen(Sync.Unsafe.defer(sessionExited.completeDiscard(())))
                        )
                        .andThen {
                          val afterAcquire: Unit < Async = acquireOutcome match
                            case StartupRace.TimedOut =>
                              Sync.Unsafe.defer {
                                startupTimer.cancel()
                                startupFailure = Some(
                                  FailureProvenance.TypedFailure(
                                    new RuntimeException(
                                      s"worker startup timed out after ${spec.callTimeout}"
                                    )
                                  )
                                )
                              }
                            case StartupRace.Stopped(req) =>
                              Sync.Unsafe.defer {
                                startupTimer.cancel()
                                teardownReq = req
                              }
                            case StartupRace.Finished =>
                              runStepBounded(
                                hooks
                                  .afterDriverAcquire(slotId)
                                  .andThen(Abort.run[Throwable](session.initialize()).map {
                                    case Result.Success(_) => ()
                                    case Result.Failure(cause) =>
                                      Sync.Unsafe.defer(synchronized {
                                        startupFailure = Some(FailureProvenance.TypedFailure(cause))
                                      })
                                    case Result.Panic(cause: Interrupted) =>
                                      Sync.Unsafe.defer {
                                        if !stopTrigger.isCompleted && !startupTimedOut.isCompleted
                                        then
                                          synchronized {
                                            startupFailure =
                                              Some(FailureProvenance.WorkerPanic(cause))
                                          }
                                      }
                                    case Result.Panic(cause) =>
                                      Sync.Unsafe.defer(synchronized {
                                        startupFailure = Some(FailureProvenance.WorkerPanic(cause))
                                      })
                                  })
                              ).map { initOutcome =>
                                Sync.Unsafe
                                  .defer(startupTimer.cancel())
                                  .andThen {
                                    initOutcome match
                                      case StartupRace.TimedOut =>
                                        Sync.Unsafe.defer {
                                          startupFailure = Some(
                                            FailureProvenance.TypedFailure(
                                              new RuntimeException(
                                                s"worker handshake timed out after ${spec.callTimeout}"
                                              )
                                            )
                                          )
                                        }
                                      case StartupRace.Stopped(req) =>
                                        Sync.Unsafe.defer { teardownReq = req }
                                      case StartupRace.Finished =>
                                        if synchronized(startupFailure.isDefined) then ()
                                        else
                                          runStepBounded(hooks.beforePublishLive(slotId)).map {
                                            case StartupRace.Stopped(req) =>
                                              Sync.Unsafe.defer { teardownReq = req }
                                            case _ =>
                                              commitAndDispatch {
                                                val out =
                                                  scala.collection.mutable.ArrayBuffer
                                                    .empty[SideEffect]
                                                val accepted = (phase, slotRt.sessionState) match
                                                  case (
                                                        open: LivePoolPhase.Open,
                                                        SlotSessionState.Spawning(g, c, st, ex, _)
                                                      ) if g == gen =>
                                                    slotRt.sessionState = SlotSessionState.Live(
                                                      g,
                                                      c,
                                                      session,
                                                      st,
                                                      ex,
                                                      None,
                                                      SlotHeartbeatState.Inactive
                                                    )
                                                    onSlotHandshakeOkLocked(open, slotId, gen, out)
                                                    true
                                                  case _ => false
                                                (accepted, out.toVector)
                                              }.map { accepted =>
                                                if !accepted then ()
                                                else
                                                  Async
                                                    .raceFirst(
                                                      sessionExited.await
                                                        .map(_ => LiveExit.Natural),
                                                      stopTrigger.await
                                                        .map(LiveExit.Requested(_))
                                                    )
                                                    .map {
                                                      case LiveExit.Natural =>
                                                        hooks
                                                          .beforeNaturalExitCommit(slotId)
                                                          .andThen(
                                                            onSlotNaturalExit(slotId, gen).map {
                                                              res =>
                                                                Sync.Unsafe.defer {
                                                                  naturalExit = res
                                                                }
                                                            }
                                                          )
                                                      case LiveExit.Requested(req) =>
                                                        Sync.Unsafe.defer { teardownReq = req }
                                                    }
                                              }
                                          }
                                  }
                              }

                          def executeStop(req: TeardownRequest): Unit < Async =
                            val waitFence: Unit < Async =
                              req.probeFence.fold[Unit < Async](())(_.await)
                            waitFence.andThen {
                              req.mode match
                                case TeardownMode.ForcedKill(unexpectedReasonOpt) =>
                                  // Invoke `session.kill()` FIRST, then emit `UnexpectedExit` (`J216-A12`, `J216-C3`).
                                  Abort
                                    .run[Throwable](Sync.defer(session.kill()))
                                    .unit
                                    .andThen {
                                      unexpectedReasonOpt.fold[Unit < Sync](())(r =>
                                        emitEvents(Vector(WorkerEvent.UnexpectedExit(slotId, r)))
                                      )
                                    }
                                    .andThen(sessionExited.await)
                                case TeardownMode.Graceful =>
                                  teardownGraceful(session, sessionExited)
                            }
                          end executeStop

                          afterAcquire.andThen {
                            val teardownStep: Unit < Async = naturalExit match
                              case NaturalExitOutcome.HandledAsBusy => ()
                              case NaturalExitOutcome.HandledAsIdle(probeFence) =>
                                // Wait for any cancelled probe's cleanup before releasing slot ownership (`J216-C2`).
                                probeFence.fold[Unit < Async](())(_.await)
                              case NaturalExitOutcome.AlreadyTearingDown(committedOpt) =>
                                // Preserve committed forced-kill + `UnexpectedExit` even when natural exit raced (`J216-C3`).
                                val runCommitted: Unit < Async = committedOpt match
                                  case Some(req @ TeardownRequest(_: TeardownMode.ForcedKill, _)) =>
                                    executeStop(req)
                                  case Some(TeardownRequest(_, Some(fence))) =>
                                    fence.await
                                  case _ => ()
                                Abort
                                  .run[Throwable](
                                    runCommitted.andThen(hooks.beforeTeardownComplete(slotId))
                                  )
                                  .unit
                              case NaturalExitOutcome.NotNatural =>
                                Abort
                                  .run[Throwable](
                                    executeStop(teardownReq)
                                      .andThen(hooks.beforeTeardownComplete(slotId))
                                  )
                                  .unit
                            teardownStep
                          }
                        }
                  end match
                }

              val finalizeSlot: Unit < Sync =
                commitAndDispatch {
                  val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
                  // Generation-scoped heartbeat revocation so an older generation's finalizer can
                  // NEVER cancel a replacement session's heartbeat (`J216-C2`)!
                  val _ = revokeHeartbeatLocked(slotRt, Some(gen))
                  naturalExit match
                    case NaturalExitOutcome.HandledAsBusy =>
                      ()
                    case NaturalExitOutcome.HandledAsIdle(_) =>
                      onProbeFenceClosedLocked(slotId, gen, out)
                      exitComplete.completeDiscard(())
                    case NaturalExitOutcome.NotNatural | NaturalExitOutcome.AlreadyTearingDown(_) =>
                      slotRt.sessionState match
                        case SlotSessionState.Spawning(g, c, _, _, _) if g == gen =>
                          slotRt.sessionState = SlotSessionState.Empty(g, c)
                        case SlotSessionState.Live(g, c, _, _, _, _, _) if g == gen =>
                          slotRt.sessionState = SlotSessionState.Empty(g, c)
                        case SlotSessionState.TearingDown(g, c, _, _) if g == gen =>
                          slotRt.sessionState = SlotSessionState.Empty(g, c)
                        case _ => ()
                      synchronized(startupFailure) match
                        case Some(prov) =>
                          onSlotHandshakeFailedLocked(slotId, gen, prov, out)
                        case None =>
                          onSlotTeardownFinishedLocked(slotId, gen, out)
                      exitComplete.completeDiscard(())
                  end match
                  ((), out.toVector)
                }

              bodyLifecycle.andThen(finalizeSlot)
          yield ()
          end for
        end ownerProgram

        Fiber.initUnscoped(ownerProgram).unit
    end match
  end launchSlotSession

  // --- Slot Transition Handlers (All Run Under Pool Monitor) ---

  private def onSlotHandshakeOkLocked(
      open: LivePoolPhase.Open,
      slotId: SlotId,
      gen: SessionGeneration,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    val slotRt = slotRuntimes(slotId.value)
    val isCurrentLive = slotRt.sessionState match
      case SlotSessionState.Live(g, _, _, _, _, None, _) if g == gen => true
      case _ => false
    if !isCurrentLive then ()
    else
      val now = clock.nowWorkerTime
      val lane = open.lanes(slotId.value)
      val (readySup, _) = lane.supervisor.step(SupervisorEvent.HandshakeOk(now))
      lane match
        case LiveLane.Member(_, _, _) =>
          armReadyLaneLocked(open, slotId, gen, readySup, now, out)
          reconcileLocked(open, now, out)
        case LiveLane.Outside(_) =>
          open.lanes = open.lanes.updated(slotId.value, LiveLane.Outside(readySup))
          open.resize match
            case ResizePhase.Growing(c, JoinPhase.Preparing, lastResizedAt) if c == slotId =>
              open.resize = ResizePhase.Growing(c, JoinPhase.ReadyForPublish(gen), lastResizedAt)
              reconcileLocked(open, now, out)
            case _ =>
              out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.Graceful)
    end if
  end onSlotHandshakeOkLocked

  private def onSlotHandshakeFailedLocked(
      slotId: SlotId,
      gen: SessionGeneration,
      provenance: FailureProvenance,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    if slotRuntimes(slotId.value).sessionState.currentGeneration != gen then ()
    else
      val now = clock.nowWorkerTime
      phase match
        case open: LivePoolPhase.Open =>
          val lane = open.lanes(slotId.value)
          val cause = provenance.throwable
          val reason = Option(cause.getMessage).getOrElse(cause.getClass.getSimpleName)
          val (failedSup, _) =
            lane.supervisor.step(SupervisorEvent.SpawnOrHandshakeFailed(reason, now))
          open.resize match
            case ResizePhase.Growing(c, _, _) if c == slotId =>
              open.lanes = open.lanes.updated(slotId.value, LiveLane.Outside(failedSup))
              open.resize = ResizePhase.Steady(Some(now))
              recordMeasureLocked(out, PoolEvent.StartupFailed(slotId))
              reconcileLocked(open, now, out)
            case _ =>
              updateLaneSupervisorLocked(open, slotId, failedSup, LiveSlotActivity.Cold)
              val result: Result[ManagedPoolError, A] =
                if failedSup.state == SupervisorState.Escalated then
                  provenance match
                    case FailureProvenance.WorkerPanic(c) => Result.panic(c)
                    case FailureProvenance.TypedFailure(_) =>
                      Result.fail(ManagedPoolError.RestartBudgetExhausted)
                else provenance.toPoolResult[A]
              failWaitingOnStartupLocked(open, slotId, failedSup, result, now, out)
              recordMeasureLocked(out, PoolEvent.StartupFailed(slotId))
              reconcileLocked(open, now, out)
          end match
        case stopping: LivePoolPhase.Stopping =>
          onReapCompletedLocked(stopping, slotId)
        case LivePoolPhase.Stopped => ()
      end match

  private def failWaitingOnStartupLocked(
      open: LivePoolPhase.Open,
      slotId: SlotId,
      failedSup: WorkerSupervisor,
      result: Result[ManagedPoolError, A],
      now: WorkerTime,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    dispatch match
      case DispatchPolicy.FirstAvailable =>
        // Charge ONLY the single live priority head on member startup failure (`R553`, `R613`,
        // `R622`, `J216-C9`) — works identically across Temporary/Transient/Permanent and
        // multi-slot pools so startup panics or failures are never silently replayed on another slot.
        val _ = failedSup
        val headOpt = (open.interactive.toVector ++ open.batch.toVector).iterator
          .flatMap(open.work.get)
          .find(_.phase.isInstanceOf[CoalescedWorkPhase.Queued[?]])
        headOpt.foreach { entry =>
          if settleAllRecipientsLocked(Some(open), entry, result, out) then
            open.work = open.work - entry.id
            removeTierLocked(open, entry.id)
            val _ = promoteWaitersLocked(open, now, out)
        }
      case _: DispatchPolicy.Keyed[?] =>
        val _ = failedSup
        val targets = (open.interactive.toVector ++ open.batch.toVector).flatMap(open.work.get)
        targets.foreach { entry =>
          entry.phase match
            case CoalescedWorkPhase.Queued(ownerOpt, _, _) if ownerOpt.contains(slotId) =>
              if settleAllRecipientsLocked(Some(open), entry, result, out) then
                open.work = open.work - entry.id
                removeTierLocked(open, entry.id)
            case _ => ()
        }
        val _ = promoteWaitersLocked(open, now, out)

  private def onSlotNaturalExit(slotId: SlotId, gen: SessionGeneration): NaturalExitOutcome < Sync =
    commitAndDispatch {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      val now = clock.nowWorkerTime
      val slotRt = slotRuntimes(slotId.value)
      val probeFence = revokeHeartbeatLocked(slotRt, Some(gen))
      val outcome: NaturalExitOutcome = slotRt.sessionState match
        case SlotSessionState.Live(g, c, _, _, _, Some(active), _) if g == gen =>
          slotRt.sessionState = SlotSessionState.ExitedWhileBusy(g, c, active)
          NaturalExitOutcome.HandledAsBusy
        case SlotSessionState.Live(g, c, _, _, _, None, _) if g == gen =>
          slotRt.sessionState = probeFence match
            case Some(fence) => SlotSessionState.ExitedWhileProbing(g, c, fence)
            case None => SlotSessionState.Empty(g, c)
          phase match
            case open: LivePoolPhase.Open =>
              val lane = open.lanes(slotId.value)
              lane match
                case LiveLane.Member(_, _, LiveSlotActivity.Reserved(resId)) =>
                  open.reservations.get(resId).foreach { res =>
                    open.reservations = open.reservations - resId
                    open.work.get(res.workId).foreach { w =>
                      w.phase match
                        case CoalescedWorkPhase.Reserved(rid, _, submittedAt, pending)
                            if rid == resId =>
                          w.phase = CoalescedWorkPhase.Queued(
                            ownerLocked(open, w.request),
                            submittedAt,
                            pending
                          )
                        case _ => ()
                    }
                  }
                case _ => ()
              end match
              val (nextSup, actions) = lane.supervisor.step(
                SupervisorEvent.WorkerExitedUnexpectedly("worker exited unexpectedly", now)
              )
              actions.foreach {
                case SupervisorAction.RecordUnexpectedExit(reason) =>
                  out += SideEffect.Observe(WorkerEvent.UnexpectedExit(slotId, reason))
                case _ => ()
              }
              updateLaneSupervisorLocked(open, slotId, nextSup, LiveSlotActivity.Cold)
              open.resize match
                case ResizePhase.Growing(cand, _, _) if cand == slotId =>
                  open.resize = ResizePhase.Steady(Some(now))
                case ResizePhase.Retiring(leaving, _, lastResizedAt) if leaving == slotId =>
                  open.resize = ResizePhase.Steady(lastResizedAt)
                case _ => ()
              reconcileLocked(open, now, out)
            case stopping: LivePoolPhase.Stopping =>
              // An open probe fence keeps the slot owned. `onProbeFenceClosedLocked` reaps it.
              if probeFence.isEmpty then onReapCompletedLocked(stopping, slotId)
            case LivePoolPhase.Stopped => ()
          end match
          NaturalExitOutcome.HandledAsIdle(probeFence)
        case SlotSessionState.TearingDown(g, _, _, committed) if g == gen =>
          NaturalExitOutcome.AlreadyTearingDown(Some(committed))
        case _ =>
          NaturalExitOutcome.AlreadyTearingDown(None)
      (outcome, out.toVector)
    }

  /** Release a slot that `ExitedWhileProbing` still owns. The supervisor already recorded the exit,
    * so this step only frees the slot and lets the pool start a replacement or finish its stop.
    */
  private def onProbeFenceClosedLocked(
      slotId: SlotId,
      gen: SessionGeneration,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    val slotRt = slotRuntimes(slotId.value)
    slotRt.sessionState match
      case SlotSessionState.ExitedWhileProbing(g, c, _) if g == gen =>
        slotRt.sessionState = SlotSessionState.Empty(g, c)
        phase match
          case open: LivePoolPhase.Open => reconcileLocked(open, clock.nowWorkerTime, out)
          case stopping: LivePoolPhase.Stopping => onReapCompletedLocked(stopping, slotId)
          case LivePoolPhase.Stopped => ()
      case _ => ()

  private def onSlotTeardownFinishedLocked(
      slotId: SlotId,
      gen: SessionGeneration,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    if slotRuntimes(slotId.value).sessionState.currentGeneration != gen then ()
    else
      val now = clock.nowWorkerTime
      phase match
        case open: LivePoolPhase.Open =>
          val lane = open.lanes(slotId.value)
          val (nextSup, _) = lane.supervisor.step(SupervisorEvent.ChildExitedOrKilled(now))
          lane match
            case LiveLane.Member(_, preservedIdle, _) =>
              open.lanes = open.lanes.updated(
                slotId.value,
                LiveLane.Member(nextSup, preservedIdle, LiveSlotActivity.Cold)
              )
            case LiveLane.Outside(_) =>
              open.lanes = open.lanes.updated(slotId.value, LiveLane.Outside(nextSup))
              open.resize match
                case ResizePhase.Retiring(leaving, _, lastResizedAt) if leaving == slotId =>
                  open.resize = ResizePhase.Steady(lastResizedAt)
                case ResizePhase.Growing(cand, _, _) if cand == slotId =>
                  open.resize = ResizePhase.Steady(Some(now))
                case _ => ()
          reconcileLocked(open, now, out)
        case stopping: LivePoolPhase.Stopping =>
          onReapCompletedLocked(stopping, slotId)
        case LivePoolPhase.Stopped => ()
      end match

  private def onReapCompletedLocked(stopping: LivePoolPhase.Stopping, slotId: SlotId)(using
      AllowUnsafe
  ): Unit =
    stopping.pendingReap = stopping.pendingReap - slotId
    if stopping.pendingReap.isEmpty then
      phase = LivePoolPhase.Stopped
      stopping.done.completeDiscard(())

  // --- Reservation Execution & Duplicate/Refusal Handling (J215-5, J215-C8, J216-A11) ---

  private enum ReserveDecision:
    case Ignore
    case Refused
    case ExpiredBeforeStart
    case Invoke(
        session: ManagedSession[Q, A],
        gen: SessionGeneration,
        callId: CallId,
        active: ActiveInvocation
    )

  private[actors] def deliverReservationForTest(
      reservation: Reservation,
      workId: WorkId
  ): Unit < Async =
    atomic {
      phase match
        case open: LivePoolPhase.Open => open.work.get(workId)
        case _ => None
    }.map {
      case None => ()
      case Some(work) => executeReservation(reservation, work)
    }

  private def executeReservation(res: Reservation, work: WorkEntry): Unit < Async =
    hooks
      .beforeReserveAccept(res.id)
      .andThen(
        commitAndDispatchAndAwaitEffects {
          val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
          val now = clock.nowWorkerTime
          val slotRt = slotRuntimes(res.slot.value)
          val decision: ReserveDecision = phase match
            case open: LivePoolPhase.Open =>
              if !open.reservations.contains(res.id) then ReserveDecision.Ignore
              else
                val freshValid = res.credit.isFreshFor(
                  res.slot,
                  slotRt.sessionState.currentGeneration,
                  slotRt.sessionState.lastConsumed
                )
                val revisionValid = dispatch match
                  case _: DispatchPolicy.Keyed[?] => res.revision == open.revision
                  case DispatchPolicy.FirstAvailable => true
                if res.credit.order.value > slotRt.sessionState.lastConsumed.value then
                  slotRt.sessionState match
                    case s: SlotSessionState.Live =>
                      slotRt.sessionState = s.copy(consumed = res.credit.order)
                    case s: SlotSessionState.Empty =>
                      slotRt.sessionState = s.copy(consumed = res.credit.order)
                    case s: SlotSessionState.PendingLaunch =>
                      slotRt.sessionState = s.copy(consumed = res.credit.order)
                    case s: SlotSessionState.Spawning =>
                      slotRt.sessionState = s.copy(consumed = res.credit.order)
                    case s: SlotSessionState.ExitedWhileBusy =>
                      slotRt.sessionState = s.copy(consumed = res.credit.order)
                    case s: SlotSessionState.ExitedWhileProbing =>
                      slotRt.sessionState = s.copy(consumed = res.credit.order)
                    case s: SlotSessionState.TearingDown =>
                      slotRt.sessionState = s.copy(consumed = res.credit.order)
                    case SlotSessionState.Closed => ()
                end if

                val lane = open.lanes(res.slot.value)
                (freshValid && revisionValid, slotRt.sessionState, lane) match
                  case (
                        true,
                        SlotSessionState.Live(gen, _, session, _, _, None, _),
                        LiveLane.Member(sup, idleSince, LiveSlotActivity.Reserved(rid))
                      ) if rid == res.id && sup.state.isInstanceOf[SupervisorState.Ready] =>
                    val (expiredRecs, nextPhase) = CoalescedWorkPhase.acceptDispatch(
                      work.phase,
                      res.slot,
                      now,
                      r =>
                        r.settlement == RecipientSettlement.Settled || expiredDeadline(r.deadline)
                    )
                    expiredRecs.foreach { r =>
                      if settleRecipientLocked(
                          Some(open),
                          r,
                          Result.fail(ManagedPoolError.Expired(ExpiryPhase.Queued)),
                          out
                        )
                      then recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Queued))
                    }
                    nextPhase match
                      case running @ CoalescedWorkPhase.Running(_, _, _, _) =>
                        // Revoke any active heartbeat BEFORE entering Busy and pass probeFence (`J216-A11`, `J216-C2`).
                        val probeFence = revokeHeartbeatLocked(slotRt, Some(gen))
                        val callId = slotRt.nextCallId
                        slotRt.nextCallId = callId.next
                        val (busySup, _) =
                          sup.step(SupervisorEvent.CallArrived(callId, work.priority, now))
                        val submittedAt = work.phase match
                          case CoalescedWorkPhase.Reserved(_, _, sub, _) => sub
                          case _ => now
                        open.reservations = open.reservations - res.id
                        removeTierLocked(open, work.id)
                        work.phase = running
                        val detachedDl: Option[Clock.Deadline] =
                          if running.dispatched.forall(_.deadline.isDefined) then
                            running.dispatched.toVector
                              .flatMap(_.deadline)
                              .maxByOption(_.unsafe.timeLeft().toNanos)
                          else None
                        val active = new ActiveInvocation(
                          callId,
                          work,
                          new SharedSignal[Boolean],
                          probeFence,
                          detachedDl,
                          None
                        )
                        slotRt.sessionState match
                          case curLive: SlotSessionState.Live =>
                            slotRt.sessionState = curLive.copy(active = Some(active))
                          case _ => ()
                        open.lanes = open.lanes.updated(
                          res.slot.value,
                          LiveLane.Member(busySup, now, LiveSlotActivity.Running(work.id, now))
                        )
                        val queueWait = submittedAt.remainingUntil(now)
                        if observe.isDefined then
                          out += SideEffect.Observe(WorkerEvent.Dispatched(res.slot, queueWait))
                        recordMeasureLocked(out, PoolEvent.Dispatched(res.slot))
                        val _ = promoteWaitersLocked(open, now, out)
                        reconcileLocked(open, now, out)
                        ReserveDecision.Invoke(session, gen, callId, active)
                      case _ =>
                        open.reservations = open.reservations - res.id
                        open.work = open.work - work.id
                        removeTierLocked(open, work.id)
                        work.phase = CoalescedWorkPhase.Settled
                        armReadyLaneLocked(open, res.slot, gen, sup, idleSince, out)
                        val _ = promoteWaitersLocked(open, now, out)
                        reconcileLocked(open, now, out)
                        ReserveDecision.ExpiredBeforeStart
                    end match
                  case _ =>
                    handleDefiniteRefusalLocked(open, res.id, now, out)
                    ReserveDecision.Refused
                end match
            case _ => ReserveDecision.Ignore
          (decision, out.toVector)
        }
      )
      .map {
        case ReserveDecision.Invoke(session, gen, callId, active) =>
          runInvocation(res.slot, gen, callId, session, active)
        case _ => ()
      }

  private def handleDefiniteRefusalLocked(
      open: LivePoolPhase.Open,
      reservationId: ReservationId,
      now: WorkerTime,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    open.reservations.get(reservationId).foreach { res =>
      open.reservations = open.reservations - reservationId
      open.work.get(res.workId).foreach { work =>
        work.phase match
          case CoalescedWorkPhase.Reserved(rid, _, submittedAt, pending) if rid == reservationId =>
            val refreshedOwner = ownerLocked(open, work.request)
            work.phase = CoalescedWorkPhase.Queued(refreshedOwner, submittedAt, pending)
          case _ => ()
      }
      open.lanes(res.slot.value) match
        case m @ LiveLane.Member(sup, idleSince, LiveSlotActivity.Reserved(rid))
            if rid == reservationId =>
          val slotRt = slotRuntimes(res.slot.value)
          slotRt.sessionState match
            case SlotSessionState.Live(gen, _, _, _, _, None, _)
                if sup.state.isInstanceOf[SupervisorState.Ready] =>
              armReadyLaneLocked(open, res.slot, gen, sup, idleSince, out)
            case _ =>
              open.lanes =
                open.lanes.updated(res.slot.value, m.copy(activity = LiveSlotActivity.Cold))
        case _ => ()
      reconcileLocked(open, now, out)
    }

  private def runInvocation(
      slotId: SlotId,
      gen: SessionGeneration,
      callId: CallId,
      session: ManagedSession[Q, A],
      active: ActiveInvocation
  ): Unit < Async =
    val work = active.work
    def probeClosed: Unit < Async = active.probeFence.fold[Unit < Async](())(_.await)
    val invokeEffect: InvokeRace < Async =
      active.startGate.await.map {
        case false => InvokeRace.AbortedBeforeStart
        case true =>
          // Wait for any cancelled in-flight heartbeat probe to finish before touching session adapter (`J216-A11`).
          probeClosed.andThen {
            val callTimedOut = new SharedSignal[Unit]
            clock
              .schedule(spec.callTimeout.toKyoDuration)(
                Sync.Unsafe.defer(callTimedOut.completeDiscard(()))
              )
              .map { timer =>
                Sync.ensure(Sync.Unsafe.defer(timer.cancel())) {
                  Async.raceFirst(
                    Abort
                      .run[Throwable](session.invoke(callId, work.request))
                      .map(InvokeRace.Resulted(_)),
                    callTimedOut.await.andThen(InvokeRace.CallTimedOut)
                  )
                }
              }
          }
      }

    hooks.beforeStartGate(slotId).andThen {
      Fiber.initUnscoped(invokeEffect).map { invokeFiber =>
        atomic {
          active.task = Some(invokeFiber)
          val stillAuthorized = phase.isInstanceOf[LivePoolPhase.Open] &&
            (work.phase match
              case CoalescedWorkPhase.Running(_, _, dispatched, _) =>
                dispatched.exists(r =>
                  r.settlement == RecipientSettlement.Active && !expiredDeadline(r.deadline)
                )
              case CoalescedWorkPhase.DetachedRunning(_, _) =>
                !expiredDeadline(active.detachedDeadline)
              case _ => false) &&
            (slotRuntimes(slotId.value).sessionState match
              case SlotSessionState.Live(g, _, _, _, _, Some(a), _) if g == gen && (a eq active) =>
                true
              case _ => false)
          active.startGate.completeDiscard(stillAuthorized)
        }.andThen(
          // An interrupted or refused call can end before the probe cleanup does. The commit below can
          // release the slot, so it also waits for that cleanup (`J216-C2`).
          invokeFiber.getResult.map(result => probeClosed.andThen(result))
        ).map { fiberResult =>
          commitAndDispatch {
            val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
            val now = clock.nowWorkerTime
            val slotRt = slotRuntimes(slotId.value)
            val (startedAt, dispatchedRecs, expiryState, isDetached, wasAlreadySettled) =
              work.phase match
                case CoalescedWorkPhase.Running(_, s, d, ex) => (s, d.toVector, ex, false, false)
                case CoalescedWorkPhase.DetachedRunning(_, s) =>
                  (s, Vector.empty[RecipientEntry], SharedExpiryState.Clean, true, false)
                case _ =>
                  (now, Vector.empty[RecipientEntry], SharedExpiryState.Clean, false, true)

            val exitedBeforeReply = slotRt.sessionState match
              case SlotSessionState.ExitedWhileBusy(g, _, a) if g == gen && (a eq active) => true
              case _ => false

            // Clear active invocation on slot runtime.
            active.cancelDetachedWatcher()
            slotRt.sessionState match
              case live @ SlotSessionState.Live(g, _, _, _, _, Some(a), _)
                  if g == gen && (a eq active) =>
                slotRt.sessionState = live.copy(active = None)
              case SlotSessionState.ExitedWhileBusy(g, c, a) if g == gen && (a eq active) =>
                slotRt.sessionState = SlotSessionState.Empty(g, c)
              case _ => ()

            phase match
              case open: LivePoolPhase.Open =>
                open.work = open.work - work.id
                work.phase = CoalescedWorkPhase.Settled
                val lane = open.lanes(slotId.value)

                def settlePerRecipient(
                    onLive: => Result[ManagedPoolError, A]
                ): SettlementSummary =
                  var liveCount = ActorCount.zero
                  var expiredCount = ActorCount.zero
                  dispatchedRecs.foreach { r =>
                    if r.settlement == RecipientSettlement.Active then
                      if expiredDeadline(r.deadline) then
                        if settleRecipientLocked(
                            Some(open),
                            r,
                            Result.fail(ManagedPoolError.Expired(ExpiryPhase.Execution)),
                            out
                          )
                        then
                          recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Execution))
                          expiredCount = expiredCount.increment
                      else if settleRecipientLocked(Some(open), r, onLive, out) then
                        liveCount = liveCount.increment
                  }
                  SettlementSummary(liveCount, expiredCount)
                end settlePerRecipient

                if wasAlreadySettled then
                  if exitedBeforeReply then
                    // Always reconcile when releasing `ExitedWhileBusy` ownership, even if orphan
                    // expiry already moved the lane to `Cold` (`J216-C6`).
                    lane match
                      case LiveLane.Member(sup, _, _: LiveSlotActivity.Draining) =>
                        updateLaneSupervisorLocked(open, slotId, sup, LiveSlotActivity.Cold)
                      case _ => ()
                    reconcileLocked(open, now, out)
                else
                  fiberResult match
                    case Result.Success(InvokeRace.AbortedBeforeStart) =>
                      val summary = settlePerRecipient(
                        Result.fail(
                          ManagedPoolError.Failed(
                            new RuntimeException("worker exited before invocation started")
                          )
                        )
                      )
                      val detachedExpired = isDetached && expiredDeadline(active.detachedDeadline)
                      val allExpired = summary.liveSettled == ActorCount.zero &&
                        (summary.expiredSettled.value > 0 ||
                          expiryState == SharedExpiryState.ExpiryObserved || detachedExpired)
                      val reason =
                        if allExpired then "request deadline exceeded before invocation"
                        else "worker exited before invocation started"
                      val (nextSup, _) = lane.supervisor.step(
                        SupervisorEvent.WorkerCrashedOrTimedOut(
                          reason,
                          timedOut = allExpired,
                          now = now
                        )
                      )
                      if exitedBeforeReply && observe.isDefined then
                        out += SideEffect.Observe(WorkerEvent.UnexpectedExit(slotId, reason))
                      val nextAct: LiveSlotActivity =
                        if exitedBeforeReply then LiveSlotActivity.Cold
                        else LiveSlotActivity.Draining(work.request)
                      updateLaneSupervisorLocked(open, slotId, nextSup, nextAct)
                      if !exitedBeforeReply then
                        claimTeardownLocked(slotId, gen, TeardownMode.ForcedKill(), out)
                      reconcileLocked(open, now, out)

                    case Result.Success(InvokeRace.Resulted(Result.Success(reply))) =>
                      val summary = settlePerRecipient(Result.succeed(reply))
                      // Check `active.detachedDeadline` on simultaneous detached reply (`J216-C5`).
                      val detachedExpired = isDetached && expiredDeadline(active.detachedDeadline)
                      val allExpiredAtReply = summary.liveSettled == ActorCount.zero &&
                        (summary.expiredSettled.value > 0 ||
                          expiryState == SharedExpiryState.ExpiryObserved || detachedExpired)
                      if allExpiredAtReply then
                        val (nextSup, _) = lane.supervisor.step(
                          SupervisorEvent.WorkerCrashedOrTimedOut(
                            "request deadline exceeded during execution",
                            timedOut = true,
                            now = now
                          )
                        )
                        val nextAct: LiveSlotActivity =
                          if exitedBeforeReply then LiveSlotActivity.Cold
                          else LiveSlotActivity.Draining(work.request)
                        updateLaneSupervisorLocked(open, slotId, nextSup, nextAct)
                        if !exitedBeforeReply then
                          claimTeardownLocked(slotId, gen, TeardownMode.ForcedKill(), out)
                        reconcileLocked(open, now, out)
                      else
                        val elapsed = startedAt.remainingUntil(now)
                        recordMeasureLocked(out, PoolEvent.Completed(slotId, elapsed))
                        if exitedBeforeReply then
                          val (nextSup, actions) =
                            lane.supervisor.step(SupervisorEvent.FinalReply(callId, now))
                          actions.foreach {
                            case SupervisorAction.RecordUnexpectedExit(reason) =>
                              out += SideEffect.Observe(WorkerEvent.UnexpectedExit(slotId, reason))
                            case _ => ()
                          }
                          updateLaneSupervisorLocked(open, slotId, nextSup, LiveSlotActivity.Cold)
                        else
                          val (readySup, _) =
                            lane.supervisor.step(SupervisorEvent.CallFinished(callId, now))
                          val liveStill = slotRt.sessionState match
                            case SlotSessionState.Live(g, _, _, _, _, None, _) if g == gen => true
                            case _ => false
                          if liveStill && readySup.state.isInstanceOf[SupervisorState.Ready] then
                            armReadyLaneLocked(open, slotId, gen, readySup, now, out)
                          else
                            updateLaneSupervisorLocked(
                              open,
                              slotId,
                              readySup,
                              LiveSlotActivity.Cold
                            )
                        end if
                        reconcileLocked(open, now, out)
                      end if

                    case Result.Success(InvokeRace.CallTimedOut) =>
                      val _ = settlePerRecipient(
                        Result.fail(ManagedPoolError.TimedOut(spec.callTimeout))
                      )
                      val (nextSup, _) = lane.supervisor.step(
                        SupervisorEvent.WorkerCrashedOrTimedOut(
                          s"exceeded ${spec.callTimeout} call timeout",
                          timedOut = true,
                          now = now
                        )
                      )
                      val nextAct: LiveSlotActivity =
                        if exitedBeforeReply then LiveSlotActivity.Cold
                        else LiveSlotActivity.Draining(work.request)
                      updateLaneSupervisorLocked(open, slotId, nextSup, nextAct)
                      if !exitedBeforeReply then
                        claimTeardownLocked(slotId, gen, TeardownMode.ForcedKill(), out)
                      reconcileLocked(open, now, out)

                    case Result.Success(InvokeRace.Resulted(Result.Failure(cause))) =>
                      val _ = settlePerRecipient(Result.fail(ManagedPoolError.Failed(cause)))
                      val reason = Option(cause.getMessage).getOrElse(cause.getClass.getSimpleName)
                      val (nextSup, _) = lane.supervisor.step(
                        SupervisorEvent.WorkerCrashedOrTimedOut(reason, timedOut = false, now = now)
                      )
                      val nextAct: LiveSlotActivity =
                        if exitedBeforeReply then LiveSlotActivity.Cold
                        else LiveSlotActivity.Draining(work.request)
                      updateLaneSupervisorLocked(open, slotId, nextSup, nextAct)
                      if !exitedBeforeReply then
                        claimTeardownLocked(slotId, gen, TeardownMode.ForcedKill(), out)
                      reconcileLocked(open, now, out)

                    case Result.Success(InvokeRace.Resulted(Result.Panic(cause))) =>
                      // Preserve worker panic provenance so `WorkerRetryPolicy.Idempotent` never retries defects (`J216-A9`).
                      val _ = settlePerRecipient(Result.panic(cause))
                      val reason = Option(cause.getMessage).getOrElse(cause.getClass.getSimpleName)
                      val (nextSup, _) = lane.supervisor.step(
                        SupervisorEvent.WorkerCrashedOrTimedOut(reason, timedOut = false, now = now)
                      )
                      val nextAct: LiveSlotActivity =
                        if exitedBeforeReply then LiveSlotActivity.Cold
                        else LiveSlotActivity.Draining(work.request)
                      updateLaneSupervisorLocked(open, slotId, nextSup, nextAct)
                      if !exitedBeforeReply then
                        claimTeardownLocked(slotId, gen, TeardownMode.ForcedKill(), out)
                      reconcileLocked(open, now, out)

                    case errRes =>
                      val cause =
                        errRes.failureOrPanic.getOrElse(new RuntimeException("worker interrupted"))
                      val _ = settlePerRecipient(Result.fail(ManagedPoolError.Failed(cause)))
                      if !exitedBeforeReply then
                        claimTeardownLocked(slotId, gen, TeardownMode.ForcedKill(), out)
                      reconcileLocked(open, now, out)
                  end match
                end if
              case stopping: LivePoolPhase.Stopping =>
                val _ = settleAllRecipientsLocked(
                  None,
                  work,
                  Result.fail(ManagedPoolError.Stopping),
                  out
                )
                if exitedBeforeReply then onReapCompletedLocked(stopping, slotId)
              case LivePoolPhase.Stopped =>
                val _ = settleAllRecipientsLocked(
                  None,
                  work,
                  Result.fail(ManagedPoolError.Stopping),
                  out
                )
            end match
            ((), out.toVector)
          }
        }
      }
    }
  end runInvocation

  // --- Idempotent Atomic Shutdown (J215-4, J215-C1, J216-A8, J216-C2, J216-C3, J216-C7) ---

  private def sealShutdownStep: Option[SharedSignal[Unit]] < Sync =
    commitAndDispatch {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      phase match
        case LivePoolPhase.Stopped =>
          admissionSealed.completeDiscard(())
          (None, Vector.empty)
        case stopping: LivePoolPhase.Stopping =>
          admissionSealed.completeDiscard(())
          (Some(stopping.done), Vector.empty)
        case open: LivePoolPhase.Open =>
          admissionSealed.completeDiscard(())
          open.wakeTimer.foreach(_.cancel())
          open.wakeTimer = None
          open.blocked.foreach { waiter =>
            waiter.state = WaiterLifecycle.Settled
            val _ = settleRecipientLocked(
              Some(open),
              waiter.recipient,
              Result.fail(ManagedPoolError.Stopping),
              out
            )
          }
          open.work.values.foreach { entry =>
            val _ = settleAllRecipientsLocked(
              Some(open),
              entry,
              Result.fail(ManagedPoolError.Stopping),
              out
            )
          }
          slotRuntimes.foreach { rt =>
            rt.sessionState match
              case SlotSessionState.PendingLaunch(g, c, _, exitComplete) =>
                rt.sessionState = SlotSessionState.Empty(g, c)
                exitComplete.completeDiscard(())
              case _ => ()
          }
          val toReap = slotRuntimes.collect {
            case rt if rt.hasReapableOwner => rt.id
          }.toSet
          val done = new SharedSignal[Unit]
          if toReap.isEmpty then phase = LivePoolPhase.Stopped
          else phase = LivePoolPhase.Stopping(toReap, done)
          recordMeasureLocked(out, PoolEvent.Stop)
          toReap.foreach { slotId =>
            val rt = slotRuntimes(slotId.value)
            rt.sessionState match
              case SlotSessionState.Spawning(gen, _, _, _, _) =>
                claimTeardownLocked(slotId, gen, TeardownMode.Graceful, out)
              case SlotSessionState.Live(gen, _, _, _, _, activeOpt, _) =>
                activeOpt.foreach { a =>
                  a.cancelDetachedWatcher()
                  a.startGate.completeDiscard(false)
                  a.task.foreach { f =>
                    val _ = f.unsafe.interrupt()
                  }
                }
                claimTeardownLocked(slotId, gen, TeardownMode.Graceful, out)
              case SlotSessionState.ExitedWhileBusy(_, _, active) =>
                active.cancelDetachedWatcher()
                active.startGate.completeDiscard(false)
                active.task.foreach { f =>
                  val _ = f.unsafe.interrupt()
                }
              case _: SlotSessionState.TearingDown =>
                // Preserve already-committed teardown (e.g., heartbeat ForcedKill + UnexpectedExit, `J216-C3`).
                ()
              case _ => ()
            end match
          }
          (if toReap.isEmpty then None else Some(done), out.toVector)
      end match
    }

  private[actors] def triggerShutdownSync: Unit < Sync =
    sealShutdownStep.unit

  private[actors] def sealShutdownNowForTest(): Unit =
    val effectsToRun = synchronized {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      phase match
        case open: LivePoolPhase.Open =>
          admissionSealed.completeDiscard(())
          open.wakeTimer.foreach(_.cancel())
          open.wakeTimer = None
          open.blocked.foreach { waiter =>
            waiter.state = WaiterLifecycle.Settled
            val _ = settleRecipientLocked(
              Some(open),
              waiter.recipient,
              Result.fail(ManagedPoolError.Stopping),
              out
            )
          }
          open.work.values.foreach { entry =>
            val _ = settleAllRecipientsLocked(
              Some(open),
              entry,
              Result.fail(ManagedPoolError.Stopping),
              out
            )
          }
          slotRuntimes.foreach { rt =>
            val _ = revokeHeartbeatLocked(rt)
            rt.sessionState match
              case SlotSessionState.PendingLaunch(g, c, _, exitComplete) =>
                rt.sessionState = SlotSessionState.Empty(g, c)
                exitComplete.completeDiscard(())
              case _ => ()
          }
          val toReap = slotRuntimes.collect {
            case rt if rt.hasReapableOwner => rt.id
          }.toSet
          if toReap.isEmpty then phase = LivePoolPhase.Stopped
          else phase = LivePoolPhase.Stopping(toReap, new SharedSignal[Unit])
        case _ =>
          admissionSealed.completeDiscard(())
      end match
      out.toVector
    }
    val _ = dispatchEffectsUnsafe(effectsToRun)
  end sealShutdownNowForTest

  def shutdown: Unit < Async =
    sealShutdownStep.map {
      case None => ()
      case Some(done) =>
        Fiber.initUnscoped(done.await).map(_.uninterruptible.map(_.get))
    }

  private[actors] def injectStaleHandshakeForTest(
      slotId: SlotId,
      staleGen: SessionGeneration
  ): Unit < Sync =
    atomic {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      phase match
        case open: LivePoolPhase.Open =>
          onSlotHandshakeOkLocked(open, slotId, staleGen, out)
        case _ => ()
      out.toVector
    }.map(runEffects)
end ManagedPoolImpl
