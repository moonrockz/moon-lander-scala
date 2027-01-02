package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.actors.AdmissionPolicy.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.{Waits, must}

/** Black-box public conformance contract for supervised, fixed, and elastic `ManagedPool`s (`R613`,
  * `R614`, `R616`, `R617`, `R618`). Runs deterministically on JVM, Scala.js, and Scala Native.
  */
abstract class ElasticWorkerContract extends Test[Async]:
  def platform: ManagedWorkerPlatform

  private def check(body: Unit < (Async & Scope & Abort[Any]))(using AssertScope): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def limits(pending: Int, waiters: Int): QueueLimits =
    must(QueueLimits.of(pending, waiters))
  private def restartCount(n: Int): RestartCount = must(RestartCount.of(n))

  private def await(condition: => Boolean < Sync): Unit < Async =
    Waits.eventually(condition)(identity).unit

  private enum ManagedReq derives CanEqual:
    case Hold(id: Int)
    case Read(id: Int)
    case Fail

  private val atlasHash: KeyHash = KeyHash.of(0x890c8c80c57b984cL)
  private val lunaHash: KeyHash = KeyHash.of(0xb1ba25adf2988067L)

  private def projectKey(req: ManagedReq): Int = req match
    case ManagedReq.Hold(n) => n % 2
    case ManagedReq.Read(n) => n % 2
    case ManagedReq.Fail => 0

  private val projectDispatch: DispatchPolicy[ManagedReq] =
    DispatchPolicy.Keyed(
      req => if projectKey(req) == 1 then atlasHash else lunaHash,
      (a, b) => projectKey(a) == projectKey(b)
    )

  // --- Source compatibility & ManagedSession termination (J215-3, J215-12) ---

  "J215-12 legacy ActorPlatform implementation compiles unchanged alongside ManagedWorkerPlatform" in {
    final class LegacyPlatform extends ActorPlatform:
      def receive[M, K](
          mailbox: MailboxPolicy,
          cleanup: ActorCleanup
      )(
          program: ActorInbox[M, K] => Unit < (Scope & Async & Abort[Throwable])
      ): Actor[M] < (Scope & Sync) = Actors.receive(mailbox, cleanup)(program)
      def startTimed[S, M, K](initial: S, mailbox: MailboxPolicy)(
          handle: (ActorTimers[K, M], S, M) => Next[S] < (Async & Abort[Throwable])
      ): Actor[M] < (Sync & Scope) = Actors.startTimed(initial, mailbox)(handle)
      def start[S, M](
          initial: S,
          mailbox: MailboxPolicy,
          onStop: () => Unit < Sync,
          payload: PayloadPolicy[M]
      )(
          handle: (S, M) => Next[S] < (Async & Abort[Throwable])
      ): Actor[M] < (Scope & Sync) = Actors.start(initial, mailbox, onStop, payload)(handle)
      def startWith[S, M](
          initial: => S < (Async & Abort[Throwable]),
          mailbox: MailboxPolicy,
          onStop: () => Unit < Sync,
          payload: PayloadPolicy[M]
      )(
          handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
      ): Actor[M] < (Scope & Async & Abort[Throwable]) =
        Actors.startWith(initial, mailbox, onStop, payload)(handle)
      def gather[Q, E, A](
          branches: Vector[Branch[Q]],
          limit: FanOutLimit,
          policy: CompletionPolicy,
          deadline: Option[Clock.Deadline]
      )(
          invoke: (Branch[Q], Option[Clock.Deadline]) => Result[E, A] < Async
      ): GatherReport[E, A] < (Async & Abort[CoordinationError]) =
        Actors.gather(branches, limit, policy, deadline)(invoke)
      def events: RuntimeEvents < (Sync & Scope) = Actors.events
      def sendRepeated[M](
          ref: ActorRef[M],
          schedule: ActorSchedule,
          message: M
      ): ActorTimer < (Sync & Scope) = Actors.sendRepeated(ref, schedule, message)
      def router[M](
          members: Vector[ActorRef[M]],
          routing: Routing[M]
      ): Router[M] < (Sync & Abort[InvalidPoolSize]) = Actors.router(members, routing)
      def pool[Q, A](size: PoolSize, pending: MailboxCapacity, routing: Routing[Q])(
          create: Int => WorkerSession[Q, A]
      ): WorkerPool[Q, A] < (Scope & Sync) = Actors.pool(size, pending, routing)(create)
      def firstAvailable[Q, A](size: PoolSize, limits: QueueLimits)(
          create: Int => WorkerSession[Q, A]
      ): AvailablePool[Q, A] < (Scope & Sync) = Actors.firstAvailable(size, limits)(create)
    end LegacyPlatform
    val legacy: ActorPlatform = new LegacyPlatform
    assert(legacy != null)
  }

  "J215-3 ManagedSession.inMemory wakes concurrent exit observers and runs release once" in check {
    for
      releases <- AtomicInt.init(0)
      session <- ManagedSession.inMemory[Int, Int](
        (_, n) => n * 2,
        release = () => releases.incrementAndGet.unit
      )
      observer1 <- Fiber.init(session.waitExit())
      observer2 <- Fiber.init(session.waitExit())
      _ <- observer1.interruptAwait
      _ <- session.close()
      _ <- session.kill()
      _ <- observer2.get
      count <- releases.get
    yield assert(count == 1)
  }

  // --- R613: Supervised session lifetimes and restart windows ---

  "R613 An exit arrives before the final reply: buffered reply succeeds and next call uses fresh session" in ActorTestClock
    .run { clock =>
      check {
        for
          started <- AtomicInt.init(0)
          exitNow <- Fiber.Promise.init[Unit, Any]
          replyNow <- Fiber.Promise.init[Unit, Any]
          exitedObserved <- AtomicInt.init(0)
          budget = must(RestartBudget.of(restartCount(3), ms(10_000), Vector(ms(10))))
          spec = WorkerSpec.default.withRestartBudget(budget)
          pool <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(4, 2),
            spec = spec,
            observe = Some {
              case WorkerEvent.UnexpectedExit(_, _) => exitedObserved.incrementAndGet.unit
              case _ => ()
            }
          ) { _ =>
            for
              gen <- started.incrementAndGet
              exited <- Fiber.Promise.init[Unit, Any]
            yield ManagedSession.of[Int, Int](
              initialize = () => (),
              invoke = (_, n) =>
                if gen == 1 then exitNow.completeUnitDiscard.andThen(replyNow.get).andThen(n * 10)
                else n * 100,
              close = () => exited.completeUnitDiscard,
              kill = () => exited.completeUnitDiscard,
              waitExit = () =>
                if gen == 1 then exitNow.get.andThen(exited.completeUnitDiscard)
                else exited.get
            )
          }
          first <- Fiber.init(pool.call(1))
          _ <- exitNow.get
          // Wait until session 1's exit transitions live count to 0 (ExitedWhileBusy) before releasing reply!
          _ <- await(pool.metrics.map(_.live.value == 0))
          _ <- replyNow.completeUnitDiscard
          r1 <- first.get
          _ <- await(exitedObserved.get.map(_ == 1))
          // Next call waits out 10ms backoff and runs on fresh session #2.
          second <- Fiber.init(pool.call(2))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          _ <- clock.advance(ms(10))
          r2 <- second.get
          totalStarts <- started.get
          _ <- pool.shutdown
        yield assert(r1 == 10 && r2 == 200 && totalStarts == 2)
      }
    }

  "R613 Restart window: exhaustion refuses calls until oldest failure ages out" in ActorTestClock
    .run { clock =>
      check {
        val boom = new RuntimeException("crash")
        for
          starts <- AtomicInt.init(0)
          budget = must(RestartBudget.of(restartCount(2), ms(100), Vector(ms(10))))
          spec = WorkerSpec.default.withRestartBudget(budget)
          pool <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(4, 2),
            spec = spec
          ) { _ =>
            starts.incrementAndGet.map { gen =>
              ManagedSession.inMemory[Int, Int]((_, n) =>
                if n < 0 then Abort.fail(boom) else gen * 10 + n
              )
            }
          }
          f1 <- Abort.run[ManagedPoolError](pool.call(-1))
          // Wait 10ms backoff before 2nd failure.
          second <- Fiber.init(Abort.run[ManagedPoolError](pool.call(-2)))
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(10))
          f2 <- second.get
          // Budget of 2 restarts in 100ms is now exhausted!
          exhausted <- Abort.run[ManagedPoolError](pool.call(1))
          // Advance 89ms (total t=99ms): oldest failure at t=0 still in window -> still exhausted.
          _ <- clock.advance(ms(89))
          stillExhausted <- Abort.run[ManagedPoolError](pool.call(2))
          // Advance 1ms (total t=100ms): oldest failure at t=0 left window -> spawns session 3!
          _ <- clock.advance(ms(1))
          recovered <- pool.call(3)
          totalStarts <- starts.get
          _ <- pool.shutdown
        yield
          assert(f1.failure.contains(ManagedPoolError.Failed(boom)))
          assert(f2.failure.contains(ManagedPoolError.Failed(boom)))
          assert(exhausted.failure.contains(ManagedPoolError.RestartBudgetExhausted))
          assert(stillExhausted.failure.contains(ManagedPoolError.RestartBudgetExhausted))
          assert(recovered == 33 && totalStarts == 3)
        end for
      }
    }

  "R613 Unexpected idle exit consumes restart budget and escalates" in ActorTestClock.run { clock =>
    check {
      for
        starts <- AtomicInt.init(0)
        exits <- AtomicInt.init(0)
        triggers <- AtomicRef.init(Vector.empty[Fiber.Promise[Unit, Any]])
        budget = must(RestartBudget.of(restartCount(2), ms(1000), Vector(ms(10))))
        spec = WorkerSpec.default.withRestartBudget(budget)
        pool <- platform.managedPool[Int, Int](
          PoolSizing.Fixed(size(1)),
          DispatchPolicy.FirstAvailable,
          limits(2, 1),
          spec = spec,
          observe = Some {
            case WorkerEvent.UnexpectedExit(_, _) => exits.incrementAndGet.unit
            case _ => ()
          }
        ) { _ =>
          for
            gen <- starts.incrementAndGet
            trigger <- Fiber.Promise.init[Unit, Any]
            _ <- triggers.updateAndGet(_ :+ trigger)
          yield ManagedSession.of[Int, Int](
            initialize = () => (),
            invoke = (_, n) => gen * 100 + n,
            close = () => trigger.completeUnitDiscard,
            kill = () => trigger.completeUnitDiscard,
            waitExit = () => trigger.get
          )
        }
        r1 <- pool.call(1)
        t1 <- triggers.get.map(_.head)
        _ <- t1.completeUnitDiscard
        _ <- await(exits.get.map(_ == 1))
        _ <- clock.advance(ms(10))
        r2 <- pool.call(2)
        t2 <- triggers.get.map(_(1))
        _ <- t2.completeUnitDiscard
        _ <- await(exits.get.map(_ == 2))
        exhausted <- Abort.run[ManagedPoolError](pool.call(3))
        totalStarts <- starts.get
        _ <- pool.shutdown
      yield
        assert(r1 == 101 && r2 == 202 && totalStarts == 2)
        assert(exhausted.failure.contains(ManagedPoolError.RestartBudgetExhausted))
    }
  }

  "R613 Temporary startup failure does not retry and charges only the failed startup" in check {
    val refused = new RuntimeException("first startup refused")
    for
      starts <- AtomicInt.init(0)
      pool <- platform.managedPool[Int, Int](
        PoolSizing.Fixed(size(2)),
        DispatchPolicy.FirstAvailable,
        limits(4, 1),
        spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
      ) { _ =>
        starts.incrementAndGet.map { n =>
          ManagedSession.inMemory[Int, Int](
            (_, v) => v * 2,
            initialize = () => if n == 1 then Abort.fail(refused) else ()
          )
        }
      }
      first <- Abort.run[ManagedPoolError](pool.call(1))
      afterFirst <- starts.get
      second <- pool.call(21)
      _ <- pool.shutdown
    yield
      assert(first.failure.contains(ManagedPoolError.Failed(refused)))
      assert(afterFirst == 1 && second == 42)
    end for
  }

  "R613 Handshake timeout bounds initialization and Graceful stop falls back to kill after stopGrace" in ActorTestClock
    .run { clock =>
      check {
        for
          initStarted <- Fiber.Promise.init[Unit, Any]
          closedGate <- Fiber.Promise.init[Unit, Any]
          closed <- AtomicInt.init(0)
          killed <- AtomicInt.init(0)
          budget = must(RestartBudget.of(restartCount(3), ms(10_000), Vector(ms(5))))
          spec = WorkerSpec.default
            .withRestartBudget(budget)
            .withCallTimeout(ms(20))
            .withStopGrace(ms(10))
          pool <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = spec
          ) { _ =>
            Fiber.Promise.init[Unit, Any].map { exitGate =>
              ManagedSession.of[Int, Int](
                initialize = () => initStarted.completeUnitDiscard.andThen(Async.never),
                invoke = (_, n) => n,
                // Ignore close() so stopGrace expires and kill() must fire!
                close = () => closed.incrementAndGet.andThen(closedGate.completeUnitDiscard),
                kill = () => killed.incrementAndGet.andThen(exitGate.completeUnitDiscard),
                waitExit = () => exitGate.get
              )
            }
          }
          callFiber <- Fiber.init(Abort.run[ManagedPoolError](pool.call(1)))
          // Wait until driver returned the session and initialize() is parked (not just startupTimer).
          _ <- initStarted.get
          // Advance 20ms: handshake hits callTimeout -> invokes close() and waits stopGrace (10ms).
          _ <- clock.advance(ms(20))
          _ <- closedGate.get
          killedBeforeGrace <- killed.get
          // Advance 10ms: stopGrace expires -> invokes kill() and finishes teardown -> call fails!
          _ <- clock.advance(ms(10))
          outcome <- callFiber.get
          killedAfterGrace <- killed.get
          _ <- pool.shutdown
        yield
          assert(killedBeforeGrace == 0 && killedAfterGrace == 1)
          assert(outcome.failure.exists(_.isInstanceOf[ManagedPoolError.Failed]))
      }
    }

  // --- R614 & R616: Elastic pool supervision and safe membership handoff ---

  "R614 R616 Sustained independent demand and Work in flight: key fencing, priority, cancellation, and handoff" in ActorTestClock
    .run { clock =>
      check {
        val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30_000)))
        for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          calls <- AtomicRef.init(Vector.empty[(Int, ManagedReq)])
          events = scala.collection.mutable.ArrayBuffer.empty[PoolEvent]
          pool <- platform.managedPool[ManagedReq, Int](
            PoolSizing.Elastic(policy),
            projectDispatch,
            limits(6, 1),
            measure = Some(m => events.synchronized { val _ = events += m.reason })
          ) { slot =>
            ManagedSession.inMemory[ManagedReq, Int]((_, req) =>
              calls
                .updateAndGet(_ :+ (slot.value -> req))
                .andThen(req match
                  case ManagedReq.Hold(_) =>
                    holdStarted.completeUnitDiscard.andThen(holdRelease.get)
                  case _ => ())
                .andThen(slot.value)
            )
          }
          // Atlas (odd=1) runs on slot 0.
          held <- Fiber.init(pool.call(ManagedReq.Hold(1), CallPriority.Batch))
          _ <- holdStarted.get
          // Queue Atlas(Batch=3), Luna(Batch=2), Atlas(Interactive=5), Atlas(Batch=7 to cancel).
          batch <- Fiber.init(pool.call(ManagedReq.Read(3), CallPriority.Batch))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          stable <- Fiber.init(pool.call(ManagedReq.Read(2), CallPriority.Batch))
          _ <- await(pool.metrics.map(_.pending.value == 2))
          urgent <- Fiber.init(pool.call(ManagedReq.Read(5), CallPriority.Interactive))
          _ <- await(pool.metrics.map(_.pending.value == 3))
          cancelled <- Fiber.init(Abort.run[ManagedPoolError](pool.call(ManagedReq.Read(7))))
          _ <- await(pool.metrics.map(_.pending.value == 4))
          // Advance threshold (10ms) -> slot 1 grows and publishes!
          _ <- clock.advance(ms(10))
          _ <- await(pool.metrics.map(_.slots.value == 2))
          _ <- cancelled.interruptAwait
          // Atlas is STILL fenced by Hold(1) on slot 0, so a 40ms Atlas deadline expires queued!
          dl <- Clock.deadline(40.millis)
          fenced <- Fiber.init(
            Abort.run[ManagedPoolError](
              pool.call(ManagedReq.Read(9), CallPriority.Interactive, deadline = Some(dl))
            )
          )
          _ <- await(pool.metrics.map(_.pending.value == 4))
          _ <- clock.advance(ms(40))
          fencedOutcome <- fenced.get
          // Still only Hold(1) has been dispatched!
          beforeReleaseCalls <- calls.get
          _ <- holdRelease.completeUnitDiscard
          rHeld <- held.get
          rStable <- stable.get
          rUrgent <- urgent.get
          rBatch <- batch.get
          allCalls <- calls.get
          allEvents <- Sync.defer(events.synchronized(events.toVector))
          _ <- pool.shutdown
        yield
          assert(fencedOutcome.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)))
          assert(beforeReleaseCalls == Vector((0, ManagedReq.Hold(1))))
          assert(rHeld == 0 && rStable == 0 && rUrgent == 1 && rBatch == 1)
          // Priority & FIFO preserved on slot 1 after fence cleared; cancelled Read(7) never ran!
          assert(
            allCalls.filter(_._1 == 1) == Vector((1, ManagedReq.Read(5)), (1, ManagedReq.Read(3)))
          )
          assert(allCalls.length == 4)
          assert(allEvents.contains(PoolEvent.Handoff))
          assert(allEvents.exists { case PoolEvent.Grew(s) => s.value == 1; case _ => false })
        end for
      }
    }

  "R614 No useful growth: single hot key never grows a second slot" in ActorTestClock.run { clock =>
    check {
      val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30_000)))
      for
        started <- AtomicRef.init(Vector.empty[Int])
        holdStarted <- Fiber.Promise.init[Unit, Any]
        holdRelease <- Fiber.Promise.init[Unit, Any]
        pool <- platform.managedPool[ManagedReq, Int](
          PoolSizing.Elastic(policy),
          projectDispatch,
          limits(4, 1)
        ) { slot =>
          started
            .updateAndGet(_ :+ slot.value)
            .andThen(
              ManagedSession.inMemory[ManagedReq, Int]((_, req) =>
                val wait: Unit < Async = req match
                  case ManagedReq.Hold(_) =>
                    holdStarted.completeUnitDiscard.andThen(holdRelease.get)
                  case _ => ()
                wait.andThen(slot.value)
              )
            )
        }
        held <- Fiber.init(pool.call(ManagedReq.Hold(1)))
        _ <- holdStarted.get
        dl <- Clock.deadline(60.millis)
        waiting <- Fiber.init(
          Abort.run[ManagedPoolError](
            pool.call(ManagedReq.Read(3), CallPriority.Interactive, deadline = Some(dl))
          )
        )
        _ <- await(pool.metrics.map(_.pending.value == 1))
        _ <- clock.advance(ms(60))
        expired <- waiting.get
        m <- pool.metrics
        _ <- holdRelease.completeUnitDiscard
        rHeld <- held.get
        rNext <- pool.call(ManagedReq.Read(5))
        s <- started.get
        _ <- pool.shutdown
      yield
        assert(expired.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)))
        assert(m.slots.value == 1 && s == Vector(0) && rHeld == 0 && rNext == 0)
      end for
    }
  }

  "R614 Failed growth: candidate rollback preserves membership, cleans up, and keeps restart budget" in ActorTestClock
    .run { clock =>
      check {
        val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30_000)))
        val initErr = new RuntimeException("candidate boom")
        for
          started <- AtomicRef.init(Vector.empty[Int])
          released <- AtomicInt.init(0)
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          events = scala.collection.mutable.ArrayBuffer.empty[PoolEvent]
          // Keep pressure sustained across failed growth and verify candidate respects its backoff
          // (default 100ms > 20ms cooldown) before succeeding on retry (`J215-C13`)!
          slot1Attempts <- AtomicInt.init(0)
          pool <- platform.managedPool[ManagedReq, Int](
            PoolSizing.Elastic(policy),
            projectDispatch,
            limits(4, 1),
            spec = WorkerSpec.default.withRestartBudget(
              must(RestartBudget.of(restartCount(3), ms(10_000), Vector(ms(50))))
            ),
            measure = Some(m => events.synchronized { val _ = events += m.reason })
          ) { slot =>
            started
              .updateAndGet(_ :+ slot.value)
              .andThen(
                ManagedSession.inMemory[ManagedReq, Int](
                  invoke = (_, req) =>
                    val wait: Unit < Async = req match
                      case ManagedReq.Hold(_) =>
                        holdStarted.completeUnitDiscard.andThen(holdRelease.get)
                      case _ => ()
                    wait.andThen(slot.value)
                  ,
                  initialize = () =>
                    if slot.value == 1 then
                      slot1Attempts.incrementAndGet
                        .map(n => if n == 1 then Abort.fail(initErr) else ())
                    else (),
                  release = () => released.incrementAndGet.unit
                )
              )
          }
          held <- Fiber.init(pool.call(ManagedReq.Hold(2))) // Luna on slot 0
          _ <- holdStarted.get
          origRev <- pool.metrics.map(_.revision)
          queued <- Fiber.init(pool.call(ManagedReq.Read(1))) // Atlas wants slot 1
          _ <- await(pool.metrics.map(_.pending.value == 1))
          _ <- clock.advance(ms(10))
          _ <- await(Sync.defer(events.synchronized(events.exists {
            case PoolEvent.StartupFailed(s) => s.value == 1
            case _ => false
          })))
          afterFail <- pool.metrics
          relAfterFail <- released.get
          // Advance 49ms (past 20ms cooldown, 1ms BEFORE 50ms candidate backoff) -> NO retry yet!
          _ <- clock.advance(ms(49))
          attemptsBeforeBackoff <- slot1Attempts.get
          // Advance 1ms (exact 50ms candidate backoff) -> candidate retries, succeeds, and serves Atlas on slot 1!
          _ <- clock.advance(ms(1))
          r2 <- queued.get
          attemptsAfterBackoff <- slot1Attempts.get
          _ <- holdRelease.completeUnitDiscard
          r1 <- held.get
          _ <- pool.shutdown
          totalRel <- released.get
          s <- started.get
        yield
          assert(afterFail.slots.value == 1 && afterFail.revision == origRev)
          assert(relAfterFail == 1 && attemptsBeforeBackoff == 1 && attemptsAfterBackoff == 2)
          assert(r1 == 0 && r2 == 1 && totalRel == 3 && s == Vector(0, 1, 1))
        end for
      }
    }

  "R614 R617 Independent growth and Idle capacity: retires above minimum, waits for exit, and preserves idleSince across Cold (J215-8)" in ActorTestClock
    .run { clock =>
      check {
        // WorkerSpec.idleTimeout (10ms) < ElasticPolicy.idle (30ms) proves J215-8!
        val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30)))
        val spec = WorkerSpec.default.withIdleTimeout(ms(10))
        for
          started <- AtomicRef.init(Vector.empty[Int])
          released <- AtomicRef.init(Vector.empty[Int])
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          pool <- platform.managedPool[ManagedReq, Int](
            PoolSizing.Elastic(policy),
            DispatchPolicy.FirstAvailable,
            limits(4, 1),
            spec = spec
          ) { slot =>
            started
              .updateAndGet(_ :+ slot.value)
              .andThen(
                ManagedSession.inMemory[ManagedReq, Int](
                  invoke = (_, req) =>
                    val wait: Unit < Async = req match
                      case ManagedReq.Hold(_) =>
                        holdStarted.completeUnitDiscard.andThen(holdRelease.get)
                      case _ => ()
                    wait.andThen(slot.value)
                  ,
                  release = () => released.updateAndGet(_ :+ slot.value).unit
                )
              )
          }
          held <- Fiber.init(pool.call(ManagedReq.Hold(1)))
          _ <- holdStarted.get
          second <- Fiber.init(pool.call(ManagedReq.Read(2)))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          // Advance 10ms -> FirstAvailable grows slot 1!
          _ <- clock.advance(ms(10))
          r2 <- second.get
          grewMetrics <- pool.metrics
          // At +10ms (t=20ms): slot 1's session retires cleanly via WorkerSpec.idleTimeout -> Cold,
          // while logical slot 1 STILL remains in membership (slots == 2)!
          _ <- clock.advance(ms(10))
          _ <- await(released.get.map(_ == Vector(1)))
          afterSessionRetire <- pool.metrics
          // At +19ms (t=39ms, 29ms since slot 1 became idle): still 2 slots!
          _ <- clock.advance(ms(19))
          at29ms <- pool.metrics
          // At +1ms (t=40ms, 30ms since slot 1 became idle, cooldown 20ms also elapsed): shrinks to 1!
          _ <- clock.advance(ms(1))
          _ <- await(pool.metrics.map(_.slots.value == 1))
          afterShrink <- pool.metrics
          // Subsequent independent job grows slot 1 cleanly again!
          third <- Fiber.init(pool.call(ManagedReq.Read(3), CallPriority.Interactive))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          _ <- clock.advance(ms(20)) // cooldown 20ms > threshold 10ms
          r3 <- third.get
          _ <- holdRelease.completeUnitDiscard
          r1 <- held.get
          _ <- pool.shutdown
        yield
          assert(r1 == 0 && r2 == 1 && r3 == 1)
          assert(grewMetrics.slots.value == 2)
          assert(afterSessionRetire.slots.value == 2 && afterSessionRetire.live.value == 1)
          assert(at29ms.slots.value == 2)
          assert(
            afterShrink.slots.value == 1 && afterShrink.revision.value > grewMetrics.revision.value
          )
        end for
      }
    }

  "R614 Cold slot contention separates keys for both Atlas/Luna submission orders (J215-7)" in ActorTestClock
    .run { clock =>
      check {
        val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30_000)))
        // Order A: Luna first (stays on gated slot 0), Atlas second (won by slot 1 -> runs immediately!).
        val runOrderA = for
          slot0Gate <- Fiber.Promise.init[Unit, Any]
          pool <- platform.managedPool[ManagedReq, Int](
            PoolSizing.Elastic(policy),
            projectDispatch,
            limits(4, 1)
          ) { slot =>
            ManagedSession.inMemory[ManagedReq, Int](
              invoke = (_, _) => slot.value,
              initialize = () => if slot.value == 0 then slot0Gate.get else ()
            )
          }
          lunaCall <- Fiber.init(pool.call(ManagedReq.Read(2)))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          atlasCall <- Fiber.init(pool.call(ManagedReq.Read(1), CallPriority.Interactive))
          _ <- await(pool.metrics.map(_.pending.value == 2))
          _ <- clock.advance(ms(10))
          atlasSlot <- atlasCall.get // Atlas completes on slot 1 while slot 0 is still gated!
          _ <- slot0Gate.completeUnitDiscard
          lunaSlot <- lunaCall.get
          _ <- pool.shutdown
        yield assert(atlasSlot == 1 && lunaSlot == 0)

        // Order B: Atlas first (on gated slot 0), Luna second -> slot 1 grows and wins Atlas (the rendezvous winner!),
        // while Luna still waits for slot 0!
        val runOrderB = for
          slot0Gate <- Fiber.Promise.init[Unit, Any]
          pool <- platform.managedPool[ManagedReq, Int](
            PoolSizing.Elastic(policy),
            projectDispatch,
            limits(4, 1)
          ) { slot =>
            ManagedSession.inMemory[ManagedReq, Int](
              invoke = (_, _) => slot.value,
              initialize = () => if slot.value == 0 then slot0Gate.get else ()
            )
          }
          atlasCall <- Fiber.init(pool.call(ManagedReq.Read(1)))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          lunaCall <- Fiber.init(pool.call(ManagedReq.Read(2), CallPriority.Interactive))
          _ <- await(pool.metrics.map(_.pending.value == 2))
          _ <- clock.advance(ms(10))
          atlasSlot <-
            atlasCall.get // Atlas (winner of slot 1) executes on slot 1 before slot 0 opens!
          lunaStillWaiting <- lunaCall.poll
          _ <- slot0Gate.completeUnitDiscard
          lunaSlot <- lunaCall.get
          _ <- pool.shutdown
        yield assert(atlasSlot == 1 && lunaStillWaiting.isEmpty && lunaSlot == 0)

        runOrderA.andThen(runOrderB)
      }
    }

  "R616 Stop during resize: closes admission, settles active and waiting callers with Stopping, and reaps all sessions" in ActorTestClock
    .run { clock =>
      check {
        val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30_000)))
        for
          slot0Active <- Fiber.Promise.init[Unit, Any]
          slot1InitStarted <- Fiber.Promise.init[Unit, Any]
          reaped <- AtomicInt.init(0)
          pool <- platform.managedPool[ManagedReq, Int](
            PoolSizing.Elastic(policy),
            DispatchPolicy.FirstAvailable,
            limits(1, 1)
          ) { slot =>
            ManagedSession.inMemory[ManagedReq, Int](
              invoke = (_, _) => slot0Active.completeUnitDiscard.andThen(Async.never),
              initialize = () =>
                if slot.value == 1 then slot1InitStarted.completeUnitDiscard.andThen(Async.never)
                else (),
              release = () => reaped.incrementAndGet.unit
            )
          }
          active <- Fiber.init(Abort.run[ManagedPoolError](pool.call(ManagedReq.Hold(1))))
          _ <- slot0Active.get
          queued <- Fiber.init(Abort.run[ManagedPoolError](pool.call(ManagedReq.Read(2))))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          blocked <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call(ManagedReq.Read(3), admission = Suspend))
          )
          _ <- await(pool.metrics.map(_.waiting.value == 1))
          _ <- clock.advance(ms(10))
          _ <- slot1InitStarted.get
          // Shutdown overlaps active call, pending call, blocked waiter, and joining slot 1!
          _ <- pool.shutdown
          rActive <- active.get
          rQueued <- queued.get
          rBlocked <- blocked.get
          rLate <- Abort.run[ManagedPoolError](pool.call(ManagedReq.Read(4)))
          m <- pool.metrics
          reapCount <- reaped.get
        yield
          assert(rActive.failure.contains(ManagedPoolError.Stopping))
          assert(rQueued.failure.contains(ManagedPoolError.Stopping))
          assert(rBlocked.failure.contains(ManagedPoolError.Stopping))
          assert(rLate.failure.contains(ManagedPoolError.Stopping))
          assert(m.pending.value == 0 && m.waiting.value == 0 && reapCount == 2)
        end for
      }
    }

  // --- R617 & R618: Managed bounded admission, FIFO promotion, cancellation, and deadlines ---

  "R618 Work limit reached, Bounded producers and FIFO promotion, and Admission cutoff precedence (J215-15)" in ActorTestClock
    .run { clock =>
      check {
        for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          log <- AtomicRef.init(Vector.empty[Int])
          pool <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(1, 2)
          ) { _ =>
            ManagedSession.inMemory[Int, Int]((_, n) =>
              log
                .updateAndGet(_ :+ n)
                .andThen(if n == 1 then holdStarted.completeUnitDiscard.andThen(holdRelease.get)
                else ())
                .andThen(n)
            )
          }
          first <- Fiber.init(pool.call(1))
          _ <- holdStarted.get
          queued <- Fiber.init(pool.call(2))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          // Reject returns Overloaded immediately.
          rejected <- Abort.run[ManagedPoolError](pool.call(3, admission = Reject))
          // Two suspended waiters fill waiter limit; 3rd gets Overloaded.
          w1 <- Fiber.init(pool.call(4, admission = Suspend))
          _ <- await(pool.metrics.map(_.waiting.value == 1))
          w2 <- Fiber.init(pool.call(5, admission = Suspend))
          _ <- await(pool.metrics.map(_.waiting.value == 2))
          excess <- Abort.run[ManagedPoolError](pool.call(6, admission = Suspend))
          // Cancel w1 frees 1 waiter slot; test both WaitUntil < deadline and deadline < WaitUntil.
          _ <- w1.interruptAwait
          _ <- await(pool.metrics.map(_.waiting.value == 1))
          _ <- Kyo.foreachDiscard(List(true, false)) { admissionFirst =>
            for
              early <- Clock.deadline(20.millis)
              late <- Clock.deadline(60.seconds)
              adm = if admissionFirst then early else late
              req = if admissionFirst then late else early
              waiter <- Fiber.init(
                Abort.run[ManagedPoolError](
                  pool.call(7, admission = WaitUntil(adm), deadline = Some(req))
                )
              )
              _ <- await(pool.metrics.map(_.waiting.value == 2))
              _ <- clock.advance(ms(19))
              stillWaiting <- pool.metrics.map(_.waiting.value)
              _ <- clock.advance(ms(1))
              out <- waiter.get
              afterWaiting <- pool.metrics.map(_.waiting.value)
            yield
              assert(stillWaiting == 2 && afterWaiting == 1)
              assert(out.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Admission)))
          }
          // Promoted WaitUntil waiter drops admission cutoff and keeps only original request deadline!
          cutoff <- Clock.deadline(10.millis)
          reqDl <- Clock.deadline(30.millis)
          promoted <- Fiber.init(
            Abort.run[ManagedPoolError](
              pool.call(8, admission = WaitUntil(cutoff), deadline = Some(reqDl))
            )
          )
          _ <- await(pool.metrics.map(_.waiting.value == 2))
          // Cancel queued(2) -> promotes w2 (FIFO head!), NOT promoted(8) -> waiting drops to 1.
          _ <- queued.interruptAwait
          _ <- await(pool.metrics.map(_.waiting.value == 1))
          // Cancel w2 -> promotes promoted(8)!
          _ <- w2.interruptAwait
          _ <- await(pool.metrics.map(_.waiting.value == 0))
          // Advance 10ms past admission cutoff -> still pending!
          _ <- clock.advance(ms(10))
          pendingAfterCutoff <- pool.metrics.map(_.pending.value)
          // Advance 20ms to request deadline -> Expired(Queued)!
          _ <- clock.advance(ms(20))
          promotedOut <- promoted.get
          _ <- holdRelease.completeUnitDiscard
          _ <- first.get
          seen <- log.get
          _ <- pool.shutdown
        yield
          assert(rejected.failure.contains(ManagedPoolError.Overloaded))
          assert(excess.failure.contains(ManagedPoolError.Overloaded))
          assert(pendingAfterCutoff == 1)
          assert(promotedOut.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)))
          assert(seen == Vector(1))
      }
    }

  "R618 Expiry during startup leaves initialization reusable and Deadline at dispatch skips expired job" in ActorTestClock
    .run { clock =>
      check {
        val testSlowStart = for
          initGate <- Fiber.Promise.init[Unit, Any]
          starts <- AtomicInt.init(0)
          log <- AtomicRef.init(Vector.empty[Int])
          pool <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(1, 1)
          ) { _ =>
            starts.incrementAndGet.andThen(
              ManagedSession.inMemory[Int, Int](
                invoke = (_, n) => log.updateAndGet(_ :+ n).andThen(n),
                initialize = () => initGate.get
              )
            )
          }
          dl <- Clock.deadline(50.millis)
          first <- Fiber.init(Abort.run[ManagedPoolError](pool.call(1, deadline = Some(dl))))
          _ <- await(starts.get.map(_ == 1))
          _ <- clock.advance(ms(50))
          expired <- first.get
          pendingAfter <- pool.metrics.map(_.pending.value)
          _ <- initGate.completeUnitDiscard
          reused <- pool.call(2)
          totalStarts <- starts.get
          seen <- log.get
          _ <- pool.shutdown
        yield
          assert(expired.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)))
          assert(pendingAfter == 0 && reused == 2 && totalStarts == 1 && seen == Vector(2))

        val testDispatchBoundary = for
          log <- AtomicRef.init(Vector.empty[Int])
          pool <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(1, 1)
          ) { _ =>
            ManagedSession.inMemory[Int, Int]((_, n) =>
              log
                .updateAndGet(_ :+ n)
                .andThen(if n == 1 then Async.sleep(30.millis) else ())
                .andThen(n)
            )
          }
          first <- Fiber.init(pool.call(1))
          _ <- await(log.get.map(_ == Vector(1)))
          dl <- Clock.deadline(30.millis)
          second <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2, deadline = Some(dl))))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          third <- Fiber.init(pool.call(3, admission = Suspend))
          _ <- await(pool.metrics.map(_.waiting.value == 1))
          _ <- clock.advance(ms(30))
          r1 <- first.get
          r2 <- second.get
          r3 <- third.get
          seen <- log.get
          _ <- pool.shutdown
        yield
          assert(r1 == 1 && r2.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)))
          assert(r3 == 3 && seen == Vector(1, 3))

        testSlowStart.andThen(testDispatchBoundary)
      }
    }

  "R617 R618 Deadline during execution beats simultaneous reply and detached cancelled call retains deadline" in ActorTestClock
    .run { clock =>
      check {
        for
          released <- AtomicInt.init(0)
          log <- AtomicRef.init(Vector.empty[Int])
          busy <- Fiber.Promise.init[Unit, Any]
          pool <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withCallTimeout(ms(5_000))
          ) { _ =>
            ManagedSession.inMemory[Int, Int](
              invoke = (_, n) =>
                log
                  .updateAndGet(_ :+ n)
                  .andThen(
                    if n == 1 then Async.sleep(10.millis)
                    else if n == 3 then busy.completeUnitDiscard.andThen(Async.never)
                    else ()
                  )
                  .andThen(n),
              release = () => released.incrementAndGet.unit
            )
          }
          // 1. Simultaneous reply at exact 10ms execution deadline -> Expired(Execution) wins!
          dl1 <- Clock.deadline(10.millis)
          active <- Fiber.init(Abort.run[ManagedPoolError](pool.call(1, deadline = Some(dl1))))
          _ <- await(log.get.map(_ == Vector(1)))
          _ <- clock.advance(ms(10))
          out1 <- active.get
          // Wait for session #1 teardown to finish, then advance past default 100ms backoff.
          _ <- await(released.get.map(_ == 1))
          _ <- clock.advance(ms(100))
          recovered <- pool.call(2)
          rel1 <- released.get
          // 2. Cancelled caller detaches without issuing credit; worker still dies at its 10ms deadline!
          dl2 <- Clock.deadline(10.millis)
          detached <- Fiber.init(pool.call(3, deadline = Some(dl2)))
          _ <- busy.get
          _ <- detached.interruptAwait
          // Next call cannot run while detached call holds the slot!
          queued <- Fiber.init(pool.call(4))
          _ <- await(pool.metrics.map(_.pending.value == 1))
          _ <- clock.advance(ms(9))
          relBefore <- released.get
          _ <- clock.advance(ms(1))
          // Wait for detached session #2 to expire & tear down BEFORE advancing past 2nd backoff step!
          _ <- await(released.get.map(_ == 2))
          _ <- clock.advance(ms(500)) // 2nd backoff step
          r4 <- queued.get
          relAfter <- released.get
          _ <- pool.shutdown
        yield
          assert(out1.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Execution)))
          assert(recovered == 2 && rel1 == 1)
          assert(relBefore == 1 && relAfter >= 2 && r4 == 4)
      }
    }

  "R613 J215-C13 Slow invocation exceeds spec.callTimeout and fails with ManagedPoolError.TimedOut(limit)" in ActorTestClock
    .run { clock =>
      check {
        val limit = ms(25)
        for
          started <- Fiber.Promise.init[Unit, Any]
          killed <- AtomicInt.init(0)
          pool <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withCallTimeout(limit)
          )(_ =>
            ManagedSession.inMemory[Int, Int](
              invoke = (_, n) =>
                if n == 1 then started.completeUnitDiscard.andThen(Async.never) else n * 2,
              release = () => killed.incrementAndGet.unit
            )
          )
          slow <- Fiber.init(Abort.run[ManagedPoolError](pool.call(1)))
          _ <- started.get
          _ <- clock.advance(ms(24))
          before <- slow.poll
          _ <- clock.advance(ms(1))
          outcome <- slow.get
          _ <- await(killed.get.map(_ == 1))
          _ <- clock.advance(ms(100))
          recovered <- pool.call(21)
          _ <- pool.shutdown
        yield
          assert(before.isEmpty)
          assert(outcome.failure.contains(ManagedPoolError.TimedOut(limit)))
          assert(recovered == 42)
        end for
      }
    }

  "R613 J215-3 J215-C13 ManagedSession.fromWorkerSession terminates cleanly and wakes concurrent exit observers" in check {
    for
      releases <- AtomicInt.init(0)
      ws = WorkerSession.apply[Int, Int](
        invoke = n => n + 10,
        release = () => releases.incrementAndGet.unit
      )
      session <- ManagedSession.fromWorkerSession(ws)
      obs1 <- Fiber.init(session.waitExit())
      obs2 <- Fiber.init(session.waitExit())
      res <- session.invoke(CallId.first, 32)
      _ <- session.close()
      _ <- session.kill()
      _ <- obs1.get
      _ <- obs2.get
      rel <- releases.get
    yield assert(res == 42 && rel == 1)
  }

  "R614 R615 J215-C13 Fixed keyed managed pool routes deterministically by modulo without elastic growth" in check {
    val fixedSize = size(3)
    for
      pool <- platform.managedPool[Int, Int](
        PoolSizing.Fixed(fixedSize),
        DispatchPolicy.Keyed[Int](k => KeyHash.of(k.toLong), _ == _),
        limits(6, 1)
      )(slot => ManagedSession.inMemory[Int, Int]((_, _) => slot.value))
      s0 <- pool.call(0)
      s1 <- pool.call(1)
      s2 <- pool.call(2)
      s3 <- pool.call(3)
      s4 <- pool.call(4)
      snap <- pool.metrics
      _ <- pool.shutdown
    yield
      assert(s0 == fixedSize.slot(0L) && s1 == fixedSize.slot(1L))
      assert(s2 == fixedSize.slot(2L) && s3 == fixedSize.slot(3L))
      assert(s4 == fixedSize.slot(4L) && snap.slots.value == 3)
    end for
  }
end ElasticWorkerContract
