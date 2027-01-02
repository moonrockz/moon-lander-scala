package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.eventing.*
import moonrockz.eventing.memory.*
import moonrockz.lander.actors.ActorError
import moonrockz.lander.core.AppName
import moonrockz.lander.eventing.*
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.Logger
import moonrockz.lander.mediator.*
import moonrockz.lander.testkit.must

final class EventingSteps extends ScalaDsl with EN:
  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  private val order = must(StreamId.parse("order-99"))
  private val shipment = must(StreamId.parse("ship-99"))
  private val projection = must(ProjectionName.parse("fulfillment"))
  private val correlation = must(CorrelationId.parse("buyer-99"))
  private val eventType = must(EventType.parse("quantity"))
  private val content =
    must(ContentType.parse("application/octet-stream"))
  private def ids(value: String) =
    IdGenerator.fixed(must(EventId.parse(value)))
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
          must(ServiceName.parse("shipper")),
          projection,
          orders,
          checkpoints,
          BatchSize.first,
          Reactor(n => Chunk(n)),
          startup = StartupMode.CatchUpBeforeReady,
          started = handle => ready.completeDiscard(Result.succeed(handle)),
          observer = EventingObserver {
            case Telemetry.BatchProcessed(_, n, _) if n.value == 1 => done.completeUnitDiscard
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
        outcome <- plan.run(must(AppName.parse("shop")), ())(_ => ()) { _ =>
          Abort
            .run[SendError | MediatorError](
              sender.send((), StreamCommand(order, 7, EventMetadata(Present(correlation))))
            )
            .map {
              case Result.Success(CommandOutcome.Accepted(_, _)) =>
                ready.get.map(_.wake).andThen(done.get)
              case _ => Abort.fail(HostedCommandError.Failed())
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

  /** Each order adds its quantity to the total of the stream. */
  private val add = Decider[Int, Int, Int, String](0, (n, _) => Result.succeed(Chunk(n)), _ + _)
  private given SnapshotCodec[Int] = SnapshotCodec.instance()(
    n => Result.succeed(Payload.Binary(Chunk(n.toByte), content)),
    {
      case Payload.Binary(bytes, _) if bytes.size == 1 => Result.succeed(bytes(0).toInt)
      case _ => Result.fail(CodecError.EncodeFailed("invalid total"))
    }
  )

  /** A store that keeps the first version of each read. */
  final private class ReadLog(base: EventStore, reads: AtomicRef[Vector[Long]]) extends EventStore:
    export base.{append, readAll, streamVersion}
    def readStream(id: StreamId, options: ReadStreamOptions) =
      reads
        .updateAndGet(_ :+ options.fromVersion.fold(0L)(_.toLong))
        .andThen(base.readStream(id, options))

  private case class Restart(first: Int, reads: Vector[Long], total: Int, stored: Int)
  private var orders = Option.empty[(InMemoryEventStore, InMemorySnapshotStore, Int)]
  private var restart = Option.empty[Restart]
  private def snapshots(store: SnapshotStore) =
    Present(SnapshotConfig(store, EventClocks.runtime, must(SnapshotPolicy.every(1))))

  Given("an order actor that saved a snapshot after orders for three and four items") { () =>
    orders = Some(run {
      for
        store <- InMemoryEventStore.init(EventClocks.runtime)
        shelf <- InMemorySnapshotStore.init
        total <- Scope.run {
          for
            one <- DeciderActor.spawn(order, store, add, ids("one"), snapshots = snapshots(shelf))
            _ <- one.execute(3)
            _ <- one.stop
            two <- DeciderActor.spawn(order, store, add, ids("two"), snapshots = snapshots(shelf))
            _ <- two.execute(4)
            total <- two.state
          yield total
        }
      yield (store, shelf, total)
    })
  }
  When("another actor starts for the same stream and takes an order for five items") { () =>
    val (store, shelf, first) = orders.get
    restart = Some(run {
      for
        reads <- AtomicRef.init(Vector.empty[Long])
        log = ReadLog(store, reads)
        actor <- DeciderActor.spawn(order, log, add, ids("three"), snapshots = snapshots(shelf))
        _ <- actor.execute(5)
        total <- actor.state
        seen <- reads.get
        rows <- store.readStream(order)
      yield Restart(first, seen, total, rows.size)
    })
  }
  Then("it reads only the events after the snapshot") { () =>
    assert(restart.exists(r => r.first == 7 && r.reads == Vector(3)), restart.toString)
  }
  Then("its total is twelve items in three stored events") { () =>
    assert(restart.exists(r => r.total == 12 && r.stored == 3), restart.toString)
  }

  private case class Count(
      outcome: Outcome,
      counted: Vector[Int],
      checkpoint: Maybe[GlobalPosition],
      log: Vector[String]
  )
  private var counting = Option.empty[(InMemoryEventStore, InMemoryCheckpointStore)]
  private var stopped = Option.empty[Count]
  private val counter = must(ServiceName.parse("counter"))
  private def book(store: EventStore, id: String, quantity: Int) =
    DeciderRunner(store, add, ids(id)).execute(order, quantity).unit

  /** A host that is told to stop while the handler has the first order. */
  private def count(store: EventStore, checkpoints: CheckpointStore) =
    for
      entered <- Fiber.Promise.init[Unit, Any]
      release <- Fiber.Promise.init[Unit, Any]
      seen <- AtomicRef.init(Vector.empty[Int])
      log <- Logger.memory
      service = EventServices.projection[Unit, Int](
        counter,
        _ =>
          CatchUpRunner(
            store,
            checkpoints,
            projection,
            BatchSize.first,
            ProjectionHandler((rows: Chunk[StoredEvent[Int]]) =>
              entered.completeUnitDiscard
                .andThen(release.get)
                .andThen(seen.updateAndGet(_ ++ rows.map(_.data)).unit)
            )
          ),
        logger = log
      )
      plan = ServicePlan.empty[Unit].add(service).getOrElse(sys.error("plan"))
      outcome <- plan.run(must(AppName.parse("shop")), ()) {
        // The order ends only after the host began to stop.
        case HostEvent.Stopping(_) => release.completeUnitDiscard
        case _ => ()
      }(ctx => entered.get.andThen(ctx.requestStop))
      counted <- seen.get
      checkpoint <- checkpoints.load(projection)
      events <- log.events
    yield Count(outcome, counted, checkpoint, events.map(_.template).toVector)

  Given("a stored order and a host that counts orders") { () =>
    counting = Some(run {
      for
        store <- InMemoryEventStore.init(EventClocks.runtime)
        checkpoints <- InMemoryCheckpointStore.init
        _ <- book(store, "first", 3)
      yield (store, checkpoints)
    })
  }
  When("the host is told to stop while it counts that order") { () =>
    val (store, checkpoints) = counting.get
    stopped = Some(run(count(store, checkpoints)))
  }
  Then("the host finishes the order and saves its checkpoint before it stops") { () =>
    val records = Vector(
      "{Service} started projection {Projection}",
      "{Service} stopped projection {Projection}"
    )
    assert(
      stopped.exists(c =>
        c.outcome.status == 0 && c.counted == Vector(3) &&
          c.checkpoint == Present(GlobalPosition.first) && c.log == records
      ),
      stopped.toString
    )
  }
  Then("the next host counts only the order that came after it") { () =>
    val (store, checkpoints) = counting.get
    val next = run(book(store, "second", 4).andThen(count(store, checkpoints)))
    assert(next.counted == Vector(4) && next.checkpoint.exists(_.toLong == 2), next.toString)
  }
end EventingSteps
