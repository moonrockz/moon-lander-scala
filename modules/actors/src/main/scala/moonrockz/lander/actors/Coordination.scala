package moonrockz.lander.actors

import kyo.*

enum CoordinationError:
  case EmptyBranches
  case InvalidBranchId(input: String, rule: BranchIdRule)
  case DuplicateBranch(id: BranchId)
  case NonPositiveFanOutLimit(value: Int)
  case NonPositiveQuorum(value: Int)
  case QuorumExceedsBranches(required: QuorumCount, available: Int)

enum BranchIdRule:
  case Empty, TooLong, InvalidUnicode
  case ControlCharacter(character: Char)

opaque type BranchId = String
object BranchId:
  def parse(input: String): Result[CoordinationError, BranchId] =
    def invalid(rule: BranchIdRule) = Result.fail(CoordinationError.InvalidBranchId(input, rule))
    if input.isEmpty then invalid(BranchIdRule.Empty)
    else if input.codePointCount(0, input.length) > 128 then invalid(BranchIdRule.TooLong)
    else
      @scala.annotation.tailrec
      def parseAt(i: Int): Result[CoordinationError, BranchId] =
        if i >= input.length then Result.succeed(input)
        else
          val c = input.codePointAt(i)
          if c < 32 || c == 127 then invalid(BranchIdRule.ControlCharacter(c.toChar))
          else if c >= 0xd800 && c <= 0xdfff then invalid(BranchIdRule.InvalidUnicode)
          else parseAt(i + Character.charCount(c))
      parseAt(0)
  private[actors] def partition(i: Int): BranchId = i.toString
  extension (id: BranchId) def text: String = id
end BranchId

opaque type FanOutLimit = Int
object FanOutLimit:
  /** Permit all supplied branches to run concurrently. */
  val all: FanOutLimit = Int.MaxValue
  val one: FanOutLimit = 1
  def of(n: Int): Result[CoordinationError, FanOutLimit] =
    if n > 0 then Result.succeed(n) else Result.fail(CoordinationError.NonPositiveFanOutLimit(n))
  extension (limit: FanOutLimit) def value: Int = limit

opaque type QuorumCount = Int
object QuorumCount:
  def of(n: Int): Result[CoordinationError, QuorumCount] =
    if n > 0 then Result.succeed(n) else Result.fail(CoordinationError.NonPositiveQuorum(n))
  extension (count: QuorumCount) def value: Int = count

enum CompletionPolicy:
  case All, FirstSuccessful, BestEffort
  case Quorum(count: QuorumCount)

enum GatherStatus:
  case Satisfied, Failed, Expired, Cancelled

enum BranchOutcome[+E, +A]:
  case Succeeded(value: A)
  case Failed(error: E)
  case Defect(cause: Throwable)
  case Expired, Cancelled

final case class Branch[Q](id: BranchId, payload: Q)
final case class BranchEntry[E, A](id: BranchId, outcome: BranchOutcome[E, A])
final case class GatherReport[E, A](status: GatherStatus, entries: Vector[BranchEntry[E, A]]):
  /** Whether the chosen completion policy was met. */
  def isSatisfied: Boolean = status == GatherStatus.Satisfied

  /** The first success in submission order. */
  def firstSuccess: Option[(BranchId, A)] =
    entries.collectFirst { case BranchEntry(id, BranchOutcome.Succeeded(a)) => id -> a }
  def succeeded: Vector[(BranchId, A)] =
    entries.collect { case BranchEntry(id, BranchOutcome.Succeeded(a)) => id -> a }

final case class MapReduceReport[E, A, B](report: GatherReport[E, A], reduced: B):
  /** Whether the underlying gather met its policy. */
  def isSatisfied: Boolean = report.isSatisfied

trait Coordinator:
  /** The branch effect receives the very same monotonic deadline for each call. */
  def gather[Q, E, A](
      branches: Vector[Branch[Q]],
      limit: FanOutLimit = FanOutLimit.all,
      policy: CompletionPolicy = CompletionPolicy.All,
      deadline: Option[Clock.Deadline] = None
  )(
      invoke: (Branch[Q], Option[Clock.Deadline]) => Result[E, A] < Async
  ): GatherReport[E, A] < (Async & Abort[CoordinationError])

  /** Pass successful rows to the pure reducer in original index order, retaining all outcomes. */
  final def mapReduce[Q, E, A, B](
      partitions: Vector[Q],
      limit: FanOutLimit = FanOutLimit.all,
      policy: CompletionPolicy = CompletionPolicy.All,
      deadline: Option[Clock.Deadline] = None
  )(
      run: (Int, Q, Option[Clock.Deadline]) => Result[E, A] < Async
  )(reduce: Vector[(Int, A)] => B): MapReduceReport[E, A, B] < (Async & Abort[CoordinationError]) =
    val branches =
      partitions.indices.map(i => Branch(BranchId.partition(i), i -> partitions(i))).toVector
    gather(branches, limit, policy, deadline)((b, d) => run(b.payload._1, b.payload._2, d)).map {
      report =>
        val rows = report.entries.zipWithIndex.collect {
          case (BranchEntry(_, BranchOutcome.Succeeded(a)), i) => i -> a
        }
        MapReduceReport(report, reduce(rows))
    }
  end mapReduce
end Coordinator

private[actors] object Deadlines:
  def remaining(deadline: Option[Clock.Deadline]): Duration < Sync =
    deadline.fold[Duration < Sync](Duration.Infinity)(_.timeLeft)

private[actors] trait LocalCoordinator extends Coordinator:
  def gather[Q, E, A](
      branches: Vector[Branch[Q]],
      limit: FanOutLimit,
      policy: CompletionPolicy,
      deadline: Option[Clock.Deadline]
  )(
      invoke: (Branch[Q], Option[Clock.Deadline]) => Result[E, A] < Async
  ): GatherReport[E, A] < (Async & Abort[CoordinationError]) = Sync.defer {
    import GatherEvent.*
    Abort.get(GatherState.create[E, A](branches.map(_.id), policy, limit)).map { initial =>
      Scope.run {
        type Completion = Option[(BranchId, GatherEvent[E, A])]
        Channel.init[Completion](Int.MaxValue).map { events =>
          def emit(event: Completion) = Abort.run[Closed](events.offerDiscard(event)).unit
          def run(id: BranchId): Unit < Async =
            Deadlines.remaining(deadline).map { left =>
              if left == Duration.Zero then emit(None)
              else
                Abort
                  .run[Throwable](Sync.defer(invoke(branches(initial.index(id)), deadline)))
                  .map { result =>
                    val event = result.foldError(
                      _.fold(
                        value => BranchSucceeded(id, value),
                        error => BranchFailed(id, error),
                        cause => BranchDefect(id, cause)
                      ),
                      e => BranchDefect(id, e.failureOrPanic)
                    )
                    Deadlines
                      .remaining(deadline)
                      .map(t => emit(if t == Duration.Zero then None else Some(id -> event)))
                  }
            }

          // Only the driver writes the registry. Broadcast before Scope joins any one child,
          // since a finalizer may need another sibling to receive its interruption first.
          var active = Map.empty[BranchId, Fiber[Unit, Any]]
          def launch(id: BranchId): Unit < (Scope & Sync) =
            Fiber.init(run(id)).ensureMap { child => active = active.updated(id, child) }
          def interruptAll: Unit < Sync =
            Sync.defer {
              // Request cancellation in submission order on both policy and external exits.
              if active.isEmpty then ()
              else Kyo.foreachDiscard(branches.flatMap(b => active.get(b.id)))(_.interrupt)
            }
          def loop(state: GatherState[E, A], event: GatherEvent[E, A])
              : GatherReport[E, A] < (Scope & Async) =
            val (next, actions) = state.step(event)
            if next.isSettled then next.report
            else
              Kyo
                .foreachDiscard(actions) {
                  case GatherAction.Launch(id) => launch(id)
                  case _ => ()
                }
                .andThen(Abort.run[Closed](events.take))
                .map { received =>
                  received.getOrElse(None) match
                    case None => loop(next, DeadlineReached)
                    case Some((id, reply)) =>
                      active -= id
                      loop(next, reply)
                }
            end if
          end loop

          Deadlines.remaining(deadline).map { left =>
            if left == Duration.Zero then initial.step(DeadlineReached)._1.report
            else
              val alarm = deadline.fold[Unit < (Scope & Sync)](()) { d =>
                Fiber.init(d.timeLeft.map(t => Async.sleep(t).andThen(emit(None)))).unit
              }
              Sync.ensure(interruptAll)(alarm.andThen(loop(initial, Start)))
          }
        }
      }
    }
  }
end LocalCoordinator
