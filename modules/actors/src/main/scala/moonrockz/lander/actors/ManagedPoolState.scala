package moonrockz.lander.actors

import scala.collection.immutable.Queue

/** Single-use ready credit tied to a logical slot, session generation, and monotonic offer order.
  */
final private[actors] case class ReadyCredit(
    slot: SlotId,
    generation: SessionGeneration,
    order: CreditOrder
) derives CanEqual:
  def isFreshFor(
      expectedSlot: SlotId,
      currentGeneration: SessionGeneration,
      lastConsumed: CreditOrder
  ): Boolean =
    slot == expectedSlot && generation == currentGeneration && order.value > lastConsumed.value

/** Single authoritative reservation record referenced by `ReservationId` from both work and slot
  * states (`J215-1`, `J215-5`).
  */
final private[actors] case class Reservation(
    id: ReservationId,
    workId: WorkId,
    slot: SlotId,
    credit: ReadyCredit,
    revision: MembershipRevision
) derives CanEqual

private[actors] enum JoinPhase derives CanEqual:
  case Preparing
  case ReadyForPublish(generation: SessionGeneration)

private[actors] enum RetirePhase derives CanEqual:
  case DrainingSession
  case SlotOnly

/** At most one resize (growth or retirement) can be in progress at a time (`J215-1`). Joining and
  * leaving slots live exclusively here rather than as redundant lane tags.
  */
private[actors] enum ResizePhase derives CanEqual:
  case Steady(lastResizedAt: Option[WorkerTime])
  case Growing(candidate: SlotId, phase: JoinPhase, lastResizedAt: Option[WorkerTime])
  case Retiring(leaving: SlotId, phase: RetirePhase, lastResizedAt: Option[WorkerTime])

  def lastResizedAt: Option[WorkerTime]

private[actors] enum SlotActivity derives CanEqual:
  case Cold
  case Warming
  case Ready(credit: ReadyCredit)
  case Reserved(reservationId: ReservationId)
  case Running(workId: WorkId, startedAt: WorkerTime)

/** Authoritative per-slot controller view. Published `Membership` is derived strictly from
  * `Lane.Member` entries. Logical-slot `idleSince` lives on `Member` so earlier session retirement
  * (`Ready -> Cold`) never erases uninterrupted logical-slot inactivity (`J215-8`).
  */
private[actors] enum Lane derives CanEqual:
  case Outside(supervisor: WorkerSupervisor)
  case Member(supervisor: WorkerSupervisor, idleSince: WorkerTime, activity: SlotActivity)

  def supervisor: WorkerSupervisor

private[actors] enum WorkState derives CanEqual:
  case Queued(owner: Option[SlotId], submittedAt: WorkerTime)
  case Reserved(reservationId: ReservationId, submittedAt: WorkerTime)
  case Running(slot: SlotId, startedAt: WorkerTime)
  case Settled

/** Pure metadata for one admitted work item in `ManagedPoolState`. */
final private[actors] case class PureWorkItem[+K](
    id: WorkId,
    key: K,
    priority: CallPriority,
    state: WorkState
) derives CanEqual

/** Pure metadata for one blocked producer waiter in `ManagedPoolState`. */
final private[actors] case class PureWaiter[+K](
    id: WorkId,
    key: K,
    priority: CallPriority
) derives CanEqual

/** Authoritative top-level lifecycle of `ManagedPoolState` (`J215-1`, `J215-4`). */
private[actors] enum PoolPhase[+K] derives CanEqual:
  case Open(
      revision: MembershipRevision,
      resize: ResizePhase,
      lanes: Vector[Lane],
      work: Map[WorkId, PureWorkItem[K]],
      reservations: Map[ReservationId, Reservation],
      interactive: Queue[WorkId],
      batch: Queue[WorkId],
      blocked: Queue[PureWaiter[K]],
      nextWorkId: WorkId,
      nextCreditOrder: CreditOrder,
      nextReservationId: ReservationId,
      timerGen: TimerGeneration
  )
  case Stopping(pendingReap: Set[SlotId])
  case Stopped
end PoolPhase

/** Pure deterministic model of the `ManagedPool` controller state transitions. Verified with
  * `kyo-test-prop` laws before effect wiring (`J215-1`, `J215-4`, `J215-5`, `J215-8`).
  */
final private[actors] case class ManagedPoolState[K](
    sizing: PoolSizing,
    limits: QueueLimits,
    dispatch: DispatchPolicy[K],
    spec: WorkerSpec,
    phase: PoolPhase[K]
):
  /** Published membership derived strictly from authoritative `Lane.Member` entries. */
  def publishedMembership: Option[Membership] = phase match
    case open: PoolPhase.Open[K] =>
      val members = open.lanes.zipWithIndex.collect { case (_: Lane.Member, idx) =>
        SlotId.of(idx).getOrElse(SlotId.first)
      }
      members.headOption.map(h => Membership.fromNonEmpty(h, members.tail))
    case _ => None

  /** Pending count = exact number of `Queued` + `Reserved` work items (0 when not Open). */
  def pendingCount: Int = phase match
    case open: PoolPhase.Open[K] =>
      open.work.values.count { item =>
        item.state match
          case _: WorkState.Queued | _: WorkState.Reserved => true
          case _ => false
      }
    case _ => 0

  /** Waiting count = exact number of blocked producers (0 when not Open). */
  def waitingCount: Int = phase match
    case open: PoolPhase.Open[K] => open.blocked.length
    case _ => 0

  def ownerFor(key: K): Option[SlotId] =
    (dispatch, publishedMembership) match
      case (DispatchPolicy.FirstAvailable, _) => None
      case (DispatchPolicy.Keyed(hash, _), Some(membership)) =>
        sizing match
          case PoolSizing.Fixed(size) => Some(SlotId.fromPoolSlot(size, hash(key)))
          case PoolSizing.Elastic(_) => Some(membership.select(hash(key)))
      case _ => None

  def isKeyFenced(key: K): Boolean = (dispatch, phase) match
    case (DispatchPolicy.Keyed(_, sameKey), open: PoolPhase.Open[K])
        if open.revision.value > MembershipRevision.initial.value =>
      open.lanes.exists {
        case Lane.Member(_, _, SlotActivity.Reserved(resId)) =>
          open.reservations
            .get(resId)
            .flatMap(r => open.work.get(r.workId))
            .exists(w => sameKey(w.key, key))
        case Lane.Member(_, _, SlotActivity.Running(workId, _)) =>
          open.work.get(workId).exists(w => sameKey(w.key, key))
        case _ => false
      }
    case _ => false

  /** Admit a new work item or block it as a waiter according to `QueueLimits` and admission mode.
    */
  def submit(
      key: K,
      priority: CallPriority,
      allowWait: Boolean,
      now: WorkerTime
  ): (ManagedPoolState[K], ManagedPoolState.SubmitOutcome) =
    phase match
      case _: PoolPhase.Stopping[?] | PoolPhase.Stopped =>
        (this, ManagedPoolState.SubmitOutcome.Rejected(ManagedPoolError.Stopping))
      case open: PoolPhase.Open[K] =>
        val id = open.nextWorkId
        val nextId = id.next
        if pendingCount < limits.pending then
          val owner = ownerFor(key)
          val item = PureWorkItem(id, key, priority, WorkState.Queued(owner, now))
          val (nextI, nextB) = enqueueTier(open.interactive, open.batch, id, priority)
          val nextLanes = owner.fold(open.lanes)(touchIdle(open.lanes, _, now))
          val nextOpen = open.copy(
            lanes = nextLanes,
            work = open.work.updated(id, item),
            interactive = nextI,
            batch = nextB,
            nextWorkId = nextId
          )
          (copy(phase = nextOpen), ManagedPoolState.SubmitOutcome.Admitted(id))
        else if !allowWait || open.blocked.length >= limits.waiters then
          (this, ManagedPoolState.SubmitOutcome.Rejected(ManagedPoolError.Overloaded))
        else
          val waiter = PureWaiter(id, key, priority)
          val nextOpen = open.copy(
            blocked = open.blocked.enqueue(waiter),
            nextWorkId = nextId
          )
          (copy(phase = nextOpen), ManagedPoolState.SubmitOutcome.Blocked(id))
        end if

  /** Register a ready credit for a member slot only when its authoritative supervisor is `Ready`.
    */
  def offerReady(
      slot: SlotId,
      generation: SessionGeneration,
      supervisor: WorkerSupervisor,
      now: WorkerTime
  ): ManagedPoolState[K] =
    phase match
      case open: PoolPhase.Open[K] =>
        open.lanes(slot.value) match
          case Lane.Member(_, _, SlotActivity.Cold | SlotActivity.Warming)
              if supervisor.state.isInstanceOf[SupervisorState.Ready] =>
            val nextOrder = open.nextCreditOrder.next
            val credit = ReadyCredit(slot, generation, nextOrder)
            val updatedLane = Lane.Member(supervisor, now, SlotActivity.Ready(credit))
            copy(phase =
              open.copy(
                lanes = open.lanes.updated(slot.value, updatedLane),
                nextCreditOrder = nextOrder
              )
            )
          case _ => this
      case _ => this

  /** Clean session idle retirement (`Ready | Cold -> Cold`) preserves logical-slot `idleSince`
    * (`J215-8`) and refuses to overwrite active `Reserved`, `Running`, or `Warming` lanes
    * (`J215-C9`).
    */
  def sessionRetiredCleanly(
      slot: SlotId,
      supervisor: WorkerSupervisor
  ): ManagedPoolState[K] =
    phase match
      case open: PoolPhase.Open[K] =>
        if supervisor.state.isInstanceOf[SupervisorState.Busy] ||
          supervisor.state == SupervisorState.Starting
        then this
        else
          open.lanes(slot.value) match
            case Lane.Member(_, preservedIdleSince, SlotActivity.Ready(_) | SlotActivity.Cold) =>
              val updated = Lane.Member(supervisor, preservedIdleSince, SlotActivity.Cold)
              copy(phase = open.copy(lanes = open.lanes.updated(slot.value, updated)))
            case Lane.Outside(_) =>
              val updated = Lane.Outside(supervisor)
              val nextResize = open.resize match
                case ResizePhase.Retiring(leaving, _, lastResizedAt) if leaving == slot =>
                  ResizePhase.Steady(lastResizedAt)
                case other => other
              copy(phase =
                open.copy(
                  resize = nextResize,
                  lanes = open.lanes.updated(slot.value, updated)
                )
              )
            case _ => this
      case PoolPhase.Stopping(pendingReap) =>
        val remaining = pendingReap - slot
        copy(phase =
          if remaining.isEmpty then PoolPhase.Stopped else PoolPhase.Stopping(remaining)
        )
      case PoolPhase.Stopped => this

  /** Reserve a queued work item on an eligible ready slot, returning the single `Reservation`. */
  def reserveNext: (ManagedPoolState[K], Option[Reservation]) =
    phase match
      case open: PoolPhase.Open[K] =>
        val orderedIds = open.interactive.toVector ++ open.batch.toVector
        orderedIds.iterator
          .flatMap { wid =>
            open.work.get(wid).flatMap { item =>
              item.state match
                case WorkState.Queued(ownerOpt, submittedAt) =>
                  selectReadyLane(open, item, ownerOpt).map { (slot, credit) =>
                    val resId = open.nextReservationId
                    val reservation = Reservation(resId, wid, slot, credit, open.revision)
                    val lane = open.lanes(slot.value).asInstanceOf[Lane.Member]
                    val nextLane = lane.copy(activity = SlotActivity.Reserved(resId))
                    val nextItem = item.copy(state = WorkState.Reserved(resId, submittedAt))
                    val nextOpen = open.copy(
                      lanes = open.lanes.updated(slot.value, nextLane),
                      work = open.work.updated(wid, nextItem),
                      reservations = open.reservations.updated(resId, reservation),
                      nextReservationId = resId.next
                    )
                    (copy(phase = nextOpen), Some(reservation))
                  }
                case _ => None
            }
          }
          .nextOption()
          .getOrElse((this, None))
      case _ => (this, None)

  /** Transition a reserved item to `Running`, advancing `WorkerSupervisor` into `Busy`, releasing
    * its pending permit, and promoting the head blocked producer in one atomic checked step
    * (`J215-C9`).
    */
  def markRunning(
      reservationId: ReservationId,
      now: WorkerTime
  ): ManagedPoolState[K] =
    phase match
      case open: PoolPhase.Open[K] =>
        open.reservations.get(reservationId) match
          case None => this
          case Some(res) =>
            (open.work.get(res.workId), open.lanes(res.slot.value)) match
              case (
                    Some(item),
                    Lane.Member(sup, _, SlotActivity.Reserved(rid))
                  )
                  if rid == reservationId &&
                    item.state.isInstanceOf[WorkState.Reserved] &&
                    sup.state.isInstanceOf[SupervisorState.Ready] =>
                val callId = CallId.of(res.workId.value).getOrElse(CallId.first)
                val (busySup, _) =
                  sup.step(SupervisorEvent.CallArrived(callId, item.priority, now))
                val nextWork = open.work.updated(
                  res.workId,
                  item.copy(state = WorkState.Running(res.slot, now))
                )
                val (nextI, nextB) = removeWorkId(open.interactive, open.batch, res.workId)
                val nextLanes = open.lanes.updated(
                  res.slot.value,
                  Lane.Member(busySup, now, SlotActivity.Running(res.workId, now))
                )
                val base = open.copy(
                  lanes = nextLanes,
                  work = nextWork,
                  reservations = open.reservations - reservationId,
                  interactive = nextI,
                  batch = nextB
                )
                copy(phase = promoteWaiters(base, now))
              case _ => this
      case _ => this

  /** Definite refusal before invocation returns the item to `Queued` at its original queue position
    * and re-evaluates its current owner. Stale/duplicate refusals for unknown or already-running
    * `reservationId`s are ignored (`J215-5`).
    */
  def reservationRefused(reservationId: ReservationId): ManagedPoolState[K] =
    phase match
      case open: PoolPhase.Open[K] =>
        open.reservations.get(reservationId) match
          case None => this
          case Some(res) =>
            open.work.get(res.workId) match
              case Some(item) =>
                item.state match
                  case WorkState.Reserved(rid, submittedAt) if rid == reservationId =>
                    val refreshedOwner = ownerFor(item.key)
                    val nextWork = open.work.updated(
                      res.workId,
                      item.copy(state = WorkState.Queued(refreshedOwner, submittedAt))
                    )
                    val nextLanes = open.lanes(res.slot.value) match
                      case m @ Lane.Member(_, _, SlotActivity.Reserved(rid2))
                          if rid2 == reservationId =>
                        open.lanes.updated(res.slot.value, m.copy(activity = SlotActivity.Cold))
                      case _ => open.lanes
                    copy(phase =
                      open.copy(
                        lanes = nextLanes,
                        work = nextWork,
                        reservations = open.reservations - reservationId
                      )
                    )
                  case _ => this
              case None => this
      case _ => this

  /** Settle a `Running` item, advancing `WorkerSupervisor` out of `Busy` and issuing a fresh
    * `ReadyCredit` when the session remains healthy (`J215-C9`).
    */
  def finishRunning(
      workId: WorkId,
      now: WorkerTime
  ): ManagedPoolState[K] =
    phase match
      case open: PoolPhase.Open[K] =>
        open.work.get(workId) match
          case Some(item) =>
            item.state match
              case WorkState.Running(slot, _) =>
                val callId = CallId.of(workId.value).getOrElse(CallId.first)
                open.lanes(slot.value) match
                  case Lane.Member(sup, _, SlotActivity.Running(activeWid, _))
                      if activeWid == workId =>
                    val (readySup, _) = sup.step(SupervisorEvent.CallFinished(callId, now))
                    val (nextActivity, nextOrder) = readySup.state match
                      case _: SupervisorState.Ready =>
                        val ord = open.nextCreditOrder.next
                        (SlotActivity.Ready(ReadyCredit(slot, SessionGeneration.initial, ord)), ord)
                      case _ =>
                        (SlotActivity.Cold, open.nextCreditOrder)
                    val nextLanes = open.lanes.updated(
                      slot.value,
                      Lane.Member(readySup, now, nextActivity)
                    )
                    copy(phase =
                      open.copy(
                        lanes = nextLanes,
                        work = open.work - workId,
                        nextCreditOrder = nextOrder
                      )
                    )
                  case _ => this
                end match
              case _ => this
          case None => this
      case _ => this

  /** Cancel or expire a queued/reserved item or a blocked waiter, releasing its permit once and
    * promoting the next blocked producer if a pending slot opened.
    */
  def removePendingOrWaiter(workId: WorkId, now: WorkerTime): ManagedPoolState[K] =
    phase match
      case open: PoolPhase.Open[K] =>
        open.work.get(workId) match
          case Some(item) =>
            item.state match
              case _: WorkState.Queued =>
                val (nextI, nextB) = removeWorkId(open.interactive, open.batch, workId)
                val base = open.copy(
                  work = open.work - workId,
                  interactive = nextI,
                  batch = nextB
                )
                copy(phase = promoteWaiters(base, now))
              case WorkState.Reserved(resId, _) =>
                val (nextI, nextB) = removeWorkId(open.interactive, open.batch, workId)
                val nextLanes = open.reservations.get(resId).fold(open.lanes) { res =>
                  open.lanes(res.slot.value) match
                    case m @ Lane.Member(_, _, SlotActivity.Reserved(r)) if r == resId =>
                      open.lanes.updated(res.slot.value, m.copy(activity = SlotActivity.Cold))
                    case _ => open.lanes
                }
                val base = open.copy(
                  lanes = nextLanes,
                  work = open.work - workId,
                  reservations = open.reservations - resId,
                  interactive = nextI,
                  batch = nextB
                )
                copy(phase = promoteWaiters(base, now))
              case _ => this
          case None =>
            val nextBlocked = open.blocked.filterNot(_.id == workId)
            if nextBlocked.length == open.blocked.length then this
            else copy(phase = open.copy(blocked = nextBlocked))
      case _ => this

  /** Begin elastic growth for one `Outside` candidate slot when `ResizePhase` is `Steady`. */
  def beginGrowth(candidate: SlotId): ManagedPoolState[K] =
    phase match
      case open: PoolPhase.Open[K] =>
        (open.resize, open.lanes(candidate.value)) match
          case (ResizePhase.Steady(lastResizedAt), _: Lane.Outside) =>
            copy(phase =
              open.copy(resize = ResizePhase.Growing(candidate, JoinPhase.Preparing, lastResizedAt))
            )
          case _ => this
      case _ => this

  /** Publish a ready joining candidate into `Lane.Member`, bump `MembershipRevision`, and reassign
    * all unstarted `Queued` work items in one atomic step.
    */
  def publishGrowth(
      candidate: SlotId,
      generation: SessionGeneration,
      supervisor: WorkerSupervisor,
      now: WorkerTime
  ): ManagedPoolState[K] =
    phase match
      case open: PoolPhase.Open[K] =>
        open.resize match
          case ResizePhase.Growing(c, _, _)
              if c == candidate && supervisor.state.isInstanceOf[SupervisorState.Ready] =>
            val nextOrder = open.nextCreditOrder.next
            val credit = ReadyCredit(candidate, generation, nextOrder)
            val nextLanes = open.lanes.updated(
              candidate.value,
              Lane.Member(supervisor, now, SlotActivity.Ready(credit))
            )
            val nextRev = open.revision.next
            val nextBase = copy(phase =
              open.copy(
                revision = nextRev,
                resize = ResizePhase.Steady(Some(now)),
                lanes = nextLanes,
                nextCreditOrder = nextOrder
              )
            )
            nextBase.reassignQueuedOwners
          case _ => this
      case _ => this

  /** Remove an idle `Member` slot above `minimum`, bumping `MembershipRevision`, reassigning
    * unstarted work, and holding `ResizePhase.Retiring` until session exit completes (`J215-1`).
    */
  def beginRetirement(
      slot: SlotId,
      retirePhase: RetirePhase,
      now: WorkerTime
  ): ManagedPoolState[K] =
    phase match
      case open: PoolPhase.Open[K] =>
        val memberCount = open.lanes.count(_.isInstanceOf[Lane.Member])
        (open.resize, open.lanes(slot.value)) match
          case (
                ResizePhase.Steady(_),
                Lane.Member(sup, _, SlotActivity.Cold | _: SlotActivity.Ready)
              ) if memberCount > sizing.minimum.value =>
            val nextLanes = open.lanes.updated(slot.value, Lane.Outside(sup))
            val nextResize = retirePhase match
              case RetirePhase.DrainingSession =>
                ResizePhase.Retiring(slot, RetirePhase.DrainingSession, Some(now))
              case RetirePhase.SlotOnly =>
                ResizePhase.Steady(Some(now))
            val nextBase = copy(phase =
              open.copy(
                revision = open.revision.next,
                resize = nextResize,
                lanes = nextLanes
              )
            )
            nextBase.reassignQueuedOwners
          case _ => this
        end match
      case _ => this

  /** Seal pool shutdown atomically, returning EVERY blocked, queued, reserved, AND running work ID
    * that must be settled with `Stopping` (`J215-4`), plus every slot requiring session reap.
    */
  def sealShutdown: (ManagedPoolState[K], Vector[WorkId], Set[SlotId]) =
    phase match
      case open: PoolPhase.Open[K] =>
        val workIds = open.work.keys.toVector ++ open.blocked.map(_.id).toVector
        val activeSlots = open.lanes.zipWithIndex.collect {
          case (Lane.Member(_, _, act), idx) if act != SlotActivity.Cold =>
            SlotId.of(idx).getOrElse(SlotId.first)
        }.toSet
        val resizeSlot = open.resize match
          case ResizePhase.Growing(c, _, _) => Set(c)
          case ResizePhase.Retiring(l, RetirePhase.DrainingSession, _) => Set(l)
          case _ => Set.empty[SlotId]
        val pendingReap = activeSlots ++ resizeSlot
        val nextPhase =
          if pendingReap.isEmpty then PoolPhase.Stopped else PoolPhase.Stopping(pendingReap)
        (copy(phase = nextPhase), workIds, pendingReap)
      case _ => (this, Vector.empty, Set.empty)

  private def reassignQueuedOwners: ManagedPoolState[K] = phase match
    case open: PoolPhase.Open[K] =>
      val updatedWork = open.work.map { (wid, item) =>
        item.state match
          case WorkState.Queued(_, submittedAt) =>
            wid -> item.copy(state = WorkState.Queued(ownerFor(item.key), submittedAt))
          case _ => wid -> item
      }
      copy(phase = open.copy(work = updatedWork))
    case _ => this

  private def selectReadyLane(
      open: PoolPhase.Open[K],
      item: PureWorkItem[K],
      ownerOpt: Option[SlotId]
  ): Option[(SlotId, ReadyCredit)] =
    (dispatch, ownerOpt) match
      case (DispatchPolicy.Keyed(_, _), Some(owner)) =>
        if isKeyFenced(item.key) then None
        else
          open.lanes(owner.value) match
            case Lane.Member(_, _, SlotActivity.Ready(credit)) => Some((owner, credit))
            case _ => None
      case (DispatchPolicy.FirstAvailable, _) =>
        open.lanes.zipWithIndex
          .collect { case (Lane.Member(_, _, SlotActivity.Ready(credit)), idx) =>
            (SlotId.of(idx).getOrElse(SlotId.first), credit)
          }
          .minByOption(_._2.order.value)
      case _ => None

  private def promoteWaiters(open: PoolPhase.Open[K], now: WorkerTime): PoolPhase.Open[K] =
    val currentPending = open.work.values.count { item =>
      item.state match
        case _: WorkState.Queued | _: WorkState.Reserved => true
        case _ => false
    }
    if currentPending >= limits.pending || open.blocked.isEmpty then open
    else
      val (head, rest) = open.blocked.dequeue
      val owner = copy(phase = open).ownerFor(head.key)
      val item = PureWorkItem(head.id, head.key, head.priority, WorkState.Queued(owner, now))
      val (nextI, nextB) = enqueueTier(open.interactive, open.batch, head.id, head.priority)
      val nextLanes = owner.fold(open.lanes)(touchIdle(open.lanes, _, now))
      promoteWaiters(
        open.copy(
          lanes = nextLanes,
          work = open.work.updated(head.id, item),
          interactive = nextI,
          batch = nextB,
          blocked = rest
        ),
        now
      )
    end if
  end promoteWaiters

  private def enqueueTier(
      interactive: Queue[WorkId],
      batch: Queue[WorkId],
      id: WorkId,
      priority: CallPriority
  ): (Queue[WorkId], Queue[WorkId]) = priority match
    case CallPriority.Interactive => (interactive.enqueue(id), batch)
    case CallPriority.Batch => (interactive, batch.enqueue(id))

  private def removeWorkId(
      interactive: Queue[WorkId],
      batch: Queue[WorkId],
      id: WorkId
  ): (Queue[WorkId], Queue[WorkId]) =
    (interactive.filterNot(_ == id), batch.filterNot(_ == id))

  private def touchIdle(lanes: Vector[Lane], slot: SlotId, now: WorkerTime): Vector[Lane] =
    lanes(slot.value) match
      case m: Lane.Member => lanes.updated(slot.value, m.copy(idleSince = now))
      case _ => lanes
end ManagedPoolState

private[actors] object ManagedPoolState:
  enum SubmitOutcome derives CanEqual:
    case Admitted(workId: WorkId)
    case Blocked(workId: WorkId)
    case Rejected(error: ManagedPoolError)

  def init[K](
      sizing: PoolSizing,
      limits: QueueLimits,
      dispatch: DispatchPolicy[K],
      spec: WorkerSpec,
      now: WorkerTime
  ): ManagedPoolState[K] =
    val minCount = sizing.minimum.value
    val maxCount = sizing.maximum.value
    val lanes = Vector.tabulate(maxCount) { idx =>
      val sup = WorkerSupervisor.init(spec)
      if idx < minCount then Lane.Member(sup, now, SlotActivity.Cold)
      else Lane.Outside(sup)
    }
    ManagedPoolState(
      sizing = sizing,
      limits = limits,
      dispatch = dispatch,
      spec = spec,
      phase = PoolPhase.Open(
        revision = MembershipRevision.initial,
        resize = ResizePhase.Steady(None),
        lanes = lanes,
        work = Map.empty,
        reservations = Map.empty,
        interactive = Queue.empty,
        batch = Queue.empty,
        blocked = Queue.empty,
        nextWorkId = WorkId.first,
        nextCreditOrder = CreditOrder.initial,
        nextReservationId = ReservationId.first,
        timerGen = TimerGeneration.initial
      )
    )
  end init
end ManagedPoolState
