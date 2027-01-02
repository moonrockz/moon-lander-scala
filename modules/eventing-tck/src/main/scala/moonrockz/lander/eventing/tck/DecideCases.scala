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
      appends: AtomicInt
  ) extends EventStore:
    export base.{readAll, streamVersion}
    def readStream(id: StreamId, options: ReadStreamOptions) =
      reads.updateAndGet(_ :+ options).andThen(base.readStream(id, options))
    def append(
        id: StreamId,
        expected: ExpectedVersion,
        events: Chunk[ProposedEvent],
        streamType: Maybe[StreamType]
    ) =
      appends.incrementAndGet
        .map(before)
        .andThen(base.append(id, expected, events, streamType))
  end Watched
  private[tck] def watched(base: EventStore)(
      before: Int => Unit < (Async & Abort[EventStoreError]) = _ => ()
  ) =
    for
      reads <- AtomicRef.init(Vector.empty[ReadStreamOptions])
      appends <- AtomicInt.init(0)
    yield Watched(base, reads, before, appends)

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

    /** The versions that a target gets for five commands. */
    def run(
        connect: Destination[StoredEvent[Int]] => (
            StoredEvent[Int] => Unit < DeciderActor.FanOut
        ) < (Scope & Sync & Abort[TopicError])
    ) =
      for
        store <- newStore
        gen <- ids
        seen <- Channel.init[StoredEvent[Int]](8)
        send <- connect(Destination.fromChannel(seen))
        actor <- DeciderActor.spawn(stream, store, decide, gen, fanOut = send)
        _ <- actor.execute(2)
        _ <- actor.execute(0)
        _ <- actor.execute(-1)
        _ <- actor.execute(1)
        rows <- seen.drain
      yield rows.map(_.streamVersion.toLong).toVector
    for
      direct <- run(target => target.send)
      shared <- run(target =>
        Topic
          .create[StoredEvent[Int]]
          .map(topic => Actors.openScope.map(_.subscribe(topic, target)).andThen(topic.publish))
      )
    yield assert(direct == Vector(1, 2, 3) && shared == Vector(1, 2, 3))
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
