package moonrockz.lander.actors

import kyo.Result

/** One input to a scatter-gather plan. Only active branches may submit outcomes. */
enum GatherEvent[+E, +A]:
  case Start, DeadlineReached, CancelRequested
  case BranchSucceeded(id: BranchId, value: A)
  case BranchFailed(id: BranchId, error: E)
  case BranchDefect(id: BranchId, cause: Throwable)
  case BranchExpired(id: BranchId)
  case BranchCancelled(id: BranchId)

/** Ordered commands for a driver. Cancellation precedes completion. */
enum GatherAction:
  case Launch(id: BranchId)
  case CancelActive(ids: Vector[BranchId])
  case Complete(status: GatherStatus)

/** A reusable immutable plan. The prefix before the cursor contains only active or finished rows.
  */
final class GatherState[E, A] private (
    plan: GatherState.Plan,
    cursor: Int,
    done: Map[BranchId, BranchOutcome[E, A]],
    successes: Int,
    loss: GatherState.Loss,
    settlement: Option[GatherState.Settlement]
):
  import GatherState.*
  import GatherEvent.*
  import GatherAction.*

  private[actors] def index(id: BranchId): Int = plan.positions(id)

  /** True after a Complete action. Later events have no effect. */
  def isSettled: Boolean = settlement.isDefined

  /** Snapshot in submission order. Unfinished work projects as cancelled before settlement. */
  def report: GatherReport[E, A] =
    val end = settlement.getOrElse(Settlement(GatherStatus.Cancelled, BranchOutcome.Cancelled))
    GatherReport(end.status, plan.ids.map(id => BranchEntry(id, done.getOrElse(id, end.rest))))

  /** Advance without changing this snapshot. Unrecognized, duplicate and late replies are inert. */
  def step(event: GatherEvent[E, A]): (GatherState[E, A], Vector[GatherAction]) =
    if isSettled then (this, Vector.empty)
    else
      event match
        case Start => refill
        case CancelRequested => settle(GatherStatus.Cancelled)
        case DeadlineReached =>
          settle(
            if plan.best then GatherStatus.Satisfied else GatherStatus.Expired,
            BranchOutcome.Expired
          )
        case BranchSucceeded(id, value) => record(id, BranchOutcome.Succeeded(value))
        case BranchFailed(id, error) => record(id, BranchOutcome.Failed(error))
        case BranchDefect(id, cause) => record(id, BranchOutcome.Defect(cause))
        case BranchExpired(id) => record(id, BranchOutcome.Expired)
        case BranchCancelled(id) => record(id, BranchOutcome.Cancelled)

  private def refill: (GatherState[E, A], Vector[GatherAction]) =
    val free = plan.width - (cursor - done.size)
    val next = cursor + free.min(plan.ids.size - cursor)
    if next == cursor then (this, Vector.empty)
    else
      val commands = Vector.tabulate(next - cursor)(i => Launch(plan.ids(cursor + i)))
      (new GatherState(plan, next, done, successes, loss, None), commands)

  private def settle(
      status: GatherStatus,
      rest: BranchOutcome[Nothing, Nothing] = BranchOutcome.Cancelled
  ): (GatherState[E, A], Vector[GatherAction]) =
    val active = plan.ids.iterator.take(cursor).filterNot(done.contains).toVector
    val end = Complete(status)
    val actions = if active.isEmpty then Vector(end) else Vector(CancelActive(active), end)
    (new GatherState(plan, cursor, done, successes, loss, Some(Settlement(status, rest))), actions)

  private def record(
      id: BranchId,
      outcome: BranchOutcome[E, A]
  ): (GatherState[E, A], Vector[GatherAction]) =
    if !plan.positions.get(id).exists(_ < cursor) || done.contains(id) then (this, Vector.empty)
    else
      val (wins, reason) = outcome match
        case BranchOutcome.Succeeded(_) => (successes + 1, loss)
        case BranchOutcome.Failed(_) | BranchOutcome.Defect(_) => (successes, Loss.Failure)
        case BranchOutcome.Expired if loss != Loss.Failure => (successes, Loss.Expiry)
        case _ => (successes, loss)
      val next = new GatherState(plan, cursor, done.updated(id, outcome), wins, reason, None)
      val remaining = plan.ids.size - done.size - 1
      if wins >= plan.required || (plan.best && remaining == 0) then
        next.settle(GatherStatus.Satisfied)
      else if !plan.best && wins + remaining < plan.required then
        next.settle(if reason == Loss.Expiry then GatherStatus.Expired else GatherStatus.Failed)
      else next.refill
end GatherState

object GatherState:
  private enum Loss:
    case NoneYet, Expiry, Failure
  final private case class Settlement(status: GatherStatus, rest: BranchOutcome[Nothing, Nothing])
  final private case class Plan(
      ids: Vector[BranchId],
      positions: Map[BranchId, Int],
      width: Int,
      required: Int,
      best: Boolean
  )

  /** Validate before launch, retaining the first repeated identity in encounter order. */
  def create[E, A](
      ids: Vector[BranchId],
      policy: CompletionPolicy,
      limit: FanOutLimit
  ): Result[CoordinationError, GatherState[E, A]] =
    if ids.isEmpty then Result.fail(CoordinationError.EmptyBranches)
    else
      @scala.annotation.tailrec
      def index(
          i: Int,
          positions: Map[BranchId, Int]
      ): Result[CoordinationError, GatherState[E, A]] =
        if i < ids.size then
          val id = ids(i)
          if positions.contains(id) then Result.fail(CoordinationError.DuplicateBranch(id))
          else index(i + 1, positions.updated(id, i))
        else
          def initial(required: Int): Result[CoordinationError, GatherState[E, A]] =
            val plan = Plan(
              ids,
              positions,
              limit.value.min(ids.size),
              required,
              policy == CompletionPolicy.BestEffort
            )
            Result.succeed(new GatherState(plan, 0, Map.empty, 0, Loss.NoneYet, None))
          policy match
            case CompletionPolicy.Quorum(k) if k.value > ids.size =>
              Result.fail(CoordinationError.QuorumExceedsBranches(k, ids.size))
            case CompletionPolicy.Quorum(k) => initial(k.value)
            case CompletionPolicy.FirstSuccessful => initial(1)
            case _ => initial(ids.size)
      index(0, Map.empty)
end GatherState
