package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.actors.*
import moonrockz.lander.eventing.*
import moonrockz.lander.testkit.LongFor.*
import moonrockz.lander.testkit.must

/** The decider actor and its program over a store: R664 to R667. */
private[tck] trait DecideCases:
  self: EventingContract =>
  private[tck] type Message = DeciderMessage[Int, Int, Int, String]
  private[tck] type Answer = Result[EventStoreError, CommandOutcome[Int, Int, String]]

  /** A store that counts its stream reads and runs `before` ahead of each append. */
  private[tck] class Watched(
      base: EventStore,
      val reads: AtomicRef[Vector[ReadStreamOptions]],
      before: Int => Unit < (Async & Abort[EventStoreError]),
      val expected: AtomicRef[Vector[ExpectedVersion]]
  ) extends EventStore:
    export base.{readAll, streamVersion}
    def readStream(id: StreamId, options: ReadStreamOptions) =
      reads.updateAndGet(_ :+ options).andThen(base.readStream(id, options))
    def append(
        id: StreamId,
        wanted: ExpectedVersion,
        events: Chunk[ProposedEvent],
        streamType: Maybe[StreamType]
    ) =
      expected
        .updateAndGet(_ :+ wanted)
        .map(all => before(all.size))
        .andThen(base.append(id, wanted, events, streamType))
  end Watched
  private[tck] def watched(base: EventStore)(
      before: Int => Unit < (Async & Abort[EventStoreError]) = _ => ()
  ) =
    for
      reads <- AtomicRef.init(Vector.empty[ReadStreamOptions])
      expected <- AtomicRef.init(Vector.empty[ExpectedVersion])
    yield Watched(base, reads, before, expected)

  private[tck] def total(store: EventStore) =
    store.readStream(stream).map(_.size)

  /** A reply port that puts each answer into one trace. */
  final private class Port[A](trace: AtomicRef[Vector[Any]]) extends Reply[A]:
    def send(value: A) = trace.updateAndGet(_ :+ value).andThen(ReplyOutcome.Delivered)
  private[tck] def script(trace: AtomicRef[Vector[Any]])(commands: Int*): Vector[Message] =
    commands.toVector.map(n => DeciderMessage.Execute(n, EventMetadata.empty, Port(trace)))
  private[tck] def query(trace: AtomicRef[Vector[Any]]): Message = DeciderMessage.Query(Port(trace))

  "@j217.decide R664 Sequential command execution and warm state query" in check {
    for
      base <- newStore
      store <- watched(base)()
      gen <- ids
      actor <- DeciderActor.spawn(stream, store, decide, gen)
      first <- actor.execute(1)
      second <- actor.execute(2)
      state <- actor.state
      reads <- store.reads.get
      rows <- base.readStream(stream)
    yield
      assert(first.isAccepted && second.isAccepted && state == 3)
      assert(rows.map(_.eventId.value).toVector == Vector("event-1", "event-2", "event-3"))
      assert(reads == Vector(ReadStreamOptions.default))
  }

  "@j217.decide R665 External write resolved by re-hydration retry" in check {
    for
      base <- newStore
      gen <- ids
      other = DeciderRunner(base, decide, gen)
      store <- watched(base)(n => if n == 1 then other.execute(stream, 1).unit else ())
      actor <- DeciderActor.spawn(stream, store, decide, gen)
      outcome <- actor.execute(1)
      reads <- store.reads.get
      size <- total(base)
    yield
      assert(outcome.isAccepted && outcome.state == Present(2))
      assert(reads.size == 2 && size == 2)
  }

  "@j217.decide R665 The command is decided again with the new state" in check {
    // Fill the order up to `n`. The events depend on the state, so the first decision is wrong
    // after the write of the other runner.
    val fill = Decider[Int, Int, Int, String](
      0,
      (n, have) => if have >= n then Result.fail("full") else Result.succeed(Chunk(n - have)),
      _ + _
    )
    def run(n: Int) =
      for
        base <- newStore
        gen <- ids
        other = DeciderRunner(base, decide, gen)
        store <- watched(base)(n => if n == 1 then other.execute(stream, 1).unit else ())
        actor <- DeciderActor.spawn(stream, store, fill, gen)
        outcome <- actor.execute(n)
        state <- actor.state
        rows <- base.readStream(stream)
        data = rows.map(row => must(codec.decodeStored(row)).data).toVector
      yield (outcome.events.map(_.data).toVector, outcome, state, data)
    for
      (added, _, state, stored) <- run(3)
      (none, outcome, same, kept) <- run(1)
    yield
      assert(added == Vector(2) && state == 3 && stored == Vector(1, 2))
      assert(none.isEmpty && outcome == CommandOutcome.Rejected("full"))
      assert(same == 1 && kept == Vector(1))
  }

  "@j217.decide R665 Retry ceiling exhausted" in check {
    for
      base <- newStore
      gen <- ids
      other = DeciderRunner(base, decide, gen)
      store <- watched(base)(_ => other.execute(stream, 1).unit)
      retry = must(RetryPolicy.parse(2))
      actor <- DeciderActor.spawn(stream, store, decide, gen, retry = retry)
      answer <- Abort.run[EventStoreError](actor.execute(1))
      state <- actor.state
      size <- total(base)
    yield
      assert(answer.failure.exists(_.isInstanceOf[EventStoreError.ConcurrencyConflict]))
      assert(state == 2 && size == 2)
  }

  "@j217.decide R665 The stream cannot be read after a conflict" in check {
    val offline = EventStoreError.StorageError("offline")
    for
      base <- newStore
      gen <- ids
      appends <- AtomicInt.init(0)
      other = DeciderRunner(base, decide, gen)
      store = new EventStore:
        export base.{readAll, streamVersion}
        def readStream(id: StreamId, options: ReadStreamOptions) =
          appends.get.map(n => if n > 0 then Abort.fail(offline) else base.readStream(id, options))
        def append(
            id: StreamId,
            expected: ExpectedVersion,
            events: Chunk[ProposedEvent],
            streamType: Maybe[StreamType]
        ) =
          other
            .execute(stream, 1)
            .andThen(appends.incrementAndGet)
            .andThen(base.append(id, expected, events, streamType))
      actor <- DeciderActor.spawn(stream, store, decide, gen)
      answer <- Abort.run[EventStoreError](actor.execute(1))
      end <- actor.join
    yield assert(answer == Result.fail(offline) && end == ActorEnd.Completed)
    end for
  }

  "@j217.decide R666 Stop after reaching terminal state" in check {
    for
      store <- newStore
      gen <- ids
      actor <- DeciderActor.spawn(
        stream,
        store,
        decide,
        gen,
        terminal = TerminalBehavior.StopAfterReply
      )
      _ <- actor.execute(2)
      open <- actor.state
      last <- actor.execute(1)
      end <- actor.join
      closed <- Abort.run[ActorError](actor.state)
    yield
      assert(open == 2 && last.state == Present(3))
      assert(end == ActorEnd.Completed && closed == Result.fail(ActorError.Closed))
  }

  "@j217.decide R666 Post-commit fan-out skips no-ops and rejections" in check {

    /** What a target gets for four commands: each version, and the size of the stream at that time.
      */
    def run(
        connect: Destination[StoredEvent[Int]] => (
            StoredEvent[Int] => Unit < DeciderActor.FanOut
        ) < (Scope & Sync & Abort[TopicError])
    ) =
      for
        store <- newStore
        gen <- ids
        seen <- AtomicRef.init(Vector.empty[(Long, Int)])
        target = Destination.from[StoredEvent[Int]](
          event =>
            Abort
              .run[EventStoreError](store.readStream(stream))
              .map(rows =>
                seen.updateAndGet(_ :+ (event.streamVersion.toLong, rows.foldError(_.size, _ => 0)))
              )
              .andThen(SendOutcome.Admitted),
          _ => moonrockz.lander.actors.Admission.Closed
        )
        send <- connect(target)
        actor <- DeciderActor.spawn(stream, store, decide, gen, fanOut = send)
        _ <- actor.execute(2)
        _ <- actor.execute(0)
        _ <- actor.execute(-1)
        _ <- actor.execute(1)
        rows <- seen.get
      yield rows
    for
      direct <- run(target => target.send)
      shared <- run(target =>
        Topic
          .create[StoredEvent[Int]]
          .map(topic => Actors.openScope.map(_.subscribe(topic, target)).andThen(topic.publish))
      )
    yield
      val stored = Vector((1L, 2), (2L, 2), (3L, 3))
      assert(direct == stored && shared == stored, s"$direct and $shared")
  }

  "@j217.decide R667 One program value, two runs" in check {
    for
      base <- newStore
      store <- watched(base)()
      gen <- ids
      trace <- AtomicRef.init(Vector.empty[Any])
      program = DeciderActor.receive(stream, store, decide, gen)
      stop = DeciderMessage.Stop[Int, Int, Int, String]()
      first <- ReceiveTest.runTest(program, script(trace)(1) :+ stop :+ query(trace))
      second <- ReceiveTest.runTest(program, script(trace)(1), TestEnd.Close)
      reads <- store.reads.get
      size <- total(base)
      answers <- trace.get
    yield
      assert(first.result == Present(Result.succeed(1)) && first.remaining.size == 1)
      assert(second.result == Present(Result.succeed(2)))
      assert(reads.size == 2 && size == 2 && answers.size == 2)
  }

  "@j217.decide R667 A stream that cannot be read" in check {
    val offline = EventStoreError.StorageError("offline")
    for
      base <- newStore
      store = new EventStore:
        export base.{append, readAll, streamVersion}
        def readStream(id: StreamId, options: ReadStreamOptions) = Abort.fail(offline)
      gen <- ids
      trace <- AtomicRef.init(Vector.empty[Any])
      run <- ReceiveTest.runTest(
        DeciderActor.receive(stream, store, decide, gen),
        script(trace)(1)
      )
      spawned <- Abort.run[EventStoreError](DeciderActor.spawn(stream, store, decide, gen))
      answers <- trace.get
    yield
      assert(run.result == Present(Result.fail(offline)))
      assert(run.remaining.size == 1 && answers.isEmpty)
      assert(spawned.failure == Present(offline))
    end for
  }
end DecideCases
