package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must
import scala.compiletime.testing.typeChecks

/** Unit & transition-matrix proofs for J2.16 checked domain types, `WorkerSupervisor` heartbeats,
  * `CoalescedWorkPhase`, `PartialGate`, and `HeartbeatLifecycleState` (`R620`–`R623`, `J216-A3`,
  * `J216-A5`, `J216-A14`, `J216-A15`, `J216-C10`).
  */
class RetryAndHeartbeatTest extends Test[Any]:
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def rc(n: Int): RestartCount = must(RestartCount.of(n))
  private def t(n: Long): WorkerTime = WorkerTime.ofMillis(n)

  "R622 R623 J216-A15 J216-C10 checked successors saturate cleanly and compile-negative boundaries block raw ints, empty phases, and boolean flags" in {
    val maxRetry = must(RetryCount.of(Int.MaxValue))
    assert(
      RetryCount.first.value == 1 && RetryCount.first.next.value == 2 && maxRetry.next == maxRetry
    )
    assert(
      RetryBudget.of(RetryCount.first, Vector.empty) == Result.fail(RetryError.EmptyRetryBackoff)
    )

    val maxMissed = must(MissedProbeLimit.of(Int.MaxValue))
    assert(
      MissedProbeLimit.one.value == 1 && MissedProbeLimit.one.next.value == 2 && maxMissed.next == maxMissed
    )
    assert(ActorCount.zero.increment.value == 1 && ActorCount.zero.increment.increment.value == 2)

    assert(!typeChecks("import moonrockz.lander.actors.*; new RetryError.NonPositiveMaxRetries(1)"))
    assert(!typeChecks("import moonrockz.lander.actors.*; val c: RetryCount = 1"))
    assert(
      !typeChecks(
        "import moonrockz.lander.actors.*; new HeartbeatConfigError.NonPositiveMaxMissed(1)"
      )
    )
    assert(!typeChecks("import moonrockz.lander.actors.*; val m: MissedProbeLimit = 2"))

    // C10: Impossible phase and transition combinations MUST NOT compile!
    assert(
      !typeChecks(
        """
        import moonrockz.lander.actors.*
        CoalescedWorkPhase.Queued(None, WorkerTime.ofMillis(0), Vector.empty[Int])
        """
      )
    )
    assert(
      !typeChecks(
        """
        import moonrockz.lander.actors.*
        CoalescedWorkPhase.Running(SlotId.first, WorkerTime.ofMillis(0), Vector.empty[Int], SharedExpiryState.ExpiryObserved)
        """
      )
    )
    assert(
      !typeChecks(
        """
        import moonrockz.lander.actors.*
        val q = CoalescedWorkPhase.Queued(None, WorkerTime.ofMillis(0), NonEmptyRecipients.one(1))
        CoalescedWorkPhase.removeRecipient(q, _ == 1, true)
        """
      )
    )
    assert(
      !typeChecks(
        """
        import moonrockz.lander.actors.*
        HeartbeatLifecycleState.onProbeFinished(
          HeartbeatLifecycleState.Probing(CreditOrder.initial),
          CreditOrder.initial,
          true
        )
        """
      )
    )
    assert(
      !typeChecks(
        """
        import moonrockz.lander.actors.*
        HeartbeatTransition.CancelAndFence(false)
        """
      )
    )
  }

  "R623 J216-A14 WorkerSupervisor heartbeat matrix covers HeartbeatOk reset, Temporary/Transient/Permanent, exhaustion, and window reopen" in {
    val hb = HeartbeatSpec.of(ms(20), must(MissedProbeLimit.of(2)))

    def driveToReady(spec: WorkerSpec): WorkerSupervisor =
      val s0 = WorkerSupervisor.init(spec)
      val (s1, _) =
        s0.step(SupervisorEvent.CallArrived(CallId.first, CallPriority.Interactive, t(100)))
      val (s2, _) = s1.step(SupervisorEvent.HandshakeOk(t(110)))
      val (s3, _) = s2.step(SupervisorEvent.CallFinished(CallId.first, t(120)))
      s3

    // 1. Default spec (heartbeat = None) ignores HeartbeatMissed completely.
    val defReady = driveToReady(WorkerSpec.default)
    val (defAfter, defActs) = defReady.step(SupervisorEvent.HeartbeatMissed("ignored", t(140)))
    assert(
      defActs.isEmpty && defAfter.state == defReady.state && defAfter.missedHeartbeats == ActorCount.zero
    )

    // 2. Transient: 1 miss -> ok resets -> 2 consecutive misses -> KillWorker + RecordUnexpectedExit + Backoff.
    val transBudget = must(RestartBudget.of(rc(2), ms(100), Vector(ms(50))))
    val transSpec = WorkerSpec.default
      .withRestartPolicy(RestartPolicy.Transient)
      .withRestartBudget(transBudget)
      .withHeartbeat(hb)
    val r0 = driveToReady(transSpec)
    val (r1, a1) = r0.step(SupervisorEvent.HeartbeatMissed("miss-1", t(140)))
    assert(
      a1.isEmpty && r1.missedHeartbeats.value == 1 && r1.state.isInstanceOf[SupervisorState.Ready]
    )
    val (r2, a2) = r1.step(SupervisorEvent.HeartbeatOk)
    assert(a2.isEmpty && r2.missedHeartbeats == ActorCount.zero)
    val (r3, a3) = r2.step(SupervisorEvent.HeartbeatMissed("miss-2", t(160)))
    assert(a3.isEmpty && r3.missedHeartbeats.value == 1)
    val (r4, a4) = r3.step(SupervisorEvent.HeartbeatMissed("miss-3", t(180)))
    assert(
      a4 == Vector(SupervisorAction.KillWorker, SupervisorAction.RecordUnexpectedExit("miss-3"))
    )
    assert(r4.missedHeartbeats == ActorCount.zero)
    assert(r4.state == SupervisorState.Backoff(t(230)))
    assert(r4.restartTimestamps == Vector(t(180)))

    // 3. Exhaustion under Permanent + exact window reopening.
    val permSpec = transSpec.withRestartPolicy(RestartPolicy.Permanent)
    val (p1, _) = r4.step(SupervisorEvent.BackoffElapsed(t(230)))
    val perm0 = driveToReady(permSpec)
    val (perm1, _) = perm0.step(SupervisorEvent.HeartbeatMissed("m1", t(200)))
    val (perm2, _) = perm1.step(SupervisorEvent.HeartbeatMissed("m2", t(210)))
    assert(perm2.state == SupervisorState.Backoff(t(260)))
    val (perm3, _) =
      perm2.step(SupervisorEvent.CallArrived(CallId.first.next, CallPriority.Batch, t(260)))
    val (perm4, _) = perm3.step(SupervisorEvent.HandshakeOk(t(265)))
    val (perm5, _) = perm4.step(SupervisorEvent.CallFinished(CallId.first.next, t(270)))
    val (perm6, _) = perm5.step(SupervisorEvent.HeartbeatMissed("m3", t(280)))
    val (perm7, permKill) = perm6.step(SupervisorEvent.HeartbeatMissed("m4", t(290)))
    assert(
      permKill == Vector(SupervisorAction.KillWorker, SupervisorAction.RecordUnexpectedExit("m4"))
    )
    assert(perm7.state == SupervisorState.Escalated)
    val (stillEsc, escActs) =
      perm7.step(SupervisorEvent.CallArrived(CallId.first, CallPriority.Batch, t(309)))
    assert(
      stillEsc.state == SupervisorState.Escalated && escActs == Vector(
        SupervisorAction.FailRestartBudgetExhausted(CallId.first)
      )
    )
    val (reopened, reopenActs) =
      stillEsc.step(SupervisorEvent.CallArrived(CallId.first, CallPriority.Batch, t(310)))
    assert(
      reopened.state == SupervisorState.Starting && reopenActs == Vector(
        SupervisorAction.SpawnWorker
      )
    )

    // 4. Temporary returns to Idle on missed heartbeat limit instead of Backoff/Escalated.
    val tempSpec = transSpec.withRestartPolicy(RestartPolicy.Temporary)
    val t0 = driveToReady(tempSpec)
    val (t1, _) = t0.step(SupervisorEvent.HeartbeatMissed("tm1", t(140)))
    val (t2, tActs) = t1.step(SupervisorEvent.HeartbeatMissed("tm2", t(160)))
    assert(
      tActs == Vector(SupervisorAction.KillWorker, SupervisorAction.RecordUnexpectedExit("tm2"))
    )
    assert(t2.state == SupervisorState.Idle && t2.missedHeartbeats == ActorCount.zero)

    // 5. CallArrived resets missedHeartbeats; HeartbeatMissed in non-Ready states is a total no-op.
    val (busyAfterMiss, _) =
      r3.step(SupervisorEvent.CallArrived(CallId.first.next, CallPriority.Batch, t(170)))
    assert(
      busyAfterMiss.state
        .isInstanceOf[SupervisorState.Busy] && busyAfterMiss.missedHeartbeats == ActorCount.zero
    )
    val (busyStill, busyActs) =
      busyAfterMiss.step(SupervisorEvent.HeartbeatMissed("busy-ignore", t(180)))
    assert(busyStill == busyAfterMiss && busyActs.isEmpty)
    assert(p1.state == SupervisorState.Idle)
  }

  "R620 J216-A3 J216-A5 J216-C10 CoalescedWorkPhase enforces non-empty recipients, DetachedRunning, and both orphan-abort orders" in {
    val q0 = CoalescedWorkPhase.Queued(None, t(10), NonEmptyRecipients.one(1))
    val q1 = CoalescedWorkPhase.attachPending(q0, 2).get
    assert(q1.pendingCount == 2)
    val afterOne = CoalescedWorkPhase.removeRecipient(q1, _ == 1, RemovalCause.Expired)
    assert(
      afterOne == RecipientRemoveOutcome.StillQueued(
        CoalescedWorkPhase.Queued(None, t(10), NonEmptyRecipients.one(2))
      )
    )
    val res =
      CoalescedWorkPhase.Reserved(ReservationId.first, None, t(10), NonEmptyRecipients.one(2))
    val afterLast = CoalescedWorkPhase.removeRecipient(res, _ == 2, RemovalCause.Cancelled)
    assert(afterLast == RecipientRemoveOutcome.BecameEmpty(Some(ReservationId.first)))

    val (_, running) = CoalescedWorkPhase.acceptDispatch(
      CoalescedWorkPhase.Reserved(
        ReservationId.first,
        None,
        t(10),
        NonEmptyRecipients(1, Vector(2))
      ),
      SlotId.first,
      t(20),
      isExpired = _ => false
    )
    assert(running.pendingCount == 0 && CoalescedWorkPhase.attachPending(running, 3).isEmpty)

    // Order A: cancel then expire -> orphan abort!
    val afterCancel =
      CoalescedWorkPhase.removeRecipient(running, _ == 1, RemovalCause.Cancelled) match
        case RecipientRemoveOutcome.RunningStillLive(next) => next
        case other => fail(s"expected RunningStillLive, got $other")
    assert(
      CoalescedWorkPhase.removeRecipient(afterCancel, _ == 2, RemovalCause.Expired) ==
        RecipientRemoveOutcome.RunningOrphanAbort(SlotId.first)
    )

    // Order B: expire then cancel -> ALSO orphan abort!
    val afterExpire =
      CoalescedWorkPhase.removeRecipient(running, _ == 1, RemovalCause.Expired) match
        case RecipientRemoveOutcome.RunningStillLive(next) => next
        case other => fail(s"expected RunningStillLive, got $other")
    assert(
      CoalescedWorkPhase.removeRecipient(afterExpire, _ == 2, RemovalCause.Cancelled) ==
        RecipientRemoveOutcome.RunningOrphanAbort(SlotId.first)
    )

    // Order C: cancel both without any expiry -> transitions to DetachedRunning cleanly (R617)!
    val afterCancel2 =
      CoalescedWorkPhase.removeRecipient(afterCancel, _ == 2, RemovalCause.Cancelled)
    assert(
      afterCancel2 == RecipientRemoveOutcome.RunningBecameDetached(
        CoalescedWorkPhase.DetachedRunning(SlotId.first, t(20))
      )
    )
  }

  "R621 R623 J216-A6 J216-A11 J216-C10 PartialGate and HeartbeatLifecycleState enforce terminal revocation and probe fencing" in {
    val seen = scala.collection.mutable.ArrayBuffer.empty[String]
    val gate = new PartialGate[String](s =>
      if s == "boom" then throw new RuntimeException("sink error")
      else
        val _ = seen += s
    )
    gate.emit("a")
    gate.emit("boom")
    gate.emit("b")
    gate.close()
    gate.emit("late")
    assert(!gate.isOpen && seen.toVector == Vector("a", "b"))

    val ord1 = CreditOrder.initial.next
    val ord2 = ord1.next
    val s0 = HeartbeatLifecycleState.Scheduled(ord1)
    assert(HeartbeatLifecycleState.onIntervalElapsed(s0, ord2)._2 == HeartbeatTransition.Ignored)
    val (probing, t1) = HeartbeatLifecycleState.onIntervalElapsed(s0, ord1)
    assert(
      t1 == HeartbeatTransition.EnterProbing && probing == HeartbeatLifecycleState.Probing(ord1)
    )
    val (cancelled, t2) = HeartbeatLifecycleState.onRevoke(probing)
    assert(t2 == HeartbeatTransition.CancelProbing)
    assert(cancelled == HeartbeatLifecycleState.Cancelled)
    assert(
      HeartbeatLifecycleState
        .onProbeFinished(cancelled, ord1, ProbeOutcome.LimitReached)
        ._2 == HeartbeatTransition.Ignored
    )
    assert(HeartbeatLifecycleState.onRevoke(s0)._2 == HeartbeatTransition.CancelScheduled)
  }
end RetryAndHeartbeatTest

class RetryAndHeartbeatLaws extends PropertyTest[Any]:
  override def numSamples = 150
  override def nonRandomSeed = 622L

  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def t(n: Long): WorkerTime = WorkerTime.ofMillis(n)

  "R622 J216-A15 RetryCount accepts strictly positive integers and preserves invalid input" -
    forAll(Gen.int) { raw =>
      val n = (raw % 100) - 50
      RetryCount.of(n) match
        case Result.Success(c) => assert(n >= 1 && c.value == n)
        case Result.Failure(RetryError.NonPositiveMaxRetries(bad)) => assert(n <= 0 && bad == n)
        case other => fail(s"unexpected $other")
    }

  "R622 J216-A15 RetryProgress yields exact maxRetries steps and RetryBudget.delayFor clamps schedule" -
    forAll(Gen.int, Gen.int) { (rawMax, rawLen) =>
      val maxR = (math.abs(rawMax % 8)) + 1
      val schedLen = (math.abs(rawLen % 4)) + 1
      val delays = Vector.tabulate(schedLen)(i => ms((i + 1) * 10))
      val budget = must(RetryBudget.of(must(RetryCount.of(maxR)), delays))

      def walk(state: RetryProgress, acc: Vector[RetryCount]): Vector[RetryCount] =
        RetryProgress.nextAttempt(state, budget) match
          case None => acc
          case Some(next) => walk(RetryProgress.Retrying(next), acc :+ next)

      val attempts = walk(RetryProgress.Initial, Vector.empty)
      assert(attempts.size == maxR && attempts.map(_.value) == (1 to maxR).toVector)
      attempts.foreach { a =>
        val expected = delays(math.min(a.value - 1, delays.length - 1))
        assert(budget.delayFor(a) == expected)
      }
    }

  "R623 J216-A15 MissedProbeLimit accepts strictly positive integers and round-trips through HeartbeatSpec" -
    forAll(Gen.int) { raw =>
      val n = (raw % 100) - 50
      MissedProbeLimit.of(n) match
        case Result.Success(lim) =>
          val hb = HeartbeatSpec.of(ms(25), lim)
          assert(n >= 1 && lim.value == n && hb.maxMissed == lim && hb.interval == ms(25))
        case Result.Failure(HeartbeatConfigError.NonPositiveMaxMissed(bad)) =>
          assert(n <= 0 && bad == n)
        case other => fail(s"unexpected $other")
    }

  "R620 J216-C10 J216-C14 generated CoalescedWorkPhase transitions preserve recipient invariants and orphan abort rules" -
    forAll(Gen.int, Gen.int, Gen.int) { (s1, s2, s3) =>
      var phase: CoalescedWorkPhase[Int] =
        CoalescedWorkPhase.Queued(None, t(0), NonEmptyRecipients.one(1))
      var nextId = 2
      var anyExpiryDuringRun = false
      val seeds = Vector(s1, s2, s3, s1 ^ s2, s2 ^ s3, s1 + s3, s1 * 31 + s2, s2 * 17 + s3)
      seeds.foreach { raw =>
        val op = math.abs(raw % 6)
        op match
          case 0 => // attach pending
            val beforePending = phase.pendingCount
            CoalescedWorkPhase.attachPending(phase, nextId) match
              case Some(next) =>
                assert(phase.isQueuedOrReserved && next.pendingCount == beforePending + 1)
                phase = next
                nextId += 1
              case None =>
                assert(!phase.isQueuedOrReserved)
          case 1 => // reserve if queued
            phase match
              case CoalescedWorkPhase.Queued(owner, sub, pending) =>
                phase = CoalescedWorkPhase.Reserved(ReservationId.first, owner, sub, pending)
                assert(phase.pendingCount == pending.size)
              case _ => ()
          case 2 => // dispatch if queued/reserved
            val (expired, next) =
              CoalescedWorkPhase.acceptDispatch(
                phase,
                SlotId.first,
                t(10),
                id => (id + raw) % 5 == 0
              )
            phase match
              case CoalescedWorkPhase.Queued(_, _, p) =>
                assert(expired.size + next.match
                  case CoalescedWorkPhase.Running(_, _, d, _) => d.size
                  case _ => 0
                == p.size)
              case CoalescedWorkPhase.Reserved(_, _, _, p) =>
                assert(expired.size + next.match
                  case CoalescedWorkPhase.Running(_, _, d, _) => d.size
                  case _ => 0
                == p.size)
              case _ => assert(expired.isEmpty && next == phase)
            phase = next
          case 3 | 4 => // cancel or expire a recipient
            val cause = if op == 3 then RemovalCause.Cancelled else RemovalCause.Expired
            val targetId = math.abs(raw % math.max(1, nextId)) + 1
            val hadTarget = phase match
              case CoalescedWorkPhase.Queued(_, _, p) => p.exists(_ == targetId)
              case CoalescedWorkPhase.Reserved(_, _, _, p) => p.exists(_ == targetId)
              case CoalescedWorkPhase.Running(_, _, d, _) => d.exists(_ == targetId)
              case CoalescedWorkPhase.DetachedRunning(_, _) | CoalescedWorkPhase.Settled => false
            val wasRunning = phase.isInstanceOf[CoalescedWorkPhase.Running[?]]
            val outcome = CoalescedWorkPhase.removeRecipient(phase, _ == targetId, cause)
            if !hadTarget then assert(outcome == RecipientRemoveOutcome.Unchanged)
            else
              if wasRunning && cause == RemovalCause.Expired then anyExpiryDuringRun = true
              outcome match
                case RecipientRemoveOutcome.StillQueued(next) =>
                  assert(next.pendingCount == phase.pendingCount - 1 && next.pendingCount >= 1)
                  phase = next
                case RecipientRemoveOutcome.BecameEmpty(_) =>
                  assert(phase.pendingCount == 1)
                  phase = CoalescedWorkPhase.Settled
                case RecipientRemoveOutcome.RunningStillLive(next) =>
                  assert(next.dispatched.size >= 1)
                  phase = next
                case RecipientRemoveOutcome.RunningBecameDetached(detached) =>
                  assert(!anyExpiryDuringRun)
                  phase = detached
                case RecipientRemoveOutcome.RunningOrphanAbort(_) =>
                  assert(anyExpiryDuringRun)
                  phase = CoalescedWorkPhase.Settled
                case RecipientRemoveOutcome.Unchanged =>
                  fail("expected state change when targetId was present")
              end match
            end if
          case _ => // terminal settle
            phase = CoalescedWorkPhase.Settled
            assert(phase.pendingCount == 0 && CoalescedWorkPhase.attachPending(phase, 999).isEmpty)
        end match
      }
    }

  "R621 J216-C14 generated PartialGate sequences never deliver callbacks after close" -
    forAll(Gen.int, Gen.int) { (s1, s2) =>
      val seen = scala.collection.mutable.ArrayBuffer.empty[Int]
      val gate = new PartialGate[Int](n => seen.append(n))
      var closed = false
      var expected = Vector.empty[Int]
      var i = 0
      var acc = s1
      while i < 16 do
        acc = acc * 1103515245 + s2 + i
        val action = math.abs(acc % 4)
        if action == 0 then
          gate.close()
          closed = true
        else
          gate.emit(i)
          if !closed then expected = expected :+ i
        assert(gate.isOpen == !closed)
        i += 1
      assert(seen.toVector == expected)
    }

  "R623 J216-C14 generated HeartbeatLifecycleState sequences respect order fencing and terminal states" -
    forAll(Gen.int, Gen.int) { (s1, s2) =>
      val ord1 = CreditOrder.initial.next
      val ord2 = ord1.next
      var state: HeartbeatLifecycleState = HeartbeatLifecycleState.Scheduled(ord1)
      var i = 0
      var acc = s1
      while i < 16 do
        acc = acc * 1664525 + s2 + i
        val op = math.abs(acc % 5)
        val useOrd = if (acc & 1) == 0 then ord1 else ord2
        val wasTerminal =
          state == HeartbeatLifecycleState.Cancelled || state == HeartbeatLifecycleState.Completed
        val (next, trans) = op match
          case 0 => HeartbeatLifecycleState.onIntervalElapsed(state, useOrd)
          case 1 =>
            HeartbeatLifecycleState.onProbeFinished(state, useOrd, ProbeOutcome.HealthyOrUnderLimit)
          case 2 =>
            HeartbeatLifecycleState.onProbeFinished(state, useOrd, ProbeOutcome.LimitReached)
          case 3 => HeartbeatLifecycleState.onRevoke(state)
          case _ => HeartbeatLifecycleState.onIntervalElapsed(state, ord1)
        if wasTerminal then assert(next == state && trans == HeartbeatTransition.Ignored)
        if useOrd == ord2 && op <= 2 then
          assert(next == state && trans == HeartbeatTransition.Ignored)
        state = next
        i += 1
      end while
    }
end RetryAndHeartbeatLaws
