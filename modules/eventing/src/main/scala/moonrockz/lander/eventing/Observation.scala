package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.logging.{Arg, Level, Logger}

object EventClocks:
  val runtime: EventClock = EventClock.fromKyoClock
  def epochMillis(read: => Long < Sync): EventClock =
    EventClock(Sync.defer(read).map(ms => Timestamp.parse(ms).getOrElse(Timestamp.zero)))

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
    val kind = StoreErrorKind.classify(error)
    val base = logger
      .withProperty("eventing.error_kind", kind.label)
      .withProperty("eventing.disposition", kind.disposition.label)
    error match
      case EventStoreError.ConcurrencyConflict(id, wanted, actual) =>
        val known = stream(base, id).withProperty("eventing.expected_version", expected(wanted))
        actual.fold(known)(v => known.withProperty("eventing.actual_version", v.toLong.toString))
      case EventStoreError.DuplicateEventId(id, event) =>
        stream(base, id).withProperty("eventing.event_id", event.value)
      case EventStoreError.InvalidStream(id, _) => stream(base, id)
      case EventStoreError.StorageError(_) => base
      case EventStoreError.CodecError(e) =>
        val named = base.withProperty("eventing.codec_error", codec(e))
        def typed(t: EventType) = named.withProperty("eventing.event_type", t.value)
        e match
          case CodecError.UnknownEventType(t) => typed(t)
          case CodecError.PayloadMismatch(t, wanted, actual) =>
            typed(t)
              .withProperty("eventing.expected_payload", payload(wanted))
              .withProperty("eventing.actual_payload", payload(actual))
          case CodecError.MalformedPayload(t, _) => typed(t)
          case CodecError.UpcastFailed(t, _) => typed(t)
          case CodecError.EncodeFailed(_) => named
    end match
  end failure

  /** A message for a person. It has typed identifiers and no free text of the error. */
  def describe(error: EventStoreError): String = error match
    case EventStoreError.ConcurrencyConflict(id, wanted, actual) =>
      val found = actual.fold("none")(_.toLong.toString)
      s"Concurrency conflict on stream '${id.value}': expected ${expected(wanted)}, actual $found"
    case EventStoreError.DuplicateEventId(id, event) =>
      s"Duplicate event id '${event.value}' on stream '${id.value}'"
    case EventStoreError.InvalidStream(id, _) => s"Invalid stream '${id.value}'"
    case EventStoreError.StorageError(_) => "Event store storage error"
    case EventStoreError.CodecError(e) =>
      def typed(t: EventType, what: String) = s"Codec error for event type '${t.value}': $what"
      e match
        case CodecError.UnknownEventType(t) => s"Codec error: unknown event type '${t.value}'"
        case CodecError.PayloadMismatch(t, wanted, actual) =>
          typed(t, s"expected ${payload(wanted)} payload, got ${payload(actual)}")
        case CodecError.MalformedPayload(t, _) => typed(t, "malformed payload")
        case CodecError.UpcastFailed(t, _) => typed(t, "upcast failed")
        case CodecError.EncodeFailed(_) => "Codec error: encode failed"

  private def codec(error: CodecError): String = error match
    case CodecError.UnknownEventType(_) => "unknown_event_type"
    case CodecError.PayloadMismatch(_, _, _) => "payload_mismatch"
    case CodecError.MalformedPayload(_, _) => "malformed_payload"
    case CodecError.UpcastFailed(_, _) => "upcast_failed"
    case CodecError.EncodeFailed(_) => "encode_failed"

  private def expected(version: ExpectedVersion): String = version match
    case ExpectedVersion.Any => "any"
    case ExpectedVersion.NoStream => "no_stream"
    case ExpectedVersion.StreamExists => "stream_exists"
    case ExpectedVersion.Exact(v) => s"exact(${v.toLong})"

  private def payload(kind: PayloadKind): String = kind match
    case PayloadKind.Json => "json"
    case PayloadKind.Binary => "binary"
end EventLog

final class EventingObserver private (receive: Telemetry => Unit < Sync):
  def record(event: Telemetry): Unit < Sync = Abort.run[Throwable](Sync.defer(receive(event))).unit
  def combine(next: EventingObserver): EventingObserver =
    EventingObserver(e => record(e).andThen(next.record(e)))

  /** Both the command sender and the decider actor report an outcome with this function. */
  private[eventing] def outcome[S, E, R](
      id: StreamId,
      streamType: Maybe[StreamType],
      result: Result[EventStoreError, CommandOutcome[S, E, R]]
  ): Unit < Sync =
    result match
      case Result.Success(outcome) =>
        record(Telemetry.CommandExecuted(id, streamType, CommandResult.of(outcome)))
      case Result.Failure(error) =>
        record(Telemetry.CommandFailed(id, streamType, StoreErrorKind.classify(error)))
      case Result.Panic(_) => ()
end EventingObserver

object EventingObserver:
  def apply(receive: Telemetry => Unit < Sync): EventingObserver = new EventingObserver(receive)
  val silent: EventingObserver = apply(_ => ())

  /** Write one record for each event, with the texts and the levels of the source. */
  def logging(logger: Logger): EventingObserver = apply {
    case Telemetry.CommandExecuted(id, streamType, result) =>
      val level = result match
        case CommandResult.Accepted(_) => Level.Information
        case CommandResult.NoOp | CommandResult.Rejected => Level.Debug
      EventLog
        .stream(logger, id, streamType)
        .write(
          level,
          "Eventing command executed with outcome {outcome} ({emitted_count} events)",
          Seq(Arg(result.label), Arg(result.emitted))
        )
    case Telemetry.CommandFailed(id, streamType, kind) =>
      EventLog
        .stream(logger, id, streamType)
        .write(
          if kind.isConflict then Level.Warning else Level.Error,
          "Eventing command failed with {error_kind}",
          Seq(Arg(kind.label))
        )
    case Telemetry.PublishFailed(id, position) =>
      EventLog
        .stream(logger, id)
        .error(
          "Eventing post-commit publish failed at index {failed_event_index} after committing {committed_count} events",
          Arg(position.index),
          Arg(position.count.value)
        )
    case Telemetry.BatchProcessed(name, count, last) =>
      val level = if count.value > 0 then Level.Information else Level.Debug
      val text = "Eventing projection batch processed {events_processed} events"
      val scoped = EventLog.projection(logger, name)
      last match
        case Present(position) =>
          scoped.write(
            level,
            s"$text at position {last_position}",
            Seq(Arg(count.value), Arg(position.toLong.toString))
          )
        case Absent => scoped.write(level, text, Seq(Arg(count.value)))
    case Telemetry.BatchFailed(name, kind, attempt) =>
      EventLog
        .projection(logger, name)
        .warn(
          "Eventing projection batch failed with {error_kind} on consecutive failure {consecutive_failures}",
          Arg(kind.label),
          Arg(attempt.value)
        )
    case Telemetry.ProjectionStopped(name, reason) =>
      val scoped = EventLog.projection(logger, name)
      reason match
        case ProjectionEnd.Failed(kind) =>
          scoped.error(
            "Eventing projection stopped after terminal failure {error_kind} ({stop_reason})",
            Arg(kind.label),
            Arg(reason.label)
          )
        case ProjectionEnd.Graceful | ProjectionEnd.Cancelled =>
          scoped.info("Eventing projection stopped ({stop_reason})", Arg(reason.label))
    case Telemetry.SnapshotFailed(id, kind) =>
      EventLog
        .stream(logger, id)
        .warn("Eventing snapshot save failed with {error_kind}", Arg(kind.label))
  }
end EventingObserver
