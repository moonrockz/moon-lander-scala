package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

class WorkerSupervisorTest extends Test[Any]:
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def count(n: Int): RestartCount = must(RestartCount.of(n))

  "PriorityCallQueue preserves FIFO per tier, cancellation, and immutability" in {
    val empty = PriorityCallQueue.empty
    val one = CallId.first
    val two = one.next
    val three = two.next
    val four = three.next

    val original = empty
      .enqueue(one, CallPriority.Batch)
      .enqueue(two, CallPriority.Batch)
      .enqueue(three, CallPriority.Batch)
    val (first, q1) = original.dequeue
    assert(first.contains(QueuedCall(one, CallPriority.Batch)))
    val q2 = q1.enqueue(four, CallPriority.Interactive).enqueue(one, CallPriority.Batch)
    val (found, q3) = q2.remove(two)
    assert(found)
    assert(!q3.remove(two)._1)
    assert(q3.length == 3)
    assert(
      q3.drainAll._1 == Vector(
        QueuedCall(four, CallPriority.Interactive),
        QueuedCall(three, CallPriority.Batch),
        QueuedCall(one, CallPriority.Batch)
      )
    )
    // Original snapshot unaffected.
    assert(original.dequeue._1 == first)
    assert(empty.isEmpty)
  }

  "one failed startup exhausts a one-failure window until its exact boundary" in {
    val limit = ms(10)
    val budget = must(RestartBudget.of(count(1), limit, Vector(limit)))
    val sup = WorkerSupervisor.init(WorkerSpec.default.withRestartBudget(budget))
    val callId = CallId.first

    val (starting, actions) =
      sup.step(SupervisorEvent.CallArrived(callId, CallPriority.Batch, WorkerTime.ofMillis(0L)))
    assert(actions == Vector(SupervisorAction.SpawnWorker))
    val (failed, _) =
      starting.step(SupervisorEvent.SpawnOrHandshakeFailed("offline", WorkerTime.ofMillis(1L)))
    assert(failed.state == SupervisorState.Escalated)
    // Backward clock step (0L) and exact boundary (10L) still refuse.
    for t <- List(0L, 10L) do
      assert(
        failed
          .step(SupervisorEvent.CallArrived(callId, CallPriority.Batch, WorkerTime.ofMillis(t)))
          ._2 == Vector(SupervisorAction.FailRestartBudgetExhausted(callId))
      )
    // At 11L, failure at 1L has left the 10ms window -> spawns again.
    assert(
      failed
        .step(SupervisorEvent.CallArrived(callId, CallPriority.Batch, WorkerTime.ofMillis(11L)))
        ._2 == Vector(SupervisorAction.SpawnWorker)
    )
  }

  "a buffered final reply keeps the next call for a fresh session after backoff" in {
    val now = WorkerTime.ofMillis(0L)
    val first = CallId.first
    val second = first.next
    val sup = WorkerSupervisor.init()
    val (starting, _) = sup.step(SupervisorEvent.CallArrived(first, CallPriority.Batch, now))
    val (active, _) = starting.step(SupervisorEvent.HandshakeOk(now))
    val (queued, _) =
      active.step(SupervisorEvent.CallArrived(second, CallPriority.Interactive, now))

    assert(queued.step(SupervisorEvent.FinalReply(second, now))._1 == queued)
    val (failed, actions) = queued.step(SupervisorEvent.FinalReply(first, now))
    assert(
      actions.headOption.exists(_.isInstanceOf[SupervisorAction.RecordUnexpectedExit]) &&
        actions.lift(1).exists(_.isInstanceOf[SupervisorAction.ScheduleBackoffRetry])
    )
    failed.state match
      case SupervisorState.Backoff(until) =>
        val (restarting, spawnActions) = failed.step(SupervisorEvent.BackoffElapsed(until))
        assert(spawnActions == Vector(SupervisorAction.SpawnWorker))
        assert(
          restarting.step(SupervisorEvent.HandshakeOk(until))._2 ==
            Vector(SupervisorAction.DispatchCall(second))
        )
      case other => fail(s"expected Backoff, got $other")
  }

  "policy-by-failure matrix: Temporary always returns to Idle while Transient/Permanent apply backoff then escalate (J215-11)" in {
    val budget = must(RestartBudget.of(count(2), ms(100), Vector(ms(20))))
    val first = CallId.first
    val second = first.next

    for policy <- List(RestartPolicy.Temporary, RestartPolicy.Transient, RestartPolicy.Permanent) do
      val spec = WorkerSpec.default.withRestartPolicy(policy).withRestartBudget(budget)
      val t0 = WorkerTime.ofMillis(0L)
      val t5 = WorkerTime.ofMillis(5L)

      // 1. Startup failure
      val (starting, _) = WorkerSupervisor
        .init(spec)
        .step(
          SupervisorEvent.CallArrived(first, CallPriority.Batch, t0)
        )
      val (afterStartup, startupActions) =
        starting.step(SupervisorEvent.SpawnOrHandshakeFailed("init boom", t5))
      if policy == RestartPolicy.Temporary then
        assert(afterStartup.state == SupervisorState.Idle)
        assert(startupActions == Vector(SupervisorAction.FailCall(first, "init boom")))
      else
        assert(afterStartup.state == SupervisorState.Backoff(WorkerTime.ofMillis(25L)))
        assert(startupActions == Vector(SupervisorAction.FailCall(first, "init boom")))

      // 2. Unexpected idle exit
      val (s1, _) = WorkerSupervisor
        .init(spec)
        .step(
          SupervisorEvent.CallArrived(first, CallPriority.Batch, t0)
        )
      val (b1, _) = s1.step(SupervisorEvent.HandshakeOk(t0))
      val (r1, _) = b1.step(SupervisorEvent.CallFinished(first, WorkerTime.ofMillis(1L)))
      val (afterIdle, idleActions) =
        r1.step(SupervisorEvent.WorkerExitedUnexpectedly("idle crash", t5))
      assert(idleActions == Vector(SupervisorAction.RecordUnexpectedExit("idle crash")))
      if policy == RestartPolicy.Temporary then assert(afterIdle.state == SupervisorState.Idle)
      else assert(afterIdle.state == SupervisorState.Backoff(WorkerTime.ofMillis(25L)))

      // 3. FinalReply while busy
      val (b2, _) = b1.step(SupervisorEvent.CallArrived(second, CallPriority.Batch, t0))
      val (afterFinal, finalActions) = b2.step(SupervisorEvent.FinalReply(first, t5))
      if policy == RestartPolicy.Temporary then
        assert(afterFinal.state == SupervisorState.Idle && afterFinal.queue.isEmpty)
        assert(finalActions.exists(_.isInstanceOf[SupervisorAction.FailCall]))
      else
        assert(afterFinal.state == SupervisorState.Backoff(WorkerTime.ofMillis(25L)))
        assert(finalActions.exists(_.isInstanceOf[SupervisorAction.ScheduleBackoffRetry]))

      // 4. Invocation crash/timeout while busy
      val (afterCrash, crashActions) =
        b1.step(SupervisorEvent.WorkerCrashedOrTimedOut("timeout", timedOut = true, t5))
      assert(crashActions.contains(SupervisorAction.KillWorker))
      assert(crashActions.contains(SupervisorAction.FailCall(first, "timeout")))
      if policy == RestartPolicy.Temporary then assert(afterCrash.state == SupervisorState.Idle)
      else assert(afterCrash.state == SupervisorState.Backoff(WorkerTime.ofMillis(25L)))
    end for
  }

  "two-failure budget enforces exact backoff and sliding window boundaries" in {
    val budget = must(RestartBudget.of(count(2), ms(100), Vector(ms(20))))
    val spec = WorkerSpec.default.withRestartBudget(budget)
    val first = CallId.first
    val second = first.next
    val third = second.next

    val (s1, _) =
      WorkerSupervisor
        .init(spec)
        .step(SupervisorEvent.CallArrived(first, CallPriority.Batch, WorkerTime.ofMillis(0L)))
    val (b1, _) = s1.step(SupervisorEvent.HandshakeOk(WorkerTime.ofMillis(0L)))
    val (r1, _) = b1.step(SupervisorEvent.CallFinished(first, WorkerTime.ofMillis(1L)))
    val (bo, _) = r1.step(SupervisorEvent.WorkerExitedUnexpectedly("c1", WorkerTime.ofMillis(5L)))
    assert(bo.state == SupervisorState.Backoff(WorkerTime.ofMillis(25L)))
    // 1 ms before backoff boundary stays in Backoff.
    val (stillBo, waitActions) = bo.step(SupervisorEvent.BackoffElapsed(WorkerTime.ofMillis(24L)))
    assert(
      stillBo.state == SupervisorState.Backoff(WorkerTime.ofMillis(25L)) && waitActions.isEmpty
    )
    // Exact backoff boundary allows spawn.
    val (s2, spawn2) =
      bo.step(SupervisorEvent.CallArrived(second, CallPriority.Batch, WorkerTime.ofMillis(25L)))
    assert(spawn2 == Vector(SupervisorAction.SpawnWorker))
    val (b2, _) = s2.step(SupervisorEvent.HandshakeOk(WorkerTime.ofMillis(25L)))
    val (r2, _) = b2.step(SupervisorEvent.CallFinished(second, WorkerTime.ofMillis(26L)))
    val (esc, _) = r2.step(SupervisorEvent.WorkerExitedUnexpectedly("c2", WorkerTime.ofMillis(30L)))
    assert(esc.state == SupervisorState.Escalated)
    // At 104L (5 + 100 - 1), oldest failure still in window -> Escalated.
    assert(
      esc
        .step(SupervisorEvent.CallArrived(third, CallPriority.Batch, WorkerTime.ofMillis(104L)))
        ._2 ==
        Vector(SupervisorAction.FailRestartBudgetExhausted(third))
    )
    // At 105L (5 + 100), failure at 5L leaves window -> spawns!
    assert(
      esc
        .step(SupervisorEvent.CallArrived(third, CallPriority.Batch, WorkerTime.ofMillis(105L)))
        ._2 ==
        Vector(SupervisorAction.SpawnWorker)
    )
  }
end WorkerSupervisorTest

class WorkerSupervisorLaws extends PropertyTest[Any]:
  override def numSamples = 150
  override def nonRandomSeed = 613L

  "WorkerSupervisor.step is total and Stopped is absorbing" - forAll(Gen.int, Gen.long) {
    (rawEventCode, rawMillis) =>
      val eventCode = math.floorMod(rawEventCode, 12)
      val millis = math.floorMod(rawMillis, 500L)
      val now = WorkerTime.ofMillis(millis)
      val id = CallId.first
      val event = eventCode match
        case 0 => SupervisorEvent.CallArrived(id, CallPriority.Batch, now)
        case 1 => SupervisorEvent.CancelQueued(id)
        case 2 => SupervisorEvent.HandshakeOk(now)
        case 3 => SupervisorEvent.SpawnOrHandshakeFailed("err", now)
        case 4 => SupervisorEvent.CallFinished(id, now)
        case 5 => SupervisorEvent.FinalReply(id, now)
        case 6 => SupervisorEvent.WorkerExitedUnexpectedly("exit", now)
        case 7 => SupervisorEvent.WorkerCrashedOrTimedOut("crash", timedOut = false, now)
        case 8 => SupervisorEvent.BackoffElapsed(now)
        case 9 => SupervisorEvent.IdleExpired(now)
        case 10 => SupervisorEvent.StopRequested(now)
        case _ => SupervisorEvent.ChildExitedOrKilled(now)

      val (stopped, _) = WorkerSupervisor.init().step(SupervisorEvent.StopRequested(now))
      assert(stopped.state == SupervisorState.Stopped)
      val (after, actions) = stopped.step(event)
      assert(after.state == SupervisorState.Stopped)
      if eventCode == 0 then assert(actions == Vector(SupervisorAction.FailStopping(id)))
      else assert(actions.isEmpty)
  }
end WorkerSupervisorLaws
