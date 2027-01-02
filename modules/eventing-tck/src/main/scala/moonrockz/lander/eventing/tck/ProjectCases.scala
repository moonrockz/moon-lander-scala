package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.actors.*
import moonrockz.lander.eventing.*
import moonrockz.lander.testkit.must
import moonrockz.lander.testkit.Waits.{eventually, settle}
import moonrockz.lander.testkit.LongFor.*

/** The projection actor and the reactor handler: R673 and R674. No test waits for real time. */
private[tck] trait ProjectCases:
  self: EventingContract =>
  private val offline = EventStoreError.StorageError("s3cret")
  // Not a `val`: this trait starts before `kind` of the contract has its value.
  private def unknown = EventStoreError.CodecError(CodecError.UnknownEventType(kind))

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

  private def alarms(n: Int) = ActorCount.sizeOf(1 to n)
  private def add(store: EventStore, id: String) =
    store.append(
      stream,
      ExpectedVersion.Any,
      Chunk(must(codec.encode(1)).toProposedEvent(must(EventId.parse(id))))
    )

  "@j217.project R673 Poll schedule and immediate Wake" in check {
    ActorTestClock.run { clock =>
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
        _ <- clock.awaitPending()
        start <- clock.now
        _ <- add(pair._1, "late-1")
        _ <- worker.wake
        woken <- seen.take
        end <- clock.now
        _ <- clock.awaitRegistered(alarms(2))
        _ <- add(pair._1, "late-2")
        _ <- clock.advance(ms(999))
        // The alarm still waits, so nothing started a batch.
        armed <- clock.pending
        early <- seen.size
        _ <- clock.advance(ms(1))
        polled <- seen.take
        _ <- worker.stop
      yield
        assert(first == "event-1" && woken == "late-1" && start == end)
        assert(early == 0 && armed == alarms(1) && polled == "late-2")
    }
  }

  "@j217.project R673 Exponential backoff and recovery on transient store errors" in check {
    ActorTestClock.run { clock =>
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
        steps <- Kyo.foreach(Vector(1 -> 10, 2 -> 20, 3 -> 40)) { (n, delay) =>
          for
            _ <- clock.awaitRegistered(alarms(n))
            status <- worker.status
            _ <- clock.advance(ms(delay - 1))
            waiting <- calls.get
            armed <- clock.pending
            _ <- clock.advance(ms(1))
          yield (status.phase, waiting, armed.value)
        }
        // The alarm of the failed second event.
        _ <- clock.awaitRegistered(alarms(4))
        again <- worker.status
        attempts <- trace.attempts
        _ <- clock.advance(ms(10))
        _ <- clock.awaitRegistered(alarms(5))
        healthy <- worker.status
        _ <- worker.stop
      yield
        def phase(n: Int) = ProjectionPhase.BackingOff(must(AttemptCount.of(n)))
        assert(steps == Vector(1, 2, 3).map(n => (phase(n), n, 1)))
        assert(again.phase == phase(1) && again.processed == 1)
        assert(attempts == Vector(1, 2, 3, 1))
        assert(healthy.phase == ProjectionPhase.Running && healthy.processed == 2)
      end for
    }
  }

  "@j217.project R673 Failure limit or non-retryable codec error stops projection actor" in check {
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

  "@j217.project R673 Graceful stop cancels timers and drains current batch" in check {
    ActorTestClock.run { clock =>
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
          start <- clock.now
          stopping <- Fiber.init(worker.stop)
          _ <- eventually(worker.stopAsked)(identity)
          _ <- release.completeUnitDiscard
          end <- stopping.get
          same <- clock.now.map(_ == start)
          // No alarm is left, so a later time cannot start a batch.
          alarms <- clock.pending
          count <- calls.get
          ends <- trace.ends
          cp <- pair._2.load(projection)
          first <- position(pair._1, 1)
        yield
          assert(end == ProjectionEnd.Graceful && ends == Vector(end))
          assert(same && count == 1 && alarms == ActorCount.zero)
          assert(cp.isEmpty || cp == first)
          cp.isDefined
      for
        polling <- run((_, _) => (), _ => clock.awaitPending())
        backing <- run((_, _) => Abort.fail(offline), _ => clock.awaitPending())
        batch <- run((in, out) => in.completeUnitDiscard.andThen(out.get), _.get)
      yield assert(Vector(polling, backing, batch) == Vector(true, false, true))
    }
  }

  "@j217.project R673 A wake during a retry" in check {
    ActorTestClock.run { clock =>
      /** Wake the projection while its second try runs, and let that try end with `result`. */
      def run(result: Unit < (Async & Abort[EventStoreError])) =
        for
          pair <- seeded(2)
          entered <- gate
          release <- gate
          calls <- AtomicInt.init(0)
          before <- clock.totalRegistered
          worker <- ProjectionActor.start(
            catchUp(pair)(_ =>
              calls.incrementAndGet.map {
                case 1 => Abort.fail(offline)
                case 2 => entered.completeUnitDiscard.andThen(release.get).andThen(result)
                case _ => ()
              }
            ),
            ProjectionOptions(
              ms(60_000),
              CatchUpMode.SingleBatch,
              FailurePolicy.RetryForever(BackoffPolicy.fixed(ms(10)))
            )
          )
          _ <- clock.awaitRegistered(alarms(before.value + 1))
          _ <- clock.advance(ms(10))
          _ <- entered.get
          _ <- worker.wake
          _ <- release.completeUnitDiscard
          _ <- clock.awaitRegistered(alarms(before.value + 2))
          _ <- eventually(calls.get, tries = 2000)(_ >= 3)
          count <- calls.get
          _ <- worker.stop
        yield count
      for
        healthy <- run(())
        failing <- run(Abort.fail(offline))
      yield assert(healthy == 3 && failing == 2, s"calls: $healthy and $failing")
    }
  }

  "@j217.project R673 A cancelled projection reports its end" in check {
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

  "@j217.project R673 The scope closes after the report" in check {
    // The observer works for a while, so a scope that does not wait for it closes first.
    def work = (1 to 2_000_000).foldLeft(1)((sum, n) => sum * 31 + n)
    def close =
      for
        pair <- seeded(1)
        trace <- trace
        entered <- gate
        slow = EventingObserver {
          case _: Telemetry.ProjectionStopped => Sync.defer(work).unit
          case _ => ()
        }
        _ <- Scope.run {
          ProjectionActor
            .start(
              catchUp(pair)(_ => entered.completeUnitDiscard.andThen(Async.never)),
              observer = slow.combine(trace.observer())
            )
            .andThen(entered.get)
        }
        ends <- trace.ends
      yield ends
    Kyo
      .foreach(Vector.fill(5)(()))(_ => close)
      .map(all => assert(all.forall(_ == Vector(ProjectionEnd.Cancelled)), all.toString))
  }

  "@j217.project R673 A wake that waits behind a failed batch" in check {
    Clock.withTimeControl { time =>
      for
        pair <- seeded(1)
        entered <- gate
        release <- gate
        calls <- AtomicInt.init(0)
        worker <- ProjectionActor.start(
          catchUp(pair)(_ =>
            calls.incrementAndGet.map(n =>
              if n == 1 then
                entered.completeUnitDiscard.andThen(release.get).andThen(Abort.fail(offline))
              else ()
            )
          ),
          ProjectionOptions(
            ms(5000),
            failure = FailurePolicy.RetryForever(BackoffPolicy.fixed(ms(10)))
          )
        )
        _ <- entered.get
        // The batch runs, so this wake waits in the mailbox until the batch failed.
        _ <- worker.wake
        _ <- release.completeUnitDiscard
        _ <- time.awaitPendingSleepers(1)
        _ <- settle()
        early <- calls.get
        status <- worker.status
        _ <- time.advance(10.millis, Duration.Zero)
        _ <- eventually(calls.get)(_ >= 2)
        _ <- worker.stop
      yield assert(early == 1 && status.phase == ProjectionPhase.BackingOff(AttemptCount.first))
    }
  }

  "@j217.project R673 One report when ends compete" in check {

    /** Interrupt the first caller of `stop` during a batch. Its request holds, so the actor ends
      * after the batch, and two later callers get the same end.
      */
    val interrupted =
      for
        pair <- seeded(1)
        trace <- trace
        entered <- gate
        release <- gate
        worker <- ProjectionActor.start(
          catchUp(pair)(_ => entered.completeUnitDiscard.andThen(release.get)),
          observer = trace.observer()
        )
        _ <- entered.get
        caller <- Fiber.initUnscoped(worker.stop)
        _ <- eventually(worker.stopAsked)(identity)
        cut <- caller.interrupt
        _ <- release.completeUnitDiscard
        alone <- worker.join
        both <- Async.zip(worker.stop, worker.stop)
        ends <- trace.ends
      yield (cut, alone, both, ends)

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
      assert(stops.forall(_ == (true, graceful, (graceful, graceful), Vector(graceful))))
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

  "@j217.project R674 Reactor handler dispatches commands per stored event" in check {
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
      cp <- other._2.load(projection)
      last <- position(other._1, 2)
    yield
      val all = for e <- Vector(1, 2); c <- Vector("a", "b") yield lineage(e, c)
      assert(called == all && sent == all && cp.isDefined && cp == last)
  }

  "@j217.project R674 A closed target" in check {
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
