package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.actors.*
import moonrockz.lander.eventing.*
import moonrockz.lander.testkit.must
import moonrockz.lander.testkit.Waits.settle
import moonrockz.lander.testkit.LongFor.*

/** The projection actor and the reactor handler: R668 and R669. No test waits for real time. */
private[tck] trait ProjectCases:
  self: EventingContract =>
  private val offline = EventStoreError.StorageError("s3cret")
  private val unknown = EventStoreError.CodecError(CodecError.UnknownEventType(kind))

  /** All telemetry of one projection, and the errors that its failure callback got. */
  final private[tck] class Trace(
      events: AtomicRef[Vector[Telemetry]],
      errors: AtomicRef[Vector[EventStoreError]]
  ):
    def observer(also: Telemetry => Unit < Sync = _ => ()) =
      EventingObserver(e => events.updateAndGet(_ :+ e).andThen(also(e)))
    def onFailure(error: EventStoreError): Unit < Sync = errors.updateAndGet(_ :+ error).unit
    def ends = events.get.map(_.collect { case Telemetry.ProjectionStopped(_, end) => end })
    def attempts = events.get.map(_.collect { case Telemetry.BatchFailed(_, _, n) => n.value })
    def failures = errors.get
  private[tck] def trace =
    for
      events <- AtomicRef.init(Vector.empty[Telemetry])
      errors <- AtomicRef.init(Vector.empty[EventStoreError])
    yield Trace(events, errors)

  private def add(store: EventStore, id: String) =
    store.append(
      stream,
      ExpectedVersion.Any,
      Chunk(must(codec.encode(1)).toProposedEvent(must(EventId.parse(id))))
    )

  "@j217.project R668 Poll schedule and immediate Wake" in check {
    Clock.withTimeControl { time =>
      for
        pair <- seeded(1)
        seen <- Channel.init[String](8)
        worker <- ProjectionActor.start(
          catchUp(pair)(rows =>
            Abort.run[Closed](Kyo.foreachDiscard(rows)(r => seen.put(r.eventId.value))).unit
          ),
          ProjectionOptions(ms(1000))
        )
        first <- seen.take
        _ <- time.awaitPendingSleepers(1)
        start <- Clock.now
        _ <- add(pair._1, "late-1")
        _ <- worker.wake
        woken <- seen.take
        end <- Clock.now
        _ <- time.awaitPendingSleepers(1)
        _ <- add(pair._1, "late-2")
        _ <- time.advance(999.millis, Duration.Zero)
        _ <- settle()
        early <- seen.size
        _ <- time.advance(1.millis, Duration.Zero)
        polled <- seen.take
        _ <- worker.stop
      yield
        assert(first == "event-1" && woken == "late-1" && start == end)
        assert(early == 0 && polled == "late-2")
    }
  }

  "@j217.project R668 Exponential backoff and recovery on transient store errors" in check {
    Clock.withTimeControl { time =>
      val backoff = must(BackoffPolicy.of(ms(10), ms(1000), 2))
      for
        pair <- seeded(2)
        trace <- trace
        calls <- AtomicInt.init(0)
        worker <- ProjectionActor.start(
          // The batch of the second event fails one time, after the first event was processed.
          catchUp(pair)(_ =>
            calls.incrementAndGet.map(n => if n == 4 || n > 5 then () else Abort.fail(offline))
          ),
          ProjectionOptions(ms(5000), failure = FailurePolicy.RetryForever(backoff)),
          trace.observer()
        )
        // One millisecond before the boundary nothing runs, and at the boundary one try runs.
        steps <- Kyo.foreach(Vector(10, 20, 40)) { delay =>
          for
            _ <- time.awaitPendingSleepers(1)
            status <- worker.status
            before <- calls.get
            _ <- time.advance((delay - 1).millis, Duration.Zero)
            _ <- settle()
            waiting <- calls.get
            _ <- time.advance(1.millis, Duration.Zero)
          yield (status.phase, waiting - before)
        }
        _ <- time.awaitPendingSleepers(1)
        again <- worker.status
        attempts <- trace.attempts
        _ <- time.advance(10.millis, Duration.Zero)
        _ <- time.awaitPendingSleepers(1)
        healthy <- worker.status
        _ <- worker.stop
      yield
        def phase(n: Int) = ProjectionPhase.BackingOff(must(AttemptCount.of(n)))
        assert(steps == Vector(1, 2, 3).map(phase(_) -> 0))
        assert(again.phase == phase(1) && again.processed == 1)
        assert(attempts == Vector(1, 2, 3, 1))
        assert(healthy.phase == ProjectionPhase.Running && healthy.processed == 2)
      end for
    }
  }

  "@j217.project R668 Failure limit or non-retryable codec error stops projection actor" in check {
    Clock.withTimeControl { time =>
      def run(error: EventStoreError, limit: Int, waits: Int) =
        val policy =
          FailurePolicy.StopAfter(must(FailureLimit.of(limit)), BackoffPolicy.fixed(ms(10)))
        for
          pair <- seeded(1)
          trace <- trace
          worker <- ProjectionActor.start(
            catchUp(pair)(_ => Abort.fail(error)),
            ProjectionOptions(failure = policy),
            trace.observer(),
            trace.onFailure
          )
          _ <- Kyo.foreachDiscard(1 to waits)(_ =>
            time.awaitPendingSleepers(1).andThen(time.advance(10.millis, Duration.Zero))
          )
          end <- worker.join
          ends <- trace.ends
          attempts <- trace.attempts
          failures <- trace.failures
          position <- pair._2.load(projection)
        yield (end, ends, attempts, failures, position)
        end for
      end run
      for
        limited <- run(offline, 3, 2)
        codec <- run(unknown, 3, 0)
      yield
        val failed = ProjectionEnd.Failed(_)
        val storage = failed(StoreErrorKind.StorageError)
        val encoding = failed(StoreErrorKind.CodecError)
        assert(limited == (storage, Vector(storage), Vector(1, 2, 3), Vector(offline), Absent))
        assert(codec == (encoding, Vector(encoding), Vector(1), Vector(unknown), Absent))
    }
  }

  "@j217.project R668 Graceful stop cancels timers and drains current batch" in check {
    Clock.withTimeControl { time =>
      /** Stop at `reached`, and then let much time go by. */
      def run(
          handler: (Gate, Gate) => Unit < (Async & Abort[EventStoreError]),
          reached: Gate => Unit < Async
      ) =
        for
          pair <- seeded(2)
          trace <- trace
          calls <- AtomicInt.init(0)
          entered <- gate
          release <- gate
          worker <- ProjectionActor.start(
            catchUp(pair)(_ => calls.incrementAndGet.andThen(handler(entered, release))),
            ProjectionOptions(
              ms(1000),
              CatchUpMode.SingleBatch,
              FailurePolicy.RetryForever(BackoffPolicy.fixed(ms(1000)))
            ),
            trace.observer()
          )
          _ <- reached(entered)
          start <- Clock.now
          stopping <- Fiber.init(worker.stop)
          _ <- settle()
          _ <- release.completeUnitDiscard
          end <- stopping.get
          same <- Clock.now.map(_ == start)
          _ <- time.advance(5000.millis, Duration.Zero)
          _ <- settle()
          count <- calls.get
          ends <- trace.ends
          position <- pair._2.load(projection)
        yield
          assert(end == ProjectionEnd.Graceful && ends == Vector(end))
          assert(same && count == 1)
          position.map(_.toLong)
      for
        polling <- run((_, _) => (), _ => time.awaitPendingSleepers(1))
        backing <- run((_, _) => Abort.fail(offline), _ => time.awaitPendingSleepers(1))
        batch <- run((in, out) => in.completeUnitDiscard.andThen(out.get), _.get)
      yield assert(
        Vector(polling, backing, batch) == Vector(Present(1L), Absent, Present(1L))
      )
    }
  }

  "@j217.project R668 A cancelled projection reports its end" in check {
    for
      pair <- seeded(1)
      trace <- trace
      entered <- gate
      worker <- Scope.run {
        ProjectionActor
          .start(
            catchUp(pair)(_ => entered.completeUnitDiscard.andThen(Async.never)),
            observer = trace.observer()
          )
          .map(worker => entered.get.andThen(worker))
      }
      // The scope returned, so the report must be there without one more wait.
      status <- worker.status
      ends <- trace.ends
      joined <- worker.join
    yield
      assert(status.phase == ProjectionPhase.Stopped(ProjectionEnd.Cancelled))
      assert(ends == Vector(ProjectionEnd.Cancelled) && joined == ProjectionEnd.Cancelled)
  }

  "@j217.project R668 One report when ends compete" in check {

    /** Interrupt the first caller of `stop` during a batch, and then stop with two callers. */
    val interrupted =
      for
        pair <- seeded(1)
        trace <- trace
        entered <- gate
        release <- gate
        asked <- gate
        worker <- ProjectionActor.start(
          catchUp(pair)(_ => entered.completeUnitDiscard.andThen(release.get)),
          observer = trace.observer()
        )
        _ <- entered.get
        caller <- Fiber.initUnscoped(asked.completeUnitDiscard.andThen(worker.stop))
        _ <- asked.get
        _ <- settle()
        _ <- caller.interrupt
        others <- Fiber.init(Async.zip(worker.stop, worker.stop))
        _ <- release.completeUnitDiscard
        both <- others.get
        ends <- trace.ends
      yield (both._1, both._2, ends)

    /** Close the scope when the observer or the callback gets a step of a terminal failure. */
    def closed(at: (Telemetry => Boolean, Boolean)) =
      for
        pair <- seeded(1)
        trace <- trace
        reached <- gate
        worker <- Scope.run {
          ProjectionActor
            .start(
              catchUp(pair)(_ => Abort.fail(unknown)),
              observer = trace.observer(e => if at._1(e) then reached.completeUnitDiscard else ()),
              onFailure =
                e => trace.onFailure(e).andThen(if at._2 then reached.completeUnitDiscard else ())
            )
            .map(worker => reached.get.andThen(worker))
        }
        status <- worker.status
        ends <- trace.ends
        failures <- trace.failures
      yield (status.phase, ends, failures)

    for
      stops <- Kyo.foreach(Vector.fill(10)(()))(_ => interrupted)
      closes <- Kyo.foreach(
        Vector[(Telemetry => Boolean, Boolean)](
          (_.isInstanceOf[Telemetry.BatchFailed], false),
          (_.isInstanceOf[Telemetry.ProjectionStopped], false),
          (_ => false, true)
        )
      )(closed)
    yield
      val graceful = ProjectionEnd.Graceful
      val failed = ProjectionEnd.Failed(StoreErrorKind.CodecError)
      assert(stops.forall(_ == (graceful, graceful, Vector(graceful))))
      assert(
        closes.forall(_ == (ProjectionPhase.Stopped(failed), Vector(failed), Vector(unknown)))
      )
    end for
  }

  /** Two events with two commands each, and the lineage of each command. */
  private def lineage(event: Int, command: String) = s"$command from event-$event for buyer"
  private def describe(command: String, data: EventMetadata) =
    s"$command from ${data.causationId.fold("-")(_.value)} for ${data.correlationId.fold("-")(_.value)}"
  private val twoEach = Reactor[Int, String](_ => Chunk("a", "b"))
  private def bought(n: Int) =
    for
      store <- newStore
      checkpoints <- newCheckpoints
      run <- runner(store)
      _ <- run.execute(
        stream,
        n,
        EventMetadata(CorrelationId.parse("buyer").toMaybe, Absent, Map("token" -> "s3cret"))
      )
    yield (store, checkpoints)
  private def react(pair: (EventStore, CheckpointStore), handler: ProjectionHandler[Int]) =
    Abort.run[EventStoreError](
      CatchUpRunner(pair._1, pair._2, projection, must(BatchSize.parse(2)), handler).catchUpOnce
    )

  "@j217.project R669 Reactor handler dispatches commands per stored event" in check {
    for
      pair <- bought(2)
      direct <- AtomicRef.init(Vector.empty[String])
      _ <- react(
        pair,
        Reactions.projection(twoEach)((c, m) => direct.updateAndGet(_ :+ describe(c, m)).unit)
      )
      other <- bought(2)
      actor <- Actors.start[Vector[String], Either[Reply[Vector[String]], String]](Vector()) {
        case (seen, Right(text)) => Next.Continue(seen :+ text)
        case (seen, Left(reply)) => reply.send(seen).andThen(Next.Continue(seen))
      }
      _ <- react(
        other,
        ActorReactions.projection(twoEach, actor.ref.toDestination)((c, m) => Right(describe(c, m)))
      )
      sent <- actor.ref.ask[Vector[String]](Left(_))
      called <- direct.get
      position <- other._2.load(projection)
    yield
      val all = for e <- Vector(1, 2); c <- Vector("a", "b") yield lineage(e, c)
      assert(called == all && sent == all && position.exists(_.toLong == 2))
  }

  "@j217.project R669 A closed target" in check {
    for
      pair <- bought(2)
      actor <- Actors.start[Int, String](0)((n, _) =>
        if n == 1 then Next.Stop else Next.Continue(n + 1)
      )
      // The target ends after its second message, and the handler waits for that end.
      target = Destination.from[String](
        text =>
          Abort.run[ActorError](actor.ref.send(text)).map {
            case Result.Success(_) if text == "b" => actor.join.andThen(SendOutcome.Admitted)
            case Result.Success(_) => SendOutcome.Admitted
            case _ => SendOutcome.Rejected
          },
        actor.ref.trySend
      )
      result <- react(pair, ActorReactions.projection(twoEach, target)((c, _) => c))
      position <- pair._2.load(projection)
    yield
      assert(result.failure == Present(EventStoreError.StorageError("reactor target failed")))
      assert(position.isEmpty)
  }
end ProjectCases
