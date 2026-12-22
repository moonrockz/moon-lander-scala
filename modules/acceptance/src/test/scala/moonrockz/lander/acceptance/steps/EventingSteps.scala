package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.eventing.*
import moonrockz.eventing.memory.*
import moonrockz.lander.actors.ActorError
import moonrockz.lander.core.AppName
import moonrockz.lander.eventing.*
import moonrockz.lander.hosting.*
import moonrockz.lander.mediator.*

final class EventingSteps extends ScalaDsl with EN:
  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  private val order = StreamId.parse("order-99").getOrElse(sys.error("order"))
  private val shipment = StreamId.parse("ship-99").getOrElse(sys.error("shipment"))
  private val projection = ProjectionName.parse("fulfillment").getOrElse(sys.error("projection"))
  private val correlation = CorrelationId.parse("buyer-99").getOrElse(sys.error("correlation"))
  private val eventType = EventType.parse("quantity").getOrElse(sys.error("type"))
  private val content =
    ContentType.parse("application/octet-stream").getOrElse(sys.error("content"))
  private def ids(value: String) =
    IdGenerator.fixed(EventId.parse(value).getOrElse(sys.error("id")))
  private given EventCodec[Int] = EventCodec.instance(
    n =>
      Result.succeed(EncodedEvent(eventType, payload = Payload.Binary(Chunk(n.toByte), content))),
    (t, p) =>
      p match
        case Payload.Binary(bytes, _) if bytes.size == 1 && t == eventType =>
          Result.succeed(bytes(0).toInt)
        case _ => Result.fail(CodecError.MalformedPayload(t, "invalid quantity"))
  )
  private val place = Decider[Int, Int, Int, String](
    0,
    (n, current) => if current == 0 then Result.succeed(Chunk(n)) else Result.succeed(Chunk.empty),
    _ + _
  )
  private var durable = false
  private var fulfilled = false
  private var drained = false

  When("the order subscriber fails after the order is placed") { () =>
    durable = run {
      for
        store <- InMemoryEventStore.init(EventClocks.runtime)
        topic = Mediator.topic[Unit, StoredEvent[Int], String]((_, _) => Abort.fail("offline"))
        sender = EventBridge.sender[Unit, Int, Int, Int, String](
          DeciderRunner(store, place, ids("placed")),
          publisher = EventPublisher.perEvent(topic)
        )
        reply <- Abort.run[SendError | MediatorError](sender.send((), StreamCommand(order, 7)))
        rows <- store.readStream(order)
      yield rows.size == 1 && reply.failure.exists(_.isInstanceOf[PostCommitFailure])
    }
  }
  Then("the buyer sees a notification failure and one persisted order")(() => assert(durable))

  When("a buyer places a correlated order for seven items and wakes fulfillment") { () =>
    val result = run {
      for
        orders <- InMemoryEventStore.init(EventClocks.runtime)
        shipments <- InMemoryEventStore.init(EventClocks.runtime)
        checkpoints <- InMemoryCheckpointStore.init
        actor <- DeciderActor.spawn(shipment, shipments, place, ids("scheduled"))
        ready <- Fiber.Promise.init[RunningProjection, Any]
        done <- Fiber.Promise.init[Unit, Any]
        service = EventServices.reactor[Unit, Int, Int](
          ServiceName.parse("shipper").getOrElse(sys.error("service")),
          projection,
          orders,
          checkpoints,
          BatchSize.first,
          Reactor(n => Chunk(n)),
          startup = StartupMode.CatchUpBeforeReady,
          started = handle => ready.completeDiscard(Result.succeed(handle)),
          observer = EventingObserver {
            case Telemetry.BatchProcessed(_, 1) => done.completeUnitDiscard
            case _ => ()
          }
        ) { (_, n, m) =>
          Abort.run[ActorError](actor.execute(n, m)).map {
            case Result.Success(_) => ()
            case _ => Abort.fail(EventStoreError.StorageError("shipment unavailable"))
          }
        }
        plan = ServicePlan.empty[Unit].add(service).getOrElse(sys.error("plan"))
        sender = EventBridge.sender[Unit, Int, Int, Int, String](
          DeciderRunner(orders, place, ids("placed"))
        )
        outcome <- plan.run(AppName.parse("shop").getOrElse(sys.error("app")), ())(_ => ()) { _ =>
          Abort
            .run[SendError | MediatorError](
              sender.send((), StreamCommand(order, 7, EventMetadata(Present(correlation))))
            )
            .map {
              case Result.Success(CommandOutcome.Accepted(_, _)) =>
                ready.get.map(_.wake).andThen(done.get)
              case _ => Abort.fail(HostedCommandError.Failed)
            }
        }
        count <- actor.state
        placed <- orders.readStream(order)
        rows <- shipments.readStream(shipment)
        cp <- checkpoints.load(projection)
        status <- ready.get.map(_.status)
      yield (
        count == 7 && rows.size == 1 && rows.head.metadata.correlationId == Present(correlation) &&
          placed.size == 1 && rows.head.metadata.causationId
            .exists(_.value == placed.head.eventId.value),
        outcome.status == 0 && status.phase == ProjectionPhase.Stopped(
          ProjectionEnd.Graceful
        ) && cp == Present(GlobalPosition.first)
      )
    }
    fulfilled = result._1
    drained = result._2
  }
  Then("the shipment contains seven items and the order event identifies its cause")(() =>
    assert(fulfilled)
  )
  Then("the host drains the projection with its checkpoint saved")(() => assert(drained))
end EventingSteps
