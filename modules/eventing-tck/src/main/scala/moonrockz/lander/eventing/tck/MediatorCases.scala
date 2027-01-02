package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.eventing.*
import moonrockz.lander.mediator.*
import moonrockz.lander.testkit.must

private[tck] trait MediatorCases:
  self: EventingContract =>
  private val two = must(CommittedCount.of(2))

  "J2.4.place R105 preview runs middleware and preserves pure decision and rejection" in check {
    val sender = EventBridge
      .preview[Unit, Int, Int, Int, String](decide)
      .use((_, q, next) => next((q._1 + 1, q._2)))
    for
      ok <- sender.send((), (0, 2))
      bad <- sender.send((), (0, -1))
    yield
      assert(ok == Result.succeed(Decision(1, 3, Chunk(1, 1), true)))
      assert(bad == Result.fail("negative"))
  }

  "J2.4.place R105 continue after a failed subscriber, preserve metadata and map only rejection" in check {
    val trace = must(CorrelationId.parse("trace"))
    for
      store <- newStore
      run <- runner(store)
      events <- AtomicRef.init(Vector.empty[Telemetry])
      rows <- AtomicRef.init(Vector.empty[StoredEvent[Int]])
      topic = Mediator.topic[Unit, StoredEvent[Int], String] { (_, e) =>
        rows.updateAndGet(_ :+ e).map(all => if all.size == 1 then Abort.fail("offline") else ())
      }
      sender = EventBridge
        .sender[Unit, Int, Int, Int, String](
          run,
          EventPublisher.perEvent(topic, failure = PublishFailurePolicy.RecordAndContinue),
          EventingObserver(e => events.updateAndGet(_ :+ e).unit),
          (_, q) => q.metadata.withCorrelationId(Present(trace))
        )
        .use(EventBridge.reject(identity))
      cmd = StreamCommand(stream, 2)
      ok <- sender.send((), cmd)
      same <- sender.send((), cmd.copy(command = 0))
      bad <- Abort.run[MediatorError](sender.send((), cmd.copy(command = -1)))
      seen <- rows.get
      log <- events.get
    yield
      assert(ok.isAccepted && same.isNoOp && bad == Result.fail(MediatorError.Rejected("negative")))
      assert(cmd.metadata == EventMetadata.empty && seen.size == 2)
      assert(seen.forall(_.metadata.correlationId == Present(trace)))
      assert(
        log.collect { case Telemetry.CommandExecuted(_, _, outcome) => outcome } ==
          Vector(CommandResult.Accepted(two), CommandResult.NoOp, CommandResult.Rejected)
      )
      assert(log.count(_.isInstanceOf[Telemetry.PublishFailed]) == 1)
    end for
  }

  "J2.4.place R105 concurrent batch overlaps subscribers and retains index zero on failure" in check {
    for
      store <- newStore
      run <- runner(store)
      first <- gate
      second <- gate
      seen <- AtomicRef.init(Vector.empty[Long])
      topic = Mediator
        .topic[Unit, Chunk[StoredEvent[Int]], String] { (_, batch) =>
          first.completeUnitDiscard
            .andThen(second.get)
            .andThen(seen.set(batch.map(_.streamVersion.toLong).toVector))
        }
        .add((_, _) => first.get.andThen(second.completeUnitDiscard).andThen(Abort.fail("offline")))
      sender = EventBridge.sender[Unit, Int, Int, Int, String](
        run,
        EventPublisher.batch(topic, DispatchMode.Concurrent)
      )
      result <- Abort.run[SendError | MediatorError](sender.send((), StreamCommand(stream, 2)))
      values <- seen.get
    yield
      assert(values == Vector(1L, 2L))
      result match
        case Result.Failure(e: PostCommitFailure) =>
          assert(e.position.index == 0 && e.position.count == two)
          assert(e.cause.failure.exists(_.isInstanceOf[MediatorError.PublishFailed]))
        case _ => fail("publish failure")
  }

  "J2.4.place R105 preserve append errors, classify without publishing" in check {
    val error = EventStoreError.InvalidStream(stream, "secret")
    for
      store <- newStore
      offline = new EventStore:
        export store.{readAll, readStream, streamVersion}
        def append(
            id: StreamId,
            expected: ExpectedVersion,
            events: Chunk[ProposedEvent],
            st: Maybe[StreamType]
        ) =
          Abort.fail(error)
      run <- runner(offline)
      trace <- AtomicRef.init(Vector.empty[Telemetry])
      published <- AtomicInt.init(0)
      topic = Mediator.topic[Unit, StoredEvent[Int], Nothing]((_, _) =>
        published.incrementAndGet.unit
      )
      sender = EventBridge.sender[Unit, Int, Int, Int, String](
        run,
        EventPublisher.perEvent(topic),
        EventingObserver(e => trace.updateAndGet(_ :+ e).unit)
      )
      answer <- Abort.run[SendError | MediatorError](sender.send((), StreamCommand(stream, 1)))
      sent <- published.get
      log <- trace.get
    yield
      assert(answer == Result.fail(error) && sent == 0)
      assert(log == Vector(Telemetry.CommandFailed(stream, Absent, StoreErrorKind.InvalidStream)))
    end for
  }

  "J2.4.route R106 topic preserves causal lineage and emission order, excludes custom metadata" in check {
    val correlation = must(CorrelationId.parse("buyer"))
    val data =
      EventMetadata(Present(correlation), CausationId.parse("old").toMaybe, Map("secret" -> "x"))
    for
      store <- newStore
      run <- runner(store)
      outcome <- run.execute(stream, 1, data)
      event = outcome.events.head
      seen <- AtomicRef.init(Vector.empty[StreamCommand[Int]])
      sender = Mediator.sender[Unit, StreamCommand[Int], Unit, Nothing]((_, q) =>
        seen.updateAndGet(_ :+ q).unit
      )
      topic = Mediator
        .topic[Unit, StoredEvent[Int], Nothing](
          EventBridge.handler(Reactor[Int, Int](n => Chunk(n, n + 1)), (e, _) => e.streamId, sender)
        )
        .add(EventBridge.handler(Reactor.empty[Int, Int], (e, _) => e.streamId, sender))
      _ <- topic.publish((), event)
      sent <- seen.get
    yield
      assert(sent.map(_.command) == Vector(1, 2))
      assert(
        sent.forall(q =>
          q.streamId == stream && q.metadata.custom.isEmpty &&
            q.metadata.correlationId == Present(correlation) && q.metadata.causationId.exists(
              _.value == event.eventId.value
            )
        )
      )
    end for
  }

  "J2.4.route R106 failure keeps the checkpoint and replays in event and emission order" in check {
    for
      pair <- seeded(2)
      seen <- AtomicRef.init(Vector.empty[String])
      handler = EventBridge.projection(Reactor[Int, String](_ => Chunk("a", "b"))) { (c, m) =>
        seen.updateAndGet(_ :+ (m.causationId.fold("")(_.value) + c)).map { all =>
          if all.size == 2 then Abort.fail(EventStoreError.StorageError("offline")) else ()
        }
      }
      run = CatchUpRunner(
        pair._1,
        pair._2,
        projection,
        must(BatchSize.parse(2)),
        handler
      )
      failure <- Abort.run[EventStoreError](run.catchUpOnce)
      before <- pair._2.load(projection)
      _ <- run.catchUpOnce
      after <- pair._2.load(projection)
      last <- position(pair._1, 2)
      commands <- seen.get
    yield
      assert(failure.isFailure && before.isEmpty && after.isDefined && after == last)
      assert(
        commands == Vector("event-1a", "event-1b", "event-1a", "event-1b", "event-2a", "event-2b")
      )
  }
end MediatorCases
