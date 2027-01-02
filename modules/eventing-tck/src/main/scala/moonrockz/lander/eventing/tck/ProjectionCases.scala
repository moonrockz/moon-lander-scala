package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.eventing.*
import moonrockz.lander.testkit.must

private[tck] trait ProjectionCases:
  self: EventingContract =>
  private[tck] def ms(n: Int) = must(TimeLimit.ofMillis(n))
  private[tck] def seeded(n: Int) = for
    store <- newStore
    run <- runner(store)
    _ <- run.execute(stream, n)
    cp <- newCheckpoints
  yield (store, cp)
  private[tck] def catchUp(pair: (EventStore, CheckpointStore))(
      handle: Chunk[StoredEvent[Int]] => Unit < (Async & Abort[EventStoreError])
  ) =
    CatchUpRunner(pair._1, pair._2, projection, BatchSize.first, ProjectionHandler(handle))

  "J2.4.project R108 retry only at the boundary despite wakes, then reset" in check {
    Clock.withTimeControl { time =>
      for
        pair <- seeded(1)
        tries <- AtomicRef.init(0)
        saved <- gate
        run = catchUp(pair)(_ =>
          tries
            .updateAndGet(_ + 1)
            .map(n => if n == 1 then Abort.fail(EventStoreError.StorageError("transient")) else ())
        )
        worker <- ProjectionActor.start(
          run,
          ProjectionOptions(
            ms(100),
            failure = FailurePolicy.RetryForever(BackoffPolicy.fixed(ms(10)))
          ),
          EventingObserver {
            case Telemetry.BatchProcessed(_, n, _) if n.value == 1 => saved.completeUnitDiscard
            case _ => ()
          }
        )
        _ <- time.awaitPendingSleepers(1)
        waiting <- worker.status
        _ <- worker.wake
        _ <- time.advance(9.millis, Duration.Zero)
        before <- tries.get
        _ <- time.advance(1.millis, Duration.Zero)
        _ <- saved.get
        after <- worker.status
        cp <- pair._2.load(projection)
        first <- position(pair._1, 1)
        _ <- worker.stop
      yield
        assert(waiting.phase == ProjectionPhase.BackingOff(AttemptCount.first))
        assert(before == 1 && after.phase == ProjectionPhase.Running)
        assert(cp.isDefined && cp == first)
    }
  }

  "J2.4.project R108 queued wakes coalesce into one extra batch" in check {
    for
      pair <- seeded(3)
      entered <- gate
      release <- gate
      second <- gate
      n <- AtomicRef.init(0)
      run = catchUp(pair)(_ =>
        n.updateAndGet(_ + 1).map {
          case 1 => entered.completeUnitDiscard.andThen(release.get)
          case _ => second.completeUnitDiscard
        }
      )
      worker <- ProjectionActor.start(
        run,
        ProjectionOptions(ms(60000), mode = CatchUpMode.SingleBatch)
      )
      _ <- entered.get
      _ <- Kyo.foreachDiscard(1 to 10)(_ => worker.wake)
      _ <- release.completeUnitDiscard
      _ <- second.get
      _ <- worker.stop
      count <- n.get
      status <- worker.status
    yield
      assert(count == 2)
      assert(status.phase == ProjectionPhase.Stopped(ProjectionEnd.Graceful))
  }

  "J2.4.project R108 immediate codec stop triggers one failure callback" in check {
    for
      pair <- seeded(1)
      seen <- AtomicRef.init(Vector.empty[EventStoreError])
      run = catchUp(pair)(_ =>
        Abort.fail(EventStoreError.CodecError(CodecError.UnknownEventType(kind)))
      )
      worker <- ProjectionActor.start(run, onFailure = e => seen.updateAndGet(_ :+ e).unit)
      end <- worker.join
      failures <- seen.get
      cp <- pair._2.load(projection)
    yield
      assert(end == ProjectionEnd.Failed(StoreErrorKind.CodecError))
      assert(failures.size == 1 && cp.isEmpty)
  }

  "J2.4.project R108 successful retry resets the limit before the next timed poll" in check {
    Clock.withTimeControl { time =>
      val limit = must(FailureLimit.of(2))
      val options = ProjectionOptions(
        ms(100),
        CatchUpMode.SingleBatch,
        FailurePolicy.StopAfter(limit, BackoffPolicy.fixed(ms(10)))
      )
      for
        pair <- seeded(2)
        calls <- AtomicRef.init(0)
        attempts <- AtomicRef.init(Vector.empty[Int])
        stopped <- AtomicRef.init(0)
        run = catchUp(pair)(_ =>
          calls
            .updateAndGet(_ + 1)
            .map(n =>
              if n == 2 then () else Abort.fail(EventStoreError.StorageError("unavailable"))
            )
        )
        worker <- ProjectionActor.start(
          run,
          options,
          EventingObserver {
            case Telemetry.BatchFailed(_, _, attempt) =>
              attempts.updateAndGet(_ :+ attempt.value).unit
            case _ => ()
          },
          _ => stopped.updateAndGet(_ + 1).unit
        )
        _ <- time.awaitPendingSleepers(1)
        _ <- time.advance(10.millis, Duration.Zero)
        _ <- time.awaitPendingSleepers(1)
        _ <- time.advance(99.millis, Duration.Zero)
        beforePoll <- calls.get
        _ <- time.advance(1.millis, Duration.Zero)
        _ <- time.awaitPendingSleepers(1)
        _ <- time.advance(9.millis, Duration.Zero)
        beforeRetry <- calls.get
        _ <- time.advance(1.millis, Duration.Zero)
        end <- worker.join
        _ <- worker.wake
        _ <- time.advance(500.millis, Duration.Zero)
        trace <- attempts.get
        count <- calls.get
        callbacks <- stopped.get
        saved <- pair._2.load(projection)
        first <- position(pair._1, 1)
      yield
        assert(beforePoll == 2 && beforeRetry == 3 && count == 4)
        assert(trace == Vector(1, 1, 2) && callbacks == 1)
        assert(end == ProjectionEnd.Failed(StoreErrorKind.StorageError))
        assert(saved.isDefined && saved == first)
      end for
    }
  }
end ProjectionCases
