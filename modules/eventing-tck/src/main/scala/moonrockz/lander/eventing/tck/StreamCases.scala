package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.eventing.*
import moonrockz.lander.actors.{ActorEnd, ActorError}

private[tck] trait StreamCases:
  self: EventingContract =>

  "J2.4.ship R107 hydrate once, recover an external write, reply before stopping" in check {
    for
      store <- newStore
      reads <- AtomicRef.init(0)
      gen <- ids
      external = DeciderRunner(store, decide, gen)
      _ <- external.execute(stream, 1)
      proxy = new EventStore:
        export store.{readAll, append, streamVersion}
        def readStream(id: StreamId, options: ReadStreamOptions) =
          reads.updateAndGet(_ + 1).andThen(store.readStream(id, options))
      actor <- DeciderActor.spawn(
        stream,
        proxy,
        decide,
        gen,
        terminal = TerminalBehavior.StopAfterReply
      )
      initial <- actor.state
      _ <- external.execute(stream, 1)
      outcome <- actor.execute(1)
      end <- actor.join
      count <- reads.get
      closed <- Abort.run[ActorError](actor.state)
    yield
      assert(initial == 1 && count == 2)
      assert(outcome.state == Present(3))
      assert(end == ActorEnd.Completed && closed == Result.fail(ActorError.Closed))
  }

  "J2.4.ship R107 exhaustion refreshes even the last conflict" in check {
    for
      store <- newStore
      gen <- ids
      actor <- DeciderActor.spawn(stream, store, decide, gen, retry = RetryPolicy.noRetry)
      _ <- DeciderRunner(store, decide, gen).execute(stream, 2)
      error <- Abort.run[EventStoreError](actor.execute(1))
      latest <- actor.state
      _ <- actor.execute(1)
      warm <- actor.state
    yield
      assert(error.failure.exists(_.isInstanceOf[EventStoreError.ConcurrencyConflict]))
      assert(latest == 2 && warm == 3)
  }

  "J2.4.ship R107 failed fan-out keeps the warm version, no-op and rejection stay quiet" in check {
    for
      store <- newStore
      gen <- ids
      trace <- AtomicRef.init(Vector.empty[Telemetry])
      fanOut <- AtomicRef.init(Vector.empty[Long])
      reads <- AtomicRef.init(0)
      counting = new EventStore:
        export store.{readAll, append, streamVersion}
        def readStream(id: StreamId, options: ReadStreamOptions) =
          reads.updateAndGet(_ + 1).andThen(store.readStream(id, options))
      actor <- DeciderActor.spawn(
        stream,
        counting,
        decide,
        gen,
        retry = RetryPolicy.noRetry,
        observer = EventingObserver(e => trace.updateAndGet(_ :+ e).unit),
        fanOut = (e: StoredEvent[Int]) =>
          fanOut.updateAndGet(_ :+ e.streamVersion.toLong).andThen(Abort.fail(ActorError.Closed))
      )
      _ <- actor.execute(1)
      _ <- actor.execute(0)
      _ <- actor.execute(-1)
      _ <- actor.execute(2)
      current <- actor.state
      events <- trace.get
      versions <- fanOut.get
      count <- reads.get
    yield
      assert(current == 3 && count == 1)
      assert(versions == Vector(1L, 2L, 3L))
      assert(events.count(_.isInstanceOf[Telemetry.PublishFailed]) == 3)
  }

  "J2.4.ship R107 undecodable commit replies with the codec error and closes" in check {
    val bad =
      EventCodec.instance[Int](codec.encode, (t, _) => Result.fail(CodecError.UnknownEventType(t)))
    for
      store <- newStore
      gen <- ids
      actor <- DeciderActor.spawn(stream, store, decide, gen)(using bad)
      answer <- Abort.run[EventStoreError](actor.execute(1))
      end <- actor.join
      rows <- store.readStream(stream)
    yield
      assert(answer.failure.exists(_.isInstanceOf[EventStoreError.CodecError]))
      assert(end == ActorEnd.Completed && rows.size == 1)
  }
end StreamCases
