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
  case Empty, TooLong, ControlCharacter, InvalidUnicode

opaque type BranchId = String
object BranchId:
  def parse(input: String): Result[CoordinationError, BranchId] =
    def invalid(rule: BranchIdRule) = Result.fail(CoordinationError.InvalidBranchId(input, rule))
    if input.isEmpty then invalid(BranchIdRule.Empty)
    else if input.codePointCount(0, input.length) > 128 then invalid(BranchIdRule.TooLong)
    else if input.exists(c => c < ' ' || c == 127) then invalid(BranchIdRule.ControlCharacter)
    else
      @scala.annotation.tailrec
      def valid(i: Int): Boolean =
        if i >= input.length then true
        else
          val c = input.codePointAt(i)
          if c >= 0xd800 && c <= 0xdfff then false
          else valid(i + Character.charCount(c))
      if valid(0) then Result.succeed(input) else invalid(BranchIdRule.InvalidUnicode)
  private[actors] def partition(i: Int): BranchId = i.toString
  extension (id: BranchId) def text: String = id
end BranchId

opaque type FanOutLimit = Int
object FanOutLimit:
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
  case Satisfied, Failed, Expired

enum BranchOutcome[+E, +A]:
  case Succeeded(value: A)
  case Failed(error: E)
  case Defect(cause: Throwable)
  case Expired, Cancelled

final case class Branch[Q](id: BranchId, payload: Q)
final case class BranchEntry[E, A](id: BranchId, outcome: BranchOutcome[E, A])
final case class GatherReport[E, A](status: GatherStatus, entries: Vector[BranchEntry[E, A]]):
  def succeeded: Vector[(BranchId, A)] =
    entries.collect { case BranchEntry(id, BranchOutcome.Succeeded(a)) => id -> a }

final case class MapReduceReport[E, A, B](report: GatherReport[E, A], reduced: B)

trait Coordinator:
  /** The branch effect receives the very same monotonic deadline for each call. */
  def gather[Q, E, A](
      branches: Vector[Branch[Q]],
      limit: FanOutLimit,
      policy: CompletionPolicy = CompletionPolicy.All,
      deadline: Option[Clock.Deadline] = None
  )(
      invoke: (Branch[Q], Option[Clock.Deadline]) => Result[E, A] < Async
  ): GatherReport[E, A] < (Async & Abort[CoordinationError])

  /** Pass successful rows to the pure reducer in original index order, retaining all outcomes. */
  final def mapReduce[Q, E, A, B](
      partitions: Vector[Q],
      limit: FanOutLimit,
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
    val n = branches.size
    val required = policy match
      case CompletionPolicy.Quorum(k) => k.value
      case CompletionPolicy.FirstSuccessful => 1
      case _ => n
    val duplicate = branches.groupMapReduce(_.id)(_ => 1)(_ + _).collectFirst {
      case (id, count) if count > 1 => id
    }
    if n == 0 then Abort.fail(CoordinationError.EmptyBranches)
    else if duplicate.isDefined then Abort.fail(CoordinationError.DuplicateBranch(duplicate.get))
    else if required > n then
      Abort.fail(
        CoordinationError.QuorumExceedsBranches(
          QuorumCount.of(required).getOrElse(sys.error("positive quorum")),
          n
        )
      )
    else
      Scope.run {
        type Completion = Option[(Int, BranchOutcome[E, A])]
        Channel.init[Completion](Int.MaxValue).map { events =>
          def emit(event: Completion) = Abort.run[Closed](events.offerDiscard(event)).unit
          def run(i: Int): Unit < Async =
            Deadlines.remaining(deadline).map { left =>
              if left == Duration.Zero then emit(None)
              else
                Abort.run[Throwable](Sync.defer(invoke(branches(i), deadline))).map { result =>
                  val outcome = result.foldError(
                    _.fold(
                      BranchOutcome.Succeeded(_),
                      BranchOutcome.Failed(_),
                      BranchOutcome.Defect(_)
                    ),
                    error => BranchOutcome.Defect(error.failureOrPanic)
                  )
                  Deadlines
                    .remaining(deadline)
                    .map(t => emit(if t == Duration.Zero then None else Some(i -> outcome)))
                }
            }

          def launch(i: Int): Unit < (Sync & Scope) = Fiber.init(run(i)).unit
          val best = policy == CompletionPolicy.BestEffort
          def loop(next: Int, successes: Int, done: Map[Int, BranchOutcome[E, A]])
              : GatherReport[E, A] < (Async & Scope) =
            def finish(status: GatherStatus, rest: BranchOutcome[E, A]) =
              GatherReport(
                status,
                Vector.tabulate(n)(i => BranchEntry(branches(i).id, done.getOrElse(i, rest)))
              )
            if successes >= required || (best && done.size == n) then
              finish(GatherStatus.Satisfied, BranchOutcome.Cancelled)
            else if !best && successes + (n - done.size) < required then
              finish(GatherStatus.Failed, BranchOutcome.Cancelled)
            else
              Abort.run[Closed](events.take).map { received =>
                received.getOrElse(None) match
                  case None =>
                    finish(
                      if best then GatherStatus.Satisfied else GatherStatus.Expired,
                      BranchOutcome.Expired
                    )
                  case Some((i, outcome)) =>
                    val updated = done.updated(i, outcome)
                    val count = outcome match
                      case BranchOutcome.Succeeded(_) => successes + 1
                      case _ => successes
                    val canContinue =
                      best || (count < required && count + (n - updated.size) >= required)
                    if next < n && canContinue then
                      launch(next).andThen(loop(next + 1, count, updated))
                    else loop(next, count, updated)
              }
            end if
          end loop
          val parallel = limit.value.min(n)
          val alarm = deadline.fold[Unit < (Scope & Sync)](()) { d =>
            Fiber.init(d.timeLeft.map(left => Async.sleep(left).andThen(emit(None)))).unit
          }
          alarm
            .andThen(Kyo.foreachDiscard((0 until parallel).toVector)(launch))
            .andThen(loop(parallel, 0, Map.empty))
        }
      }
    end if
  }
end LocalCoordinator
