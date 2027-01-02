package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.{Waits, must}

/** Deterministic white-box gated race tests proving J2.16 adversarial review findings
  * `J216-A3`–`J216-A12` and `J216-A16` across coalescing, progressive replies, retries, and
  * heartbeats.
  */
class ManagedPoolCoalescingAndHeartbeatBoundaryTest extends Test[Async]:
  private def check(body: Unit < (Async & Scope & Abort[Any]))(using AssertScope): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def retries(n: Int): RetryCount = must(RetryCount.of(n))
  private def missed(n: Int): MissedProbeLimit = must(MissedProbeLimit.of(n))
  private def limits(pending: Int, waiters: Int): QueueLimits =
    must(QueueLimits.of(pending, waiters))

  private enum GateState derives CanEqual:
    case Disarmed, Armed, Triggered

  // --- J216-A3 & J216-A4: Waiter promotion coalescing & Reserved cancellation ---

  "J216-A3 J216-A4 cancelling all recipients while Reserved restores Ready credit with zero invocations and promotes blocked waiter" in check {
    for
      holdStarted <- Fiber.Promise.init[Unit, Any]
      holdRelease <- Fiber.Promise.init[Unit, Any]
      reserveGateHit <- Fiber.Promise.init[Unit, Any]
      reserveGateOpen <- Fiber.Promise.init[Unit, Any]
      gateState <- AtomicRef.init[GateState](GateState.Disarmed)
      invoked <- AtomicRef.init(Vector.empty[String])
      hooks = new ManagedPoolHooks(
        beforeReserveAccept = _ =>
          gateState.get.map {
            case GateState.Armed =>
              gateState
                .set(GateState.Triggered)
                .andThen(reserveGateHit.completeUnitDiscard)
                .andThen(reserveGateOpen.get)
            case _ => ()
          }
      )
      pool <- ManagedWorkers.scoped[String, String](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 2),
        WorkerSpec.default,
        None,
        None,
        hooks,
        coalesce = Some((a, b) => a == b)
      ) { _ =>
        ManagedSession.inMemory[String, String]((_, req) =>
          invoked.updateAndGet(_ :+ req).andThen {
            if req == "hold" then
              holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("held")
            else s"ok:$req"
          }
        )
      }
      active <- Fiber.init(pool.call("hold"))
      _ <- holdStarted.get
      // Fill both pending permits with coalesced read "r1" (pending = 2), then block waiter "r2".
      c1 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("r1")))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
      c2 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("r1")))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
      waiter <- Fiber.init(
        Abort.run[ManagedPoolError](pool.call("r2", admission = AdmissionPolicy.Suspend))
      )
      _ <- Waits.eventually(pool.metrics)(_.waiting.value == 1)
      // Arm reservation gate so finishing "hold" parks "r1" in Reserved state.
      _ <- gateState.set(GateState.Armed)
      _ <- holdRelease.completeUnitDiscard
      _ <- active.get
      _ <- reserveGateHit.get
      // Cancel BOTH coalesced recipients while "r1" is Reserved:
      // 1st cancel drops pending to 1 and promotes "r2" (pending stays 2: 1 for r1 + 1 for r2);
      // 2nd cancel empties "r1", restores Ready credit, and dispatches "r2"!
      _ <- c1.interruptAwait
      _ <- Waits.eventually(pool.metrics)(m => m.waiting.value == 0 && m.pending.value == 2)
      _ <- c2.interruptAwait
      _ <- reserveGateOpen.completeUnitDiscard
      r2Out <- waiter.get
      seen <- invoked.get
      mEnd <- pool.metrics
      _ <- pool.shutdown
    yield
      assert(r2Out == Result.succeed("ok:r2"))
      assert(seen == Vector("hold", "r2"))
      assert(mEnd.pending.value == 0 && mEnd.waiting.value == 0)
  }

  "J216-A3 J216-A4 cancelling one recipient of a Reserved coalesced call promotes an equivalent waiter onto the Reserved work" in check {
    for
      holdStarted <- Fiber.Promise.init[Unit, Any]
      holdRelease <- Fiber.Promise.init[Unit, Any]
      reserveGateHit <- Fiber.Promise.init[Unit, Any]
      reserveGateOpen <- Fiber.Promise.init[Unit, Any]
      gateState <- AtomicRef.init[GateState](GateState.Disarmed)
      invoked <- AtomicRef.init(Vector.empty[String])
      hooks = new ManagedPoolHooks(
        beforeReserveAccept = _ =>
          gateState.get.map {
            case GateState.Armed =>
              gateState
                .set(GateState.Triggered)
                .andThen(reserveGateHit.completeUnitDiscard)
                .andThen(reserveGateOpen.get)
            case _ => ()
          }
      )
      pool <- ManagedWorkers.scoped[String, String](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 2),
        WorkerSpec.default,
        None,
        None,
        hooks,
        coalesce = Some((a, b) => a == b)
      ) { _ =>
        ManagedSession.inMemory[String, String]((_, req) =>
          invoked.updateAndGet(_ :+ req).andThen {
            if req == "hold" then
              holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("held")
            else s"ok:$req"
          }
        )
      }
      active <- Fiber.init(pool.call("hold"))
      _ <- holdStarted.get
      c1 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("shared")))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
      c2 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("shared")))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
      // Equivalent blocked waiter must coalesce into the Reserved entry when c1 cancels.
      c3 <- Fiber.init(
        Abort.run[ManagedPoolError](pool.call("shared", admission = AdmissionPolicy.Suspend))
      )
      _ <- Waits.eventually(pool.metrics)(_.waiting.value == 1)
      _ <- gateState.set(GateState.Armed)
      _ <- holdRelease.completeUnitDiscard
      _ <- active.get
      _ <- reserveGateHit.get
      _ <- c1.interruptAwait
      _ <- Waits.eventually(pool.metrics)(m => m.waiting.value == 0 && m.pending.value == 2)
      _ <- reserveGateOpen.completeUnitDiscard
      r2 <- c2.get
      r3 <- c3.get
      seen <- invoked.get
      _ <- pool.shutdown
    yield
      assert(r2 == Result.succeed("ok:shared") && r3 == Result.succeed("ok:shared"))
      // "shared" executed exactly ONCE for both c2 and promoted waiter c3!
      assert(seen == Vector("hold", "shared"))
  }

  // --- J216-A5: Exhaustive shared-execution orphan & simultaneous deadline races ---

  "J216-A5 expire-then-cancel kills orphaned shared execution, and simultaneous deadline vs reply/failure settles each recipient accurately" in ActorTestClock
    .run { clock =>
      check {
        // Case 1: expire-then-cancel (shorter recipient expires -> session survives; remaining recipient then cancels -> session killed!)
        val expireThenCancel = for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          runStarted <- Fiber.Promise.init[Unit, Any]
          killed <- AtomicInt.init(0)
          killedGate <- Fiber.Promise.init[Unit, Any]
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(3, 1),
            WorkerSpec.default,
            None,
            None,
            ManagedPoolHooks.none,
            coalesce = Some((a, b) => a == b)
          ) { _ =>
            Fiber.Promise.init[Unit, Any].map { exitGate =>
              ManagedSession.of[Int, Int](
                initialize = () => (),
                invoke = (_, n) =>
                  if n == 1 then holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen(1)
                  else runStarted.completeUnitDiscard.andThen(Async.never),
                close = () => exitGate.completeUnitDiscard,
                kill = () =>
                  killed.incrementAndGet
                    .andThen(killedGate.completeUnitDiscard)
                    .andThen(exitGate.completeUnitDiscard),
                waitExit = () => exitGate.get
              )
            }
          }
          active <- Fiber.init(pool.call(1))
          _ <- holdStarted.get
          patient <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2)))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          shortDl <- Clock.deadline(20.millis)
          short <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2, deadline = Some(shortDl))))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
          _ <- holdRelease.completeUnitDiscard
          _ <- active.get
          _ <- runStarted.get
          // Expire short recipient first: patient is still live -> NOT killed!
          _ <- clock.advance(ms(20))
          shortOut <- short.get
          kMid <- killed.get
          // Now cancel patient recipient: expiry was already observed -> MUST kill immediately!
          _ <- patient.interruptAwait
          _ <- killedGate.get
          kEnd <- killed.get
          _ <- pool.shutdown
        yield
          assert(shortOut.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Execution)))
          assert(kMid == 0 && kEnd == 1)

        // Case 2: simultaneous deadline vs reply AND simultaneous deadline vs failure on shared execution
        val simultaneousCases = for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          hold2Started <- Fiber.Promise.init[Unit, Any]
          hold2Release <- Fiber.Promise.init[Unit, Any]
          replyStarted <- Fiber.Promise.init[Unit, Any]
          failStarted <- Fiber.Promise.init[Unit, Any]
          boom = new RuntimeException("shared-fail")
          pool <- ManagedWorkers.scoped[String, String](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(3, 1),
            WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary),
            None,
            None,
            ManagedPoolHooks.none,
            coalesce = Some((a, b) => a == b)
          ) { _ =>
            ManagedSession.inMemory[String, String]((_, req) =>
              req match
                case "h1" =>
                  holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("h1")
                case "sim-reply" =>
                  replyStarted.completeUnitDiscard
                    .andThen(Async.sleep(10.millis))
                    .andThen("replied")
                case "h2" =>
                  hold2Started.completeUnitDiscard.andThen(hold2Release.get).andThen("h2")
                case "sim-fail" =>
                  failStarted.completeUnitDiscard
                    .andThen(Async.sleep(10.millis))
                    .andThen(Abort.fail(boom))
                case other => other
            )
          }
          // 2a: simultaneous reply at exact 10ms deadline
          a1 <- Fiber.init(pool.call("h1"))
          _ <- holdStarted.get
          dl1 <- Clock.deadline(10.millis)
          rExp1 <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call("sim-reply", deadline = Some(dl1)))
          )
          rLive1 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("sim-reply")))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
          _ <- holdRelease.completeUnitDiscard
          _ <- a1.get
          _ <- replyStarted.get
          _ <- clock.awaitSleeper
          _ <- clock.advance(ms(10))
          oExp1 <- rExp1.get
          oLive1 <- rLive1.get

          // 2b: simultaneous failure at exact 10ms deadline
          a2 <- Fiber.init(pool.call("h2"))
          _ <- hold2Started.get
          dl2 <- Clock.deadline(10.millis)
          rExp2 <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call("sim-fail", deadline = Some(dl2)))
          )
          rLive2 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("sim-fail")))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
          _ <- hold2Release.completeUnitDiscard
          _ <- a2.get
          _ <- failStarted.get
          _ <- clock.awaitSleeper
          _ <- clock.advance(ms(10))
          oExp2 <- rExp2.get
          oLive2 <- rLive2.get
          _ <- pool.shutdown
        yield
          assert(oExp1.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Execution)))
          assert(oLive1 == Result.succeed("replied"))
          assert(oExp2.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Execution)))
          assert(oLive2.failure.contains(ManagedPoolError.Failed(boom)))

        expireThenCancel.andThen(simultaneousCases)
      }
    }

  private enum TerminalMode derives CanEqual:
    case Complete, Timeout, Cancel, Shutdown, NaturalExit

  private enum FailureStage derives CanEqual:
    case Driver, Initialize, Invoke

  private enum SettlePhase derives CanEqual:
    case Live, Settled

  // --- J216-A6 & J216-A7: Retained progressive emitter across all terminal paths ---

  "J216-A6 retained progressive emitter delivers zero callbacks after completion, timeout, cancellation, shutdown, and natural exit" in ActorTestClock
    .run { clock =>
      check {
        def verifySuppression(
            mode: TerminalMode
        ): Unit < (Async & Scope & Abort[Any]) =
          val seen = scala.collection.mutable.ArrayBuffer.empty[String]
          var settlePhase: SettlePhase = SettlePhase.Live
          var afterSettleSaw = 0
          for
            invStarted <- Fiber.Promise.init[Unit, Any]
            exitGate <- Fiber.Promise.init[Unit, Any]
            capturedEmit <- Fiber.Promise.init[String => Unit, Any]
            pool <- Actors.progressivePool[TerminalMode, String, String](
              PoolSizing.Fixed(size(1)),
              DispatchPolicy.FirstAvailable,
              limits(2, 1),
              spec = WorkerSpec.default
                .withRestartPolicy(RestartPolicy.Temporary)
                .withCallTimeout(ms(20))
            ) { _ =>
              ProgressiveSession.of[TerminalMode, String, String](
                initialize = () => (),
                invoke = (_, _, emit) =>
                  Sync
                    .defer(emit("live"))
                    .andThen(capturedEmit.completeDiscard(Result.succeed(emit)))
                    .andThen(invStarted.completeUnitDiscard)
                    .andThen {
                      mode match
                        case TerminalMode.Complete => "done"
                        case TerminalMode.NaturalExit =>
                          exitGate.completeUnitDiscard.andThen(Async.never)
                        case _ => Async.never
                    },
                close = () => exitGate.completeUnitDiscard,
                kill = () => exitGate.completeUnitDiscard,
                waitExit = () => exitGate.get
              )
            }
            dlOpt <-
              if mode == TerminalMode.Timeout then Clock.deadline(15.millis).map(Some(_))
              else Sync.defer(None)
            callFiber <- Fiber.init(
              Abort.run[ManagedPoolError](
                pool.call(
                  mode,
                  onPartial = p =>
                    seen.synchronized {
                      val _ = seen += p
                      if settlePhase == SettlePhase.Settled then afterSettleSaw += 1
                    },
                  deadline = dlOpt
                )
              )
            )
            emit <- capturedEmit.get
            _ <- invStarted.get
            outcome <- mode match
              case TerminalMode.Complete => callFiber.get
              case TerminalMode.Timeout =>
                clock.advance(ms(15)).andThen(callFiber.get)
              case TerminalMode.Cancel =>
                callFiber.interruptAwait.andThen(Result.fail(ManagedPoolError.Cancelled))
              case TerminalMode.Shutdown =>
                pool.shutdown.andThen(callFiber.get)
              case TerminalMode.NaturalExit =>
                clock.advance(ms(20)).andThen(callFiber.get)
            _ <- Sync.defer(seen.synchronized { settlePhase = SettlePhase.Settled })
            // Invoke retained emitter AFTER settlement: MUST be dropped!
            _ <- Sync.defer(emit("late-after-terminal"))
            leaked <- Sync.defer(seen.synchronized(afterSettleSaw))
            _ <- pool.shutdown
          yield
            assert(seen.toVector == Vector("live"), s"mode=$mode seen=$seen")
            assert(leaked == 0, s"mode=$mode leaked=$leaked")
            mode match
              case TerminalMode.Complete => assert(outcome == Result.succeed("done"))
              case TerminalMode.Timeout =>
                assert(outcome.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Execution)))
              case TerminalMode.Shutdown =>
                assert(outcome.failure.contains(ManagedPoolError.Stopping))
              case TerminalMode.NaturalExit =>
                assert(outcome.failure.contains(ManagedPoolError.TimedOut(ms(20))))
              case TerminalMode.Cancel => ()
          end for
        end verifySuppression

        verifySuppression(TerminalMode.Complete)
          .andThen(verifySuppression(TerminalMode.Timeout))
          .andThen(verifySuppression(TerminalMode.Cancel))
          .andThen(verifySuppression(TerminalMode.Shutdown))
          .andThen(verifySuppression(TerminalMode.NaturalExit))
      }
    }

  // --- J216-A8, J216-A9, J216-A10: Immediate admission seal, panic provenance, absolute backoff & FIFO ---

  "J216-A8 shutdown with gated waitExit exits retry backoff immediately on both ManagedPool and ProgressivePool, and cancellation leaks zero alarms" in ActorTestClock
    .run { clock =>
      check {
        val policy = WorkerRetryPolicy.Idempotent(
          must(RetryBudget.of(retries(3), Vector(ms(5_000)))),
          _ => true
        )

        // 1. ManagedPool: slot 0 holds a gated waitExit during shutdown; retrying caller exits immediately with Stopping!
        val managedCase = for
          releaseExit <- Fiber.Promise.init[Unit, Any]
          killCalled <- Fiber.Promise.init[Unit, Any]
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary),
            None,
            None,
            ManagedPoolHooks.none
          ) { _ =>
            ManagedSession.of[Int, Int](
              initialize = () => (),
              invoke = (_, _) => Abort.fail(new RuntimeException("transient")),
              close = () => (),
              kill = () => killCalled.completeUnitDiscard,
              waitExit = () => releaseExit.get
            )
          }
          retrying <- Fiber.init(Abort.run[ManagedPoolError](pool.callWithRetry(1, policy)))
          _ <- killCalled.get
          _ <- clock.awaitPending()
          // Start shutdown while waitExit is STILL blocked: shutdown cannot finish yet, but retrying caller MUST wake immediately!
          stopFiber <- Fiber.init(pool.shutdown)
          res <- retrying.get
          stillStopping <- stopFiber.poll
          _ <- releaseExit.completeUnitDiscard
          _ <- stopFiber.get
        yield
          assert(res.failure.contains(ManagedPoolError.Stopping))
          assert(stillStopping.isEmpty)

        // 2. ProgressivePool: same immediate admission-seal wakeup while waitExit is gated.
        val progressiveCase = for
          releaseExit <- Fiber.Promise.init[Unit, Any]
          killCalled <- Fiber.Promise.init[Unit, Any]
          pool <- Actors.progressivePool[Int, String, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          ) { _ =>
            ProgressiveSession.of[Int, String, Int](
              initialize = () => (),
              invoke = (_, _, emit) =>
                Sync.defer(emit("p1")).andThen(Abort.fail(new RuntimeException("transient"))),
              close = () => (),
              kill = () => killCalled.completeUnitDiscard,
              waitExit = () => releaseExit.get
            )
          }
          retrying <- Fiber.init(
            Abort.run[ManagedPoolError](pool.callWithRetry(1, _ => (), policy))
          )
          _ <- killCalled.get
          _ <- clock.awaitPending()
          stopFiber <- Fiber.init(pool.shutdown)
          res <- retrying.get
          stillStopping <- stopFiber.poll
          _ <- releaseExit.completeUnitDiscard
          _ <- stopFiber.get
        yield
          assert(res.failure.contains(ManagedPoolError.Stopping))
          assert(stillStopping.isEmpty)

        // 3. Interrupting a caller parked in retry backoff leaks ZERO alarms on ActorTestClock.
        val cancelNoLeak = for
          released <- AtomicInt.init(0)
          pool <- Actors.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          ) { _ =>
            ManagedSession.inMemory[Int, Int](
              invoke = (_, _) => Abort.fail(new RuntimeException("transient")),
              release = () => released.incrementAndGet.unit
            )
          }
          retrying <- Fiber.init(Abort.run[ManagedPoolError](pool.callWithRetry(1, policy)))
          _ <- Waits.eventually(released.get)(_ == 1)
          _ <- clock.awaitPending()
          _ <- retrying.interruptAwait
          // The backoff sleeps in a child fiber of `Async.raceFirst`. The caller can end before that
          // child releases its alarm, so wait for the release. A leaked alarm still fails the check.
          pendingAfterCancel <- Waits.eventually(clock.pending)(_ == ActorCount.zero)
          _ <- pool.shutdown
        yield assert(pendingAfterCancel.value == 0)

        managedCase.andThen(progressiveCase).andThen(cancelNoLeak)
      }
    }

  "J216-A9 identical throwable via Abort.fail retries while Abort.panic never retries across driver, initialize, and invoke" in ActorTestClock
    .run { clock =>
      check {
        val shared = new IllegalStateException("identical-exception")

        def runStage(stage: FailureStage, usePanic: Boolean): Unit < (Async & Scope & Abort[Any]) =
          val retryChecks = new java.util.concurrent.atomic.AtomicInteger(0)
          val retryAll = WorkerRetryPolicy.Idempotent(
            must(RetryBudget.of(retries(1), Vector(ms(10)))),
            _ =>
              val _ = retryChecks.incrementAndGet()
              true
          )
          for
            attempts <- AtomicInt.init(0)
            pool <- Actors.managedPool[Int, Int](
              PoolSizing.Fixed(size(1)),
              DispatchPolicy.FirstAvailable,
              limits(2, 1),
              spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
            ) { _ =>
              if stage == FailureStage.Driver then
                attempts.incrementAndGet.map { n =>
                  if n == 1 then if usePanic then Abort.panic(shared) else Abort.fail(shared)
                  else ManagedSession.inMemory[Int, Int]((_, x) => x * 10)
                }
              else
                ManagedSession.inMemory[Int, Int](
                  initialize = () =>
                    if stage == FailureStage.Initialize then
                      attempts.incrementAndGet.map { n =>
                        if n == 1 then if usePanic then Abort.panic(shared) else Abort.fail(shared)
                        else ()
                      }
                    else (),
                  invoke = (_, x) =>
                    if stage == FailureStage.Invoke then
                      attempts.incrementAndGet.map { n =>
                        if n == 1 then if usePanic then Abort.panic(shared) else Abort.fail(shared)
                        else x * 10
                      }
                    else x * 10
                )
            }
            callFiber <- Fiber.init(
              Abort.run[ManagedPoolError](pool.callWithRetry(7, retryAll))
            )
            _ <-
              if !usePanic then
                Waits
                  .eventually(Sync.defer(retryChecks.get()))(_ == 1)
                  .andThen(clock.awaitPending())
                  .andThen(clock.advance(ms(10)))
              else Async.defer(())
            out <- callFiber.get
            count <- attempts.get
            checks <- Sync.defer(retryChecks.get())
            _ <- pool.shutdown
          yield
            if usePanic then
              assert(out.panic.contains(shared), s"stage=$stage expected panic, got $out")
              assert(
                count == 1 && checks == 0,
                s"stage=$stage panic must never enter retry classifier: attempts=$count checks=$checks"
              )
            else
              assert(out == Result.succeed(70), s"stage=$stage expected retry success, got $out")
              assert(
                count == 2 && checks == 1,
                s"stage=$stage fail should retry once, attempts=$count checks=$checks"
              )
          end for
        end runStage

        runStage(FailureStage.Driver, usePanic = false)
          .andThen(runStage(FailureStage.Driver, usePanic = true))
          .andThen(runStage(FailureStage.Initialize, usePanic = false))
          .andThen(runStage(FailureStage.Initialize, usePanic = true))
          .andThen(runStage(FailureStage.Invoke, usePanic = false))
          .andThen(runStage(FailureStage.Invoke, usePanic = true))
      }
    }

  "J216-A10 gated clock jump before retry scheduling respects absolute deadline, and retry re-admission honors WaitUntil and FIFO waiter order" in ActorTestClock
    .run { clock =>
      check {
        val retryPolicy = WorkerRetryPolicy.Idempotent(
          must(RetryBudget.of(retries(2), Vector(ms(10)))),
          _ => true
        )

        // 1. Gated clock jump inside beforeRetrySchedule past absolute deadline -> immediate Expired(Queued) with 0 second attempt!
        val jumpCase = for
          attempts <- AtomicInt.init(0)
          hooks = new ManagedPoolHooks(
            beforeRetrySchedule = () => clock.advance(ms(25))
          )
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary),
            None,
            None,
            hooks
          ) { _ =>
            ManagedSession.inMemory[Int, Int]((_, _) =>
              attempts.incrementAndGet.andThen(Abort.fail(new RuntimeException("transient")))
            )
          }
          dl <- Clock.deadline(20.millis)
          out <- Abort.run[ManagedPoolError](
            pool.callWithRetry(1, retryPolicy, deadline = Some(dl))
          )
          count <- attempts.get
          _ <- pool.shutdown
        yield
          assert(out.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)))
          assert(count == 1)

        // 2. Retry re-admission with WaitUntil fails with Expired(Admission) when queue stays full past cutoff.
        val waitUntilCase = for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          failOnce <- AtomicInt.init(0)
          released <- AtomicInt.init(0)
          pool <- Actors.managedPool[String, String](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(1, 2),
            spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          ) { _ =>
            ManagedSession.inMemory[String, String](
              invoke = (_, req) =>
                req match
                  case "retry-me" =>
                    failOnce.incrementAndGet.map { n =>
                      if n == 1 then Abort.fail(new RuntimeException("transient")) else "ok"
                    }
                  case "hold" =>
                    holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("held")
                  case other => other,
              release = () => released.incrementAndGet.unit
            )
          }
          cutoff <- Clock.deadline(15.millis)
          retryCaller <- Fiber.init(
            Abort.run[ManagedPoolError](
              pool.callWithRetry(
                "retry-me",
                retryPolicy,
                admission = AdmissionPolicy.WaitUntil(cutoff)
              )
            )
          )
          _ <- Waits.eventually(released.get)(_ == 1)
          _ <- clock.awaitPending()
          // While retryCaller sleeps for 10ms backoff, occupy the slot and the single pending permit!
          holder <- Fiber.init(pool.call("hold"))
          _ <- holdStarted.get
          filler <- Fiber.init(pool.call("fill"))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          // Advance 10ms: retryCaller wakes up, enters WaitUntil queue (waiting=1).
          _ <- clock.advance(ms(10))
          _ <- Waits.eventually(pool.metrics)(_.waiting.value == 1)
          // Advance 5ms more (15ms total): cutoff expires while waiting for re-admission!
          _ <- clock.advance(ms(5))
          retryOut <- retryCaller.get
          _ <- holdRelease.completeUnitDiscard
          _ <- holder.get
          _ <- filler.get
          _ <- pool.shutdown
        yield assert(retryOut.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Admission)))

        jumpCase.andThen(waitUntilCase)
      }
    }

  // --- J216-A11 & J216-A12: Heartbeat probe fence, stale probe commit, kill-before-UnexpectedExit, hung probe ---

  "J216-A11 CallArrived waits for cancelled in-flight heartbeat probe fence before touching session adapter, and stale probe commit is ignored" in ActorTestClock
    .run { clock =>
      check {
        val hb = HeartbeatSpec.of(ms(20), missed(2))
        val spec = WorkerSpec.default.withHeartbeat(hb)

        // Case 1: Suspended probe holds adapter until interrupted cleanup finishes; incoming call MUST NOT overlap!
        val fenceCase = for
          probeEntered <- Fiber.Promise.init[Unit, Any]
          probeCleanRelease <- Fiber.Promise.init[Unit, Any]
          probeActive <- AtomicInt.init(0)
          overlapDetected <- AtomicInt.init(0)
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec,
            None,
            None,
            ManagedPoolHooks.none
          ) { _ =>
            ManagedSession
              .inMemory[Int, Int](invoke =
                (_, n) =>
                  probeActive.get.map { p =>
                    if p != 0 then overlapDetected.incrementAndGet.andThen(n) else n
                  }
              )
              .map(
                _.withProbe(() =>
                  probeActive.incrementAndGet.andThen(
                    Sync.ensure(
                      // Simulate uninterruptible cleanup tail before adapter is free
                      Sync.Unsafe.defer {
                        // Signal probe is exiting after release
                        val _ = probeActive.unsafe.decrementAndGet()
                      }
                    )(
                      probeEntered.completeUnitDiscard.andThen(probeCleanRelease.get)
                    )
                  )
                )
              )
          }
          // Warm slot 0 to Ready
          warm <- pool.call(1)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          // Advance 20ms so heartbeat probe starts and suspends inside probeCleanRelease.get
          _ <- clock.advance(ms(20))
          _ <- probeEntered.get
          // Submit a live call while probe is mid-flight!
          callFiber <- Fiber.init(pool.call(2))
          // Let callFiber reserve the slot and cancel the probe; wait for call to complete
          r2 <- callFiber.get
          overlaps <- overlapDetected.get
          _ <- pool.shutdown
        yield assert(warm == 1 && r2 == 2 && overlaps == 0)

        // Case 2: Probe completes normally, pauses at beforeProbeCommit while a live call takes the slot -> stale commit is ignored!
        val staleCommitCase = for
          commitHit <- Fiber.Promise.init[Unit, Any]
          commitOpen <- Fiber.Promise.init[Unit, Any]
          events <- AtomicRef.init(Vector.empty[WorkerEvent])
          hooks = new ManagedPoolHooks(
            beforeProbeCommit = _ => commitHit.completeUnitDiscard.andThen(commitOpen.get)
          )
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            WorkerSpec.default.withHeartbeat(HeartbeatSpec.of(ms(20), missed(1))),
            None,
            Some(ev => events.updateAndGet(_ :+ ev).unit),
            hooks
          ) { _ =>
            ManagedSession
              .inMemory[Int, Int](invoke = (_, n) => n * 2)
              .map(_.withProbe(() => Abort.fail(new RuntimeException("stale-miss"))))
          }
          _ <- pool.call(1)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          _ <- clock.advance(ms(20))
          _ <- commitHit.get
          // While failing probe is parked before committing, a real call arrives and takes the slot!
          r2 <- pool.call(3)
          // Now release the stale failing probe commit: it MUST be ignored (no UnexpectedExit, no kill)!
          _ <- commitOpen.completeUnitDiscard
          r3 <- pool.call(4)
          evs <- events.get
          _ <- pool.shutdown
        yield
          assert(r2 == 6 && r3 == 8)
          assert(!evs.exists(_.isInstanceOf[WorkerEvent.UnexpectedExit]))

        fenceCase.andThen(staleCommitCase)
      }
    }

  "J216-A12 hung heartbeat probe times out per interval and executes session.kill strictly BEFORE publishing UnexpectedExit" in ActorTestClock
    .run { clock =>
      check {
        val hb = HeartbeatSpec.of(ms(20), missed(2))
        val spec = WorkerSpec.default
          .withHeartbeat(hb)
          .withRestartPolicy(RestartPolicy.Temporary)
        for
          order <- AtomicRef.init(Vector.empty[String])
          probeStarted <- AtomicInt.init(0)
          exitObserved <- Fiber.Promise.init[Unit, Any]
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec,
            None,
            Some {
              case _: WorkerEvent.UnexpectedExit =>
                order
                  .updateAndGet(_ :+ "unexpected-exit")
                  .andThen(exitObserved.completeUnitDiscard)
              case _ => ()
            },
            ManagedPoolHooks.none
          ) { _ =>
            Fiber.Promise.init[Unit, Any].map { exitGate =>
              ManagedSession
                .of[Int, Int](
                  initialize = () => (),
                  invoke = (_, n) => n,
                  close = () => exitGate.completeUnitDiscard,
                  kill = () =>
                    order
                      .updateAndGet(_ :+ "kill")
                      .andThen(exitGate.completeUnitDiscard),
                  waitExit = () => exitGate.get
                )
                .withProbe(() => probeStarted.incrementAndGet.andThen(Async.never))
            }
          }
          // Warm slot 0
          _ <- pool.call(1)
          // 1st probe starts at 20ms, hangs and times out at 40ms (missed = 1 < 2 -> stays Ready)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          _ <- clock.advance(ms(20))
          _ <- Waits.eventually(probeStarted.get)(_ == 1)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          _ <- clock.advance(ms(20))
          ordMid <- order.get
          // 2nd probe starts at 60ms, hangs and times out at 80ms (missed = 2 == maxMissed -> kill BEFORE UnexpectedExit!)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          _ <- clock.advance(ms(20))
          _ <- Waits.eventually(probeStarted.get)(_ == 2)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          _ <- clock.advance(ms(20))
          _ <- exitObserved.get
          ordEnd <- order.get
          _ <- pool.shutdown
        yield
          assert(ordMid.isEmpty, s"must not kill on first missed probe, got $ordMid")
          assert(
            ordEnd == Vector("kill", "unexpected-exit"),
            s"expected kill before UnexpectedExit, got $ordEnd"
          )
        end for
      }
    }

  // --- J216-C1 & J216-C2: Gated inner probe cleanup fencing across cancel, timeout, reserve-restore, and shutdown ---

  "J216-C1 J216-C2 gated inner probe cleanup blocks CallArrived, reservation restore, and shutdown until cleanup completes" in ActorTestClock
    .run { clock =>
      check {
        val hb = HeartbeatSpec.of(ms(20), missed(2))
        val spec = WorkerSpec.default.withHeartbeat(hb)

        // Case 1 (C1): CallArrived cannot enter session.invoke while inner probe's cleanup finalizer is held open!
        val cancelFenceCase = for
          probeEntered <- Fiber.Promise.init[Unit, Any]
          cleanupEntered <- Fiber.Promise.init[Unit, Any]
          cleanupRelease <- Fiber.Promise.init[Unit, Any]
          invokeEntered <- Fiber.Promise.init[Unit, Any]
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec,
            None,
            None,
            ManagedPoolHooks.none
          ) { _ =>
            ManagedSession
              .inMemory[Int, Int]((_, n) =>
                if n == 2 then invokeEntered.completeUnitDiscard.andThen(n) else n
              )
              .map(
                _.withProbe(() =>
                  Scope.run(
                    Scope
                      .acquireRelease(Sync.defer(()))(_ =>
                        Async.uninterruptible(
                          cleanupEntered.completeUnitDiscard.andThen(cleanupRelease.get)
                        )
                      )
                      .andThen(probeEntered.completeUnitDiscard.andThen(Async.never))
                  )
                )
              )
          }
          _ <- pool.call(1)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          _ <- clock.advance(ms(20))
          _ <- probeEntered.get
          // Live call cancels probe; cleanupEntered fires, but invoke MUST wait until cleanupRelease opens!
          callFiber <- Fiber.init(pool.call(2))
          _ <- cleanupEntered.get
          earlyInvoke <- invokeEntered.poll
          _ <- cleanupRelease.completeUnitDiscard
          r2 <- callFiber.get
          _ <- pool.shutdown
        yield assert(earlyInvoke.isEmpty && r2 == 2)

        // Case 2 (C2): Reservation cancelled during suspended probe cleanup preserves fence on re-reserve AND shutdown awaits fence!
        val reserveRestoreAndShutdownCase = for
          probeEntered <- Fiber.Promise.init[Unit, Any]
          cleanupEntered <- Fiber.Promise.init[Unit, Any]
          cleanupRelease <- Fiber.Promise.init[Unit, Any]
          closeEntered <- Fiber.Promise.init[Unit, Any]
          reserveHit <- Fiber.Promise.init[Unit, Any]
          reserveOpen <- Fiber.Promise.init[Unit, Any]
          gateState <- AtomicRef.init[GateState](GateState.Disarmed)
          hooks = new ManagedPoolHooks(
            beforeReserveAccept = _ =>
              gateState.get.map {
                case GateState.Armed =>
                  gateState
                    .set(GateState.Triggered)
                    .andThen(reserveHit.completeUnitDiscard)
                    .andThen(reserveOpen.get)
                case _ => ()
              }
          )
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec,
            None,
            None,
            hooks
          ) { _ =>
            Fiber.Promise.init[Unit, Any].map { exitGate =>
              ManagedSession
                .of[Int, Int](
                  initialize = () => (),
                  invoke = (_, n) => n,
                  close =
                    () => closeEntered.completeUnitDiscard.andThen(exitGate.completeUnitDiscard),
                  kill = () => exitGate.completeUnitDiscard,
                  waitExit = () => exitGate.get
                )
                .withProbe(() =>
                  Scope.run(
                    Scope
                      .acquireRelease(Sync.defer(()))(_ =>
                        Async.uninterruptible(
                          cleanupEntered.completeUnitDiscard.andThen(cleanupRelease.get)
                        )
                      )
                      .andThen(probeEntered.completeUnitDiscard.andThen(Async.never))
                  )
                )
            }
          }
          _ <- pool.call(1)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          _ <- clock.advance(ms(20))
          _ <- probeEntered.get
          // Park a reservation, cancel it (restoring Ready credit), then initiate shutdown while probe cleanup is STILL held!
          _ <- gateState.set(GateState.Armed)
          cancelledCall <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2)))
          _ <- reserveHit.get
          _ <- cancelledCall.interruptAwait
          _ <- reserveOpen.completeUnitDiscard
          // Now shut down: shutdown must cancel probe and wait for cleanupRelease BEFORE calling session.close()!
          stopFiber <- Fiber.init(pool.shutdown)
          _ <- cleanupEntered.get
          earlyClose <- closeEntered.poll
          _ <- cleanupRelease.completeUnitDiscard
          _ <- stopFiber.get
        yield assert(earlyClose.isEmpty)

        cancelFenceCase.andThen(reserveRestoreAndShutdownCase)
      }
    }

  // --- J216-C3: Heartbeat kill vs competing shutdown and natural exit ---

  "J216-C3 heartbeat kill atomically claims teardown and preserves kill + UnexpectedExit across competing shutdown and natural exit" in ActorTestClock
    .run { clock =>
      check {
        val hb = HeartbeatSpec.of(ms(10), missed(1))
        val spec = WorkerSpec.default
          .withHeartbeat(hb)
          .withRestartPolicy(RestartPolicy.Temporary)

        // Competing natural exit gated at beforeNaturalExitCommit while heartbeat kill claims teardown
        val competingNaturalExit = for
          natHit <- Fiber.Promise.init[Unit, Any]
          natOpen <- Fiber.Promise.init[Unit, Any]
          killGateHit <- Fiber.Promise.init[Unit, Any]
          exitGate <- Fiber.Promise.init[Unit, Any]
          order <- AtomicRef.init(Vector.empty[String])
          exitObserved <- Fiber.Promise.init[Unit, Any]
          hooks = new ManagedPoolHooks(
            beforeNaturalExitCommit = _ => natHit.completeUnitDiscard.andThen(natOpen.get)
          )
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec,
            None,
            Some {
              case _: WorkerEvent.UnexpectedExit =>
                order
                  .updateAndGet(_ :+ "unexpected-exit")
                  .andThen(exitObserved.completeUnitDiscard)
              case _ => ()
            },
            hooks
          ) { _ =>
            ManagedSession
              .of[Int, Int](
                initialize = () => (),
                invoke = (_, n) => n,
                close = () => exitGate.completeUnitDiscard,
                kill = () =>
                  order
                    .updateAndGet(_ :+ "kill")
                    .andThen(killGateHit.completeUnitDiscard),
                waitExit = () => exitGate.get
              )
              .withProbe(() => Abort.fail(new RuntimeException("hb-dead")))
          }
          _ <- pool.call(1)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          // Trigger natural exit first and pause it BEFORE commit; then trigger heartbeat kill
          // and wait until heartbeat kill has committed TearingDown (live == 0) before releasing natural exit!
          _ <- exitGate.completeUnitDiscard
          _ <- natHit.get
          _ <- clock.advance(ms(10))
          _ <- Waits.eventually(pool.metrics)(_.live.value == 0)
          _ <- natOpen.completeUnitDiscard
          _ <- killGateHit.get
          _ <- exitObserved.get
          ord <- order.get
          _ <- pool.shutdown
        yield assert(ord == Vector("kill", "unexpected-exit"))

        // Competing shutdown racing heartbeat kill preserves kill + UnexpectedExit!
        val competingShutdown = for
          killGateHit <- Fiber.Promise.init[Unit, Any]
          exitGate <- Fiber.Promise.init[Unit, Any]
          order <- AtomicRef.init(Vector.empty[String])
          exitObserved <- Fiber.Promise.init[Unit, Any]
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec,
            None,
            Some {
              case _: WorkerEvent.UnexpectedExit =>
                order
                  .updateAndGet(_ :+ "unexpected-exit")
                  .andThen(exitObserved.completeUnitDiscard)
              case _ => ()
            },
            ManagedPoolHooks.none
          ) { _ =>
            ManagedSession
              .of[Int, Int](
                initialize = () => (),
                invoke = (_, n) => n,
                close = () => exitGate.completeUnitDiscard,
                kill = () =>
                  order
                    .updateAndGet(_ :+ "kill")
                    .andThen(killGateHit.completeUnitDiscard),
                waitExit = () => exitGate.get
              )
              .withProbe(() => Abort.fail(new RuntimeException("hb-dead")))
          }
          _ <- pool.call(1)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          _ <- clock.advance(ms(10))
          _ <- killGateHit.get
          // Start shutdown while heartbeat forced-kill is still awaiting exitGate!
          stopFiber <- Fiber.init(pool.shutdown)
          earlyStop <- stopFiber.poll
          _ <- exitGate.completeUnitDiscard
          _ <- exitObserved.get
          _ <- stopFiber.get
          ord <- order.get
        yield
          assert(earlyStop.isEmpty)
          assert(ord == Vector("kill", "unexpected-exit"))

        competingNaturalExit.andThen(competingShutdown)
      }
    }

  // --- J216-C4: Natural exit closes PartialGate immediately while preserving buffered final reply ---

  "J216-C4 natural exit closes PartialGate before buffered final reply with zero timeout advance" in check {
    val seen = scala.collection.mutable.ArrayBuffer.empty[String]
    for
      exitGate <- Fiber.Promise.init[Unit, Any]
      releaseReply <- Fiber.Promise.init[Unit, Any]
      capturedEmit <- Fiber.Promise.init[String => Unit, Any]
      pool <- Actors.progressivePool[Int, String, String](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 1),
        spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
      ) { _ =>
        ProgressiveSession.of[Int, String, String](
          initialize = () => (),
          invoke = (_, _, emit) =>
            Sync
              .defer(emit("live-before-exit"))
              .andThen(capturedEmit.completeDiscard(Result.succeed(emit)))
              .andThen(exitGate.completeUnitDiscard)
              .andThen(releaseReply.get)
              .andThen("buffered-final"),
          close = () => exitGate.completeUnitDiscard,
          kill = () => exitGate.completeUnitDiscard,
          waitExit = () => exitGate.get
        )
      }
      callFiber <- Fiber.init(
        pool.call(1, onPartial = p => seen.synchronized { val _ = seen += p })
      )
      emit <- capturedEmit.get
      // Wait until natural exit is authoritative (live == 0) while buffered reply is STILL gated!
      _ <- Waits.eventually(pool.metrics)(_.live.value == 0)
      // Emit after natural exit and BEFORE releasing buffered reply: MUST be dropped!
      _ <- Sync.defer(emit("late-after-natural-exit"))
      _ <- releaseReply.completeUnitDiscard
      reply <- callFiber.get
      _ <- pool.shutdown
    yield
      assert(reply == "buffered-final")
      assert(seen.toVector == Vector("live-before-exit"))
    end for
  }

  // --- J216-C5 & J216-C6: Simultaneous detached reply at deadline & orphan expiry after natural exit ---

  "J216-C5 simultaneous detached reply at exact detachedDeadline forces retirement and starts fresh replacement" in ActorTestClock
    .run { clock =>
      check {
        for
          started <- AtomicInt.init(0)
          released <- AtomicInt.init(0)
          invEntered <- Fiber.Promise.init[Unit, Any]
          pool <- Actors.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          ) { _ =>
            started.incrementAndGet.map { gen =>
              ManagedSession.inMemory[Int, Int](
                invoke = (_, n) =>
                  if gen == 1 then
                    invEntered.completeUnitDiscard
                      .andThen(Async.sleep(10.millis))
                      .andThen(gen * 10 + n)
                  else gen * 10 + n,
                release = () => released.incrementAndGet.unit
              )
            }
          }
          dl <- Clock.deadline(10.millis)
          detached <- Fiber.init(pool.call(1, deadline = Some(dl)))
          _ <- invEntered.get
          _ <- clock.awaitSleeper
          // Detach caller BEFORE deadline; wait for WatchDetached alarm registration before advancing!
          regBeforeDetach <- clock.totalRegistered
          _ <- detached.interruptAwait
          _ <- clock.awaitRegistered(regBeforeDetach.increment)
          _ <- clock.advance(ms(10))
          _ <- Waits.eventually(released.get)(_ == 1)
          nextReply <- pool.call(2)
          totalStarts <- started.get
          _ <- pool.shutdown
        yield
          assert(totalStarts == 2)
          assert(nextReply == 22)
      }
    }

  "J216-C6 orphan expiry after natural exit on 1-slot Temporary pool dispatches queued deadline-free successor automatically" in ActorTestClock
    .run { clock =>
      check {
        for
          starts <- AtomicInt.init(0)
          exitGate <- Fiber.Promise.init[Unit, Any]
          invEntered <- Fiber.Promise.init[Unit, Any]
          pool <- Actors.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          ) { _ =>
            starts.incrementAndGet.map { gen =>
              if gen == 1 then
                ManagedSession.of[Int, Int](
                  initialize = () => (),
                  invoke = (_, _) =>
                    invEntered.completeUnitDiscard
                      .andThen(exitGate.completeUnitDiscard)
                      .andThen(Async.never),
                  close = () => exitGate.completeUnitDiscard,
                  kill = () => exitGate.completeUnitDiscard,
                  waitExit = () => exitGate.get
                )
              else ManagedSession.inMemory[Int, Int]((_, n) => gen * 100 + n)
            }
          }
          dl <- Clock.deadline(15.millis)
          first <- Fiber.init(Abort.run[ManagedPoolError](pool.call(1, deadline = Some(dl))))
          _ <- invEntered.get
          // Wait for session 1 to enter ExitedWhileBusy (live == 0)
          _ <- Waits.eventually(pool.metrics)(_.live.value == 0)
          // Queue a deadline-free successor behind it
          successor <- Fiber.init(pool.call(2))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          // Expire first caller: ExitedWhileBusy releases on invocation interruption and MUST reconcile successor automatically!
          _ <- clock.advance(ms(15))
          firstOut <- first.get
          succReply <- successor.get
          _ <- pool.shutdown
        yield
          assert(firstOut.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Execution)))
          assert(succReply == 202)
      }
    }

  // --- J216-C7 & J216-C8: Single-owner ScheduledAlarm lifecycle & interrupted shutdown completion ---

  "J216-C7 J216-C8 ScheduledAlarm single-owner cancel before/during/after fire leaves zero pending alarms and interrupted shutdown still completes teardown" in ActorTestClock
    .run { clock =>
      check {
        for
          ac <- ActorClock.current
          fired <- AtomicInt.init(0)
          // 1. Cancel before fire -> zero pending, clock advances cleanly
          a1 <- ac.schedule(10.millis)(fired.incrementAndGet.unit)
          _ <- Sync.Unsafe.defer(a1.cancel())
          p1 <- clock.pending
          _ <- clock.advance(ms(10))
          f1 <- fired.get
          // 2. Normal fire + post-fire cancel -> fires once, idempotent cancel, zero pending
          a2 <- ac.schedule(10.millis)(fired.incrementAndGet.unit)
          _ <- clock.advance(ms(10))
          _ <- Waits.eventually(fired.get)(_ == 1)
          _ <- Sync.Unsafe.defer(a2.cancel())
          p2 <- clock.pending
          // 3. Interrupted pool.shutdown commits teardown effects atomically so a second shutdown completes cleanly!
          releaseExit <- Fiber.Promise.init[Unit, Any]
          closeCalled <- Fiber.Promise.init[Unit, Any]
          pool <- Actors.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1)
          ) { _ =>
            ManagedSession.of[Int, Int](
              initialize = () => (),
              invoke = (_, n) => n,
              close = () => closeCalled.completeUnitDiscard,
              kill = () => releaseExit.completeUnitDiscard,
              waitExit = () => releaseExit.get
            )
          }
          _ <- pool.call(1)
          stop1 <- Fiber.init(pool.shutdown)
          _ <- closeCalled.get
          _ <- stop1.interruptAwait
          stop2 <- Fiber.init(pool.shutdown)
          _ <- releaseExit.completeUnitDiscard
          _ <- stop2.get
          mEnd <- pool.metrics
        yield
          assert(p1 == ActorCount.zero && f1 == 0 && p2 == ActorCount.zero)
          assert(mEnd.live == ActorCount.zero)
      }
    }

  // --- J216-C9: Worker-originated Interrupted panic & 2-slot FirstAvailable Transient panic attribution ---

  "J216-C9 worker-originated Interrupted panic in driver/initialize and 2-slot FirstAvailable Transient startup panic never publish or replay" in ActorTestClock
    .run { _ =>
      check {
        val retryChecks = new java.util.concurrent.atomic.AtomicInteger(0)
        val retryAll = WorkerRetryPolicy.Idempotent(
          must(RetryBudget.of(retries(2), Vector(ms(10)))),
          _ =>
            val _ = retryChecks.incrementAndGet()
            true
        )
        val userInterrupted = Interrupted(summon[Frame])
        val defect = new IllegalStateException("slot-0-defect")

        // 1. User-raised Interrupted in initialize MUST fail startup with panic (not publish live session!)
        val initInterruptedCase = for
          attempts <- AtomicInt.init(0)
          pool <- Actors.managedPool[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          ) { _ =>
            ManagedSession.inMemory[Int, Int](
              initialize = () => attempts.incrementAndGet.andThen(Abort.panic(userInterrupted)),
              invoke = (_, n) => n
            )
          }
          out <- Abort.run[ManagedPoolError](pool.callWithRetry(1, retryAll))
          count <- attempts.get
          _ <- pool.shutdown
        yield
          assert(out.panic.contains(userInterrupted))
          assert(count == 1)

        // 2. 2-slot FirstAvailable Transient pool: slot 0 driver panic attributes directly to original caller without succeeding on slot 1!
        val twoSlotTransientCase = for
          starts <- AtomicInt.init(0)
          pool <- Actors.managedPool[Int, Int](
            PoolSizing.Fixed(size(2)),
            DispatchPolicy.FirstAvailable,
            limits(4, 1),
            spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Transient)
          ) { slotId =>
            starts.incrementAndGet.map { _ =>
              if slotId.value == 0 then Abort.panic(defect)
              else ManagedSession.inMemory[Int, Int]((_, n) => n * 10)
            }
          }
          out <- Abort.run[ManagedPoolError](pool.callWithRetry(5, retryAll))
          checks <- Sync.defer(retryChecks.get())
          _ <- pool.shutdown
        yield
          assert(out.panic.contains(defect), s"expected original defect panic, got $out")
          assert(checks == 0)

        initInterruptedCase.andThen(twoSlotTransientCase)
      }
    }

  // --- J216-C11: Coherent backoff target comparison after partial clock advance ---

  "J216-C11 advancing 6ms between target construction and deadline check inside a 15ms window still allows 10ms retry" in ActorTestClock
    .run { clock =>
      check {
        val retryPolicy = WorkerRetryPolicy.Idempotent(
          must(RetryBudget.of(retries(1), Vector(ms(10)))),
          _ => true
        )
        for
          attempts <- AtomicInt.init(0)
          compareDone <- Fiber.Promise.init[Unit, Any]
          hooks = new ManagedPoolHooks(
            beforeRetryCompare = () => clock.advance(ms(6)).andThen(compareDone.completeUnitDiscard)
          )
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary),
            None,
            None,
            hooks
          ) { _ =>
            ManagedSession.inMemory[Int, Int]((_, n) =>
              attempts.incrementAndGet.map { a =>
                if a == 1 then Abort.fail(new RuntimeException("transient")) else n * 10
              }
            )
          }
          // 15ms absolute deadline, 10ms backoff target -> even after 6ms advance before comparison,
          // target (10ms) is STILL 5ms before deadline (15ms), so retry succeeds at t=10ms!
          dl <- Clock.deadline(15.millis)
          f <- Fiber.init(
            Abort.run[ManagedPoolError](pool.callWithRetry(3, retryPolicy, deadline = Some(dl)))
          )
          _ <- compareDone.get
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(4))
          out <- f.get
          count <- attempts.get
          _ <- pool.shutdown
        yield assert(out == Result.succeed(30) && count == 2)
        end for
      }
    }

  // --- PR #107 review: deadline comparison on a clock that never stands still ---

  "J216-C11 compares a retry target with the request deadline on the live clock" in
    Sync.Unsafe.defer {
      val live = Clock.live.unsafe
      val clock = new ActorClock(Clock.live, None)
      def after(delay: Duration): Clock.Deadline = live.deadline(delay).safe
      val request = after(1.hour)
      assert(!clock.backoffExceedsDeadline(after(30.minutes), Some(request)))
      assert(clock.backoffExceedsDeadline(after(2.hours), Some(request)))
      assert(clock.backoffExceedsDeadline(after(30.minutes), Some(after(Duration.Zero))))
      assert(!clock.backoffExceedsDeadline(after(30.minutes), None))
      assert(!clock.backoffExceedsDeadline(after(30.minutes), Some(after(Duration.Infinity))))
    }

  // --- PR #107 review: natural exit while the cleanup of a probe is open ---

  "J216-C2 natural exit during a probe keeps the slot owned until the probe cleanup ends" in ActorTestClock
    .run { clock =>
      check {
        val spec = WorkerSpec.default
          .withRestartPolicy(RestartPolicy.Temporary)
          .withHeartbeat(HeartbeatSpec.of(ms(20), missed(2)))

        // A bounded live wait: it can only miss a fault, and it can never fail correct code.
        def endsSoon[A](fiber: Fiber[A, Any]): Boolean < Async =
          Clock.let(Clock.live)(Async.sleep(50.millis)).andThen(fiber.done)

        def heldProbe(
            entered: Fiber.Promise[Unit, Any],
            cleanupEntered: Fiber.Promise[Unit, Any],
            cleanupRelease: Fiber.Promise[Unit, Any]
        ): () => Unit < (Async & Abort[Throwable]) = () =>
          Scope.run(
            Scope
              .acquireRelease(Sync.defer(()))(_ =>
                Async.uninterruptible(
                  cleanupEntered.completeUnitDiscard.andThen(cleanupRelease.get)
                )
              )
              .andThen(entered.completeUnitDiscard.andThen(Async.never))
          )

        // Stop the first session while its probe runs, then hold the cleanup of that probe open.
        def exitDuringProbe(
            launches: AtomicInt,
            cleanupRelease: Fiber.Promise[Unit, Any]
        ): ManagedPool[Int, Int] < (Async & Scope & Abort[Any]) =
          for
            probeEntered <- Fiber.Promise.init[Unit, Any]
            cleanupEntered <- Fiber.Promise.init[Unit, Any]
            firstExit <- Fiber.Promise.init[Unit, Any]
            pool <- ManagedWorkers.scoped[Int, Int](
              PoolSizing.Fixed(size(1)),
              DispatchPolicy.FirstAvailable,
              limits(2, 1),
              spec,
              None,
              None,
              ManagedPoolHooks.none
            ) { _ =>
              for
                launch <- launches.incrementAndGet
                later <- Fiber.Promise.init[Unit, Any]
                exit = if launch == 1 then firstExit else later
              yield ManagedSession
                .of[Int, Int](
                  initialize = () => (),
                  invoke = (_, n) => n,
                  close = () => exit.completeUnitDiscard,
                  kill = () => exit.completeUnitDiscard,
                  waitExit = () => exit.get
                )
                .withProbe(heldProbe(probeEntered, cleanupEntered, cleanupRelease))
            }
            _ <- pool.call(1)
            _ <- clock.awaitPending(must(MessageCount.of(2)))
            _ <- clock.advance(ms(20))
            _ <- probeEntered.get
            _ <- firstExit.completeUnitDiscard
            _ <- cleanupEntered.get
          yield pool

        val shutdownWaits =
          for
            launches <- AtomicInt.init(0)
            release <- Fiber.Promise.init[Unit, Any]
            pool <- exitDuringProbe(launches, release)
            stop <- Fiber.init(pool.shutdown)
            stoppedEarly <- endsSoon(stop)
            _ <- release.completeUnitDiscard
            _ <- stop.get
          yield assert(!stoppedEarly)

        val replacementWaits =
          for
            launches <- AtomicInt.init(0)
            release <- Fiber.Promise.init[Unit, Any]
            pool <- exitDuringProbe(launches, release)
            next <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2)))
            answeredEarly <- endsSoon(next)
            launchedEarly <- launches.get
            _ <- release.completeUnitDiscard
            reply <- next.get
            launched <- launches.get
            _ <- pool.shutdown
          yield
            assert(!answeredEarly && launchedEarly == 1)
            assert(reply == Result.succeed(2) && launched == 2)

        // A call cancels the probe, then the session exits before that call can start.
        val shutdownWaitsForUnstartedCall =
          for
            probeEntered <- Fiber.Promise.init[Unit, Any]
            cleanupEntered <- Fiber.Promise.init[Unit, Any]
            release <- Fiber.Promise.init[Unit, Any]
            exit <- Fiber.Promise.init[Unit, Any]
            exitSeen <- Fiber.Promise.init[Unit, Any]
            pool <- ManagedWorkers.scoped[Int, Int](
              PoolSizing.Fixed(size(1)),
              DispatchPolicy.FirstAvailable,
              limits(2, 1),
              spec,
              None,
              None,
              new ManagedPoolHooks(beforeNaturalExitCommit = _ => exitSeen.completeUnitDiscard)
            ) { _ =>
              ManagedSession
                .of[Int, Int](
                  initialize = () => (),
                  invoke = (_, n) => n,
                  close = () => exit.completeUnitDiscard,
                  kill = () => exit.completeUnitDiscard,
                  waitExit = () => exit.get
                )
                .withProbe(heldProbe(probeEntered, cleanupEntered, release))
            }
            _ <- pool.call(1)
            _ <- clock.awaitPending(must(MessageCount.of(2)))
            _ <- clock.advance(ms(20))
            _ <- probeEntered.get
            waiting <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2)))
            _ <- cleanupEntered.get
            _ <- exit.completeUnitDiscard
            _ <- exitSeen.get
            _ <- endsSoon(waiting)
            stop <- Fiber.init(pool.shutdown)
            stoppedEarly <- endsSoon(stop)
            _ <- release.completeUnitDiscard
            _ <- stop.get
            reply <- waiting.get
          yield
            assert(!stoppedEarly)
            assert(reply == Result.fail(ManagedPoolError.Stopping))

        shutdownWaits.andThen(replacementWaits).andThen(shutdownWaitsForUnstartedCall)
      }
    }

  // --- J216-C14: Promoted recipient self-cancellation, multi-waiter FIFO retry, and beforeProbeInvoke race ---

  "J216-C14 cancelling a promoted recipient on queued/reserved work, multi-waiter FIFO retry order, and beforeProbeInvoke revocation" in ActorTestClock
    .run { clock =>
      check {
        // 1. Multi-waiter FIFO retry re-admission: retry caller queues BEHIND an already-blocked producer!
        val fifoRetryCase = for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          order <- AtomicRef.init(Vector.empty[String])
          failOnce <- AtomicInt.init(0)
          released <- AtomicInt.init(0)
          retryPolicy = WorkerRetryPolicy.Idempotent(
            must(RetryBudget.of(retries(1), Vector(ms(10)))),
            _ => true
          )
          pool <- Actors.managedPool[String, String](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(1, 3),
            spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          ) { _ =>
            ManagedSession.inMemory[String, String](
              invoke = (_, req) =>
                req match
                  case "retry-call" =>
                    failOnce.incrementAndGet.map { n =>
                      if n == 1 then Abort.fail(new RuntimeException("transient"))
                      else order.updateAndGet(_ :+ "retry-call").andThen("retry-ok")
                    }
                  case "hold" =>
                    holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("held")
                  case other =>
                    order.updateAndGet(_ :+ other).andThen(s"ok:$other")
              ,
              release = () => released.incrementAndGet.unit
            )
          }
          retrying <- Fiber.init(
            pool.callWithRetry("retry-call", retryPolicy, admission = AdmissionPolicy.Suspend)
          )
          _ <- Waits.eventually(released.get)(_ == 1)
          _ <- clock.awaitPending()
          // Fill slot + 1 pending + 1 existing blocked producer ("first-waiter") BEFORE retry wakes at 10ms!
          holder <- Fiber.init(pool.call("hold"))
          _ <- holdStarted.get
          filler <- Fiber.init(pool.call("fill"))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          firstWaiter <- Fiber.init(
            pool.call("first-waiter", admission = AdmissionPolicy.Suspend)
          )
          _ <- Waits.eventually(pool.metrics)(_.waiting.value == 1)
          // Advance 10ms: retrying wakes and enters waiter queue BEHIND "first-waiter" (waiting == 2)!
          _ <- clock.advance(ms(10))
          _ <- Waits.eventually(pool.metrics)(_.waiting.value == 2)
          _ <- holdRelease.completeUnitDiscard
          _ <- holder.get
          _ <- filler.get
          _ <- firstWaiter.get
          _ <- retrying.get
          seenOrder <- order.get
          _ <- pool.shutdown
        yield assert(seenOrder == Vector("fill", "first-waiter", "retry-call"))

        // 2. Cancelling the promoted recipient ITSELF after attachment to coalesced Reserved work leaves original intact!
        val cancelPromotedCase = for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          reserveHit <- Fiber.Promise.init[Unit, Any]
          reserveOpen <- Fiber.Promise.init[Unit, Any]
          gateState <- AtomicRef.init[GateState](GateState.Disarmed)
          hooks = new ManagedPoolHooks(
            beforeReserveAccept = _ =>
              gateState.get.map {
                case GateState.Armed =>
                  gateState
                    .set(GateState.Triggered)
                    .andThen(reserveHit.completeUnitDiscard)
                    .andThen(reserveOpen.get)
                case _ => ()
              }
          )
          pool <- ManagedWorkers.scoped[String, String](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 2),
            WorkerSpec.default,
            None,
            None,
            hooks,
            coalesce = Some((a, b) => a == b)
          )(_ =>
            ManagedSession.inMemory[String, String]((_, req) =>
              if req == "hold" then
                holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("held")
              else s"ok:$req"
            )
          )
          active <- Fiber.init(pool.call("hold"))
          _ <- holdStarted.get
          c1 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("shared")))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          c2 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("shared")))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
          promoted <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call("shared", admission = AdmissionPolicy.Suspend))
          )
          _ <- Waits.eventually(pool.metrics)(_.waiting.value == 1)
          _ <- gateState.set(GateState.Armed)
          _ <- holdRelease.completeUnitDiscard
          _ <- active.get
          _ <- reserveHit.get
          _ <- c1.interruptAwait
          // Wait for `promoted` to attach to the Reserved coalesced entry, then cancel `promoted` ITSELF!
          _ <- Waits.eventually(pool.metrics)(m => m.waiting.value == 0 && m.pending.value == 2)
          _ <- promoted.interruptAwait
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          _ <- reserveOpen.completeUnitDiscard
          r2 <- c2.get
          _ <- pool.shutdown
        yield assert(r2 == Result.succeed("ok:shared"))

        // 3. Gated beforeProbeInvoke revoked by incoming CallArrived skips probeFn completely!
        val beforeProbeInvokeCase = for
          hookHit <- Fiber.Promise.init[Unit, Any]
          hookOpen <- Fiber.Promise.init[Unit, Any]
          probeRan <- AtomicInt.init(0)
          accepted <- AtomicInt.init(0)
          hooks = new ManagedPoolHooks(
            beforeStartGate = _ => accepted.incrementAndGet.unit,
            beforeProbeInvoke = _ => hookHit.completeUnitDiscard.andThen(hookOpen.get)
          )
          pool <- ManagedWorkers.scoped[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(2, 1),
            WorkerSpec.default.withHeartbeat(HeartbeatSpec.of(ms(20), missed(1))),
            None,
            None,
            hooks
          )(_ =>
            ManagedSession
              .inMemory[Int, Int]((_, n) => n * 2)
              .map(_.withProbe(() => probeRan.incrementAndGet.unit))
          )
          _ <- pool.call(1)
          _ <- clock.awaitPending(must(MessageCount.of(2)))
          _ <- clock.advance(ms(20))
          _ <- hookHit.get
          // A live call arrives while the probe is paused before `probeFn`. The pool cancels the probe
          // when it accepts the reservation, not when it makes it, so wait for the second accepted
          // call before the hook opens. `probeFn` must not run.
          callFiber <- Fiber.init(pool.call(5))
          _ <- Waits.eventually(accepted.get)(_ == 2)
          _ <- hookOpen.completeUnitDiscard
          r5 <- callFiber.get
          ran <- probeRan.get
          _ <- pool.shutdown
        yield assert(r5 == 10 && ran == 0)

        fifoRetryCase.andThen(cancelPromotedCase).andThen(beforeProbeInvokeCase)
      }
    }
end ManagedPoolCoalescingAndHeartbeatBoundaryTest
