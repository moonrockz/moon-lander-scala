package moonrockz.lander.eventing

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.logging.{Logger, Level}

class ObservationTest extends Test[Async]:
  private val id = StreamId.parse("orders").getOrElse(sys.error("stream"))
  private val kind = EventType.parse("placed").getOrElse(sys.error("event type"))
  private val projection = ProjectionName.parse("summary").getOrElse(sys.error("projection"))

  "J2.4.configure R104 only typed conflicts are retryable conflicts" in {
    val errors = Vector(
      EventStoreError.ConcurrencyConflict(id, ExpectedVersion.NoStream, Absent),
      EventStoreError.DuplicateEventId(id, EventId.parse("evt").getOrElse(fail("id"))),
      EventStoreError.InvalidStream(id, "secret"),
      EventStoreError.CodecError(CodecError.UnknownEventType(kind)),
      EventStoreError.StorageError("ConcurrencyConflict")
    )
    val kinds = errors.map(StoreErrorKind.classify)
    assert(kinds == StoreErrorKind.values.toVector)
    assert(kinds.filter(_.isConflict) == Vector(StoreErrorKind.ConcurrencyConflict))
  }

  "J2.4.configure R104 structured logging omits secrets and isolates a broken observer" in {
    val data = EventMetadata(
      CorrelationId.parse("trace").toMaybe,
      CausationId.parse("event").toMaybe,
      Map("token" -> "secret")
    )
    val error = EventStoreError.CodecError(CodecError.MalformedPayload(kind, "secret"))
    for
      log <- Logger.memory
      trace <- AtomicRef.init(Vector.empty[Int])
      enriched = EventLog.metadata(EventLog.failure(log, error), data)
      a = EventingObserver(_ => trace.updateAndGet(_ :+ 1).unit)
      b = EventingObserver(_ => trace.updateAndGet(_ :+ 2).unit)
      broken = EventingObserver(_ => Sync.defer(throw new IllegalStateException("secret")))
      _ <- a
        .combine(broken)
        .combine(b)
        .combine(EventingObserver.logging(enriched))
        .record(
          Telemetry.ProjectionStopped(projection, ProjectionEnd.Failed(StoreErrorKind.CodecError))
        )
      seen <- trace.get
      events <- log.events
    yield
      assert(seen == Vector(1, 2))
      assert(events.size == 1 && events.head.level == Level.Error)
      assert(
        events.head.context.map(_.name).toSet == Set(
          "eventing.error_kind",
          "eventing.event_type",
          "eventing.projection",
          "eventing.correlation_id",
          "eventing.causation_id"
        )
      )
      assert(!events.toString.contains("secret"))
    end for
  }

  "J2.4.configure R104 safe clocks read on each use and follow virtual time" in
    Clock.withTimeControl { time =>
      for
        ref <- AtomicRef.init(-10L)
        clock = EventClocks.epochMillis(ref.get)
        a <- clock.now
        _ <- ref.set(12L)
        b <- clock.now
        c <- EventClocks.runtime.now
        _ <- time.advance(13.millis, Duration.Zero)
        d <- EventClocks.runtime.now
      yield assert(
        a == Timestamp.zero && b.epochMillis == 12 && d.epochMillis - c.epochMillis == 13
      )
    }

  "J2.4.configure R104 inverted bounds and stop limit equality" in {
    val small = TimeLimit.ofMillis(1).getOrElse(fail("first"))
    val large = TimeLimit.ofMillis(50).getOrElse(fail("last"))
    val policy = FailurePolicy.StopAfter(
      FailureLimit.of(2).getOrElse(fail("limit")),
      BackoffPolicy.fixed(small)
    )
    assert(BackoffPolicy.of(large, small, 2).isFailure)
    assert(policy.decide(AttemptCount.first) == Recovery.Retry(small))
    assert(policy.decide(AttemptCount.first.next) == Recovery.Stop)
    assert(policy.decide(AttemptCount.first.next.next) == Recovery.Stop)
  }
end ObservationTest
