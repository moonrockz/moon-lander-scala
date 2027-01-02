package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.eventing.*
import moonrockz.lander.mediator.*
import moonrockz.lander.testkit.must

/** The command sender and its publisher over a store: R659 and R660. */
private[tck] trait NotifyCases:
  self: EventingContract =>
  private type Row = StoredEvent[Int]
  private type Sent = CommandOutcome[Int, Int, String]
  private type Failed = SendError | MediatorError

  /** A store with one sender, and everything that its observer got. */
  final private class Shop(
      val store: EventStore,
      run: DeciderRunner[Int, Int, Int, String],
      val log: AtomicRef[Vector[Telemetry]]
  ):
    val observer = EventingObserver(e => log.updateAndGet(_ :+ e).unit)
    def send(
        command: Int,
        publisher: EventPublisher[Unit, Int] = EventPublisher.silent[Unit, Int]
    ): Result[Failed, Sent] < Async =
      val sender = EventBridge.sender[Unit, Int, Int, Int, String](run, publisher, observer)
      Abort.run[Failed](sender.send((), StreamCommand(stream, command)))
    def versions = store.readStream(stream).map(_.map(_.streamVersion.toLong).toVector)
  private def open(store: EventStore) =
    for
      run <- runner(store)
      log <- AtomicRef.init(Vector.empty[Telemetry])
    yield Shop(store, run, log)
  private def shop = newStore.map(open)
  private def committed(n: Int) = CommandResult.Accepted(must(CommittedCount.of(n)))

  "@j217.notify R659 Accepted command returns stored events and records telemetry" in check {
    for
      shop <- shop
      answer <- shop.send(2)
      stored <- shop.versions
      log <- shop.log.get
    yield
      val outcome = must(answer)
      assert(outcome.isAccepted && outcome.state == Present(2))
      assert(
        outcome.events.map(_.streamVersion.toLong).toVector == stored && stored == Vector(1, 2)
      )
      assert(log == Vector(Telemetry.CommandExecuted(stream, Absent, committed(2))))
  }

  "@j217.notify R659 No-op and rejected commands do not publish events" in check {
    for
      shop <- shop
      published <- AtomicInt.init(0)
      topic = Mediator.topic[Unit, Row, Nothing]((_, _) => published.incrementAndGet.unit)
      same <- shop.send(0, EventPublisher.perEvent(topic))
      refused <- shop.send(-1, EventPublisher.perEvent(topic))
      count <- published.get
      stored <- shop.versions
      log <- shop.log.get
    yield
      assert(same == Result.succeed(CommandOutcome.NoOp(0)))
      assert(refused == Result.succeed(CommandOutcome.Rejected("negative")))
      assert(count == 0 && stored.isEmpty)
      assert(
        log == Vector(CommandResult.NoOp, CommandResult.Rejected)
          .map(Telemetry.CommandExecuted(stream, Absent, _))
      )
  }

  "@j217.notify R659 Store failure propagates and records telemetry" in check {
    val error = EventStoreError.StorageError("s3cret")
    for
      store <- newStore
      shop <- open(new EventStore:
        export store.{append, readAll, streamVersion}
        def readStream(id: StreamId, options: ReadStreamOptions) = Abort.fail(error))
      published <- AtomicInt.init(0)
      topic = Mediator.topic[Unit, Row, Nothing]((_, _) => published.incrementAndGet.unit)
      answer <- shop.send(1, EventPublisher.perEvent(topic))
      count <- published.get
      log <- shop.log.get
    yield
      assert(answer == Result.fail(error) && count == 0)
      assert(log == Vector(Telemetry.CommandFailed(stream, Absent, StoreErrorKind.StorageError)))
  }

  "@j217.notify R659 Context metadata enrichment" in check {
    for
      store <- newStore
      run <- runner(store)
      sender = EventBridge.sender[String, Int, Int, Int, String](
        run,
        metadata = (buyer, q) => q.metadata.withCorrelationId(CorrelationId.parse(buyer).toMaybe)
      )
      _ <- sender.send("buyer-7", StreamCommand(stream, 2))
      rows <- store.readStream(stream)
    yield assert(
      rows.map(_.metadata.correlationId.fold("")(_.value)).toVector == Vector("buyer-7", "buyer-7")
    )
  }

  "@j217.notify R660 Per-event sequential publication preserves stream order" in check {
    for
      shop <- shop
      seen <- AtomicRef.init(Vector.empty[(Long, Int)])
      topic = Mediator.topic[Unit, Row, EventStoreError]((_, e) =>
        shop.versions.map(all => seen.updateAndGet(_ :+ (e.streamVersion.toLong -> all.size)).unit)
      )
      answer <- shop.send(3, EventPublisher.perEvent(topic))
      trace <- seen.get
    yield
      assert(answer.isSuccess)
      assert(trace == Vector(1L -> 3, 2L -> 3, 3L -> 3))
  }

  "@j217.notify R660 Per-event concurrent dispatch and batch publication" in check {
    for
      shop <- shop
      first <- gate
      second <- gate
      // Each handler waits for the other one, so the publication ends only if they overlap.
      met <- AtomicRef.init(Vector.empty[(Long, Int)])
      note = (e: Row) =>
        shop.versions.map(all => met.updateAndGet(_ :+ (e.streamVersion.toLong -> all.size)).unit)
      pair = Mediator
        .topic[Unit, Row, EventStoreError]((_, e) =>
          first.completeUnitDiscard.andThen(second.get).andThen(note(e))
        )
        .add((_, e) => second.completeUnitDiscard.andThen(first.get).andThen(note(e)))
      overlapped <- shop.send(1, EventPublisher.perEvent(pair, DispatchMode.Concurrent))
      batches <- AtomicRef.init(Vector.empty[(Vector[Long], Int)])
      whole = Mediator.topic[Unit, Chunk[Row], EventStoreError]((_, rows) =>
        shop.versions.map(all =>
          batches.updateAndGet(_ :+ (rows.map(_.streamVersion.toLong).toVector -> all.size)).unit
        )
      )
      batched <- shop.send(2, EventPublisher.batch(whole))
      both <- met.get
      seen <- batches.get
    yield
      assert(overlapped.isSuccess && batched.isSuccess)
      assert(both == Vector(1L -> 1, 1L -> 1))
      assert(seen == Vector(Vector(2L, 3L) -> 3))
  }

  private val failsAtTwo = Mediator.topic[Unit, Row, String]((_, e) =>
    if e.streamVersion.toLong == 2 then Abort.fail("s3cret cause") else ()
  )

  "@j217.notify R660 Post-commit publish failure under PropagateError" in check {
    for
      shop <- shop
      answer <- shop.send(3, EventPublisher.perEvent(failsAtTwo))
      stored <- shop.versions
    yield
      assert(stored == Vector(1, 2, 3))
      answer match
        case Result.Failure(e: PostCommitFailure) =>
          assert(e.streamId == stream && e.lastVersion.toLong == 3)
          assert(e.position.index == 1 && e.position.count.value == 3)
          val causes = e.cause.failure.collect { case MediatorError.PublishFailed(report) =>
            report.failures.map(_.cause.failure)
          }
          assert(causes == Present(Vector(Present("s3cret cause"))))
          assert(
            e.toString == "Post-commit event publish failed on stream 'order-99' at event index 1 " +
              "after committing 3 events (last version 3)"
          )
        case other => fail(s"no post-commit failure: $other")
  }

  "@j217.notify R660 Post-commit publish failure under RecordAndContinue" in check {
    val publisher = EventPublisher.perEvent[Unit, Int, String](
      failsAtTwo,
      failure = PublishFailurePolicy.RecordAndContinue
    )
    for
      shop <- shop
      answer <- shop.send(3, publisher)
      log <- shop.log.get
    yield
      val outcome = must(answer)
      assert(outcome.state == Present(3) && outcome.events.size == 3)
      val failures = log.collect { case Telemetry.PublishFailed(id, p) =>
        (id, p.index, p.count.value)
      }
      assert(failures == Vector((stream, 1, 3)))
  }
end NotifyCases
