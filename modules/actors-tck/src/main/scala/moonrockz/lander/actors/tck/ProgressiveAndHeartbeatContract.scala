package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.{Waits, must}
import scala.compiletime.testing.typeChecks

/** Black-box cross-target TCK for progressive partial replies (`R621`) and optional session
  * heartbeat probes (`R623`), including hostile recovery, retry-streaming, and compile-negative
  * boundary checks (`J216-A7`, `J216-A12`, `J216-A14`, `J216-A15`, `J216-A16`).
  */
abstract class ProgressiveAndHeartbeatContract extends Test[Async]:
  def platform: ManagedWorkerPlatform

  private def check(body: Unit < (Async & Scope & Abort[Any]))(using AssertScope): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def limits(pending: Int, waiters: Int): QueueLimits =
    must(QueueLimits.of(pending, waiters))
  private def retries(n: Int): RetryCount = must(RetryCount.of(n))
  private def missed(n: Int): MissedProbeLimit = must(MissedProbeLimit.of(n))
  private def restartCount(n: Int): RestartCount = must(RestartCount.of(n))

  // --- R623: HeartbeatSpec validation & compile-negative plain-type boundaries ---

  "R623 J216-A15 HeartbeatSpec validates MissedProbeLimit, keeps default off, and rejects raw ints" in {
    assert(WorkerSpec.default.heartbeat.isEmpty)
    val interval = ms(25)
    val hb = HeartbeatSpec.of(interval, missed(2))
    assert(hb.interval == interval && hb.maxMissed == missed(2))
    assert(WorkerSpec.default.withHeartbeat(hb).heartbeat.contains(hb))
    assert(WorkerSpec.default.withHeartbeat(hb).withoutHeartbeat.heartbeat.isEmpty)
    MissedProbeLimit.of(0) match
      case Result.Failure(HeartbeatConfigError.NonPositiveMaxMissed(v)) => assert(v == 0)
      case other => fail(s"expected NonPositiveMaxMissed(0), got $other")
    MissedProbeLimit.of(-1) match
      case Result.Failure(HeartbeatConfigError.NonPositiveMaxMissed(v)) => assert(v == -1)
      case other => fail(s"expected NonPositiveMaxMissed(-1), got $other")

    assert(
      !typeChecks(
        """
        import moonrockz.lander.actors.*
        new HeartbeatConfigError.NonPositiveMaxMissed(1)
        """
      )
    )
    assert(
      !typeChecks(
        """
        import moonrockz.lander.actors.*
        import moonrockz.lander.core.TimeLimit
        val d = TimeLimit.ofMillis(25).getOrElse(???)
        HeartbeatSpec.of(d, 2)
        """
      )
    )
  }

  // --- R621: Progressive partial replies ---

  "R621 Ordered partial progress before completion" in check {
    val partials = scala.collection.mutable.ArrayBuffer.empty[String]
    for
      pool <- platform.progressivePool[Int, String, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 1)
      ) { _ =>
        ProgressiveSession.inMemory[Int, String, Int]((_, n, emit) =>
          Sync.defer {
            emit(s"step-1:$n")
            emit(s"step-2:$n")
            n * 2
          }
        )
      }
      reply <- pool.call(21, onPartial = p => partials.synchronized { val _ = partials += p })
      _ <- pool.shutdown
    yield
      assert(reply == 42)
      assert(partials.toVector == Vector("step-1:21", "step-2:21"))
    end for
  }

  "R621 Late partial update after timeout is dropped without invoking callback" in ActorTestClock
    .run { clock =>
      check {
        val partials = scala.collection.mutable.ArrayBuffer.empty[String]
        for
          invokeStarted <- Fiber.Promise.init[Unit, Any]
          capturedEmit <- Fiber.Promise.init[String => Unit, Any]
          pool <- platform.progressivePool[Int, String, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withCallTimeout(ms(20)).withStopGrace(ms(10))
          ) { _ =>
            ProgressiveSession.inMemory[Int, String, Int]((_, _, emit) =>
              Sync
                .defer(emit("before-timeout"))
                .andThen(capturedEmit.completeDiscard(Result.succeed(emit)))
                .andThen(invokeStarted.completeUnitDiscard)
                .andThen(Async.never)
            )
          }
          callFiber <- Fiber.init(
            Abort.run[ManagedPoolError](
              pool.call(1, onPartial = p => partials.synchronized { val _ = partials += p })
            )
          )
          _ <- invokeStarted.get
          emitFn <- capturedEmit.get
          _ <- clock.advance(ms(20))
          outcome <- callFiber.get
          // Retiring session emits one more buffered update AFTER timeout!
          _ = emitFn("late-after-timeout")
          _ <- pool.shutdown
        yield
          assert(outcome.failure.contains(ManagedPoolError.TimedOut(ms(20))))
          assert(partials.toVector == Vector("before-timeout"))
        end for
      }
    }

  "R621 J216-A7 Retry attempts suppress post-terminal updates from earlier attempts while streaming attempt two" in ActorTestClock
    .run { clock =>
      check {
        val partials = scala.collection.mutable.ArrayBuffer.empty[String]
        val policy = WorkerRetryPolicy.Idempotent(
          must(RetryBudget.of(retries(1), Vector(ms(10)))),
          {
            case ManagedPoolError.Failed(_) => true
            case _ => false
          }
        )
        for
          attempts <- AtomicInt.init(0)
          released <- AtomicInt.init(0)
          attempt1Emit <- Fiber.Promise.init[String => Unit, Any]
          pool <- platform.progressivePool[Int, String, String](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          ) { _ =>
            ProgressiveSession.inMemory[Int, String, String](
              invoke = (_, _, emit) =>
                attempts.incrementAndGet.map { n =>
                  if n == 1 then
                    Sync
                      .defer(emit("attempt-1-live"))
                      .andThen(attempt1Emit.completeDiscard(Result.succeed(emit)))
                      .andThen(Abort.fail(new RuntimeException("transient")))
                  else
                    attempt1Emit.get.map { staleEmit =>
                      // Late emission from attempt 1's retiring session MUST be dropped!
                      staleEmit("attempt-1-late")
                      emit("attempt-2-live")
                      "done-2"
                    }
                },
              release = () => released.incrementAndGet.unit
            )
          }
          callFiber <- Fiber.init(
            Abort.run[ManagedPoolError](
              pool.callWithRetry(
                1,
                onPartial = p => partials.synchronized { val _ = partials += p },
                retry = policy
              )
            )
          )
          _ <- Waits.eventually(released.get)(_ == 1)
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(10))
          outcome <- callFiber.get
          _ <- pool.shutdown
        yield
          assert(outcome == Result.succeed("done-2"))
          assert(partials.toVector == Vector("attempt-1-live", "attempt-2-live"))
        end for
      }
    }

  // --- R623: Optional session heartbeat probes ---

  "R623 J216-A16 Default local sessions and unprobed sessions send zero probes" in ActorTestClock
    .run { clock =>
      check {
        for
          probesDefault <- AtomicInt.init(0)
          // 1. Default WorkerSpec (heartbeat = None) with a probe hook -> zero probes armed.
          pool1 <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1)
          ) { _ =>
            ManagedSession
              .inMemory[Int, Int]((_, n) => n + 1)
              .map(_.withProbe(() => probesDefault.incrementAndGet.unit))
          }
          r1 <- pool1.call(41)
          _ <- clock.advance(ms(50))
          p1 <- probesDefault.get
          _ <- pool1.shutdown

          // 2. HeartbeatSpec enabled on WorkerSpec but session has no probe -> zero failures.
          hb = HeartbeatSpec.of(ms(10), missed(2))
          pool2 <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withHeartbeat(hb)
          ) { _ =>
            ManagedSession.inMemory[Int, Int]((_, n) => n + 1)
          }
          r2 <- pool2.call(41)
          _ <- clock.advance(ms(50))
          m2 <- pool2.metrics
          _ <- pool2.shutdown
        yield
          assert(r1 == 42 && p1 == 0)
          assert(r2 == 42 && m2.live.value == 1)
      }
    }

  "R623 J216-A12 J216-A14 Missed remote heartbeats kill before UnexpectedExit, respect HeartbeatOk reset, and recover under policy/budget" in ActorTestClock
    .run { clock =>
      check {
        val hb = HeartbeatSpec.of(ms(10), missed(2))
        val budget = must(RestartBudget.of(restartCount(4), ms(60_000), Vector(ms(5))))
        // Deterministic virtual-time progression with zero wall-clock sleeps (`J216-C15`):
        // each completed probe that stays alive registers 2 alarms (`probeTimedOut` + next `ScheduleHeartbeat`).
        for
          starts <- AtomicInt.init(0)
          killed <- AtomicInt.init(0)
          probeCount <- AtomicInt.init(0)
          killedAtObserve <- AtomicRef.init(Option.empty[Int])
          observedExit <- Fiber.Promise.init[Unit, Any]
          pool <- platform.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withRestartBudget(budget).withHeartbeat(hb),
            observe = Some {
              case WorkerEvent.UnexpectedExit(_, _) =>
                killed.get.map(k =>
                  killedAtObserve.set(Some(k)).andThen(observedExit.completeUnitDiscard)
                )
              case _ => ()
            }
          ) { _ =>
            starts.incrementAndGet.map { gen =>
              Fiber.Promise.init[Unit, Any].map { exitGate =>
                ManagedSession
                  .of[Int, Int](
                    initialize = () => (),
                    invoke = (_, v) => gen * 100 + v,
                    close = () => exitGate.completeUnitDiscard,
                    kill = () => killed.incrementAndGet.andThen(exitGate.completeUnitDiscard),
                    waitExit = () => exitGate.get
                  )
                  .withProbe { () =>
                    if gen == 1 then
                      probeCount.incrementAndGet.map { n =>
                        // Miss #1, then Ok (resets counter!), then Miss #2 + Miss #3 -> kill!
                        if n == 2 then ()
                        else Abort.fail(new RuntimeException(s"peer silent $n"))
                      }
                    else ()
                  }
              }
            }
          }
          r1 <- pool.call(1)
          // Wait for idle timer + 1st heartbeat alarm to register, then verify exact 9ms/10ms boundary.
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          r0 <- clock.totalRegistered
          _ <- clock.advance(ms(9))
          pBefore1 <- probeCount.get
          _ <- clock.advance(ms(1))
          // Wait for probe #1 timeout registration + next heartbeat registration (r0 + 2).
          _ <- clock.awaitRegistered(r0.increment.increment)
          pAfter1 <- probeCount.get

          // Probe #2 succeeds -> resets missed counter (still alive!).
          _ <- clock.advance(ms(9))
          pBefore2 <- probeCount.get
          _ <- clock.advance(ms(1))
          _ <- clock.awaitRegistered(r0.increment.increment.increment.increment)
          pAfter2 <- probeCount.get

          // Miss #1 after reset (still alive!).
          _ <- clock.advance(ms(9))
          pBefore3 <- probeCount.get
          _ <- clock.advance(ms(1))
          _ <- clock.awaitRegistered(
            r0.increment.increment.increment.increment.increment.increment
          )
          pAfter3 <- probeCount.get
          killedBeforeLimit <- killed.get

          // Miss #2 after reset -> verify not killed at 9ms, then killed BEFORE UnexpectedExit at 10ms!
          _ <- clock.advance(ms(9))
          killedAt9ms <- killed.get
          _ <- clock.advance(ms(1))
          _ <- observedExit.get
          obsKilled <- killedAtObserve.get
          totalKilled <- killed.get
          // Wait for teardown to settle, then advance 5ms backoff so replacement session 2 starts!
          _ <- Waits.eventually(pool.metrics)(_.live.value == 0)
          _ <- clock.advance(ms(5))
          r2 <- pool.call(2)
          totalStarts <- starts.get
          _ <- pool.shutdown
        yield
          assert(pBefore1 == 0 && pAfter1 == 1)
          assert(pBefore2 == 1 && pAfter2 == 2)
          assert(pBefore3 == 2 && pAfter3 == 3)
          assert(r1 == 101 && killedBeforeLimit == 0 && killedAt9ms == 0)
          assert(obsKilled.contains(1) && totalKilled == 1)
          assert(r2 == 202 && totalStarts == 2)
        end for
      }
    }

  "R623 J216-A14 Heartbeat kill obeys Temporary, Permanent, RestartBudget exhaustion, and window-reopen recovery matrix" in ActorTestClock
    .run { clock =>
      check {
        val hb = HeartbeatSpec.of(ms(10), missed(1))

        def runPolicyCase(
            restartPolicy: RestartPolicy,
            budget: RestartBudget
        ): Unit < (Async & Scope & Abort[Any]) =
          for
            starts <- AtomicInt.init(0)
            exitObserved <- Fiber.Promise.init[Unit, Any]
            pool <- platform.managedPool[Int, Int](
              PoolSizing.Fixed(size(1)),
              DispatchPolicy.FirstAvailable,
              limits(2, 1),
              spec = WorkerSpec.default
                .withRestartPolicy(restartPolicy)
                .withRestartBudget(budget)
                .withHeartbeat(hb),
              observe = Some {
                case WorkerEvent.UnexpectedExit(_, _) => exitObserved.completeUnitDiscard
                case _ => ()
              }
            ) { _ =>
              starts.incrementAndGet.map { gen =>
                ManagedSession
                  .inMemory[Int, Int]((_, n) => gen * 10 + n)
                  .map(
                    _.withProbe(() =>
                      if gen == 1 then Abort.fail(new RuntimeException("hb-miss")) else ()
                    )
                  )
              }
            }
            first <- pool.call(1)
            _ <- clock.awaitPending(must(MessageCount.of(2)))
            _ <- clock.advance(ms(10))
            _ <- exitObserved.get
            _ <- Waits.eventually(pool.metrics)(_.live.value == 0)
            // Under budget(1, 50ms, [10ms]):
            // - Temporary ignores budget and immediately starts replacement on next call!
            // - Transient/Permanent exhaust the 1-failure budget, return RestartBudgetExhausted until 50ms window ages out, then recover!
            afterKill <- Abort.run[ManagedPoolError](pool.call(2))
            recovered <-
              if restartPolicy == RestartPolicy.Temporary then Sync.defer(afterKill)
              else
                clock
                  .advance(ms(50))
                  .andThen(Abort.run[ManagedPoolError](pool.call(2)))
            _ <- pool.shutdown
          yield
            assert(first == 11)
            if restartPolicy == RestartPolicy.Temporary then assert(afterKill == Result.succeed(22))
            else
              assert(afterKill.failure.contains(ManagedPoolError.RestartBudgetExhausted))
              assert(recovered == Result.succeed(22))

        val tightBudget = must(RestartBudget.of(restartCount(1), ms(50), Vector(ms(10))))
        runPolicyCase(RestartPolicy.Temporary, tightBudget)
          .andThen(runPolicyCase(RestartPolicy.Transient, tightBudget))
          .andThen(runPolicyCase(RestartPolicy.Permanent, tightBudget))
      }
    }
end ProgressiveAndHeartbeatContract
