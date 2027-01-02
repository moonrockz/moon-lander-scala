package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.{Waits, must}

/** Deterministic white-box gated race tests proving `J215-2`, `J215-4`, `J215-5`, `J215-6`, and
  * code review findings `J215-C1`–`J215-C13`.
  */
class ManagedPoolBoundaryTest extends Test[Async]:
  private def check(body: Unit < (Async & Scope & Abort[Any]))(using AssertScope): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def limits(pending: Int, waiters: Int): QueueLimits =
    must(QueueLimits.of(pending, waiters))

  private enum ShutdownGateStage derives CanEqual:
    case AfterDriver, DuringInit, BeforePublish, DuringTeardown

  "J215-2: shutdown gated after driver acquire, during initialize, at publication, and during teardown runs teardown once" in check {
    def runGate(stage: ShutdownGateStage) =
      for
        acquired <- AtomicInt.init(0)
        released <- AtomicInt.init(0)
        teardownDone <- AtomicInt.init(0)
        hitStage <- Fiber.Promise.init[Unit, Any]
        releaseStage <- Fiber.Promise.init[Unit, Any]
        hooks = new ManagedPoolHooks(
          afterDriverAcquire = _ =>
            if stage == ShutdownGateStage.AfterDriver then
              hitStage.completeUnitDiscard.andThen(releaseStage.get)
            else (),
          beforePublishLive = _ =>
            if stage == ShutdownGateStage.BeforePublish then
              hitStage.completeUnitDiscard.andThen(releaseStage.get)
            else (),
          beforeTeardownComplete = _ =>
            if stage == ShutdownGateStage.DuringTeardown then
              hitStage.completeUnitDiscard
                .andThen(releaseStage.get)
                .andThen(teardownDone.incrementAndGet.unit)
            else teardownDone.incrementAndGet.unit
        )
        pool <- ManagedWorkers.scoped[Int, Int](
          PoolSizing.Fixed(size(1)),
          DispatchPolicy.FirstAvailable,
          limits(2, 1),
          WorkerSpec.default,
          None,
          None,
          hooks
        ) { _ =>
          acquired.incrementAndGet.andThen(
            ManagedSession.inMemory[Int, Int](
              invoke = (_, n) => n,
              initialize = () =>
                if stage == ShutdownGateStage.DuringInit then
                  hitStage.completeUnitDiscard.andThen(releaseStage.get)
                else (),
              release = () => released.incrementAndGet.unit
            )
          )
        }
        caller <- Fiber.init(Abort.run[ManagedPoolError](pool.call(1)))
        _ <-
          if stage == ShutdownGateStage.DuringTeardown then
            caller.get.andThen(Fiber.init(pool.shutdown).map { stopFiber =>
              hitStage.get
                .andThen(stopFiber.poll.map(early => assert(early.isEmpty)))
                .andThen(releaseStage.completeUnitDiscard)
                .andThen(stopFiber.get)
            })
          else
            hitStage.get
              .andThen(pool.shutdown)
              .andThen(
                caller.get.map(res => assert(res.failure.contains(ManagedPoolError.Stopping)))
              )
        acq <- acquired.get
        rel <- released.get
        td <- teardownDone.get
      yield assert(acq == 1 && rel == 1 && td == 1, s"stage=$stage acq=$acq rel=$rel td=$td")

    runGate(ShutdownGateStage.AfterDriver)
      .andThen(runGate(ShutdownGateStage.DuringInit))
      .andThen(runGate(ShutdownGateStage.BeforePublish))
      .andThen(runGate(ShutdownGateStage.DuringTeardown))
  }

  "J215-C1: shutdown racing before SpawnSlot cancels PendingLaunch with zero acquisitions and completes cleanly" in check {
    var poolHandle: ManagedPoolImpl[Int, Int] = null
    for
      starts <- AtomicInt.init(0)
      pool <- ManagedWorkers.scoped[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 1),
        WorkerSpec.default,
        measure = Some { m =>
          if m.reason == PoolEvent.Submitted && poolHandle != null then
            // Seal shutdown synchronously BEFORE SideEffect.SpawnSlot executes!
            poolHandle.sealShutdownNowForTest()
        },
        observe = None
      )(_ => starts.incrementAndGet.andThen(ManagedSession.inMemory[Int, Int]((_, n) => n)))
      _ = poolHandle = pool.asInstanceOf[ManagedPoolImpl[Int, Int]]
      outcome <- Abort.run[ManagedPoolError](pool.call(1))
      _ <- pool.shutdown
      totalStarts <- starts.get
    yield
      assert(outcome.failure.contains(ManagedPoolError.Stopping))
      assert(totalStarts == 0)
    end for
  }

  "J215-C3: natural exit gated before controller commit racing shutdown completes with zero orphaned reaps" in check {
    for
      exitTrigger <- Fiber.Promise.init[Unit, Any]
      hitNaturalGate <- Fiber.Promise.init[Unit, Any]
      releaseNaturalGate <- Fiber.Promise.init[Unit, Any]
      hooks = new ManagedPoolHooks(
        beforeNaturalExitCommit =
          _ => hitNaturalGate.completeUnitDiscard.andThen(releaseNaturalGate.get)
      )
      pool <- ManagedWorkers.scoped[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 1),
        WorkerSpec.default,
        None,
        None,
        hooks
      ) { _ =>
        ManagedSession.of[Int, Int](
          initialize = () => (),
          invoke = (_, n) => n,
          close = () => exitTrigger.completeUnitDiscard,
          kill = () => exitTrigger.completeUnitDiscard,
          waitExit = () => exitTrigger.get
        )
      }
      warm <- pool.call(1)
      // Trigger natural exit, pause at beforeNaturalExitCommit, start shutdown (moving Live -> TearingDown), then release!
      _ <- exitTrigger.completeUnitDiscard
      _ <- hitNaturalGate.get
      stopFiber <- Fiber.init(pool.shutdown)
      _ <- Waits.settle(20)
      _ <- releaseNaturalGate.completeUnitDiscard
      _ <- stopFiber.get
      afterStop <- Abort.run[ManagedPoolError](pool.call(2))
    yield
      assert(warm == 1)
      assert(afterStop.failure.contains(ManagedPoolError.Stopping))
  }

  "J215-C4: interrupting ManagedSession.inMemory and fromWorkerSession release still wakes every waitExit observer once" in check {
    def runOnce =
      for
        releases <- AtomicInt.init(0)
        inMem <- ManagedSession.inMemory[Int, Int](
          invoke = (_, n) => n,
          release = () =>
            // Multi-step Sync chain so interrupting the caller of close() cannot strand waitExit!
            Sync.defer(()).andThen(releases.incrementAndGet.unit)
        )
        obs1 <- Fiber.init(inMem.waitExit())
        obs2 <- Fiber.init(inMem.waitExit())
        closer <- Fiber.init(inMem.close())
        _ <- closer.interruptAwait
        _ <- inMem.kill()
        _ <- obs1.get
        _ <- obs2.get
        relCount <- releases.get
      yield assert(relCount == 1)

    for
      // Repeat 25 times to prove zero interruption window between `state = Releasing` and release fiber start!
      _ <- Kyo.foreachDiscard(1 to 25)(_ => runOnce.unit)

      // Also verify ManagedSession.fromWorkerSession termination and single release!
      wsReleases <- AtomicInt.init(0)
      ws = WorkerSession.apply[Int, Int](
        invoke = n => n * 3,
        release = () => wsReleases.incrementAndGet.unit
      )
      adapted <- ManagedSession.fromWorkerSession(ws)
      wsObs1 <- Fiber.init(adapted.waitExit())
      wsObs2 <- Fiber.init(adapted.waitExit())
      wsRes <- adapted.invoke(CallId.first, 7)
      _ <- adapted.close()
      _ <- adapted.kill()
      _ <- wsObs1.get
      _ <- wsObs2.get
      wsRelCount <- wsReleases.get
    yield assert(wsRes == 21 && wsRelCount == 1)
    end for
  }

  "J215-4: shutdown racing a late successful CallReply settles active caller with Stopping once" in check {
    for
      invokeStarted <- Fiber.Promise.init[Unit, Any]
      letReplyReturn <- Fiber.Promise.init[Unit, Any]
      pool <- ManagedWorkers.scoped[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 1),
        WorkerSpec.default,
        None,
        None
      ) { _ =>
        ManagedSession.inMemory[Int, Int]((_, n) =>
          invokeStarted.completeUnitDiscard.andThen(letReplyReturn.get).andThen(n * 2)
        )
      }
      active <- Fiber.init(Abort.run[ManagedPoolError](pool.call(21)))
      _ <- invokeStarted.get
      stopFiber <- Fiber.init(pool.shutdown)
      _ <- Waits.eventually(pool.metrics)(_.slots.value == 0)
      _ <- letReplyReturn.completeUnitDiscard
      _ <- stopFiber.get
      outcome <- active.get
    yield assert(outcome.failure.contains(ManagedPoolError.Stopping))
  }

  "J215-5 & J215-C13: in-flight duplicate reservation delivery while beforeReserveAccept is held invokes once" in check {
    for
      invocations <- AtomicInt.init(0)
      capturedRes <- Fiber.Promise.init[ReservationId, Any]
      allowAccept <- Fiber.Promise.init[Unit, Any]
      acceptCalls <- AtomicInt.init(0)
      hooks = new ManagedPoolHooks(
        beforeReserveAccept = id =>
          acceptCalls.incrementAndGet.map { n =>
            if n == 2 then capturedRes.completeDiscard(Result.succeed(id)).andThen(allowAccept.get)
            else ()
          }
      )
      pool <- ManagedWorkers.scoped[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 1),
        WorkerSpec.default,
        None,
        None,
        hooks
      )(_ => ManagedSession.inMemory[Int, Int]((_, n) => invocations.incrementAndGet.andThen(n)))
      impl = pool.asInstanceOf[ManagedPoolImpl[Int, Int]]
      first <- pool.call(1)
      // Second call reserves slot 0 and parks INSIDE beforeReserveAccept while reservation is LIVE!
      secondFiber <- Fiber.init(pool.call(2))
      liveResId <- capturedRes.get
      // Inject a duplicate delivery of the EXACT same live ReservationId concurrently!
      dupCredit = ReadyCredit(
        SlotId.first,
        SessionGeneration.initial.next,
        CreditOrder.initial.next.next
      )
      dupRes = Reservation(
        liveResId,
        WorkId.first.next,
        SlotId.first,
        dupCredit,
        MembershipRevision.initial
      )
      dupFiber <- Fiber.init(impl.deliverReservationForTest(dupRes, WorkId.first.next))
      _ <- allowAccept.completeUnitDiscard
      second <- secondFiber.get
      _ <- dupFiber.get
      _ <- impl.injectStaleHandshakeForTest(SlotId.first, SessionGeneration.initial)
      count <- invocations.get
      _ <- pool.shutdown
      _ <- impl.injectStaleHandshakeForTest(SlotId.first, SessionGeneration.initial.next)
      afterClose <- Abort.run[ManagedPoolError](pool.call(3))
    yield
      assert(first == 1 && second == 2 && count == 2)
      assert(afterClose.failure.contains(ManagedPoolError.Stopping))
  }

  "J215-5: fresh definite ReservationRefused preserves queue order and original deadline before backoff" in ActorTestClock
    .run { clock =>
      check {
        for
          starts <- AtomicInt.init(0)
          order <- AtomicRef.init(Vector.empty[Int])
          exitSession1 <- Fiber.Promise.init[Unit, Any]
          reserveHit <- Fiber.Promise.init[Unit, Any]
          allowReserve <- Fiber.Promise.init[Unit, Any]
          reserveCount <- AtomicInt.init(0)
          hooks = new ManagedPoolHooks(
            beforeReserveAccept = _ =>
              reserveCount.incrementAndGet.map { n =>
                if n == 2 then reserveHit.completeUnitDiscard.andThen(allowReserve.get)
                else ()
              }
          )
          budget = must(RestartBudget.of(must(RestartCount.of(3)), ms(10_000), Vector(ms(10))))
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(4, 1),
            WorkerSpec.default.withRestartBudget(budget),
            None,
            None,
            hooks
          ) { _ =>
            starts.incrementAndGet.map { gen =>
              if gen == 1 then
                ManagedSession.of[Int, Int](
                  initialize = () => (),
                  invoke = (_, n) => order.updateAndGet(_ :+ n).andThen(n),
                  close = () => exitSession1.completeUnitDiscard,
                  kill = () => exitSession1.completeUnitDiscard,
                  waitExit = () => exitSession1.get
                )
              else
                ManagedSession.inMemory[Int, Int]((_, n) => order.updateAndGet(_ :+ n).andThen(n))
            }
          }
          warm <- pool.call(0)
          dl <- Clock.deadline(50.millis)
          first <- Fiber.init(pool.call(1, deadline = Some(dl)))
          _ <- reserveHit.get
          second <- Fiber.init(pool.call(2))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
          _ <- exitSession1.completeUnitDiscard
          _ <- Waits.eventually(pool.metrics)(_.live.value == 0)
          _ <- allowReserve.completeUnitDiscard
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(10))
          r1 <- first.get
          r2 <- second.get
          observedOrder <- order.get
          totalStarts <- starts.get
          _ <- pool.shutdown
        yield assert(
          warm == 0 && r1 == 1 && r2 == 2 && observedOrder == Vector(0, 1, 2) && totalStarts == 2
        )
      }
    }

  "J215-C5: execution expiry retains key fence until old worker waitExit finishes while unrelated keys progress" in ActorTestClock
    .run { clock =>
      check {
        val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30_000)))
        val atlasHash = KeyHash.fnv1a64("atlas")
        val lunaHash = KeyHash.fnv1a64("luna")
        val otherSlot1Hash = KeyHash.of(0x404dab3852af2839L) // distinct key also owned by slot 1
        val dispatch = DispatchPolicy.Keyed[String](
          k =>
            if k == "atlas" then atlasHash
            else if k == "other1" then otherSlot1Hash
            else lunaHash,
          _ == _
        )
        for
          slot0Starts <- AtomicInt.init(0)
          slot0Started <- Fiber.Promise.init[Unit, Any]
          slot0Killed <- Fiber.Promise.init[Unit, Any]
          allowSlot0Exit <- Fiber.Promise.init[Unit, Any]
          slot1Calls <- AtomicRef.init(Vector.empty[String])
          pool <- ManagedWorkers.scoped[String, Int](
            PoolSizing.Elastic(policy),
            dispatch,
            limits(6, 1),
            WorkerSpec.default.withCallTimeout(ms(5_000)),
            None,
            None
          ) { slot =>
            if slot.value == 0 then
              slot0Starts.incrementAndGet.map { gen =>
                if gen == 1 then
                  ManagedSession.of[String, Int](
                    initialize = () => (),
                    invoke = (_, req) =>
                      if req == "atlas" then slot0Started.completeUnitDiscard.andThen(Async.never)
                      else 0,
                    close = () => slot0Killed.completeUnitDiscard,
                    kill = () => slot0Killed.completeUnitDiscard,
                    waitExit = () => allowSlot0Exit.get
                  )
                else ManagedSession.inMemory[String, Int]((_, _) => 0)
              }
            else
              ManagedSession.inMemory[String, Int]((_, req) =>
                slot1Calls.updateAndGet(_ :+ req).andThen(1)
              )
          }
          // Atlas starts on slot 0 with a 20ms deadline; Luna contends -> grows slot 1 (Atlas's new owner!).
          dl <- Clock.deadline(20.millis)
          oldAtlas <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call("atlas", deadline = Some(dl)))
          )
          _ <- slot0Started.get
          luna1 <- Fiber.init(pool.call("luna"))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          // Advance 10ms -> grows slot 1; Atlas is now owned by slot 1 (fenced by oldAtlas on slot 0!).
          _ <- clock.advance(ms(10))
          _ <- Waits.eventually(pool.metrics)(_.slots.value == 2)
          newAtlas <- Fiber.init(pool.call("atlas"))
          _ <- Waits.eventually(pool.metrics)(_.pending.value >= 2)
          // Advance 10ms (t=20ms) -> oldAtlas expires with Expired(Execution) and kills slot 0,
          // BUT allowSlot0Exit is STILL held! newAtlas MUST remain fenced while unrelated key on slot 1 progresses!
          _ <- clock.advance(ms(10))
          oldOutcome <- oldAtlas.get
          _ <- slot0Killed.get
          unrelatedSlot <- pool.call("other1")
          _ <- Waits.settle(30)
          newAtlasWhileDraining <- newAtlas.poll
          // Now let slot 0 actually exit -> fence clears and newAtlas runs on slot 1!
          _ <- allowSlot0Exit.completeUnitDiscard
          newAtlasSlot <- newAtlas.get
          _ <- clock.advance(ms(100)) // allow slot 0 backoff to finish luna1
          lunaSlot <- luna1.get
          seenOn1 <- slot1Calls.get
          _ <- pool.shutdown
        yield
          assert(oldOutcome.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Execution)))
          assert(unrelatedSlot == 1 && newAtlasWhileDraining.isEmpty)
          assert(newAtlasSlot == 1 && lunaSlot == 0 && seenOn1 == Vector("other1", "atlas"))
        end for
      }
    }

  "J215-C6: restart-budget exhaustion settles all promoted blocked producers cleanly without stranding" in ActorTestClock
    .run { _ =>
      check {
        val boom = new RuntimeException("crash")
        val budget = must(RestartBudget.of(must(RestartCount.of(1)), ms(100), Vector(ms(10))))
        for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          failNow <- Fiber.Promise.init[Unit, Any]
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(1, 3),
            WorkerSpec.default.withRestartBudget(budget),
            None,
            None
          )(_ =>
            ManagedSession.inMemory[Int, Int]((_, n) =>
              if n == 1 then
                holdStarted.completeUnitDiscard.andThen(failNow.get).andThen(Abort.fail(boom))
              else n
            )
          )
          active <- Fiber.init(Abort.run[ManagedPoolError](pool.call(1)))
          _ <- holdStarted.get
          p1 <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call(2, admission = AdmissionPolicy.Suspend))
          )
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          w1 <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call(3, admission = AdmissionPolicy.Suspend))
          )
          _ <- Waits.eventually(pool.metrics)(_.waiting.value == 1)
          w2 <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call(4, admission = AdmissionPolicy.Suspend))
          )
          _ <- Waits.eventually(pool.metrics)(_.waiting.value == 2)
          w3 <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call(5, admission = AdmissionPolicy.Suspend))
          )
          _ <- Waits.eventually(pool.metrics)(_.waiting.value == 3)
          // Fail active call -> budget exhausted -> pending AND all 3 blocked producers must settle immediately!
          _ <- failNow.completeUnitDiscard
          rActive <- active.get
          rP1 <- p1.get
          rW1 <- w1.get
          rW2 <- w2.get
          rW3 <- w3.get
          snap <- pool.metrics
          _ <- pool.shutdown
        yield
          assert(rActive.failure.contains(ManagedPoolError.Failed(boom)))
          assert(rP1.failure.contains(ManagedPoolError.RestartBudgetExhausted))
          assert(rW1.failure.contains(ManagedPoolError.RestartBudgetExhausted))
          assert(rW2.failure.contains(ManagedPoolError.RestartBudgetExhausted))
          assert(rW3.failure.contains(ManagedPoolError.RestartBudgetExhausted))
          assert(snap.pending.value == 0 && snap.waiting.value == 0)
        end for
      }
    }

  "J215-C7: single cumulative callTimeout bounds both stalled driver and slow driver plus initialize" in ActorTestClock
    .run { clock =>
      check {
        val spec = WorkerSpec.default.withCallTimeout(ms(10)).withStopGrace(ms(5))
        // Case A: stalled driver(slotId) returning Async.never times out at 10ms!
        val stalledDriver = for
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec,
            None,
            None
          )(_ => Async.never)
          callFiber <- Fiber.init(Abort.run[ManagedPoolError](pool.call(1)))
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(9))
          before <- callFiber.poll
          _ <- clock.advance(ms(1))
          outcome <- callFiber.get
          _ <- pool.shutdown
        yield
          assert(before.isEmpty)
          assert(outcome.failure.exists(_.isInstanceOf[ManagedPoolError.Failed]))

        // Case B: driver takes 6ms + initialize takes 6ms -> combined 12ms exceeds 10ms cumulative bound!
        val combinedSlow = for
          released <- AtomicInt.init(0)
          initStarted <- Fiber.Promise.init[Unit, Any]
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec,
            None,
            None
          )(_ =>
            Async
              .sleep(6.millis)
              .andThen(
                ManagedSession.inMemory[Int, Int](
                  invoke = (_, n) => n,
                  initialize = () => initStarted.completeUnitDiscard.andThen(Async.sleep(6.millis)),
                  release = () => released.incrementAndGet.unit
                )
              )
          )
          callFiber <- Fiber.init(Abort.run[ManagedPoolError](pool.call(1)))
          _ <- clock.awaitPending()
          _ <- clock.awaitSleeper
          _ <- clock.advance(ms(6))
          _ <- initStarted.get
          at6 <- callFiber.poll
          _ <- clock.advance(ms(4)) // total 10ms -> cumulative timeout fires!
          outcome <- callFiber.get
          rel <- released.get
          _ <- pool.shutdown
        yield
          assert(at6.isEmpty && rel == 1)
          assert(outcome.failure.exists(_.isInstanceOf[ManagedPoolError.Failed]))

        stalledDriver.andThen(combinedSlow)
      }
    }

  "J215-C8: settling work by expiry or shutdown while dispatch observer blocks prevents session.invoke" in ActorTestClock
    .run { _ =>
      check {
        var poolHandle: ManagedPoolImpl[Int, Int] = null
        for
          invocations <- AtomicInt.init(0)
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            WorkerSpec.default,
            None,
            observe = Some {
              case WorkerEvent.Dispatched(_, _) if poolHandle != null =>
                // Trigger shutdown right during Dispatched observation BEFORE runInvocation enters!
                poolHandle.triggerShutdownSync
              case _ => ()
            }
          )(_ =>
            ManagedSession.inMemory[Int, Int]((_, n) => invocations.incrementAndGet.andThen(n))
          )
          _ = poolHandle = pool.asInstanceOf[ManagedPoolImpl[Int, Int]]
          outcome <- Abort.run[ManagedPoolError](pool.call(1))
          _ <- pool.shutdown
          count <- invocations.get
        yield
          assert(outcome.failure.contains(ManagedPoolError.Stopping))
          assert(count == 0)
        end for
      }
    }

  "J215-6 & J215-C10: single-authority Clock.Deadline enforces exact and fractional boundaries under advancement" in ActorTestClock
    .run { clock =>
      check {
        for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            WorkerSpec.default,
            None,
            None
          )(_ =>
            ManagedSession.inMemory[Int, Int]((_, n) =>
              val wait: Unit < Async =
                if n == 1 then holdStarted.completeUnitDiscard.andThen(holdRelease.get) else ()
              wait.andThen(n)
            )
          )
          active <- Fiber.init(pool.call(1))
          _ <- holdStarted.get
          // 1. Pre-advanced 10ms deadline expires at exact t=10ms (not t=6ms).
          dl <- Clock.deadline(10.millis)
          _ <- clock.advance(ms(4))
          waiting <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2, deadline = Some(dl))))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          // 2. Fractional 1500us deadline from t=4ms -> alive at t=5ms (1ms), expires by t=6ms (2ms)!
          fracDl <- Clock.deadline(1500.micros)
          fracWait <- Fiber.init(Abort.run[ManagedPoolError](pool.call(3, deadline = Some(fracDl))))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
          _ <- clock.advance(ms(1)) // t=5ms: 500us remaining on fracDl!
          fracAt1ms <- fracWait.poll
          _ <- clock.advance(ms(1)) // t=6ms: fracDl expired, dl still has 4ms left!
          fracAt2ms <- fracWait.get
          dlAt6ms <- waiting.poll
          _ <- clock.advance(ms(3)) // t=9ms: 1ms left on dl
          dlAt9ms <- waiting.poll
          _ <- clock.advance(ms(1)) // t=10ms: exact expiry!
          dlAt10ms <- waiting.get
          _ <- holdRelease.completeUnitDiscard
          _ <- active.get
          _ <- pool.shutdown
        yield
          assert(fracAt1ms.isEmpty)
          assert(fracAt2ms.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)))
          assert(dlAt6ms.isEmpty && dlAt9ms.isEmpty)
          assert(dlAt10ms.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)))
      }
    }

  "J215-C12: throwing measure and observe callbacks never abort controller progress or shutdown" in check {
    for
      pool <- ManagedWorkers.scoped[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 1),
        WorkerSpec.default,
        measure = Some(_ => throw new RuntimeException("boom measure")),
        observe = Some(_ => Sync.defer(throw new RuntimeException("boom observe")))
      )(_ => ManagedSession.inMemory[Int, Int]((_, n) => n * 10))
      r1 <- pool.call(4)
      r2 <- pool.call(5)
      _ <- pool.shutdown
      after <- Abort.run[ManagedPoolError](pool.call(6))
    yield
      assert(r1 == 40 && r2 == 50)
      assert(after.failure.contains(ManagedPoolError.Stopping))
  }

  "PR98-P1: session exit between Running commit and startGate settles caller and frees slot for fresh session" in ActorTestClock
    .run { clock =>
      check {
        for
          starts <- AtomicInt.init(0)
          invocations <- AtomicInt.init(0)
          exitSession1 <- Fiber.Promise.init[Unit, Any]
          gateHit <- Fiber.Promise.init[Unit, Any]
          allowGate <- Fiber.Promise.init[Unit, Any]
          gateCount <- AtomicInt.init(0)
          hooks = new ManagedPoolHooks(
            beforeStartGate = _ =>
              gateCount.incrementAndGet.map { n =>
                if n == 2 then gateHit.completeUnitDiscard.andThen(allowGate.get)
                else ()
              }
          )
          budget = must(RestartBudget.of(must(RestartCount.of(3)), ms(10_000), Vector(ms(10))))
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            WorkerSpec.default.withRestartBudget(budget),
            None,
            None,
            hooks
          ) { _ =>
            starts.incrementAndGet.map { gen =>
              if gen == 1 then
                ManagedSession.of[Int, Int](
                  initialize = () => (),
                  invoke = (_, n) => invocations.incrementAndGet.andThen(n * 10),
                  close = () => exitSession1.completeUnitDiscard,
                  kill = () => exitSession1.completeUnitDiscard,
                  waitExit = () => exitSession1.get
                )
              else
                ManagedSession.inMemory[Int, Int]((_, n) =>
                  invocations.incrementAndGet.andThen(n * 100)
                )
            }
          }
          // Call 1 warms session 1 cleanly.
          warm <- pool.call(1)
          // Call 2 commits Running then pauses BEFORE startGate opens!
          call2 <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2)))
          _ <- gateHit.get
          // Session 1 exits naturally (Live -> ExitedWhileBusy) BEFORE startGate runs!
          _ <- exitSession1.completeUnitDiscard
          _ <- Waits.eventually(pool.metrics)(_.live.value == 0)
          _ <- allowGate.completeUnitDiscard
          out2 <- call2.get
          // Slot transitions out of Busy -> Backoff(10ms); call 3 runs on fresh session 2 after backoff!
          call3 <- Fiber.init(pool.call(3))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          _ <- clock.advance(ms(10))
          r3 <- call3.get
          totalStarts <- starts.get
          totalInvokes <- invocations.get
          _ <- pool.shutdown
        yield
          assert(warm == 10 && out2.failure.exists(_.isInstanceOf[ManagedPoolError.Failed]))
          assert(r3 == 300 && totalStarts == 2 && totalInvokes == 2)
      }
    }

  "PR98-P2: Scope.run awaits ManagedPool session teardown and waitExit before returning" in {
    for
      closed <- Fiber.Promise.init[Unit, Any]
      allowExit <- Fiber.Promise.init[Unit, Any]
      exited <- AtomicInt.init(0)
      scopeFiber <- Fiber.init {
        Scope.run {
          Abort
            .run[Any] {
              for
                pool <- ManagedWorkers.scoped[Int, Int](
                  PoolSizing.Fixed(size(1)),
                  DispatchPolicy.FirstAvailable,
                  limits(2, 1),
                  WorkerSpec.default,
                  None,
                  None
                ) { _ =>
                  ManagedSession.of[Int, Int](
                    initialize = () => (),
                    invoke = (_, n) => n * 2,
                    close = () => closed.completeUnitDiscard,
                    kill = () => closed.completeUnitDiscard,
                    waitExit = () => allowExit.get.andThen(exited.incrementAndGet.unit)
                  )
                }
                res <- pool.call(21)
              // Exit Scope.run WITHOUT calling pool.shutdown explicitly!
              yield res
            }
            .map(_.foldError(identity, e => fail(e.toString)))
        }
      }
      // Scope exit must invoke close() and STAY PENDING while waitExit is gated!
      _ <- closed.get
      _ <- Waits.settle(30)
      earlyPoll <- scopeFiber.poll
      exitedBefore <- exited.get
      _ <- allowExit.completeUnitDiscard
      scopeResult <- scopeFiber.get
      exitedAfter <- exited.get
    yield
      assert(earlyPoll.isEmpty && exitedBefore == 0)
      assert(scopeResult == 42 && exitedAfter == 1)
  }
end ManagedPoolBoundaryTest
