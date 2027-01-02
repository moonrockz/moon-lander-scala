package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.eventing.memory.*
import moonrockz.lander.actors.*
import moonrockz.lander.eventing.*
import moonrockz.lander.testkit.LongFor.*
import moonrockz.lander.testkit.must

/** Cases that need a snapshot store or the runtime clock. The contract asks an external store for
  * neither, so they belong to the memory binding: R664, R667, R670 and R672.
  */
private[tck] trait SnapshotCases:
  self: EventingContract =>
  private val content = must(ContentType.parse("application/octet-stream"))
  private def payload(n: Int) = Payload.Binary(Chunk(n.toByte), content)
  private def version(n: Int) = must(StreamVersion.parse(n))
  private val offline = EventStoreError.StorageError("s3cret")

  /** A state of 99 does not encode, and an empty payload does not decode. */
  private given states: SnapshotCodec[Int] = SnapshotCodec.instance()(
    n =>
      if n >= 99 then Result.fail(CodecError.EncodeFailed("s3cret"))
      else Result.succeed(payload(n)),
    {
      case Payload.Binary(bytes, _) if bytes.size == 1 => Result.succeed(bytes(0).toInt)
      case _ => Result.fail(CodecError.EncodeFailed("bad state"))
    }
  )

  /** A snapshot store that keeps each save in order and can fail. */
  final private class Shelf(
      base: InMemorySnapshotStore,
      saves: AtomicRef[Vector[Long]],
      val broken: AtomicRef[Boolean]
  ) extends SnapshotStore:
    def load(id: StreamId) = base.load(id)
    def save(snapshot: Snapshot) =
      saves.updateAndGet(_ :+ snapshot.streamVersion.toLong).andThen(broken.get).map { fails =>
        if fails then Abort.fail(offline) else base.save(snapshot)
      }
    def put(state: Int, at: Int, edit: Snapshot => Snapshot = identity) =
      base.save(
        edit(Snapshot(stream, version(at), payload = payload(state), recordedAt = Timestamp.zero))
      )
    def tried = saves.get
  end Shelf
  private def shelf =
    for
      base <- InMemorySnapshotStore.init
      saves <- AtomicRef.init(Vector.empty[Long])
      broken <- AtomicRef.init(false)
    yield Shelf(base, saves, broken)
  private def every(n: Int, shelf: Shelf) =
    Present(SnapshotConfig(shelf, EventClocks.runtime, must(SnapshotPolicy.every(n))))

  /** A store with `n` events, and a record of the reads after that. */
  private def stocked(n: Int) =
    for
      base <- newStore
      gen <- ids
      _ <- if n > 0 then DeciderRunner(base, decide, gen).execute(stream, n).unit else Kyo.unit
      store <- watched(base)()
    yield (store, gen, base)
  private def starts(reads: Vector[ReadStreamOptions]) =
    reads.map(_.fromVersion.fold(0L)(_.toLong))

  "@j217.decide R664 Startup hydration from existing stream and snapshot" in check {
    for
      (store, gen, base) <- stocked(4)
      shelf <- shelf
      _ <- shelf.put(103, 3)
      plain <- DeciderActor.spawn(stream, store, decide, gen)
      fromEvents <- plain.state
      actor <- DeciderActor.spawn(stream, store, decide, gen, snapshots = every(100, shelf))
      // The snapshot has another state than the events, so the sum shows where the actor started.
      fromSnapshot <- actor.state
      outcome <- actor.execute(1)
      reads <- store.reads.get
      size <- total(base)
    yield
      assert(fromEvents == 4 && fromSnapshot == 104)
      assert(outcome.events.map(_.streamVersion.toLong).toVector == Vector(5) && size == 5)
      assert(starts(reads) == Vector(0, 4))
  }

  "@j217.decide R667 Deterministic Receive test with in-memory store" in check {
    Clock.withTimeControl { _ =>
      val run =
        for
          (store, gen, _) <- stocked(1)
          trace <- AtomicRef.init(Vector.empty[Any])
          messages = script(trace)(2, 0, -1) :+ query(trace)
          run <- ReceiveTest.runTest(
            DeciderActor.receive(stream, store, decide, gen),
            messages,
            TestEnd.Close
          )
          answers <- trace.get
        yield (run.result, answers)
      for
        first <- run
        second <- run
      yield
        assert(first == second && first._1 == Present(Result.succeed(3)))
        assert(first._2.size == 4 && first._2.last == 3)
    }
  }

  "@j217.decide R670 Read only the events after the snapshot" in check {
    for
      (store, gen, _) <- stocked(7)
      shelf <- shelf
      _ <- shelf.put(2, 2)
      actor <- DeciderActor.spawn(
        stream,
        store,
        decide,
        gen,
        snapshots = every(100, shelf),
        readBatchSize = Present(must(BatchSize.parse(2)))
      )
      state <- actor.state
      reads <- store.reads.get
    yield assert(state == 7 && starts(reads) == Vector(3, 5, 7))
  }

  "@j217.decide R670 A snapshot that cannot be used" in check {
    val other = must(StreamId.parse("other"))
    val edits = Vector[(Int, Snapshot => Snapshot)](
      1 -> (_.copy(schemaVersion = must(SchemaVersion.parse(2)))),
      1 -> (_.copy(streamId = other)),
      1 -> (_.copy(payload = Payload.Binary(Chunk(), content))),
      3 -> identity
    )

    /** A store that gives the snapshot for each ID, so the actor must compare the ID itself. */
    def fixed(snapshot: Snapshot) = new SnapshotStore:
      def load(id: StreamId) = Present(snapshot)
      def save(snapshot: Snapshot) = ()
    def made(at: Int, edit: Snapshot => Snapshot) =
      edit(Snapshot(stream, version(at), payload = payload(50), recordedAt = Timestamp.zero))

    Kyo
      .foreachDiscard(edits) { (at, edit) =>
        for
          // The stream has two events, then the conflict adds the third one.
          (base, gen, _) <- stocked(2)
          rival = DeciderRunner(base, decide, gen)
          config = Present(SnapshotConfig.readOnly(fixed(made(at, edit))))
          actor <- DeciderActor.spawn(stream, base, decide, gen, snapshots = config)
          started <- actor.state
          before <- base.reads.get
          _ <- if at == 3 then Kyo.unit else rival.execute(stream, 1).unit
          outcome <- actor.execute(1)
          reads <- base.reads.get
        yield
          assert(started == 2 && starts(before) == Vector(0))
          assert(outcome.state == Present(if at == 3 then 3 else 4))
          assert(starts(reads).distinct == Vector(0))
      }
      .andThen {
        // The stream is absent, and a rival makes one event before the append. The snapshot is
        // after the end of the stream at the start and also after the conflict.
        for
          base <- newStore
          gen <- ids
          rival = DeciderRunner(base, decide, gen)
          store <- watched(base)(n => if n == 1 then rival.execute(stream, 1).unit else ())
          config = Present(SnapshotConfig.readOnly(fixed(made(5, identity))))
          actor <- DeciderActor.spawn(stream, store, decide, gen, snapshots = config)
          started <- actor.state
          outcome <- actor.execute(1)
          reads <- store.reads.get
        yield
          assert(started == 0 && outcome.state == Present(2))
          assert(starts(reads) == Vector(0, 0))
      }
  }

  "@j217.decide R670 Save by policy" in check {
    for
      (store, gen, _) <- stocked(0)
      shelf <- shelf
      actor <- DeciderActor.spawn(stream, store, decide, gen, snapshots = every(3, shelf))
      _ <- Kyo.foreachDiscard(Vector(1, 1, 0, -1, 2, 1, 1, 1))(actor.execute(_))
      saved <- shelf.tried
      kept <- shelf.load(stream)
      reader <- DeciderActor.spawn(
        stream,
        store,
        decide,
        gen,
        snapshots = Present(SnapshotConfig.readOnly(shelf))
      )
      _ <- reader.execute(5)
      same <- shelf.tried
    yield
      // The versions after the commits are 1, 2, 4, 5, 6 and 7.
      assert(saved == Vector(4, 7) && same == saved)
      assert(kept.map(s => s.streamVersion.toLong -> s.payload) == Present(7L -> payload(7)))
  }

  "@j217.decide R670 A failed save keeps the commit" in check {
    for
      (store, gen, base) <- stocked(0)
      shelf <- shelf
      trace <- trace
      log <- AtomicRef.init(Vector.empty[Telemetry])
      actor <- DeciderActor.spawn(
        stream,
        store,
        decide,
        gen,
        observer = trace.observer(e => log.updateAndGet(_ :+ e).unit),
        snapshots = every(2, shelf)
      )
      _ <- shelf.broken.set(true)
      failed <- actor.execute(2)
      _ <- shelf.broken.set(false)
      next <- actor.execute(1)
      unencoded <- actor.execute(96)
      reads <- store.reads.get
      tried <- shelf.tried
      kept <- shelf.load(stream)
      kinds <- log.get.map(_.collect { case Telemetry.SnapshotFailed(`stream`, kind) => kind })
      size <- total(base)
    yield
      assert(failed.state == Present(2) && next.state == Present(3))
      assert(unencoded.isAccepted && unencoded.state == Present(99) && size == 99)
      assert(tried == Vector(2, 3) && kept.exists(_.streamVersion.toLong == 3))
      assert(kinds == Vector(StoreErrorKind.StorageError, StoreErrorKind.CodecError))
      assert(reads.size == 1)
  }

  "@j217.decide R670 A failed save of a terminal commit" in check {
    for
      (store, gen, _) <- stocked(0)
      shelf <- shelf
      _ <- shelf.broken.set(true)
      sent <- AtomicRef.init(Vector.empty[Long])
      actor <- DeciderActor.spawn(
        stream,
        store,
        decide,
        gen,
        terminal = TerminalBehavior.StopAfterReply,
        fanOut = (e: StoredEvent[Int]) => sent.updateAndGet(_ :+ e.streamVersion.toLong).unit,
        snapshots = every(1, shelf)
      )
      outcome <- actor.execute(3)
      end <- actor.join
      rows <- sent.get
      tried <- shelf.tried
    yield
      assert(outcome.isAccepted && outcome.state == Present(3))
      assert(end == ActorEnd.Completed && rows == Vector(1, 2, 3) && tried == Vector(3))
  }

  "@j217.host R672 Virtual clock on wasm-gc and wall clock on event-loop targets" in check {

    /** The time of the event and the time of its snapshot. */
    def stamps =
      for
        store <- InMemoryEventStore.init(EventClocks.runtime)
        gen <- ids
        shelf <- shelf
        actor <- DeciderActor.spawn(stream, store, decide, gen, snapshots = every(1, shelf))
        outcome <- actor.execute(1)
        snapshot <- shelf.load(stream)
      yield outcome.events.map(_.recordedAt.epochMillis).toVector ++
        snapshot.map(_.recordedAt.epochMillis).toList
    def wall = Clock.now.map(_.toJava.toEpochMilli)
    def at(ms: Long) = Instant.fromJava(java.time.Instant.ofEpochMilli(ms))
    for
      (later, early) <- Clock.withTimeControl { time =>
        for
          _ <- time.set(at(1_767_225_600_123L))
          later <- stamps
          _ <- time.set(at(-5L))
          early <- stamps
        yield (later, early)
      }
      before <- wall
      real <- stamps
      after <- wall
    yield
      assert(later == Vector(1_767_225_600_123L, 1_767_225_600_123L) && early == Vector(0L, 0L))
      assert(real.size == 2 && real.forall(n => before <= n && n <= after))
    end for
  }
end SnapshotCases
