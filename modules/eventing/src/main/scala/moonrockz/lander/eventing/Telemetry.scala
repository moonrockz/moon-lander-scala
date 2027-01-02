package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*

enum EventCountError:
  case Negative(value: Int)
  case NotPositive(value: Int)

/** A number of events that can be zero, as in an empty batch. */
opaque type EventCount = Int
object EventCount:
  val zero: EventCount = 0
  def of(n: Int): Result[EventCountError, EventCount] =
    if n >= 0 then Result.succeed(n) else Result.fail(EventCountError.Negative(n))
  extension (n: EventCount) def value: Int = n

/** The number of events of one commit: one or more. */
opaque type CommittedCount = Int
object CommittedCount:
  def of(n: Int): Result[EventCountError, CommittedCount] =
    if n > 0 then Result.succeed(n) else Result.fail(EventCountError.NotPositive(n))
  extension (n: CommittedCount) def value: Int = n

enum PublishPositionError:
  case OutsideBatch(count: CommittedCount, index: Int)

/** The index of the event whose publication failed, inside the batch that the store committed. */
final class PublishPosition private (val count: CommittedCount, val index: Int)
object PublishPosition:
  def of(count: CommittedCount, index: Int): Result[PublishPositionError, PublishPosition] =
    if index >= 0 && index < count.value then Result.succeed(new PublishPosition(count, index))
    else Result.fail(PublishPositionError.OutsideBatch(count, index))

  /** One position for each row, in order. No rows give no position. */
  private[eventing] def each(rows: Chunk[StoredEvent[?]]): Chunk[PublishPosition] =
    CommittedCount
      .of(rows.size)
      .foldError(count => Chunk.from(rows.indices.map(new PublishPosition(count, _))), _ => Chunk())

enum CommandResult:
  case Accepted(events: CommittedCount)
  case NoOp, Rejected

  def label: String = this match
    case Accepted(_) => "accepted"
    case NoOp => "no_op"
    case Rejected => "rejected"

  /** The number of events that the command stored. */
  def emitted: Int = this match
    case Accepted(events) => events.value
    case NoOp | Rejected => 0

object CommandResult:
  private[eventing] def of(outcome: CommandOutcome[?, ?, ?]): CommandResult = outcome match
    // The runner accepts only a batch with events. A batch without one stored nothing.
    case CommandOutcome.Accepted(_, rows) =>
      CommittedCount.of(rows.size).foldError(Accepted(_), _ => NoOp)
    case CommandOutcome.NoOp(_) => NoOp
    case CommandOutcome.Rejected(_) => Rejected

enum ProjectionEnd:
  case Graceful, Cancelled
  case Failed(kind: StoreErrorKind)

  def label: String = this match
    case Graceful => "graceful_stop"
    case Cancelled => "cancelled"
    case Failed(kind) => s"failed:${kind.label}"

/** What a bridge tells an observer. It has typed identifiers and kinds, and no payload or raw
  * error.
  */
enum Telemetry:
  case CommandExecuted(stream: StreamId, streamType: Maybe[StreamType], result: CommandResult)
  case CommandFailed(stream: StreamId, streamType: Maybe[StreamType], kind: StoreErrorKind)
  case PublishFailed(stream: StreamId, position: PublishPosition)
  case BatchProcessed(name: ProjectionName, count: EventCount, last: Maybe[GlobalPosition])
  case BatchFailed(name: ProjectionName, kind: StoreErrorKind, attempt: AttemptCount)
  case ProjectionStopped(name: ProjectionName, reason: ProjectionEnd)

  /** The commit is stored and its snapshot is not. The next commit tries again. */
  case SnapshotFailed(stream: StreamId, kind: StoreErrorKind)
