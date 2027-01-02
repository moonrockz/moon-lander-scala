package moonrockz.lander.eventing

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.mediator.*
import moonrockz.lander.testkit.must

/** The parts of the mediator bridge that need no store. */
class BridgeTest extends Test[Async]:
  private val id = must(StreamId.parse("order-99"))
  private val correlation = must(CorrelationId.parse("buyer"))
  private val rows = Chunk.from(1 to 3).map { n =>
    StoredEvent(
      eventId = must(EventId.parse(s"event-$n")),
      streamId = id,
      streamVersion = must(StreamVersion.parse(n)),
      globalPosition = must(GlobalPosition.parse(n)),
      eventType = must(EventType.parse("placed")),
      recordedAt = Timestamp.zero,
      metadata = EventMetadata(Present(correlation), Absent, Map("token" -> "s3cret")),
      data = n
    )
  }
  private val decider = Decider[Int, Int, Int, String](
    0,
    (n, _) => if n < 0 then Result.fail("negative") else Result.succeed(Chunk.fill(n)(1)),
    _ + _,
    _ >= 3
  )

  "@j217.notify R663 Construct and enrich a stream command" in {
    val first = StreamCommand(id, 5)
    val data = EventMetadata(Present(correlation), Absent)
    val second = first.withMetadata(data)
    assert(second == StreamCommand(id, 5, data))
    assert(first == StreamCommand(id, 5, EventMetadata.empty))
  }

  "@j217.notify R666 Pure decider step through sync mediator middleware" in {
    for
      trace <- AtomicRef.init(Vector.empty[String])
      note = (text: String) => trace.updateAndGet(_ :+ text).unit
      sender = EventBridge
        .preview[Unit, Int, Int, Int, String](decider)
        .use((_, q, next) => note("before").andThen(next(q)).map(r => note("after").andThen(r)))
      ok <- sender.send((), (1, 2))
      refused <- sender.send((), (1, -1))
      seen <- trace.get
    yield
      assert(ok == Result.succeed(Decision(1, 3, Chunk(1, 1), true)))
      assert(refused == Result.fail("negative"))
      assert(seen == Vector("before", "after", "before", "after"))
  }

  "@j217.notify R666 Publish stored events in order" in {
    for
      seen <- AtomicRef.init(Vector.empty[Int])
      topic = Mediator.topic[Unit, StoredEvent[Int], String]((_, e) =>
        seen.updateAndGet(_ :+ e.data).map(_ => if e.data == 2 then Abort.fail("offline") else ())
      )
      result <- Abort.run[String | MediatorError](EventBridge.publishAll(topic, (), rows))
      some <- seen.getAndSet(Vector.empty)
      quiet = Mediator.topic[Unit, StoredEvent[Int], Nothing]((_, e) =>
        seen.updateAndGet(_ :+ e.data).unit
      )
      _ <- Abort.run[MediatorError](EventBridge.publishAll(quiet, (), rows))
      all <- seen.get
    yield
      val causes = result.failure.collect { case MediatorError.PublishFailed(report) =>
        report.failures.map(_.cause.failure)
      }
      assert(causes == Present(Vector(Present("offline"))) && some == Vector(1, 2))
      assert(all == Vector(1, 2, 3))
  }

  "@j217.notify R667 Rejection mapped to MediatorError" in {
    type Outcome = CommandOutcome[Int, Int, String]
    val outcomes = Vector[Outcome](
      CommandOutcome.Rejected("stock"),
      CommandOutcome.Accepted(1, rows),
      CommandOutcome.NoOp(0)
    )
    val sender = Mediator
      .sender[Unit, StreamCommand[Int], Outcome, SendError]((_, q) => outcomes(q.command))
      .use(EventBridge.reject(reason => s"no $reason"))
    Kyo
      .foreach(Vector(0, 1, 2))(n =>
        Abort.run[SendError | MediatorError](sender.send((), StreamCommand(id, n)))
      )
      .map(results =>
        assert(
          results == Vector(
            Result.fail(MediatorError.Rejected("no stock")),
            Result.succeed(outcomes(1)),
            Result.succeed(outcomes(2))
          )
        )
      )
  }

  /** What the target of a reactor gets for the first event. */
  private def routed(reactor: Reactor[Int, Int]) =
    for
      seen <- AtomicRef.init(Vector.empty[StreamCommand[Int]])
      target = Mediator.sender[Unit, StreamCommand[Int], Unit, Nothing]((_, q) =>
        seen.updateAndGet(_ :+ q).unit
      )
      topic = Mediator.topic[Unit, StoredEvent[Int], Nothing](
        EventBridge.handler(reactor, (_, c) => must(StreamId.parse(s"shipment-$c")), target)
      )
      result <- Abort.run[MediatorError](topic.publish((), rows.head))
      sent <- seen.get
    yield result.map(_ => sent)

  "@j217.notify R668 Reactor dispatches commands with causal lineage" in {
    val lineage = EventMetadata(Present(correlation), CausationId.parse("event-1").toMaybe)
    routed(Reactor(n => Chunk(n + 6, n + 7))).map(sent =>
      assert(
        sent == Result.succeed(
          Vector(7, 8).map(n => StreamCommand(must(StreamId.parse(s"shipment-$n")), n, lineage))
        )
      )
    )
  }

  "@j217.notify R668 Reactor emits zero commands" in
    routed(Reactor.empty[Int, Int]).map(sent => assert(sent == Result.succeed(Vector())))
end BridgeTest
