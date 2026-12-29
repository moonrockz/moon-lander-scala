package moonrockz.lander.mediator

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Infrastructure outcomes. Application failures pass through send unchanged. */
enum MediatorError:
  /** A public explanation supplied by the caller. Keep sensitive details out of it. */
  case Rejected private (reason: String)

  /** The whole wrapped operation exceeded its validated limit. */
  case TimedOut private (after: TimeLimit)

  /** One or more subscribers failed. */
  case PublishFailed private (report: PublishReport)

  /** Render no event, request or subscriber cause. */
  def message: String = this match
    case Rejected(reason) => s"Request rejected: $reason"
    case TimedOut(after) => s"Request timed out after ${after.millis} ms"
    case PublishFailed(report) => report.toString

  override def toString: String = message
end MediatorError

object MediatorError:
  // Keep the original factory spelling and extractors while hiding raw enum construction.
  object Rejected:
    /** Reject a call with a reason safe to display. */
    def apply(reason: String): Rejected = new Rejected(reason)
  object TimedOut:
    /** Report that a call exceeded its validated deadline. */
    def apply(after: TimeLimit): TimedOut = new TimedOut(after)
  object PublishFailed:
    /** Preserve an existing nonempty failure report. */
    def apply(report: PublishReport): PublishFailed = new PublishFailed(report)

  /** One slot per subscriber, in registration order. Absent denotes successful delivery. */
  def fromPublishErrors[E](errors: Seq[Maybe[E]]): Maybe[PublishFailed] =
    PublishReport.derive(errors.iterator.map(_.map(Result.Failure(_)))).map(PublishFailed(_))
end MediatorError

/** An immutable snapshot with one-based positions in registration order. */
final class PublishReport private (
    val handlers: Int,
    val failures: Vector[PublishReport.Failure]
):
  override def toString: String =
    val label = if failures.size == 1 then "position" else "positions"
    val positions = failures.iterator.map(_.position).mkString(", ")
    s"Publish failed: ${failures.size} of $handlers handlers raised an error ($label $positions)"

object PublishReport:
  /** Inspect the original abort or panic explicitly. Its details may be sensitive. */
  final class Failure private[PublishReport] (val position: Int, val cause: Result.Error[?]):
    override def toString: String = s"Failure($position)"

  /** Derive positions from every handler outcome. An empty or successful input has no report. */
  def from[E](outcomes: Seq[Result[E, Unit]]): Maybe[PublishReport] =
    derive(outcomes.iterator.map(_.error))

  private[mediator] def derive(slots: Iterator[Maybe[Result.Error[?]]]): Maybe[PublishReport] =
    // Count the slots as we consume them. Even a lazy input is traversed only once.
    @scala.annotation.tailrec
    def loop(count: Int, failures: Vector[Failure]): Maybe[PublishReport] =
      if slots.hasNext then
        val next = slots.next() match
          case Present(cause) => failures :+ new Failure(count + 1, cause)
          case Absent => failures
        loop(count + 1, next)
      else if failures.isEmpty then Absent
      else Present(new PublishReport(count, failures))
    loop(0, Vector.empty)
end PublishReport
