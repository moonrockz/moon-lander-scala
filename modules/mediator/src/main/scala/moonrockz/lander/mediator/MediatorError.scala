package moonrockz.lander.mediator

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Infrastructure outcomes. Application failures pass through send unchanged. */
enum MediatorError:
  /** A public explanation supplied by the caller. Keep sensitive details out of it. */
  case Rejected(reason: String)

  /** The whole wrapped operation exceeded its validated limit. */
  case TimedOut(after: TimeLimit)

  /** One or more subscribers failed. */
  case PublishFailed(report: PublishReport)

  /** Render no event, request or subscriber cause. */
  def message: String = this match
    case Rejected(reason) => s"Request rejected: $reason"
    case TimedOut(after) => s"Request timed out after ${after.millis} ms"
    case PublishFailed(report) => report.toString

  override def toString: String = message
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
    val failures = outcomes.iterator.zipWithIndex.flatMap { (result, index) =>
      result.error.toOption.map(new Failure(index + 1, _))
    }.toVector
    if failures.isEmpty then Absent else Present(new PublishReport(outcomes.size, failures))
