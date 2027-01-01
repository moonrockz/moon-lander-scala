package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit
import scala.collection.immutable.Queue

/** Internal deterministic hooks for white-box gated race tests (`ManagedPoolBoundaryTest`). Zero
  * overhead when `ManagedPoolHooks.none` is used in production.
  */
final private[actors] class ManagedPoolHooks(
    val afterDriverAcquire: SlotId => Unit < Async = _ => (),
    val beforePublishLive: SlotId => Unit < Async = _ => (),
    val beforeTeardownComplete: SlotId => Unit < Async = _ => (),
    val beforeReserveAccept: ReservationId => Unit < Async = _ => (),
    val beforeNaturalExitCommit: SlotId => Unit < Async = _ => (),
    val beforeStartGate: SlotId => Unit < Async = _ => ()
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
      hooks: ManagedPoolHooks = ManagedPoolHooks.none
  )(
      driver: SlotId => ManagedSession[Q, A] < (Async & Abort[Throwable])
  ): ManagedPool[Q, A] < (Scope & Sync) =
    ActorClock.current.map { clock =>
      Scope.acquireRelease(Sync.Unsafe.defer {
        new ManagedPoolImpl[Q, A](sizing, dispatch, limits, spec, measure, observe, hooks, clock)(
          driver
        )
      })(_.shutdown)
    }
end ManagedWorkers

/** Live supervised fixed/elastic worker pool backed by single-owner slot lifetimes (`J215-2`,
  * `J215-C1`–`J215-C3`), derived membership (`J215-1`), key fencing across forced teardown
  * (`J215-C5`), cumulative startup timeout (`J215-C7`), gated invocation start (`J215-C8`),
  * single-authority `Clock.Deadline` checks (`J215-6`), and atomic shutdown settlement (`J215-4`).
  */
final private[actors] class ManagedPoolImpl[Q, A](
    val sizing: PoolSizing,
    val dispatch: DispatchPolicy[Q],
    val limits: QueueLimits,
    val spec: WorkerSpec,
    measure: Option[PoolMetrics => Unit],
    observe: Option[WorkerEvent => Unit < Sync],
    hooks: ManagedPoolHooks,
    clock: ActorClock
)(
    driver: SlotId => ManagedSession[Q, A] < (Async & Abort[Throwable])
)(using AllowUnsafe)
    extends ManagedPool[Q, A]:

  private enum TeardownMode derives CanEqual:
    case Graceful, ForcedKill

  private enum NaturalExitOutcome derives CanEqual:
    case NotNatural
    case HandledAsBusy
    case HandledAsIdle
    case AlreadyTearingDown

  private enum StartupRace derives CanEqual:
    case Finished
    case TimedOut
    case Stopped(mode: TeardownMode)

  private enum LiveExit derives CanEqual:
    case Natural
    case Requested(mode: TeardownMode)

  private enum InvokeRace derives CanEqual:
    case AbortedBeforeStart
    case Resulted(result: Result[Throwable, A])
    case CallTimedOut

  private enum WorkLifecycle derives CanEqual:
    case Queued(owner: Option[SlotId], submittedAt: WorkerTime)
    case Reserved(reservationId: ReservationId, submittedAt: WorkerTime)
    case Running(slot: SlotId, startedAt: WorkerTime)
    case Settled

  private enum WaiterLifecycle derives CanEqual:
    case Waiting
    case Promoted
    case Settled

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

  final private class WaiterEntry(
      val id: WorkId,
      val request: Q,
      val priority: CallPriority,
      val cutoff: Option[Clock.Deadline],
      val deadline: Option[Clock.Deadline],
      val answer: SharedSignal[Result[ManagedPoolError, A]]
  ):
    var state: WaiterLifecycle = WaiterLifecycle.Waiting
    var alarm: Option[Fiber[Unit, Any]] = None

    def settle(result: Result[ManagedPoolError, A])(using AllowUnsafe): Boolean =
      state match
        case WaiterLifecycle.Settled => false
        case _ =>
          state = WaiterLifecycle.Settled
          alarm.foreach { f =>
            val _ = f.unsafe.interrupt()
          }
          alarm = None
          answer.complete(result)
  end WaiterEntry

  final private class WorkEntry(
      val id: WorkId,
      val request: Q,
      val priority: CallPriority,
      val deadline: Option[Clock.Deadline],
      val answer: SharedSignal[Result[ManagedPoolError, A]],
      initialState: WorkLifecycle
  ):
    var state: WorkLifecycle = initialState
    var alarm: Option[Fiber[Unit, Any]] = None

    def settle(result: Result[ManagedPoolError, A])(using AllowUnsafe): Boolean =
      state match
        case WorkLifecycle.Settled => false
        case _ =>
          state = WorkLifecycle.Settled
          alarm.foreach { f =>
            val _ = f.unsafe.interrupt()
          }
          alarm = None
          answer.completeDiscard(result)
          true
  end WorkEntry

  final private class ActiveInvocation(
      val callId: CallId,
      val work: WorkEntry,
      val startGate: SharedSignal[Boolean],
      var task: Option[Fiber[InvokeRace, Any]]
  )

  private enum SlotSessionState:
    case Empty(generation: SessionGeneration, consumed: CreditOrder)
    case PendingLaunch(
        generation: SessionGeneration,
        consumed: CreditOrder,
        stopTrigger: SharedSignal[TeardownMode],
        exitComplete: SharedSignal[Unit]
    )
    case Spawning(
        generation: SessionGeneration,
        consumed: CreditOrder,
        stopTrigger: SharedSignal[TeardownMode],
        exitComplete: SharedSignal[Unit],
        var task: Option[Fiber[Unit, Any]]
    )
    case Live(
        generation: SessionGeneration,
        consumed: CreditOrder,
        session: ManagedSession[Q, A],
        stopTrigger: SharedSignal[TeardownMode],
        exitComplete: SharedSignal[Unit],
        active: Option[ActiveInvocation]
    )
    case ExitedWhileBusy(
        generation: SessionGeneration,
        consumed: CreditOrder,
        active: ActiveInvocation
    )
    case TearingDown(
        generation: SessionGeneration,
        consumed: CreditOrder,
        exitComplete: SharedSignal[Unit]
    )
    case Closed

    def currentGeneration: SessionGeneration = this match
      case Empty(g, _) => g
      case PendingLaunch(g, _, _, _) => g
      case Spawning(g, _, _, _, _) => g
      case Live(g, _, _, _, _, _) => g
      case ExitedWhileBusy(g, _, _) => g
      case TearingDown(g, _, _) => g
      case Closed => SessionGeneration.initial

    def lastConsumed: CreditOrder = this match
      case Empty(_, c) => c
      case PendingLaunch(_, c, _, _) => c
      case Spawning(_, c, _, _, _) => c
      case Live(_, c, _, _, _, _) => c
      case ExitedWhileBusy(_, c, _) => c
      case TearingDown(_, c, _) => c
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
          _: SlotSessionState.TearingDown =>
        true
      case _ => false

    def hasReapableOwner: Boolean = sessionState match
      case _: SlotSessionState.Spawning | _: SlotSessionState.Live |
          _: SlotSessionState.ExitedWhileBusy | _: SlotSessionState.TearingDown =>
        true
      case _ => false
  end SlotRuntime

  private enum LivePoolPhase:
    case Open(
        var revision: MembershipRevision,
        var resize: ResizePhase,
        var lanes: Vector[LiveLane],
        var work: Map[WorkId, WorkEntry],
        var reservations: Map[ReservationId, Reservation],
        var interactive: Queue[WorkId],
        var batch: Queue[WorkId],
        var blocked: Queue[WaiterEntry],
        var nextWorkId: WorkId,
        var nextCreditOrder: CreditOrder,
        var nextReservationId: ReservationId,
        var timerGen: TimerGeneration,
        var wakeTimer: Option[Fiber[Unit, Any]]
    )
    case Stopping(
        var pendingReap: Set[SlotId],
        done: SharedSignal[Unit]
    )
    case Stopped
  end LivePoolPhase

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
      reservations = Map.empty,
      interactive = Queue.empty,
      batch = Queue.empty,
      blocked = Queue.empty,
      nextWorkId = WorkId.first,
      nextCreditOrder = CreditOrder.initial,
      nextReservationId = ReservationId.first,
      timerGen = TimerGeneration.initial,
      wakeTimer = None
    )
  end phase

  private def atomic[B](op: AllowUnsafe ?=> B): B < Sync =
    Sync.Unsafe.defer(synchronized(op))

  // --- Metrics & Observation (isolated from mandatory controller effects, J215-C12) ---

  private def snapshotLocked(reason: PoolEvent): PoolMetrics =
    phase match
      case open: LivePoolPhase.Open =>
        val memberCount = open.lanes.count(_.isInstanceOf[LiveLane.Member])
        val liveCount = slotRuntimes.count(_.isLive)
        val readyCount = open.lanes.count {
          case LiveLane.Member(_, _, _: LiveSlotActivity.Ready) => true
          case _ => false
        }
        val pendingCount = open.work.values.count { w =>
          w.state match
            case _: WorkLifecycle.Queued | _: WorkLifecycle.Reserved => true
            case _ => false
        }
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

  private def pendingCountLocked(open: LivePoolPhase.Open): Int =
    open.work.values.count { w =>
      w.state match
        case _: WorkLifecycle.Queued | _: WorkLifecycle.Reserved => true
        case _ => false
    }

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

  // --- Controller Side-Effect Actions Produced Under Lock & Executed Outside Lock ---

  private enum SideEffect:
    case SpawnSlot(slot: SlotId, generation: SessionGeneration)
    case AcceptReservation(reservation: Reservation, work: WorkEntry)
    case RequestTeardown(slot: SlotId, generation: SessionGeneration, mode: TeardownMode)
    case ScheduleWake(gen: TimerGeneration, target: WorkerTime)
    case Measure(snapshot: PoolMetrics)
    case Observe(event: WorkerEvent)
    case StartWatcher(entry: Either[WaiterEntry, WorkEntry])

  private def recordMeasureLocked(
      out: scala.collection.mutable.ArrayBuffer[SideEffect],
      reason: PoolEvent
  ): Unit =
    if measure.isDefined then out += SideEffect.Measure(snapshotLocked(reason))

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
        if expiredDeadline(head.cutoff) || expiredDeadline(head.deadline) then
          if head.settle(Result.fail(ManagedPoolError.Expired(ExpiryPhase.Admission))) then
            recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Admission))
        else
          head.state = WaiterLifecycle.Promoted
          val owner = ownerLocked(open, head.request)
          val workEntry = new WorkEntry(
            id = head.id,
            request = head.request,
            priority = head.priority,
            deadline = head.deadline,
            answer = head.answer,
            initialState = WorkLifecycle.Queued(owner, now)
          )
          head.alarm.foreach { f =>
            val _ = f.unsafe.interrupt()
          }
          head.alarm = None
          open.work = open.work.updated(workEntry.id, workEntry)
          enqueueTierLocked(open, workEntry.id, workEntry.priority)
          owner.foreach(touchIdleLocked(open, _, now))
          recordMeasureLocked(out, PoolEvent.Submitted)
          if workEntry.deadline.isDefined then out += SideEffect.StartWatcher(Right(workEntry))
          promotedAny = true
      end if
    end while
    promotedAny
  end promoteWaitersLocked

  // --- Public Call Entry Point ---

  def call(
      request: Q,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError]) =
    val cutoff: Option[Clock.Deadline] = admission match
      case AdmissionPolicy.WaitUntil(limit) => Some(limit)
      case _ => None
    val allowWait = admission != AdmissionPolicy.Reject
    Sync.defer(new SharedSignal[Result[ManagedPoolError, A]]).map { answer =>
      val submitStep: (Option[WorkId], Vector[SideEffect]) < Sync = atomic {
        val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
        phase match
          case _: LivePoolPhase.Stopping | LivePoolPhase.Stopped =>
            answer.completeDiscard(Result.fail(ManagedPoolError.Stopping))
            (None, Vector.empty)
          case open: LivePoolPhase.Open =>
            if expiredDeadline(cutoff) || expiredDeadline(deadline) then
              answer.completeDiscard(Result.fail(ManagedPoolError.Expired(ExpiryPhase.Admission)))
              recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Admission))
              (None, out.toVector)
            else if pendingCountLocked(open) < limits.pending then
              val now = clock.nowWorkerTime
              val id = open.nextWorkId
              open.nextWorkId = id.next
              val owner = ownerLocked(open, request)
              val entry = new WorkEntry(
                id = id,
                request = request,
                priority = priority,
                deadline = deadline,
                answer = answer,
                initialState = WorkLifecycle.Queued(owner, now)
              )
              open.work = open.work.updated(id, entry)
              enqueueTierLocked(open, id, priority)
              owner.foreach(touchIdleLocked(open, _, now))
              recordMeasureLocked(out, PoolEvent.Submitted)
              if deadline.isDefined then out += SideEffect.StartWatcher(Right(entry))
              reconcileLocked(open, now, out)
              (Some(id), out.toVector)
            else if !allowWait || open.blocked.length >= limits.waiters then
              answer.completeDiscard(Result.fail(ManagedPoolError.Overloaded))
              recordMeasureLocked(out, PoolEvent.Rejected)
              (None, out.toVector)
            else
              val id = open.nextWorkId
              open.nextWorkId = id.next
              val waiter = new WaiterEntry(id, request, priority, cutoff, deadline, answer)
              open.blocked = open.blocked.enqueue(waiter)
              if cutoff.isDefined || deadline.isDefined then
                out += SideEffect.StartWatcher(Left(waiter))
              (Some(id), out.toVector)
        end match
      }

      submitStep.map { (maybeId, effects) =>
        // Install cancellation cleanup BEFORE executing submission side effects (`J215-C12`).
        Sync.ensure[A, ManagedPoolError, Async](_ =>
          maybeId.fold[Unit < Sync](())(id => cancelCaller(id))
        ) {
          runEffects(effects).andThen(answer.await.map(r => Abort.get(r)))
        }
      }
    }
  end call

  private def cancelCaller(workId: WorkId): Unit < Sync =
    atomic {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      phase match
        case open: LivePoolPhase.Open =>
          val now = clock.nowWorkerTime
          open.work.get(workId) match
            case Some(entry) =>
              entry.state match
                case _: WorkLifecycle.Queued =>
                  if entry.settle(Result.fail(ManagedPoolError.Cancelled)) then
                    open.work = open.work - workId
                    removeTierLocked(open, workId)
                    val _ = promoteWaitersLocked(open, now, out)
                    reconcileLocked(open, now, out)
                case WorkLifecycle.Reserved(resId, _) =>
                  if entry.settle(Result.fail(ManagedPoolError.Cancelled)) then
                    open.work = open.work - workId
                    removeTierLocked(open, workId)
                    open.reservations.get(resId).foreach { res =>
                      open.reservations = open.reservations - resId
                      open.lanes(res.slot.value) match
                        case m @ LiveLane.Member(_, _, LiveSlotActivity.Reserved(r))
                            if r == resId =>
                          val slotRt = slotRuntimes(res.slot.value)
                          slotRt.sessionState match
                            case SlotSessionState.Live(gen, _, _, _, _, None)
                                if m.supervisor.state.isInstanceOf[SupervisorState.Ready] =>
                              val nextOrder = open.nextCreditOrder.next
                              open.nextCreditOrder = nextOrder
                              val freshCredit = ReadyCredit(res.slot, gen, nextOrder)
                              open.lanes = open.lanes.updated(
                                res.slot.value,
                                m.copy(activity = LiveSlotActivity.Ready(freshCredit))
                              )
                            case _ =>
                              open.lanes = open.lanes.updated(
                                res.slot.value,
                                m.copy(activity = LiveSlotActivity.Cold)
                              )
                          end match
                        case _ => ()
                      end match
                    }
                    val _ = promoteWaitersLocked(open, now, out)
                    reconcileLocked(open, now, out)
                case _: WorkLifecycle.Running =>
                  // Caller detaches without interrupting the worker or issuing credit (R617).
                  val _ = entry.answer.complete(Result.fail(ManagedPoolError.Cancelled))
                case WorkLifecycle.Settled => ()
            case None =>
              val found = open.blocked.find(_.id == workId)
              found.foreach { waiter =>
                if waiter.state == WaiterLifecycle.Waiting then
                  open.blocked = open.blocked.filterNot(_.id == workId)
                  val _ = waiter.settle(Result.fail(ManagedPoolError.Cancelled))
              }
          end match
        case _ => ()
      end match
      out.toVector
    }.map(runEffects)

  // --- Deadline Watcher (Single-Authority Clock.Deadline, J215-6) ---

  private def watchWaiter(waiter: WaiterEntry): Unit < Async =
    atomic {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      val continueWait =
        if waiter.state != WaiterLifecycle.Waiting then false
        else
          val left = remainingFor(waiter.cutoff, waiter.deadline, stillWaiting = true)
          if left == Duration.Zero then
            phase match
              case open: LivePoolPhase.Open =>
                open.blocked = open.blocked.filterNot(_.id == waiter.id)
                if waiter.settle(Result.fail(ManagedPoolError.Expired(ExpiryPhase.Admission))) then
                  recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Admission))
              case _ => ()
            false
          else true
      (continueWait, out.toVector)
    }.map { (continueWait, effects) =>
      runEffects(effects).andThen {
        if continueWait then
          clock.sleepUntilDeadlines(waiter.cutoff, waiter.deadline).andThen(watchWaiter(waiter))
        else ()
      }
    }

  private def watchWork(entry: WorkEntry): Unit < Async =
    atomic {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      val continueWait =
        if entry.state == WorkLifecycle.Settled then false
        else
          val left = remainingFor(None, entry.deadline, stillWaiting = false)
          if left == Duration.Zero then
            expireWorkLocked(entry, out)
            false
          else true
      (continueWait, out.toVector)
    }.map { (continueWait, effects) =>
      runEffects(effects).andThen {
        if continueWait then
          clock.sleepUntilDeadlines(entry.deadline, None).andThen(watchWork(entry))
        else ()
      }
    }

  private def expireWorkLocked(
      entry: WorkEntry,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    phase match
      case open: LivePoolPhase.Open =>
        val now = clock.nowWorkerTime
        entry.state match
          case _: WorkLifecycle.Queued =>
            if entry.settle(Result.fail(ManagedPoolError.Expired(ExpiryPhase.Queued))) then
              open.work = open.work - entry.id
              removeTierLocked(open, entry.id)
              recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Queued))
              val _ = promoteWaitersLocked(open, now, out)
              reconcileLocked(open, now, out)
          case WorkLifecycle.Reserved(resId, _) =>
            if entry.settle(Result.fail(ManagedPoolError.Expired(ExpiryPhase.Queued))) then
              open.work = open.work - entry.id
              removeTierLocked(open, entry.id)
              open.reservations.get(resId).foreach { res =>
                open.reservations = open.reservations - resId
                open.lanes(res.slot.value) match
                  case m @ LiveLane.Member(_, _, LiveSlotActivity.Reserved(r)) if r == resId =>
                    val slotRt = slotRuntimes(res.slot.value)
                    slotRt.sessionState match
                      case SlotSessionState.Live(gen, _, _, _, _, None)
                          if m.supervisor.state.isInstanceOf[SupervisorState.Ready] =>
                        val nextOrder = open.nextCreditOrder.next
                        open.nextCreditOrder = nextOrder
                        open.lanes = open.lanes.updated(
                          res.slot.value,
                          m.copy(activity =
                            LiveSlotActivity.Ready(ReadyCredit(res.slot, gen, nextOrder))
                          )
                        )
                      case _ =>
                        open.lanes = open.lanes.updated(
                          res.slot.value,
                          m.copy(activity = LiveSlotActivity.Cold)
                        )
                    end match
                  case _ => ()
                end match
              }
              recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Queued))
              val _ = promoteWaitersLocked(open, now, out)
              reconcileLocked(open, now, out)
          case WorkLifecycle.Running(slotId, _) =>
            if entry.settle(Result.fail(ManagedPoolError.Expired(ExpiryPhase.Execution))) then
              recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Execution))
              // Force-kill the running session without replay and keep the key fenced in `Draining`
              // until actual process exit finishes (`J215-C5`)!
              val slotRt = slotRuntimes(slotId.value)
              val needsDrainFence = slotRt.sessionState match
                case SlotSessionState.Live(gen, _, _, _, _, activeOpt) =>
                  activeOpt.foreach { a =>
                    a.startGate.completeDiscard(false)
                    a.task.foreach { f =>
                      val _ = f.unsafe.interrupt()
                    }
                  }
                  out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.ForcedKill)
                  true
                case SlotSessionState.ExitedWhileBusy(_, _, active) =>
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
          case WorkLifecycle.Settled => ()
        end match
      case _ => ()
  end expireWorkLocked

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
          val stopTrigger = new SharedSignal[TeardownMode]
          val exitComplete = new SharedSignal[Unit]
          // Explicit `PendingLaunch` state so shutdown before `SpawnSlot` cancels cleanly with
          // zero acquisitions and zero orphaned `pendingReap` (`J215-C1`).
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

      // 1. Prune expired queued items (exact boundary check, zero restart budget spent).
      val queuedIds = open.interactive.toVector ++ open.batch.toVector
      queuedIds.foreach { wid =>
        open.work.get(wid).foreach { entry =>
          entry.state match
            case _: WorkLifecycle.Queued if expiredDeadline(entry.deadline) =>
              if entry.settle(Result.fail(ManagedPoolError.Expired(ExpiryPhase.Queued))) then
                open.work = open.work - wid
                removeTierLocked(open, wid)
                recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Queued))
                didChange = true
            case _ => ()
        }
      }
      if promoteWaitersLocked(open, now, out) then didChange = true

      // 2. Offer reservations to ready member slots in priority order (Interactive then Batch).
      val ordered = open.interactive.toVector ++ open.batch.toVector
      ordered.foreach { wid =>
        open.work.get(wid).foreach { entry =>
          entry.state match
            case WorkLifecycle.Queued(ownerOpt, submittedAt) =>
              selectReadyLaneLocked(open, entry, ownerOpt).foreach { (slotId, credit) =>
                val resId = open.nextReservationId
                open.nextReservationId = resId.next
                val reservation = Reservation(resId, wid, slotId, credit, open.revision)
                open.reservations = open.reservations.updated(resId, reservation)
                entry.state = WorkLifecycle.Reserved(resId, submittedAt)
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
          entry.state match
            case WorkLifecycle.Queued(Some(ownerId), _) =>
              val lane = open.lanes(ownerId.value)
              val delayOpt = lane.supervisor.availableAt
              delayOpt match
                case Some(at) if !now.isAtOrAfter(at) =>
                  if lane.supervisor.state == SupervisorState.Escalated then
                    if entry.settle(Result.fail(ManagedPoolError.RestartBudgetExhausted)) then
                      open.work = open.work - wid
                      removeTierLocked(open, wid)
                      didChange = true
                      if promoteWaitersLocked(open, now, out) then didChange = true
                  else noteWakeAt(at)
                case _ =>
                  val _ = prepareSlotLocked(open, ownerId, now, out)
            case WorkLifecycle.Queued(None, _) =>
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
            entry.state match
              case _: WorkLifecycle.Queued =>
                if entry.settle(Result.fail(ManagedPoolError.RestartBudgetExhausted)) then
                  open.work = open.work - entry.id
                  removeTierLocked(open, entry.id)
                  didChange = true
              case _ => ()
          }
          if promoteWaitersLocked(open, now, out) then didChange = true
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
                  case SlotSessionState.Live(gen, _, _, _, _, None) =>
                    out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.Graceful)
                  case _ => ()
              else noteWakeAt(due)
            case _ => ()
        case _ => ()
      }
      didChange
    end runPass

    // Loop to fixpoint so promotions caused by exhaustion or expiry are immediately reconciled (`J215-C6`).
    while runPass() do ()

    // 5. Elastic pool supervision (R614, R616, R617); if growth published, run fixpoint dispatch again.
    sizing match
      case PoolSizing.Elastic(policy) =>
        if reconcileElasticLocked(open, policy, now, noteWakeAt, out) then while runPass() do ()
      case PoolSizing.Fixed(_) => ()

    // 6. Replace single controller wakeup timer (bounded timers, tagged by TimerGeneration).
    open.wakeTimer.foreach { f =>
      val _ = f.unsafe.interrupt()
    }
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
              case w if w.state.isInstanceOf[WorkLifecycle.Queued] =>
                w.state.asInstanceOf[WorkLifecycle.Queued].submittedAt
            }
      case DispatchPolicy.Keyed(hash, sameKey) =>
        val coldFirst = scala.collection.mutable.HashMap.empty[Int, WorkEntry]
        (open.interactive.toVector ++ open.batch.toVector).iterator
          .flatMap(open.work.get)
          .flatMap { entry =>
            entry.state match
              case WorkLifecycle.Queued(Some(owner), submittedAt) =>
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
      entry.state match
        case WorkLifecycle.Queued(oldOwner, submittedAt) =>
          val newOwner = ownerLocked(open, entry.request)
          if newOwner != oldOwner then
            entry.state = WorkLifecycle.Queued(newOwner, submittedAt)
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
            val nextOrder = open.nextCreditOrder.next
            open.nextCreditOrder = nextOrder
            val credit = ReadyCredit(candidate, gen, nextOrder)
            open.lanes = open.lanes.updated(
              candidate.value,
              LiveLane.Member(lane.supervisor, now, LiveSlotActivity.Ready(credit))
            )
            open.resize = ResizePhase.Steady(Some(now))
            publishMembershipChangeLocked(open, PoolEvent.Grew(candidate), out)
            true
          else
            val retiringSup = lane.supervisor.beginRetire.getOrElse(lane.supervisor)
            open.lanes = open.lanes.updated(candidate.value, LiveLane.Outside(retiringSup))
            open.resize =
              ResizePhase.Retiring(candidate, RetirePhase.DrainingSession, lastResizedAt)
            out += SideEffect.RequestTeardown(candidate, gen, TeardownMode.Graceful)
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
                  w.state match
                    case WorkLifecycle.Queued(None, _) => true
                    case WorkLifecycle.Queued(Some(owner), _) => owner == slotId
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
                case SlotSessionState.Live(gen, _, _, _, _, None) =>
                  val retiringSup =
                    memberLane.supervisor.beginRetire.getOrElse(memberLane.supervisor)
                  open.lanes = open.lanes.updated(slotId.value, LiveLane.Outside(retiringSup))
                  open.resize = ResizePhase.Retiring(slotId, RetirePhase.DrainingSession, Some(now))
                  publishMembershipChangeLocked(open, PoolEvent.Removed(slotId), out)
                  out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.Graceful)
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
                    val _ = f.unsafe.interrupt()
              }
            }
        case SideEffect.Measure(snap) => emitMeasure(Vector(snap))
        case SideEffect.Observe(ev) => emitEvents(Vector(ev))
        case SideEffect.StartWatcher(Left(waiter)) =>
          clock
            .scheduleDeadlines(waiter.cutoff, waiter.deadline)(watchWaiter(waiter))
            .map { f =>
              atomic {
                if waiter.state == WaiterLifecycle.Waiting then waiter.alarm = Some(f)
                else
                  val _ = f.unsafe.interrupt()
              }
            }
        case SideEffect.StartWatcher(Right(work)) =>
          clock
            .scheduleDeadlines(work.deadline, None)(watchWork(work))
            .map { f =>
              atomic {
                if work.state != WorkLifecycle.Settled then work.alarm = Some(f)
                else
                  val _ = f.unsafe.interrupt()
              }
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

  // --- Single-Owner Slot Session Lifecycle (J215-2, J215-C1, J215-C2, J215-C3, J215-C7) ---

  private def teardownGraceful(
      session: ManagedSession[Q, A],
      sessionExited: SharedSignal[Unit]
  ): Unit < Async =
    val graceExpired = new SharedSignal[Unit]
    // Register stopGrace timer synchronously BEFORE calling session.close() so deterministic
    // virtual-time tests observing close() immediately see the stopGrace alarm registered.
    clock
      .schedule(spec.stopGrace.toKyoDuration)(Sync.Unsafe.defer(graceExpired.completeDiscard(())))
      .map { timer =>
        Sync.ensure(Sync.Unsafe.defer { val _ = timer.unsafe.interrupt() }) {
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
    atomic {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      val slotRt = slotRuntimes(slotId.value)
      slotRt.sessionState match
        case SlotSessionState.PendingLaunch(g, c, _, exitComplete) if g == gen =>
          // Launch never started: cancel immediately with zero acquisitions (`J215-C1`).
          slotRt.sessionState = SlotSessionState.Empty(g, c)
          exitComplete.completeDiscard(())
          onSlotTeardownFinishedLocked(slotId, gen, out)
        case SlotSessionState.Spawning(g, c, stopTrigger, exitComplete, taskOpt) if g == gen =>
          stopTrigger.completeDiscard(mode)
          taskOpt.foreach { t =>
            val _ = t.unsafe.interrupt()
          }
          slotRt.sessionState = SlotSessionState.TearingDown(g, c, exitComplete)
        case SlotSessionState.Live(g, c, _, stopTrigger, exitComplete, activeOpt) if g == gen =>
          if mode == TeardownMode.ForcedKill then
            activeOpt.foreach { a =>
              a.startGate.completeDiscard(false)
              a.task.foreach { f =>
                val _ = f.unsafe.interrupt()
              }
            }
          stopTrigger.completeDiscard(mode)
          slotRt.sessionState = SlotSessionState.TearingDown(g, c, exitComplete)
        case _ => ()
      end match
      out.toVector
    }.map(runEffects)

  private def launchSlotSession(slotId: SlotId, gen: SessionGeneration): Unit < Sync =
    val slotRt = slotRuntimes(slotId.value)
    // Atomically claim `PendingLaunch -> Spawning` under pool monitor (`J215-C1`).
    val claimed: Option[(SharedSignal[TeardownMode], SharedSignal[Unit])] = synchronized {
      slotRt.sessionState match
        case SlotSessionState.PendingLaunch(g, c, st, ex) if g == gen =>
          slotRt.sessionState = SlotSessionState.Spawning(g, c, st, ex, None)
          Some((st, ex))
        case _ => None
    }
    claimed match
      case None => ()
      case Some((stopTrigger, exitComplete)) =>
        // ONE single uninterruptible owner fiber owns the ENTIRE session lifetime (`J215-C2`):
        //   1) cumulative `callTimeout` spanning BOTH `driver` AND `initialize` (`J215-C7`)
        //   2) interruptible `acquireFiber` with atomic session recording & uninterruptible join
        //   3) uninterruptible `sessionExited` watcher started directly by owner
        //   4) interruptible `initFiber` (hooks + initialize) with uninterruptible join
        //   5) live exit race -> serialized `onSlotNaturalExit` returning `NaturalExitOutcome` (`J215-C3`)
        //   6) single async `doTeardown` + serialized `finalizeSlot` discharging `pendingReap`!
        val ownerProgram: Unit < Async =
          val startupTimedOut = new SharedSignal[Unit]
          for
            startupTimer <- clock.schedule(spec.callTimeout.toKyoDuration)(
              Sync.Unsafe.defer(startupTimedOut.completeDiscard(()))
            )
            _ <-
              var acquiredSession = Option.empty[ManagedSession[Q, A]]
              var startupFailure = Option.empty[Throwable]
              var teardownMode = TeardownMode.Graceful
              var naturalExit = NaturalExitOutcome.NotNatural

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
                          case StartupRace.Stopped(mode) =>
                            Sync.Unsafe.defer {
                              teardownMode = mode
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
                      // Single atomic Sync step immediately on driver return (`J215-C2`).
                      Sync.Unsafe.defer(synchronized { acquiredSession = Some(session) })
                    case err =>
                      Sync.Unsafe.defer {
                        err.failureOrPanic.foreach {
                          case _: Interrupted => ()
                          case cause => synchronized { startupFailure = Some(cause) }
                        }
                      }
                  }
                )

              val bodyLifecycle: Unit < Async =
                acquireStep.map { acquireOutcome =>
                  val maybeSession = synchronized(acquiredSession)
                  maybeSession match
                    case None =>
                      Sync.Unsafe.defer {
                        val _ = startupTimer.unsafe.interrupt()
                        acquireOutcome match
                          case StartupRace.TimedOut =>
                            if startupFailure.isEmpty then
                              startupFailure = Some(
                                new RuntimeException(
                                  s"worker startup timed out after ${spec.callTimeout}"
                                )
                              )
                          case _ => ()
                      }
                    case Some(session) =>
                      // Start the single uninterruptible exit watcher directly from the owner fiber (`J215-C2`).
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
                                val _ = startupTimer.unsafe.interrupt()
                                startupFailure = Some(
                                  new RuntimeException(
                                    s"worker startup timed out after ${spec.callTimeout}"
                                  )
                                )
                              }
                            case StartupRace.Stopped(mode) =>
                              Sync.Unsafe.defer {
                                val _ = startupTimer.unsafe.interrupt()
                                teardownMode = mode
                              }
                            case StartupRace.Finished =>
                              // Phase 2: initialize bounded by the SAME cumulative `startupTimedOut` (`J215-C7`).
                              runStepBounded(
                                hooks
                                  .afterDriverAcquire(slotId)
                                  .andThen(Abort.run[Throwable](session.initialize()).map {
                                    case Result.Success(_) => ()
                                    case err =>
                                      Sync.Unsafe.defer {
                                        err.failureOrPanic.foreach {
                                          case _: Interrupted => ()
                                          case cause =>
                                            synchronized { startupFailure = Some(cause) }
                                        }
                                      }
                                  })
                              ).map { initOutcome =>
                                Sync.Unsafe
                                  .defer { val _ = startupTimer.unsafe.interrupt() }
                                  .andThen {
                                    initOutcome match
                                      case StartupRace.TimedOut =>
                                        Sync.Unsafe.defer {
                                          startupFailure = Some(
                                            new RuntimeException(
                                              s"worker handshake timed out after ${spec.callTimeout}"
                                            )
                                          )
                                        }
                                      case StartupRace.Stopped(mode) =>
                                        Sync.Unsafe.defer { teardownMode = mode }
                                      case StartupRace.Finished =>
                                        if synchronized(startupFailure.isDefined) then ()
                                        else
                                          // Phase 3: beforePublishLive hook (interruptible by stopTrigger) + publish Live.
                                          runStepBounded(hooks.beforePublishLive(slotId)).map {
                                            case StartupRace.Stopped(mode) =>
                                              Sync.Unsafe.defer { teardownMode = mode }
                                            case _ =>
                                              atomic {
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
                                                      None
                                                    )
                                                    onSlotHandshakeOkLocked(open, slotId, gen, out)
                                                    true
                                                  case _ => false
                                                (accepted, out.toVector)
                                              }.map { (accepted, effects) =>
                                                runEffects(effects).andThen {
                                                  if !accepted then ()
                                                  else
                                                    // Phase 4: live wait for natural exit or teardown request.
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
                                                        case LiveExit.Requested(mode) =>
                                                          Sync.Unsafe.defer { teardownMode = mode }
                                                      }
                                                }
                                              }
                                          }
                                  }
                              }

                          // Always run teardown ONCE after acquisition unless already handled as natural exit (`J215-C2`, `J215-C3`).
                          afterAcquire.andThen {
                            val teardownStep: Unit < Async = naturalExit match
                              case NaturalExitOutcome.HandledAsBusy |
                                  NaturalExitOutcome.HandledAsIdle =>
                                ()
                              case NaturalExitOutcome.AlreadyTearingDown =>
                                // Session already exited naturally while teardown began -> run hook only.
                                Abort
                                  .run[Throwable](hooks.beforeTeardownComplete(slotId))
                                  .unit
                              case NaturalExitOutcome.NotNatural =>
                                val runStop: Unit < Async = teardownMode match
                                  case TeardownMode.ForcedKill =>
                                    Abort
                                      .run[Throwable](Sync.defer(session.kill()))
                                      .unit
                                      .andThen(sessionExited.await)
                                  case TeardownMode.Graceful =>
                                    teardownGraceful(session, sessionExited)
                                Abort
                                  .run[Throwable](
                                    runStop.andThen(hooks.beforeTeardownComplete(slotId))
                                  )
                                  .unit
                            teardownStep
                          }
                        }
                  end match
                }

              val finalizeSlot: Unit < Sync =
                atomic {
                  val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
                  naturalExit match
                    case NaturalExitOutcome.HandledAsBusy =>
                      // `ExitedWhileBusy` owns cleanup/reap until `runInvocation` completes.
                      ()
                    case NaturalExitOutcome.HandledAsIdle =>
                      // `onSlotNaturalExit` already transitioned `Live -> Empty` and discharged reap.
                      exitComplete.completeDiscard(())
                    case NaturalExitOutcome.NotNatural | NaturalExitOutcome.AlreadyTearingDown =>
                      slotRt.sessionState match
                        case SlotSessionState.Spawning(g, c, _, _, _) if g == gen =>
                          slotRt.sessionState = SlotSessionState.Empty(g, c)
                        case SlotSessionState.Live(g, c, _, _, _, _) if g == gen =>
                          slotRt.sessionState = SlotSessionState.Empty(g, c)
                        case SlotSessionState.TearingDown(g, c, _) if g == gen =>
                          slotRt.sessionState = SlotSessionState.Empty(g, c)
                        case _ => ()
                      synchronized(startupFailure) match
                        case Some(cause) =>
                          onSlotHandshakeFailedLocked(slotId, gen, cause, out)
                        case None =>
                          onSlotTeardownFinishedLocked(slotId, gen, out)
                      exitComplete.completeDiscard(())
                  end match
                  out.toVector
                }.map(runEffects)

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
      case SlotSessionState.Live(g, _, _, _, _, None) if g == gen => true
      case _ => false
    if !isCurrentLive then ()
    else
      val now = clock.nowWorkerTime
      val lane = open.lanes(slotId.value)
      val (readySup, _) = lane.supervisor.step(SupervisorEvent.HandshakeOk(now))
      lane match
        case LiveLane.Member(_, _, _) =>
          val nextOrder = open.nextCreditOrder.next
          open.nextCreditOrder = nextOrder
          val credit = ReadyCredit(slotId, gen, nextOrder)
          open.lanes = open.lanes.updated(
            slotId.value,
            LiveLane.Member(readySup, now, LiveSlotActivity.Ready(credit))
          )
          reconcileLocked(open, now, out)
        case LiveLane.Outside(_) =>
          open.lanes = open.lanes.updated(slotId.value, LiveLane.Outside(readySup))
          open.resize match
            case ResizePhase.Growing(c, JoinPhase.Preparing, lastResizedAt) if c == slotId =>
              open.resize = ResizePhase.Growing(c, JoinPhase.ReadyForPublish(gen), lastResizedAt)
              reconcileLocked(open, now, out)
            case _ =>
              out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.Graceful)
      end match
    end if
  end onSlotHandshakeOkLocked

  private def onSlotHandshakeFailedLocked(
      slotId: SlotId,
      gen: SessionGeneration,
      cause: Throwable,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    if slotRuntimes(slotId.value).sessionState.currentGeneration != gen then ()
    else
      val now = clock.nowWorkerTime
      phase match
        case open: LivePoolPhase.Open =>
          val lane = open.lanes(slotId.value)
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
              val err: ManagedPoolError =
                if failedSup.state == SupervisorState.Escalated then
                  ManagedPoolError.RestartBudgetExhausted
                else ManagedPoolError.Failed(cause)
              failWaitingOnStartupLocked(open, slotId, failedSup, err, now, out)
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
      err: ManagedPoolError,
      now: WorkerTime,
      out: scala.collection.mutable.ArrayBuffer[SideEffect]
  )(using AllowUnsafe): Unit =
    dispatch match
      case DispatchPolicy.FirstAvailable if failedSup.state == SupervisorState.Idle =>
        // Temporary startup failure charges only the single head live pending call in priority order!
        val headOpt = (open.interactive.toVector ++ open.batch.toVector).iterator
          .flatMap(open.work.get)
          .find(_.state.isInstanceOf[WorkLifecycle.Queued])
        headOpt.foreach { entry =>
          if entry.settle(Result.fail(err)) then
            open.work = open.work - entry.id
            removeTierLocked(open, entry.id)
            val _ = promoteWaitersLocked(open, now, out)
        }
      case _ =>
        val memberCount = open.lanes.count(_.isInstanceOf[LiveLane.Member])
        val targets = (open.interactive.toVector ++ open.batch.toVector).flatMap(open.work.get)
        targets.foreach { entry =>
          entry.state match
            case WorkLifecycle.Queued(ownerOpt, _)
                if ownerOpt.contains(slotId) || (ownerOpt.isEmpty && memberCount == 1) =>
              if entry.settle(Result.fail(err)) then
                open.work = open.work - entry.id
                removeTierLocked(open, entry.id)
            case _ => ()
        }
        val _ = promoteWaitersLocked(open, now, out)

  private def onSlotNaturalExit(slotId: SlotId, gen: SessionGeneration): NaturalExitOutcome < Sync =
    atomic {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      val now = clock.nowWorkerTime
      val slotRt = slotRuntimes(slotId.value)
      val outcome: NaturalExitOutcome = slotRt.sessionState match
        case SlotSessionState.Live(g, c, _, _, _, Some(active)) if g == gen =>
          // Exit arrived before final reply! Keep active invocation alive to return buffered reply (R613).
          slotRt.sessionState = SlotSessionState.ExitedWhileBusy(g, c, active)
          NaturalExitOutcome.HandledAsBusy
        case SlotSessionState.Live(g, c, _, _, _, None) if g == gen =>
          slotRt.sessionState = SlotSessionState.Empty(g, c)
          phase match
            case open: LivePoolPhase.Open =>
              val lane = open.lanes(slotId.value)
              // Definitely refuse any in-flight reservation for this dead session before backoff/respawn (`J215-5`).
              lane match
                case LiveLane.Member(_, _, LiveSlotActivity.Reserved(resId)) =>
                  open.reservations.get(resId).foreach { res =>
                    open.reservations = open.reservations - resId
                    open.work.get(res.workId).foreach { w =>
                      w.state match
                        case WorkLifecycle.Reserved(rid, submittedAt) if rid == resId =>
                          w.state = WorkLifecycle.Queued(ownerLocked(open, w.request), submittedAt)
                        case _ => ()
                    }
                  }
                case _ => ()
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
              onReapCompletedLocked(stopping, slotId)
            case LivePoolPhase.Stopped => ()
          end match
          NaturalExitOutcome.HandledAsIdle
        case SlotSessionState.TearingDown(g, _, _) if g == gen =>
          // Teardown already took over concurrently (`J215-C3`): let `finalizeSlot` discharge teardown/reap!
          NaturalExitOutcome.AlreadyTearingDown
        case _ =>
          NaturalExitOutcome.AlreadyTearingDown
      (outcome, out.toVector)
    }.map { (outcome, effects) =>
      runEffects(effects).andThen(outcome)
    }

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
              // Clears `Draining(fencedReq)` -> `Cold` only now that process exit is confirmed (`J215-C5`)!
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
          end match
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

  // --- Reservation Execution & Duplicate/Refusal Handling (J215-5, J215-C8) ---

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

  /** Exposed `private[actors]` so white-box race tests can deliver a duplicate or stale reservation
    * command deterministically (`J215-5`).
    */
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
        atomic {
          val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
          val now = clock.nowWorkerTime
          val slotRt = slotRuntimes(res.slot.value)
          val decision: ReserveDecision = phase match
            case open: LivePoolPhase.Open =>
              // Already-settled / duplicate reservation ID -> IGNORE without false refusal (`J215-5`)!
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
                    case s: SlotSessionState.TearingDown =>
                      slotRt.sessionState = s.copy(consumed = res.credit.order)
                    case SlotSessionState.Closed => ()
                end if

                val lane = open.lanes(res.slot.value)
                (freshValid && revisionValid, slotRt.sessionState, lane) match
                  case (
                        true,
                        live @ SlotSessionState.Live(gen, _, session, _, _, None),
                        m @ LiveLane.Member(sup, _, LiveSlotActivity.Reserved(rid))
                      ) if rid == res.id && sup.state.isInstanceOf[SupervisorState.Ready] =>
                    if expiredDeadline(work.deadline) || work.state == WorkLifecycle.Settled then
                      open.reservations = open.reservations - res.id
                      open.work = open.work - work.id
                      removeTierLocked(open, work.id)
                      if work.settle(Result.fail(ManagedPoolError.Expired(ExpiryPhase.Queued))) then
                        recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Queued))
                      val nextOrder = open.nextCreditOrder.next
                      open.nextCreditOrder = nextOrder
                      open.lanes = open.lanes.updated(
                        res.slot.value,
                        m.copy(activity =
                          LiveSlotActivity.Ready(ReadyCredit(res.slot, gen, nextOrder))
                        )
                      )
                      val _ = promoteWaitersLocked(open, now, out)
                      reconcileLocked(open, now, out)
                      ReserveDecision.ExpiredBeforeStart
                    else
                      val callId = slotRt.nextCallId
                      slotRt.nextCallId = callId.next
                      val (busySup, _) =
                        sup.step(SupervisorEvent.CallArrived(callId, work.priority, now))
                      val submittedAt = work.state match
                        case WorkLifecycle.Reserved(_, sub) => sub
                        case _ => now
                      open.reservations = open.reservations - res.id
                      removeTierLocked(open, work.id)
                      work.state = WorkLifecycle.Running(res.slot, now)
                      val active =
                        new ActiveInvocation(callId, work, new SharedSignal[Boolean], None)
                      slotRt.sessionState = live.copy(active = Some(active))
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
                    handleDefiniteRefusalLocked(open, res.id, now, out)
                    ReserveDecision.Refused
                end match
            case _ => ReserveDecision.Ignore
          (decision, out.toVector)
        }
      )
      .map { (decision, effects) =>
        runEffects(effects).andThen {
          decision match
            case ReserveDecision.Invoke(session, gen, callId, active) =>
              runInvocation(res.slot, gen, callId, session, active)
            case _ => ()
        }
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
        work.state match
          case WorkLifecycle.Reserved(rid, submittedAt) if rid == reservationId =>
            val refreshedOwner = ownerLocked(open, work.request)
            work.state = WorkLifecycle.Queued(refreshedOwner, submittedAt)
          case _ => ()
      }
      open.lanes(res.slot.value) match
        case m @ LiveLane.Member(_, _, LiveSlotActivity.Reserved(rid)) if rid == reservationId =>
          val slotRt = slotRuntimes(res.slot.value)
          slotRt.sessionState match
            case SlotSessionState.Live(gen, _, _, _, _, None)
                if m.supervisor.state.isInstanceOf[SupervisorState.Ready] =>
              val nextOrder = open.nextCreditOrder.next
              open.nextCreditOrder = nextOrder
              open.lanes = open.lanes.updated(
                res.slot.value,
                m.copy(activity = LiveSlotActivity.Ready(ReadyCredit(res.slot, gen, nextOrder)))
              )
            case _ =>
              open.lanes =
                open.lanes.updated(res.slot.value, m.copy(activity = LiveSlotActivity.Cold))
        case _ => ()
      end match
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
    // Gate actual `session.invoke` on `active.startGate` so if shutdown or deadline expiry settled
    // `work` during dispatch side effects, ZERO adapter invocations occur (`J215-C8`).
    val invokeEffect: InvokeRace < Async =
      active.startGate.await.map {
        case false => InvokeRace.AbortedBeforeStart
        case true =>
          val callTimedOut = new SharedSignal[Unit]
          clock
            .schedule(spec.callTimeout.toKyoDuration)(
              Sync.Unsafe.defer(callTimedOut.completeDiscard(()))
            )
            .map { timer =>
              Sync.ensure(Sync.Unsafe.defer { val _ = timer.unsafe.interrupt() }) {
                Async.raceFirst(
                  Abort
                    .run[Throwable](session.invoke(callId, work.request))
                    .map(InvokeRace.Resulted(_)),
                  callTimedOut.await.andThen(InvokeRace.CallTimedOut)
                )
              }
            }
      }

    hooks.beforeStartGate(slotId).andThen {
      Fiber.initUnscoped(invokeEffect).map { invokeFiber =>
        atomic {
          active.task = Some(invokeFiber)
          val stillAuthorized = phase.isInstanceOf[LivePoolPhase.Open] &&
            work.state.isInstanceOf[WorkLifecycle.Running] &&
            !expiredDeadline(work.deadline) &&
            (slotRuntimes(slotId.value).sessionState match
              case SlotSessionState.Live(g, _, _, _, _, Some(a)) if g == gen && (a eq active) =>
                true
              case _ => false)
          active.startGate.completeDiscard(stillAuthorized)
        }.andThen(invokeFiber.getResult).map { fiberResult =>
          atomic {
            val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
            val now = clock.nowWorkerTime
            val slotRt = slotRuntimes(slotId.value)
            val startedAt = work.state match
              case WorkLifecycle.Running(_, s) => s
              case _ => now
            val wasAlreadySettled = work.state == WorkLifecycle.Settled
            val deadlineExpiredNow = expiredDeadline(work.deadline)

            val exitedBeforeReply = slotRt.sessionState match
              case SlotSessionState.ExitedWhileBusy(g, _, a) if g == gen && (a eq active) => true
              case _ => false

            // Clear active invocation on slot runtime.
            slotRt.sessionState match
              case live @ SlotSessionState.Live(g, _, _, _, _, Some(a))
                  if g == gen && (a eq active) =>
                slotRt.sessionState = live.copy(active = None)
              case SlotSessionState.ExitedWhileBusy(g, c, a) if g == gen && (a eq active) =>
                slotRt.sessionState = SlotSessionState.Empty(g, c)
              case _ => ()

            phase match
              case open: LivePoolPhase.Open =>
                open.work = open.work - work.id
                val lane = open.lanes(slotId.value)
                if wasAlreadySettled then
                  if exitedBeforeReply then
                    lane match
                      case LiveLane.Member(sup, _, _: LiveSlotActivity.Draining) =>
                        updateLaneSupervisorLocked(open, slotId, sup, LiveSlotActivity.Cold)
                        reconcileLocked(open, now, out)
                      case _ => ()
                else
                  fiberResult match
                    case Result.Success(InvokeRace.AbortedBeforeStart) =>
                      val err: ManagedPoolError =
                        if deadlineExpiredNow then ManagedPoolError.Expired(ExpiryPhase.Execution)
                        else
                          ManagedPoolError.Failed(
                            new RuntimeException("worker exited before invocation started")
                          )
                      if work.settle(Result.fail(err)) && deadlineExpiredNow then
                        recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Execution))
                      val reason =
                        if deadlineExpiredNow then "request deadline exceeded before invocation"
                        else "worker exited before invocation started"
                      val (nextSup, _) = lane.supervisor.step(
                        SupervisorEvent.WorkerCrashedOrTimedOut(
                          reason,
                          timedOut = deadlineExpiredNow,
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
                        out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.ForcedKill)
                      reconcileLocked(open, now, out)

                    case Result.Success(InvokeRace.Resulted(Result.Success(reply)))
                        if !deadlineExpiredNow =>
                      val _ = work.settle(Result.succeed(reply))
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
                          case SlotSessionState.Live(g, _, _, _, _, None) if g == gen => true
                          case _ => false
                        if liveStill && readySup.state.isInstanceOf[SupervisorState.Ready] then
                          val nextOrder = open.nextCreditOrder.next
                          open.nextCreditOrder = nextOrder
                          val credit = ReadyCredit(slotId, gen, nextOrder)
                          open.lanes = open.lanes.updated(
                            slotId.value,
                            LiveLane.Member(readySup, now, LiveSlotActivity.Ready(credit))
                          )
                        else
                          updateLaneSupervisorLocked(open, slotId, readySup, LiveSlotActivity.Cold)
                      end if
                      reconcileLocked(open, now, out)

                    case Result.Success(InvokeRace.Resulted(Result.Success(_))) =>
                      if work.settle(Result.fail(ManagedPoolError.Expired(ExpiryPhase.Execution)))
                      then
                        recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Execution))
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
                        out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.ForcedKill)
                      reconcileLocked(open, now, out)

                    case Result.Success(InvokeRace.CallTimedOut) =>
                      val err =
                        if deadlineExpiredNow then ManagedPoolError.Expired(ExpiryPhase.Execution)
                        else ManagedPoolError.TimedOut(spec.callTimeout)
                      val _ = work.settle(Result.fail(err))
                      if deadlineExpiredNow then
                        recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Execution))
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
                        out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.ForcedKill)
                      reconcileLocked(open, now, out)

                    case Result.Success(InvokeRace.Resulted(errRes)) =>
                      val cause =
                        errRes.failureOrPanic.getOrElse(new RuntimeException("worker failed"))
                      val err =
                        if deadlineExpiredNow then ManagedPoolError.Expired(ExpiryPhase.Execution)
                        else ManagedPoolError.Failed(cause)
                      val _ = work.settle(Result.fail(err))
                      if deadlineExpiredNow then
                        recordMeasureLocked(out, PoolEvent.DeadlineExpired(ExpiryPhase.Execution))
                      val reason = Option(cause.getMessage).getOrElse(cause.getClass.getSimpleName)
                      val (nextSup, _) = lane.supervisor.step(
                        SupervisorEvent.WorkerCrashedOrTimedOut(reason, timedOut = false, now = now)
                      )
                      val nextAct: LiveSlotActivity =
                        if exitedBeforeReply then LiveSlotActivity.Cold
                        else LiveSlotActivity.Draining(work.request)
                      updateLaneSupervisorLocked(open, slotId, nextSup, nextAct)
                      if !exitedBeforeReply then
                        out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.ForcedKill)
                      reconcileLocked(open, now, out)

                    case errRes =>
                      val cause =
                        errRes.failureOrPanic.getOrElse(new RuntimeException("worker interrupted"))
                      val _ = work.settle(Result.fail(ManagedPoolError.Failed(cause)))
                      if !exitedBeforeReply then
                        out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.ForcedKill)
                      reconcileLocked(open, now, out)
                  end match
                end if
              case stopping: LivePoolPhase.Stopping =>
                val _ = work.settle(Result.fail(ManagedPoolError.Stopping))
                if exitedBeforeReply then onReapCompletedLocked(stopping, slotId)
              case LivePoolPhase.Stopped =>
                val _ = work.settle(Result.fail(ManagedPoolError.Stopping))
            end match
            out.toVector
          }.map(runEffects)
        }
      }
    }
  end runInvocation

  // --- Idempotent Atomic Shutdown (J215-4, J215-C1) ---

  private def sealShutdownStep: (Option[SharedSignal[Unit]], Vector[SideEffect]) < Sync =
    atomic {
      val out = scala.collection.mutable.ArrayBuffer.empty[SideEffect]
      phase match
        case LivePoolPhase.Stopped =>
          (None, Vector.empty)
        case stopping: LivePoolPhase.Stopping =>
          (Some(stopping.done), Vector.empty)
        case open: LivePoolPhase.Open =>
          open.wakeTimer.foreach { f =>
            val _ = f.unsafe.interrupt()
          }
          open.wakeTimer = None
          // Atomically settle EVERY blocked waiter, queued, reserved, AND running caller with Stopping (J215-4)!
          open.blocked.foreach { waiter =>
            val _ = waiter.settle(Result.fail(ManagedPoolError.Stopping))
          }
          open.work.values.foreach { entry =>
            val _ = entry.settle(Result.fail(ManagedPoolError.Stopping))
          }
          // Cancel any unstarted `PendingLaunch` immediately so it never enters `pendingReap` (`J215-C1`).
          slotRuntimes.foreach { rt =>
            rt.sessionState match
              case SlotSessionState.PendingLaunch(g, c, _, exitComplete) =>
                rt.sessionState = SlotSessionState.Empty(g, c)
                exitComplete.completeDiscard(())
              case _ => ()
          }
          // Identify every slot that has a live owner fiber or active session to reap!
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
                out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.Graceful)
              case SlotSessionState.Live(gen, _, _, _, _, activeOpt) =>
                activeOpt.foreach { a =>
                  a.startGate.completeDiscard(false)
                  a.task.foreach { f =>
                    val _ = f.unsafe.interrupt()
                  }
                }
                out += SideEffect.RequestTeardown(slotId, gen, TeardownMode.Graceful)
              case SlotSessionState.ExitedWhileBusy(_, _, active) =>
                active.startGate.completeDiscard(false)
                active.task.foreach { f =>
                  val _ = f.unsafe.interrupt()
                }
              case _ => ()
            end match
          }
          (if toReap.isEmpty then None else Some(done), out.toVector)
      end match
    }

  /** Synchronous release entry point for `Scope.acquireRelease` so scope exit always seals the pool
    * and launches teardown effects cleanly even when callers omit explicit `pool.shutdown`.
    */
  private[actors] def triggerShutdownSync: Unit < Sync =
    sealShutdownStep.map((_, effects) => runEffects(effects))

  /** Synchronous seal helper for cross-platform white-box tests gating `measure` before `SpawnSlot`
    * (`J215-C1`).
    */
  private[actors] def sealShutdownNowForTest(): Unit =
    synchronized {
      phase match
        case open: LivePoolPhase.Open =>
          open.wakeTimer.foreach { f =>
            val _ = f.unsafe.interrupt()
          }
          open.wakeTimer = None
          open.blocked.foreach { waiter =>
            val _ = waiter.settle(Result.fail(ManagedPoolError.Stopping))
          }
          open.work.values.foreach { entry =>
            val _ = entry.settle(Result.fail(ManagedPoolError.Stopping))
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
          if toReap.isEmpty then phase = LivePoolPhase.Stopped
          else phase = LivePoolPhase.Stopping(toReap, new SharedSignal[Unit])
        case _ => ()
    }

  def shutdown: Unit < Async =
    sealShutdownStep.map { (doneOpt, effects) =>
      runEffects(effects).andThen {
        doneOpt match
          case None => ()
          case Some(done) =>
            Fiber.initUnscoped(done.await).map(_.uninterruptible.map(_.get))
      }
    }

  /** Internal helper for white-box tests verifying stale readiness events after rollback/shutdown.
    */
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
