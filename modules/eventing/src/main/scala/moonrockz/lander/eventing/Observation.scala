package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.logging.{Level, Logger}

object EventClocks:
  val runtime: EventClock = EventClock.fromKyoClock
  def epochMillis(read: => Long < Sync): EventClock =
    EventClock(Sync.defer(read).map(ms => Timestamp.parse(ms).getOrElse(Timestamp.zero)))

enum StoreErrorKind:
  case ConcurrencyConflict, DuplicateEventId, InvalidStream, CodecError, StorageError
  def isConflict: Boolean = this == ConcurrencyConflict

object StoreErrorKind:
  def classify(error: EventStoreError): StoreErrorKind = error match
    case _: EventStoreError.ConcurrencyConflict => ConcurrencyConflict
    case _: EventStoreError.DuplicateEventId => DuplicateEventId
    case _: EventStoreError.InvalidStream => InvalidStream
    case _: EventStoreError.CodecError => CodecError
    case _: EventStoreError.StorageError => StorageError

/** Deliberately exclude custom metadata, raw errors, command values and payloads. */
object EventLog:
  def stream(logger: Logger, id: StreamId, streamType: Maybe[StreamType] = Absent): Logger =
    val base = logger.withProperty("eventing.stream_id", id.value)
    streamType.fold(base)(t => base.withProperty("eventing.stream_type", t.value))
  def metadata(logger: Logger, data: EventMetadata): Logger =
    val base = data.correlationId.fold(logger)(id =>
      logger.withProperty("eventing.correlation_id", id.value)
    )
    data.causationId.fold(base)(id => base.withProperty("eventing.causation_id", id.value))
  def projection(logger: Logger, name: ProjectionName): Logger =
    logger.withProperty("eventing.projection", name.value)
  def failure(logger: Logger, error: EventStoreError): Logger =
    val base = logger.withProperty("eventing.error_kind", StoreErrorKind.classify(error).toString)
    def typed(t: EventType) = base.withProperty("eventing.event_type", t.value)
    error match
      case EventStoreError.ConcurrencyConflict(id, _, _) => stream(base, id)
      case EventStoreError.DuplicateEventId(id, _) => stream(base, id)
      case EventStoreError.InvalidStream(id, _) => stream(base, id)
      case EventStoreError.StorageError(_) => base
      case EventStoreError.CodecError(e) =>
        e match
          case CodecError.UnknownEventType(t) => typed(t)
          case CodecError.PayloadMismatch(t, _, _) => typed(t)
          case CodecError.MalformedPayload(t, _) => typed(t)
          case CodecError.UpcastFailed(t, _) => typed(t)
          case CodecError.EncodeFailed(_) => base
  end failure
end EventLog

/** Positions can only come from traversing a nonempty committed batch. */
final class PublishPosition private[eventing] (val count: Int, val index: Int)

enum CommandResult:
  case Accepted, NoOp, Rejected

enum ProjectionEnd:
  case Graceful, Cancelled
  case Failed(kind: StoreErrorKind)

enum Telemetry:
  case CommandExecuted(stream: StreamId, result: CommandResult)
  case CommandFailed(stream: StreamId, kind: StoreErrorKind)
  case PublishFailed(stream: StreamId, position: PublishPosition)
  case BatchProcessed(name: ProjectionName, count: Int)
  case BatchFailed(name: ProjectionName, kind: StoreErrorKind, attempt: AttemptCount)
  case ProjectionStopped(name: ProjectionName, reason: ProjectionEnd)

final class EventingObserver private (receive: Telemetry => Unit < Sync):
  def record(event: Telemetry): Unit < Sync = Abort.run[Throwable](Sync.defer(receive(event))).unit
  def combine(next: EventingObserver): EventingObserver =
    EventingObserver(e => record(e).andThen(next.record(e)))

  /** Both the command sender and the decider actor report an outcome with this function. */
  private[eventing] def outcome[S, E, R](
      id: StreamId,
      result: Result[EventStoreError, CommandOutcome[S, E, R]]
  ): Unit < Sync =
    result match
      case Result.Success(outcome) =>
        val kind = outcome match
          case CommandOutcome.Accepted(_, _) => CommandResult.Accepted
          case CommandOutcome.NoOp(_) => CommandResult.NoOp
          case CommandOutcome.Rejected(_) => CommandResult.Rejected
        record(Telemetry.CommandExecuted(id, kind))
      case Result.Failure(error) =>
        record(Telemetry.CommandFailed(id, StoreErrorKind.classify(error)))
      case Result.Panic(_) => ()
end EventingObserver

object EventingObserver:
  def apply(receive: Telemetry => Unit < Sync): EventingObserver = new EventingObserver(receive)
  val silent: EventingObserver = apply(_ => ())
  def logging(logger: Logger): EventingObserver = apply {
    case Telemetry.CommandExecuted(id, result) =>
      EventLog
        .stream(logger, id)
        .withProperty("eventing.outcome", result.toString)
        .info("Command executed")
    case Telemetry.CommandFailed(id, kind) =>
      EventLog
        .stream(logger, id)
        .withProperty("eventing.error_kind", kind.toString)
        .write(if kind.isConflict then Level.Warning else Level.Error, "Command failed")
    case Telemetry.PublishFailed(id, p) =>
      EventLog
        .stream(logger, id)
        .withProperty("eventing.failed_event_index", p.index)
        .withProperty("eventing.committed_count", p.count)
        .error("Post-commit publication failed")
    case Telemetry.BatchProcessed(name, n) =>
      EventLog
        .projection(logger, name)
        .withProperty("eventing.processed", n)
        .debug("Batch processed")
    case Telemetry.BatchFailed(name, kind, n) =>
      EventLog
        .projection(logger, name)
        .withProperty("eventing.error_kind", kind.toString)
        .withProperty("eventing.attempt", n.value)
        .warn("Batch failed")
    case Telemetry.ProjectionStopped(name, ProjectionEnd.Cancelled) =>
      EventLog.projection(logger, name).warn("Projection cancelled")
    case Telemetry.ProjectionStopped(name, ProjectionEnd.Graceful) =>
      EventLog.projection(logger, name).info("Projection stopped")
    case Telemetry.ProjectionStopped(name, ProjectionEnd.Failed(kind)) =>
      EventLog
        .projection(logger, name)
        .withProperty("eventing.error_kind", kind.toString)
        .error("Projection failed")
  }
end EventingObserver
