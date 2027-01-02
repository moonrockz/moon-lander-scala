package moonrockz.lander.eventing

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.logging.{Level, LogEvent, Logger}
import moonrockz.lander.testkit.must

class TelemetryTest extends Test[Async]:
  private val id = must(StreamId.parse("order-99"))
  private val orders = must(StreamType.parse("order"))
  private val summary = must(ProjectionName.parse("summary"))
  private val storage = StoreErrorKind.StorageError
  private val two = must(CommittedCount.of(2))

  private def logged(events: Telemetry*): Chunk[LogEvent] < Async =
    for
      log <- Logger.memory
      observer = EventingObserver.logging(log)
      _ <- Kyo.foreachDiscard(events)(observer.record)
      written <- log.events
    yield Chunk.from(written)

  /** One record: level, template, arguments and context. The JSON form keeps number and text apart.
    */
  private def row(event: LogEvent) = (
    event.level,
    event.template,
    event.properties.map(p => p.name -> p.value.json).toVector,
    event.context.map(p => p.name -> p.value.text).toVector
  )

  "@j217.observe R661 Enrich logger with stream and projection context" in {
    for
      log <- Logger.memory
      _ <- EventLog.stream(log, id).info("one")
      _ <- EventLog.stream(log, id, Present(orders)).info("two")
      _ <- EventLog.projection(log, summary).info("three")
      events <- log.events
    yield assert(
      events.map(_.context.map(p => p.name -> p.value.text).toVector).toVector == Vector(
        Vector("eventing.stream_id" -> "order-99"),
        Vector("eventing.stream_id" -> "order-99", "eventing.stream_type" -> "order"),
        Vector("eventing.projection" -> "summary")
      )
    )
  }

  "@j217.observe R661 Enrich logger with metadata identifiers only" in {
    val data = EventMetadata(
      CorrelationId.parse("trace").toMaybe,
      CausationId.parse("cause").toMaybe,
      Map("auth_token" -> "s3cret")
    )
    for
      log <- Logger.memory
      _ <- EventLog.metadata(log, data).info("one")
      _ <- EventLog.metadata(log, EventMetadata.empty).info("two")
      events <- log.events
    yield assert(
      events.map(_.context.map(p => p.name -> p.value.text).toMap).toVector == Vector(
        Map("eventing.correlation_id" -> "trace", "eventing.causation_id" -> "cause"),
        Map.empty
      )
    )
  }

  "@j217.observe R662 Logger-backed observer records lifecycle events" in
    logged(
      Telemetry.CommandExecuted(id, Absent, CommandResult.Accepted(two)),
      Telemetry.CommandExecuted(id, Absent, CommandResult.NoOp),
      Telemetry.CommandFailed(id, Absent, StoreErrorKind.ConcurrencyConflict),
      Telemetry.CommandFailed(id, Absent, storage),
      Telemetry.BatchProcessed(summary, EventCount.zero, Absent),
      Telemetry.BatchFailed(summary, storage, AttemptCount.first),
      Telemetry.ProjectionStopped(summary, ProjectionEnd.Graceful),
      Telemetry.ProjectionStopped(summary, ProjectionEnd.Failed(storage))
    ).map(events =>
      assert(
        events.map(_.level).toVector == Vector(
          Level.Information,
          Level.Debug,
          Level.Warning,
          Level.Error,
          Level.Debug,
          Level.Warning,
          Level.Information,
          Level.Error
        )
      )
    )

  "@j217.observe R662 Combining observers fans out in order" in {
    val event = Telemetry.ProjectionStopped(summary, ProjectionEnd.Graceful)
    for
      trace <- AtomicRef.init(Vector.empty[(Int, Telemetry)])
      observer = (n: Int) => EventingObserver(e => trace.updateAndGet(_ :+ (n -> e)).unit)
      first = observer(1)
      second = observer(2)
      _ <- first.combine(second).record(event)
      both <- trace.getAndSet(Vector.empty)
      _ <- first.record(event)
      alone <- trace.get
    yield
      assert(both == Vector(1 -> event, 2 -> event))
      assert(alone == Vector(1 -> event))
  }

  "@j217.observe R662 The text and the values of each record" in {
    val stream = "eventing.stream_id" -> "order-99"
    val typed = Vector(stream, "eventing.stream_type" -> "order")
    val projection = Vector("eventing.projection" -> "summary")
    val executed =
      "Eventing command executed with outcome {outcome} ({emitted_count} events)"
    val failed = "Eventing command failed with {error_kind}"
    val batch = "Eventing projection batch processed {events_processed} events"
    val stopped = "Eventing projection stopped ({stop_reason})"
    def text(name: String, value: String) = name -> s"\"$value\""
    val table = Vector(
      Telemetry.CommandExecuted(id, Present(orders), CommandResult.Accepted(two)) ->
        (
          Level.Information,
          executed,
          Vector(text("outcome", "accepted"), "emitted_count" -> "2"),
          typed
        ),
      Telemetry.CommandExecuted(id, Absent, CommandResult.NoOp) ->
        (
          Level.Debug,
          executed,
          Vector(text("outcome", "no_op"), "emitted_count" -> "0"),
          Vector(stream)
        ),
      Telemetry.CommandExecuted(id, Absent, CommandResult.Rejected) ->
        (
          Level.Debug,
          executed,
          Vector(text("outcome", "rejected"), "emitted_count" -> "0"),
          Vector(stream)
        ),
      Telemetry.CommandFailed(id, Present(orders), StoreErrorKind.ConcurrencyConflict) ->
        (Level.Warning, failed, Vector(text("error_kind", "concurrency_conflict")), typed),
      Telemetry.CommandFailed(id, Absent, StoreErrorKind.DuplicateEventId) ->
        (Level.Error, failed, Vector(text("error_kind", "duplicate_event_id")), Vector(stream)),
      Telemetry.PublishFailed(id, must(PublishPosition.of(two, 1))) ->
        (
          Level.Error,
          "Eventing post-commit publish failed at index {failed_event_index} after committing {committed_count} events",
          Vector("failed_event_index" -> "1", "committed_count" -> "2"),
          Vector(stream)
        ),
      Telemetry.BatchProcessed(
        summary,
        must(EventCount.of(3)),
        Present(must(GlobalPosition.parse(7)))
      ) ->
        (
          Level.Information,
          s"$batch at position {last_position}",
          Vector("events_processed" -> "3", text("last_position", "7")),
          projection
        ),
      Telemetry.BatchProcessed(summary, EventCount.zero, Absent) ->
        (Level.Debug, batch, Vector("events_processed" -> "0"), projection),
      Telemetry.BatchFailed(summary, storage, AttemptCount.first.next) ->
        (
          Level.Warning,
          "Eventing projection batch failed with {error_kind} on consecutive failure {consecutive_failures}",
          Vector(text("error_kind", "storage"), "consecutive_failures" -> "2"),
          projection
        ),
      Telemetry.ProjectionStopped(summary, ProjectionEnd.Graceful) ->
        (Level.Information, stopped, Vector(text("stop_reason", "graceful_stop")), projection),
      Telemetry.ProjectionStopped(summary, ProjectionEnd.Cancelled) ->
        (Level.Information, stopped, Vector(text("stop_reason", "cancelled")), projection),
      Telemetry.ProjectionStopped(summary, ProjectionEnd.Failed(StoreErrorKind.CodecError)) ->
        (
          Level.Error,
          "Eventing projection stopped after terminal failure {error_kind} ({stop_reason})",
          Vector(text("error_kind", "codec"), text("stop_reason", "failed:codec")),
          projection
        ),
      Telemetry.SnapshotFailed(id, storage) ->
        (
          Level.Warning,
          "Eventing snapshot save failed with {error_kind}",
          Vector(text("error_kind", "storage")),
          Vector(stream)
        )
    )
    logged(table.map(_._1)*).map(events => assert(events.map(row).toVector == table.map(_._2)))
  }

  "@j217.observe R662 Counts that a commit can have" in {
    assert(CommittedCount.of(0) == Result.fail(EventCountError.NotPositive(0)))
    assert(CommittedCount.of(-1) == Result.fail(EventCountError.NotPositive(-1)))
    assert(EventCount.of(-1) == Result.fail(EventCountError.Negative(-1)))
    assert(EventCount.of(0) == Result.succeed(EventCount.zero))
    assert(
      Vector(-1, 2).map(PublishPosition.of(two, _).failure) ==
        Vector(-1, 2).map(n => Present(PublishPositionError.OutsideBatch(two, n)))
    )
    val last = must(PublishPosition.of(two, 1))
    assert(last.index == 1 && last.count == two)
  }
end TelemetryTest
