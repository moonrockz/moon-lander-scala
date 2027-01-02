package moonrockz.lander.eventing

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.logging.Logger
import moonrockz.lander.testkit.must

/** Classification, messages and properties of a store error. Each free text here holds a secret. */
class StoreErrorTest extends Test[Async]:
  private val id = must(StreamId.parse("orders"))
  private val placed = must(EventType.parse("placed"))
  private val secret = "s3cret ConcurrencyConflict"
  private val conflict =
    EventStoreError.ConcurrencyConflict(
      id,
      ExpectedVersion.Exact(StreamVersion.first),
      Present(must(StreamVersion.parse(3)))
    )
  private val duplicate = EventStoreError.DuplicateEventId(id, must(EventId.parse("evt-1")))
  private val invalid = EventStoreError.InvalidStream(id, secret)
  private val storage = EventStoreError.StorageError(secret)
  private val codecs = Vector(
    CodecError.UnknownEventType(placed),
    CodecError.PayloadMismatch(placed, PayloadKind.Json, PayloadKind.Binary),
    CodecError.MalformedPayload(placed, secret),
    CodecError.EncodeFailed(secret),
    CodecError.UpcastFailed(placed, secret)
  ).map(EventStoreError.CodecError(_))

  /** The context that `EventLog.failure` gives to one event, with the text of each value. */
  private def properties(error: EventStoreError): Map[String, String] < Async =
    for
      log <- Logger.memory
      _ <- EventLog.failure(log, error).info("failed")
      events <- log.events
    yield events.head.context.map(p => p.name -> p.value.text).toMap

  "@j217.observe R651 Concurrency conflict classification" in {
    val kind = StoreErrorKind.classify(conflict)
    assert(kind == StoreErrorKind.ConcurrencyConflict && kind.isConflict)
    assert(kind.disposition == FailureDisposition.TransientConflict)
    assert(kind.label == "concurrency_conflict")
    assert(kind.disposition.label == "transient_conflict")
  }

  "@j217.observe R651 Non-retryable store error classification" in {
    val errors = Vector(duplicate, codecs.head, invalid, storage)
    val kinds = errors.map(StoreErrorKind.classify)
    assert(kinds.map(_.label) == Vector("duplicate_event_id", "codec", "invalid_stream", "storage"))
    assert(
      kinds.map(_.disposition.label) == Vector("duplicate", "permanent", "permanent", "permanent")
    )
    assert(!kinds.exists(_.isConflict))
  }

  "@j217.observe R652 Concurrency conflict log properties" in {
    val absent = EventStoreError.ConcurrencyConflict(id, ExpectedVersion.StreamExists, Absent)
    val base = Map(
      "eventing.error_kind" -> "concurrency_conflict",
      "eventing.disposition" -> "transient_conflict",
      "eventing.stream_id" -> "orders"
    )
    for
      found <- properties(conflict)
      missing <- properties(absent)
      expected <- Kyo.foreach(Vector(ExpectedVersion.Any, ExpectedVersion.NoStream))(e =>
        properties(EventStoreError.ConcurrencyConflict(id, e, Absent))
      )
    yield
      assert(
        found == base ++ Map(
          "eventing.expected_version" -> "exact(1)",
          "eventing.actual_version" -> "3"
        )
      )
      assert(missing == base + ("eventing.expected_version" -> "stream_exists"))
      assert(expected.map(_("eventing.expected_version")) == Vector("any", "no_stream"))
    end for
  }

  "@j217.observe R652 Codec error log properties" in {
    val base = Map("eventing.error_kind" -> "codec", "eventing.disposition" -> "permanent")
    val typed = Map("eventing.event_type" -> "placed")
    val payloads =
      Map("eventing.expected_payload" -> "json", "eventing.actual_payload" -> "binary")
    def named(codec: String) = base + ("eventing.codec_error" -> codec)
    Kyo.foreach(codecs)(properties).map { found =>
      assert(
        found == Vector(
          named("unknown_event_type") ++ typed,
          named("payload_mismatch") ++ typed ++ payloads,
          named("malformed_payload") ++ typed,
          named("encode_failed"),
          named("upcast_failed") ++ typed
        )
      )
    }
  }

  "@j217.observe R652 A message without the free text" in {
    val errors = Vector(
      conflict,
      EventStoreError.ConcurrencyConflict(id, ExpectedVersion.NoStream, Absent),
      duplicate,
      invalid,
      storage
    ) ++ codecs
    val messages = errors.map(EventLog.describe)
    assert(
      messages == Vector(
        "Concurrency conflict on stream 'orders': expected exact(1), actual 3",
        "Concurrency conflict on stream 'orders': expected no_stream, actual none",
        "Duplicate event id 'evt-1' on stream 'orders'",
        "Invalid stream 'orders'",
        "Event store storage error",
        "Codec error: unknown event type 'placed'",
        "Codec error for event type 'placed': expected json payload, got binary",
        "Codec error for event type 'placed': malformed payload",
        "Codec error: encode failed",
        "Codec error for event type 'placed': upcast failed"
      )
    )
    Kyo.foreach(errors)(properties).map { found =>
      assert(!(messages.mkString + found.toString).contains("s3cret"))
    }
  }
end StoreErrorTest
