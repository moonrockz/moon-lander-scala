package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.actors.AdmissionPolicy.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.{Waits, must}
import scala.compiletime.testing.typeChecks

/** Black-box cross-target TCK for optional coalescing of waiting reads (`R620`), opt-in idempotent
  * retries (`R622`), source compatibility (`J216-A2`), and checked retry boundaries (`J216-A15`,
  * `J216-A16`).
  */
abstract class CoalescingAndRetryContract extends Test[Async]:
  def platform: ManagedWorkerPlatform

  private def check(body: Unit < (Async & Scope & Abort[Any]))(using AssertScope): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def limits(pending: Int, waiters: Int): QueueLimits =
    must(QueueLimits.of(pending, waiters))
  private def retries(n: Int): RetryCount = must(RetryCount.of(n))
  private def restartCount(n: Int): RestartCount = must(RestartCount.of(n))

  final private case class AuthRead(
      key: String,
      principal: String,
      freshness: Int,
      payload: String
  ) derives CanEqual

  private val authReadDispatch: DispatchPolicy[AuthRead] =
    DispatchPolicy.Keyed(r => KeyHash.fnv1a64(r.key), (a, b) => a.key == b.key)

  private val authReadInterchangeable: (AuthRead, AuthRead) => Boolean =
    (a, b) => a == b

  final private class TransientNetworkError(msg: String) extends RuntimeException(msg)

  // --- J216-A2 & J216-C12: Source compatibility of existing external trait & constructor consumers ---

  "J216-A2 J216-C12 existing external ManagedWorkerPlatform, ManagedPool, WorkerSpec.of, and ManagedSession consumers compile unchanged" in {
    final class LegacyPool[Q, A] extends ManagedPool[Q, A]:
      def call(
          request: Q,
          priority: CallPriority,
          admission: AdmissionPolicy,
          deadline: Option[Clock.Deadline]
      ): A < (Async & Abort[ManagedPoolError]) = Abort.fail(ManagedPoolError.Stopping)
      def metrics: PoolMetrics < Sync = Abort.run[Any](()).map(_ => sys.error("unused"))
      def shutdown: Unit < Async = ()

    final class LegacyPlatform extends ManagedWorkerPlatform:
      def managedPool[Q, A](
          sizing: PoolSizing,
          dispatch: DispatchPolicy[Q],
          limits: QueueLimits,
          spec: WorkerSpec,
          measure: Option[PoolMetrics => Unit],
          observe: Option[WorkerEvent => Unit < Sync]
      )(
          driver: SlotId => ManagedSession[Q, A] < (Async & Abort[Throwable])
      ): ManagedPool[Q, A] < (Scope & Sync) = new LegacyPool[Q, A]

    val p: ManagedWorkerPlatform = new LegacyPlatform
    val ofRef: (
        () => Unit < (Async & Abort[Throwable]),
        (CallId, Int) => Int < (Async & Abort[Throwable]),
        () => Unit < Sync,
        () => Unit < Sync,
        () => Unit < Async
    ) => ManagedSession[Int, Int] = ManagedSession.of[Int, Int]
    val inMemoryRef: (
        (CallId, Int) => Int < (Async & Abort[Throwable]),
        () => Unit < (Async & Abort[Throwable]),
        () => Unit < Sync
    ) => ManagedSession[Int, Int] < Sync = ManagedSession.inMemory[Int, Int]
    val workerSpecOfRef: (
        RestartPolicy,
        RestartBudget,
        TimeLimit,
        TimeLimit,
        TimeLimit
    ) => WorkerSpec = WorkerSpec.of

    val pool: ManagedPool[Int, Int] = new LegacyPool[Int, Int]
    for
      res <- Abort.run[ManagedPoolError](pool.call(1))
      retryRes <- Abort.run[ManagedPoolError](pool.callWithRetry(1, WorkerRetryPolicy.NoRetry))
    yield
      assert(p != null && ofRef != null && inMemoryRef != null && workerSpecOfRef != null)
      assert(res.failure.contains(ManagedPoolError.Stopping))
      assert(retryRes.failure.contains(ManagedPoolError.Stopping))
  }

  // --- R622: RetryBudget validation & compile-negative plain-type boundaries ---

  "R622 J216-A15 RetryCount and RetryBudget validate boundaries, clamp schedule, and block invalid construction" in {
    val d1 = ms(10)
    val d2 = ms(50)
    val budget = must(RetryBudget.of(retries(2), Vector(d1, d2)))
    assert(budget.maxRetries == retries(2))
    assert(budget.backoff == Vector(d1, d2))
    assert(budget.delayFor(RetryCount.first) == d1)
    assert(budget.delayFor(RetryCount.first.next) == d2)
    assert(budget.delayFor(retries(5)) == d2)

    RetryCount.of(0) match
      case Result.Failure(RetryError.NonPositiveMaxRetries(v)) => assert(v == 0)
      case other => fail(s"expected NonPositiveMaxRetries(0), got $other")
    RetryCount.of(-2) match
      case Result.Failure(RetryError.NonPositiveMaxRetries(v)) => assert(v == -2)
      case other => fail(s"expected NonPositiveMaxRetries(-2), got $other")
    assert(RetryBudget.of(retries(1), Vector.empty) == Result.fail(RetryError.EmptyRetryBackoff))

    assert(
      !typeChecks(
        """
        import moonrockz.lander.actors.*
        new RetryError.NonPositiveMaxRetries(1)
        """
      )
    )
    assert(
      !typeChecks(
        """
        import moonrockz.lander.actors.*
        import moonrockz.lander.core.TimeLimit
        val d = TimeLimit.ofMillis(10).getOrElse(???)
        val b = RetryBudget.of(RetryCount.first, Vector(d)).getOrElse(???)
        b.delayFor(-1)
        """
      )
    )
  }

  // --- R620: Optional coalescing of waiting reads ---

  "R620 Independent recipients: equivalent waiting reads share one invocation and pre-dispatch expiry releases permit" in ActorTestClock
    .run { clock =>
      check {
        for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          invocations <- AtomicInt.init(0)
          pool <- platform.managedPoolWithCoalescing[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(3, 1),
            coalesce = (a, b) => a == b
          ) { _ =>
            ManagedSession.inMemory[Int, Int]((_, n) =>
              invocations.incrementAndGet.andThen {
                val gate: Unit < Async =
                  if n == 1 then holdStarted.completeUnitDiscard.andThen(holdRelease.get)
                  else ()
                gate.andThen(n * 10)
              }
            )
          }
          active <- Fiber.init(pool.call(1))
          _ <- holdStarted.get
          dl <- Clock.deadline(10.millis)
          expiring <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2, deadline = Some(dl))))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          survivor <- Fiber.init(pool.call(2))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
          _ <- clock.advance(ms(10))
          expRes <- expiring.get
          snapAfterExpiry <- pool.metrics
          _ <- holdRelease.completeUnitDiscard
          rActive <- active.get
          rSurvivor <- survivor.get
          totalInvokes <- invocations.get
          _ <- pool.shutdown
        yield
          assert(expRes.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)))
          assert(snapAfterExpiry.pending.value == 1)
          assert(rActive == 10 && rSurvivor == 20 && totalInvokes == 2)
      }
    }

  "R620 All callers leave: cancelling the last shared waiting recipient frees all permits and skips invocation" in check {
    for
      holdStarted <- Fiber.Promise.init[Unit, Any]
      holdRelease <- Fiber.Promise.init[Unit, Any]
      invocations <- AtomicInt.init(0)
      pool <- platform.managedPoolWithCoalescing[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(2, 1),
        coalesce = (a, b) => a == b
      ) { _ =>
        ManagedSession.inMemory[Int, Int]((_, n) =>
          invocations.incrementAndGet.andThen {
            val gate: Unit < Async =
              if n == 1 then holdStarted.completeUnitDiscard.andThen(holdRelease.get)
              else ()
            gate.andThen(n * 10)
          }
        )
      }
      active <- Fiber.init(pool.call(1))
      _ <- holdStarted.get
      r1 <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2)))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
      r2 <- Fiber.init(Abort.run[ManagedPoolError](pool.call(2)))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
      // Pending limit (2) is full even though r1 and r2 share one WorkEntry!
      overloaded <- Abort.run[ManagedPoolError](pool.call(2))
      _ <- r1.interruptAwait
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
      _ <- r2.interruptAwait
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 0)
      _ <- holdRelease.completeUnitDiscard
      rActive <- active.get
      // Slot is still warm and serves a fresh call cleanly with zero spurious invocation of `2`.
      r3 <- pool.call(3)
      totalInvokes <- invocations.get
      _ <- pool.shutdown
    yield
      assert(overloaded.failure.contains(ManagedPoolError.Overloaded))
      assert(rActive == 10 && r3 == 30 && totalInvokes == 2)
  }

  "R620 J216-A13 Different context: distinct auth/freshness, priority, colliding key, running call, and default pool never coalesce" in check {
    // 1. Default pool (no coalescing) runs two identical waiting reads separately.
    val defaultSeparate = for
      holdStarted <- Fiber.Promise.init[Unit, Any]
      holdRelease <- Fiber.Promise.init[Unit, Any]
      invocations <- AtomicInt.init(0)
      pool <- platform.managedPool[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(3, 1)
      ) { _ =>
        ManagedSession.inMemory[Int, Int]((_, n) =>
          invocations.incrementAndGet.andThen {
            val gate: Unit < Async =
              if n == 1 then holdStarted.completeUnitDiscard.andThen(holdRelease.get)
              else ()
            gate.andThen(n)
          }
        )
      }
      active <- Fiber.init(pool.call(1))
      _ <- holdStarted.get
      c1 <- Fiber.init(pool.call(2))
      c2 <- Fiber.init(pool.call(2))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
      _ <- holdRelease.completeUnitDiscard
      _ <- active.get
      _ <- c1.get
      _ <- c2.get
      count <- invocations.get
      _ <- pool.shutdown
    yield assert(count == 3)

    // 2. Keyed coalescing pool: distinct auth/freshness, distinct priority, colliding keys, and already-started call stay separate.
    val keyedContext = for
      holdStarted <- Fiber.Promise.init[Unit, Any]
      holdRelease <- Fiber.Promise.init[Unit, Any]
      invocations <- AtomicRef.init(Vector.empty[AuthRead])
      // Deliberately constant hash so distinct keys collide on KeyHash and must be disambiguated by sameKey!
      collidingDispatch = DispatchPolicy.Keyed[AuthRead](
        _ => KeyHash.of(42L),
        (a, b) => a.key == b.key
      )
      pool <- platform.managedPoolWithCoalescing[AuthRead, String](
        PoolSizing.Fixed(size(1)),
        collidingDispatch,
        limits(8, 1),
        coalesce = authReadInterchangeable
      ) { _ =>
        ManagedSession.inMemory[AuthRead, String]((_, req) =>
          invocations.updateAndGet(_ :+ req).andThen {
            val gate: Unit < Async =
              if req.payload == "hold" then holdStarted.completeUnitDiscard.andThen(holdRelease.get)
              else ()
            gate.andThen(s"${req.key}:${req.principal}:${req.freshness}:${req.payload}")
          }
        )
      }
      runningReq = AuthRead("k1", "alice", 1, "hold")
      active <- Fiber.init(pool.call(runningReq, priority = CallPriority.Batch))
      _ <- holdStarted.get
      // Same request as already-started call -> MUST NOT join running call!
      afterStart <- Fiber.init(pool.call(runningReq, priority = CallPriority.Batch))
      // Distinct principal -> MUST NOT coalesce
      bobReq = AuthRead("k1", "bob", 1, "read")
      aliceReq = AuthRead("k1", "alice", 1, "read")
      aliceStale = AuthRead("k1", "alice", 2, "read")
      otherKey = AuthRead("k2", "alice", 1, "read")
      cAlice1 <- Fiber.init(pool.call(aliceReq, priority = CallPriority.Batch))
      cAlice2 <- Fiber.init(pool.call(aliceReq, priority = CallPriority.Batch))
      cAliceInteractive <- Fiber.init(pool.call(aliceReq, priority = CallPriority.Interactive))
      cBob <- Fiber.init(pool.call(bobReq, priority = CallPriority.Batch))
      cFresh <- Fiber.init(pool.call(aliceStale, priority = CallPriority.Batch))
      cCollide <- Fiber.init(pool.call(otherKey, priority = CallPriority.Batch))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 7)
      _ <- holdRelease.completeUnitDiscard
      rAct <- active.get
      rAfter <- afterStart.get
      rA1 <- cAlice1.get
      rA2 <- cAlice2.get
      rAInt <- cAliceInteractive.get
      rBob <- cBob.get
      rFresh <- cFresh.get
      rCol <- cCollide.get
      seen <- invocations.get
      _ <- pool.shutdown
    yield
      assert(rAct == "k1:alice:1:hold" && rAfter == "k1:alice:1:hold")
      assert(rA1 == "k1:alice:1:read" && rA2 == "k1:alice:1:read" && rAInt == "k1:alice:1:read")
      assert(rBob == "k1:bob:1:read" && rFresh == "k1:alice:2:read" && rCol == "k2:alice:1:read")
      // 1 active + 1 afterStart + 1 coalesced (cAlice1+cAlice2) + 1 interactive + 1 bob + 1 fresh + 1 collide = 7 invocations (8 callers)!
      assert(seen.size == 7)

    // 3. Opt-in FirstAvailable enforces distinct auth/freshness contexts (`J216-A13`, `J216-C14`).
    val firstAvailableContext = for
      holdStarted <- Fiber.Promise.init[Unit, Any]
      holdRelease <- Fiber.Promise.init[Unit, Any]
      invocations <- AtomicRef.init(Vector.empty[AuthRead])
      pool <- platform.managedPoolWithCoalescing[AuthRead, String](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(6, 1),
        coalesce = authReadInterchangeable
      ) { _ =>
        ManagedSession.inMemory[AuthRead, String]((_, req) =>
          invocations.updateAndGet(_ :+ req).andThen {
            val gate: Unit < Async =
              if req.payload == "hold" then holdStarted.completeUnitDiscard.andThen(holdRelease.get)
              else ()
            gate.andThen(s"${req.principal}:${req.freshness}:${req.payload}")
          }
        )
      }
      active <- Fiber.init(pool.call(AuthRead("k1", "sys", 0, "hold")))
      _ <- holdStarted.get
      a1 <- Fiber.init(pool.call(AuthRead("k1", "alice", 1, "read")))
      a2 <- Fiber.init(pool.call(AuthRead("k1", "alice", 1, "read")))
      bob <- Fiber.init(pool.call(AuthRead("k1", "bob", 1, "read")))
      fresh <- Fiber.init(pool.call(AuthRead("k1", "alice", 2, "read")))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 4)
      _ <- holdRelease.completeUnitDiscard
      _ <- active.get
      ra1 <- a1.get
      ra2 <- a2.get
      rb <- bob.get
      rf <- fresh.get
      seen <- invocations.get
      _ <- pool.shutdown
    yield
      assert(ra1 == "alice:1:read" && ra2 == "alice:1:read")
      assert(rb == "bob:1:read" && rf == "alice:2:read")
      assert(seen.size == 4)

    // 4. Colliding KeyHash where consumer predicate returns true still stays separate via `sameKey` (`J216-C14`).
    val collidingSameKeyGuard = for
      holdStarted <- Fiber.Promise.init[Unit, Any]
      holdRelease <- Fiber.Promise.init[Unit, Any]
      invocations <- AtomicRef.init(Vector.empty[String])
      colliding = DispatchPolicy.Keyed[AuthRead](
        _ => KeyHash.of(99L),
        (a, b) => a.key == b.key
      )
      pool <- platform.managedPoolWithCoalescing[AuthRead, String](
        PoolSizing.Fixed(size(1)),
        colliding,
        limits(4, 1),
        // Permissive consumer predicate ignores key — DispatchPolicy.Keyed.sameKey MUST still prevent cross-key coalescing!
        coalesce = (a, b) => a.payload == b.payload
      ) { _ =>
        ManagedSession.inMemory[AuthRead, String]((_, req) =>
          invocations.updateAndGet(_ :+ req.key).andThen {
            val gate: Unit < Async =
              if req.payload == "hold" then holdStarted.completeUnitDiscard.andThen(holdRelease.get)
              else ()
            gate.andThen(s"${req.key}:${req.payload}")
          }
        )
      }
      active <- Fiber.init(pool.call(AuthRead("k0", "sys", 0, "hold")))
      _ <- holdStarted.get
      c1 <- Fiber.init(pool.call(AuthRead("k1", "alice", 1, "read")))
      // Admit the first read before the second starts, so that the order of the calls is fixed.
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
      c2 <- Fiber.init(pool.call(AuthRead("k2", "alice", 1, "read")))
      _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
      _ <- holdRelease.completeUnitDiscard
      _ <- active.get
      r1 <- c1.get
      r2 <- c2.get
      seen <- invocations.get
      _ <- pool.shutdown
    yield
      assert(r1 == "k1:read" && r2 == "k2:read")
      assert(seen == Vector("k0", "k1", "k2"))

    defaultSeparate
      .andThen(keyedContext)
      .andThen(firstAvailableContext)
      .andThen(collidingSameKeyGuard)
  }

  "R620 J216-A5 J216-A16 Shared execution deadline: surviving recipient keeps session healthy while orphan expiry kills session" in ActorTestClock
    .run { clock =>
      check {
        // Case A: shorter recipient expires during execution while patient recipient survives -> session NOT killed!
        val survivorCase = for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          secondStarted <- Fiber.Promise.init[Unit, Any]
          secondRelease <- Fiber.Promise.init[Unit, Any]
          killed <- AtomicInt.init(0)
          invocations <- AtomicInt.init(0)
          pool <- platform.managedPoolWithCoalescing[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(3, 1),
            coalesce = (a, b) => a == b
          ) { _ =>
            Fiber.Promise.init[Unit, Any].map { exitGate =>
              ManagedSession.of[Int, Int](
                initialize = () => (),
                invoke = (_, n) =>
                  invocations.incrementAndGet.andThen {
                    val wait: Unit < Async =
                      if n == 1 then holdStarted.completeUnitDiscard.andThen(holdRelease.get)
                      else secondStarted.completeUnitDiscard.andThen(secondRelease.get)
                    wait.andThen(n * 10)
                  },
                close = () => exitGate.completeUnitDiscard,
                kill = () => killed.incrementAndGet.andThen(exitGate.completeUnitDiscard),
                waitExit = () => exitGate.get
              )
            }
          }
          active <- Fiber.init(pool.call(1))
          _ <- holdStarted.get
          patient <- Fiber.init(pool.call(2))
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 1)
          shortDl <- Clock.deadline(20.millis)
          expiring <- Fiber.init(
            Abort.run[ManagedPoolError](pool.call(2, deadline = Some(shortDl)))
          )
          _ <- Waits.eventually(pool.metrics)(_.pending.value == 2)
          _ <- holdRelease.completeUnitDiscard
          _ <- secondStarted.get
          _ <- clock.advance(ms(20))
          expOut <- expiring.get
          killedMid <- killed.get
          _ <- secondRelease.completeUnitDiscard
          rAct <- active.get
          rPat <- patient.get
          killedEnd <- killed.get
          total <- invocations.get
          _ <- pool.shutdown
        yield
          assert(expOut.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Execution)))
          assert(killedMid == 0 && killedEnd == 0 && rAct == 10 && rPat == 20 && total == 2)

        // Case B: long-lived recipient cancels during execution, then shorter recipient expires -> orphaned session IS killed!
        val orphanCase = for
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          secondStarted <- Fiber.Promise.init[Unit, Any]
          killed <- AtomicInt.init(0)
          killedGate <- Fiber.Promise.init[Unit, Any]
          pool <- platform.managedPoolWithCoalescing[Int, Int](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(3, 1),
            coalesce = (a, b) => a == b
          ) { _ =>
            Fiber.Promise.init[Unit, Any].map { exitGate =>
              ManagedSession.of[Int, Int](
                initialize = () => (),
                invoke = (_, n) =>
                  if n == 1 then
                    holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen(10)
                  else secondStarted.completeUnitDiscard.andThen(Async.never),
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
          _ <- secondStarted.get
          _ <- patient.interruptAwait
          _ <- clock.advance(ms(20))
          shortOut <- short.get
          _ <- killedGate.get
          k <- killed.get
          _ <- active.get
          _ <- pool.shutdown
        yield
          assert(shortOut.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Execution)))
          assert(k == 1)

        survivorCase.andThen(orphanCase)
      }
    }

  // --- R622: Opt-in idempotent retry policy ---

  "R622 Default NoRetry never replays; Idempotent retries transient failures, exhausts exact maxRetries+1, and stops on non-retryable" in ActorTestClock
    .run { clock =>
      check {
        val transientErr = new TransientNetworkError("transient network")
        // Distinct exception class with IDENTICAL message text MUST NOT be classified as retryable (`J216-C17`).
        val sameMsgFatalErr = new IllegalArgumentException("transient network")
        val retryBudget = must(RetryBudget.of(retries(2), Vector(ms(10), ms(25))))
        val retryable: ManagedPoolError => Boolean = {
          case ManagedPoolError.Failed(_: TransientNetworkError) => true
          case _ => false
        }
        val policy = WorkerRetryPolicy.Idempotent(retryBudget, retryable)

        for
          attempts <- AtomicInt.init(0)
          released <- AtomicInt.init(0)
          spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          pool <- platform.managedPool[String, String](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(4, 1),
            spec = spec
          ) { _ =>
            ManagedSession.inMemory[String, String](
              invoke = (_, req) =>
                attempts.incrementAndGet.map { n =>
                  req match
                    case "default-fail" => Abort.fail(transientErr)
                    case "recover-on-2" =>
                      if n == 1 then Abort.fail(transientErr) else s"ok-$n"
                    case "always-transient" => Abort.fail(transientErr)
                    case "non-retryable" => Abort.fail(sameMsgFatalErr)
                    case other => other
                },
              release = () => released.incrementAndGet.unit
            )
          }
          // 1. Default call (NoRetry) never replays!
          _ <- attempts.set(0)
          rDef <- Abort.run[ManagedPoolError](pool.call("default-fail"))
          aDef <- attempts.get
          _ <- Waits.eventually(released.get)(_ == 1)

          // 2. Idempotent recovers on 2nd attempt before absolute deadline (no 3rd attempt!).
          _ <- attempts.set(0)
          rStart2 <- released.get
          dl <- Clock.deadline(100.millis)
          recFiber <- Fiber.init(
            Abort.run[ManagedPoolError](
              pool.callWithRetry("recover-on-2", policy, deadline = Some(dl))
            )
          )
          _ <- Waits.eventually(released.get)(_ == rStart2 + 1)
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(10))
          rRec <- recFiber.get
          aRec <- attempts.get

          // 3. Persistent retryable failure executes EXACTLY maxRetries + 1 = 3 attempts (J216-A16).
          // Slot 0 is currently Ready from step 2, so shut down or use a fresh failure:
          // Attempt 1 fails on that Ready session (clearing its idle timer) and releases it.
          _ <- attempts.set(0)
          rStart3 <- released.get
          exhFiber <- Fiber.init(
            Abort.run[ManagedPoolError](pool.callWithRetry("always-transient", policy))
          )
          _ <- Waits.eventually(released.get)(_ == rStart3 + 1)
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(10))
          _ <- Waits.eventually(released.get)(_ == rStart3 + 2)
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(25))
          rExh <- exhFiber.get
          aExh <- attempts.get
          _ <- Waits.eventually(released.get)(_ == rStart3 + 3)

          // 4. Non-retryable failure stops immediately on attempt 1 without sleeping.
          _ <- attempts.set(0)
          rStart4 <- released.get
          rNon <- Abort.run[ManagedPoolError](pool.callWithRetry("non-retryable", policy))
          aNon <- attempts.get
          _ <- Waits.eventually(released.get)(_ == rStart4 + 1)

          // 5. ServiceDirectory.callWithRetry forwards retry policy cleanly.
          _ <- attempts.set(0)
          rStart5 <- released.get
          svcName = must(ServiceName.parse("search"))
          dir = must(ServiceDirectory.of(Vector(svcName -> pool)))
          svcFiber <- Fiber.init(
            Abort.run[ServiceCallError](dir.callWithRetry(svcName, "recover-on-2", policy))
          )
          _ <- Waits.eventually(released.get)(_ == rStart5 + 1)
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(10))
          rSvc <- svcFiber.get
          aSvc <- attempts.get

          _ <- dir.shutdown
        yield
          assert(rDef.failure.contains(ManagedPoolError.Failed(transientErr)) && aDef == 1)
          assert(rRec == Result.succeed("ok-2") && aRec == 2)
          assert(rExh.failure.contains(ManagedPoolError.Failed(transientErr)) && aExh == 3)
          assert(rNon.failure.contains(ManagedPoolError.Failed(sameMsgFatalErr)) && aNon == 1)
          assert(rSvc == Result.succeed("ok-2") && aSvc == 2)
        end for
      }
    }

  "R622 J216-A9 J216-A16 Worker panics never retry, backoff honors absolute deadline, and mixed retry policies work on one coalesced invocation" in ActorTestClock
    .run { clock =>
      check {
        val defect = new IllegalStateException("worker bug")
        val retryAll = WorkerRetryPolicy.Idempotent(
          must(RetryBudget.of(retries(2), Vector(ms(20)))),
          _ => true
        )
        for
          attempts <- AtomicInt.init(0)
          spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
          pool <- platform.managedPoolWithCoalescing[String, String](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(4, 1),
            coalesce = (a, b) => a == b,
            spec = spec
          ) { _ =>
            ManagedSession.inMemory[String, String]((_, req) =>
              attempts.incrementAndGet.map { n =>
                req match
                  case "panic" => Abort.panic(defect)
                  case "deadline-short" => Abort.fail(new RuntimeException("flaky"))
                  case "shared-flaky" =>
                    if n == 1 then Abort.fail(new RuntimeException("flaky-once")) else "recovered"
                  case other => other
              }
            )
          }
          // 1. Worker Abort.panic must propagate as Panic without retrying (attempts == 1).
          _ <- attempts.set(0)
          panicRes <- Abort.run[ManagedPoolError](pool.callWithRetry("panic", retryAll))
          panicAttempts <- attempts.get

          // 2. Remaining deadline (15ms) <= backoff (20ms) -> immediate Expired(Queued) without sleeping or replaying!
          _ <- attempts.set(0)
          shortDl <- Clock.deadline(15.millis)
          shortRes <- Abort.run[ManagedPoolError](
            pool.callWithRetry("deadline-short", retryAll, deadline = Some(shortDl))
          )
          shortAttempts <- attempts.get

          // 3. Mixed retry policies on one shared coalesced invocation: NoRetry caller fails while Idempotent caller retries and succeeds!
          _ <- pool.shutdown
          _ <- attempts.set(0)
          released2 <- AtomicInt.init(0)
          holdStarted <- Fiber.Promise.init[Unit, Any]
          holdRelease <- Fiber.Promise.init[Unit, Any]
          pool2 <- platform.managedPoolWithCoalescing[String, String](
            PoolSizing.Fixed(size(1)),
            DispatchPolicy.FirstAvailable,
            limits(4, 1),
            coalesce = (a, b) => a == b,
            spec = spec
          ) { _ =>
            ManagedSession.inMemory[String, String](
              invoke = (_, req) =>
                req match
                  case "hold" =>
                    holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("held")
                  case "shared-flaky" =>
                    attempts.incrementAndGet.map { n =>
                      if n == 1 then Abort.fail(new RuntimeException("flaky-once"))
                      else "recovered"
                    }
                  case other => other,
              release = () => released2.incrementAndGet.unit
            )
          }
          active <- Fiber.init(pool2.call("hold"))
          _ <- holdStarted.get
          noRetryCaller <- Fiber.init(Abort.run[ManagedPoolError](pool2.call("shared-flaky")))
          retryCaller <- Fiber.init(
            Abort.run[ManagedPoolError](pool2.callWithRetry("shared-flaky", retryAll))
          )
          _ <- Waits.eventually(pool2.metrics)(_.pending.value == 2)
          _ <- holdRelease.completeUnitDiscard
          _ <- active.get
          noRetryOut <- noRetryCaller.get
          _ <- Waits.eventually(released2.get)(_ == 1)
          _ <- clock.awaitPending()
          _ <- clock.advance(ms(20))
          retryOut <- retryCaller.get
          sharedAttempts <- attempts.get

          _ <- pool2.shutdown
        yield
          assert(panicRes.panic.contains(defect) && panicAttempts == 1)
          assert(
            shortRes.failure.contains(ManagedPoolError.Expired(ExpiryPhase.Queued)) &&
              shortAttempts == 1
          )
          assert(noRetryOut.failure.exists(_.isInstanceOf[ManagedPoolError.Failed]))
          assert(retryOut == Result.succeed("recovered") && sharedAttempts == 2)
        end for
      }
    }
end CoalescingAndRetryContract
