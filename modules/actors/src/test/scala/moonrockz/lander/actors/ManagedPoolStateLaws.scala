package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

private object ManagedPoolStateFixtures:
  def size(n: Int): PoolSize = must(PoolSize.of(n))
  def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  def slot(n: Int): SlotId = must(SlotId.of(n))
  def limits(pending: Int, waiters: Int): QueueLimits =
    must(QueueLimits.of(pending, waiters))

  val atlasHash: KeyHash = KeyHash.of(0x890c8c80c57b984cL)
  val lunaHash: KeyHash = KeyHash.of(0xb1ba25adf2988067L)

  def readySupervisor(at: WorkerTime): WorkerSupervisor =
    val s0 = WorkerSupervisor.init()
    val (s1, _) = s0.step(SupervisorEvent.CallArrived(CallId.first, CallPriority.Batch, at))
    val (s2, _) = s1.step(SupervisorEvent.HandshakeOk(at))
    val (s3, _) = s2.step(SupervisorEvent.CallFinished(CallId.first, at))
    s3

  def stoppedSupervisor(at: WorkerTime): WorkerSupervisor =
    WorkerSupervisor.init().step(SupervisorEvent.StopRequested(at))._1

  def keyedState(now: WorkerTime = WorkerTime.ofMillis(0L)): ManagedPoolState[String] =
    val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30)))
    ManagedPoolState.init[String](
      sizing = PoolSizing.Elastic(policy),
      limits = limits(4, 2),
      dispatch = DispatchPolicy.Keyed(
        k => if k == "atlas" then atlasHash else lunaHash,
        (a, b) => a == b
      ),
      spec = WorkerSpec.default,
      now = now
    )
end ManagedPoolStateFixtures

class ManagedPoolStateTest extends Test[Any]:
  import ManagedPoolStateFixtures.*

  "J215-1: derived membership excludes Outside/Joining/Leaving slots and offerReady rejects Stopped supervisor" in {
    val t0 = WorkerTime.ofMillis(0L)
    val s0 = keyedState(t0)
    assert(s0.publishedMembership.map(_.slots).contains(Vector(slot(0))))

    val rejected = s0.offerReady(slot(0), SessionGeneration.initial.next, stoppedSupervisor(t0), t0)
    assert(rejected == s0)

    val growing = s0.beginGrowth(slot(1))
    assert(growing.publishedMembership.map(_.slots).contains(Vector(slot(0))))
    val doubleResize = growing.beginRetirement(slot(0), RetirePhase.SlotOnly, t0)
    assert(doubleResize == growing)

    val published =
      growing.publishGrowth(slot(1), SessionGeneration.initial.next, readySupervisor(t0), t0)
    assert(published.publishedMembership.map(_.slots).contains(Vector(slot(0), slot(1))))

    val retiring =
      published.beginRetirement(slot(1), RetirePhase.DrainingSession, WorkerTime.ofMillis(50L))
    assert(retiring.publishedMembership.map(_.slots).contains(Vector(slot(0))))
    assert(retiring.beginGrowth(slot(1)) == retiring)
    val afterExit = retiring.sessionRetiredCleanly(slot(1), WorkerSupervisor.init())
    afterExit.phase match
      case open: PoolPhase.Open[?] =>
        assert(open.resize == ResizePhase.Steady(Some(WorkerTime.ofMillis(50L))))
      case other => fail(s"expected Open, got $other")
  }

  "J215-5: duplicate or post-running reservationRefused is ignored while fresh refusal preserves order" in {
    val t0 = WorkerTime.ofMillis(0L)
    val s0 =
      keyedState(t0).offerReady(slot(0), SessionGeneration.initial.next, readySupervisor(t0), t0)
    val (s1, out1) = s0.submit("atlas", CallPriority.Batch, allowWait = false, t0)
    val (s2, out2) = s1.submit("luna", CallPriority.Batch, allowWait = false, t0)
    assert(out1.isInstanceOf[ManagedPoolState.SubmitOutcome.Admitted])
    assert(out2.isInstanceOf[ManagedPoolState.SubmitOutcome.Admitted])

    val (s3, resOpt) = s2.reserveNext
    val res = resOpt.getOrElse(fail("expected reservation"))
    assert(s3.pendingCount == 2)

    val running = s3.markRunning(res.id, t0)
    assert(running.pendingCount == 1)
    assert(running.reservationRefused(res.id) == running)

    val refused = s3.reservationRefused(res.id)
    assert(refused.pendingCount == 2)
    refused.phase match
      case open: PoolPhase.Open[?] =>
        assert(open.reservations.isEmpty)
        assert(open.batch.headOption.contains(res.workId))
      case other => fail(s"expected Open, got $other")
  }

  "J215-8: clean session idle retirement preserves logical-slot idleSince across Cold" in {
    val t10 = WorkerTime.ofMillis(10L)
    val s0 = keyedState(t10)
      .beginGrowth(slot(1))
      .publishGrowth(slot(1), SessionGeneration.initial.next, readySupervisor(t10), t10)
    val afterSessionRetire = s0.sessionRetiredCleanly(slot(1), WorkerSupervisor.init())
    afterSessionRetire.phase match
      case open: PoolPhase.Open[?] =>
        open.lanes(1) match
          case Lane.Member(_, preservedIdle, SlotActivity.Cold) =>
            assert(preservedIdle == t10)
          case other => fail(s"expected Member Cold with preserved idleSince, got $other")
      case other => fail(s"expected Open, got $other")
  }

  "J215-4: sealShutdown settles all blocked, queued, reserved, and running work IDs and cannot reopen" in {
    val t0 = WorkerTime.ofMillis(0L)
    val s0 = ManagedPoolState
      .init[String](
        sizing = PoolSizing.Fixed(size(1)),
        limits = limits(1, 1),
        dispatch = DispatchPolicy.FirstAvailable,
        spec = WorkerSpec.default,
        now = t0
      )
      .offerReady(slot(0), SessionGeneration.initial.next, readySupervisor(t0), t0)

    val (s1, ManagedPoolState.SubmitOutcome.Admitted(w1)) =
      s0.submit("a", CallPriority.Batch, allowWait = false, t0): @unchecked
    val (s2, Some(res1)) = s1.reserveNext: @unchecked
    val s3 = s2.markRunning(res1.id, t0)
    val (s4, ManagedPoolState.SubmitOutcome.Admitted(w2)) =
      s3.submit("b", CallPriority.Batch, allowWait = false, t0): @unchecked
    val (s5, ManagedPoolState.SubmitOutcome.Blocked(w3)) =
      s4.submit("c", CallPriority.Batch, allowWait = true, t0): @unchecked

    val (stopping, settledIds, pendingReap) = s5.sealShutdown
    assert(settledIds.toSet == Set(w1, w2, w3))
    assert(pendingReap == Set(slot(0)))
    assert(stopping.pendingCount == 0 && stopping.waitingCount == 0)

    assert(
      stopping.submit("d", CallPriority.Batch, allowWait = true, t0)._2 ==
        ManagedPoolState.SubmitOutcome.Rejected(ManagedPoolError.Stopping)
    )
    assert(
      stopping.offerReady(slot(0), SessionGeneration.initial.next, readySupervisor(t0), t0) ==
        stopping
    )
    val stopped = stopping.sessionRetiredCleanly(slot(0), WorkerSupervisor.init())
    assert(stopped.phase == PoolPhase.Stopped)
  }

  "J215-C9: markRunning advances supervisor to Busy, finishRunning returns to Ready, and sessionRetiredCleanly rejects busy/reserved slots" in {
    val t0 = WorkerTime.ofMillis(0L)
    val s0 =
      keyedState(t0).offerReady(slot(0), SessionGeneration.initial.next, readySupervisor(t0), t0)
    val (s1, ManagedPoolState.SubmitOutcome.Admitted(w1)) =
      s0.submit("atlas", CallPriority.Batch, allowWait = false, t0): @unchecked
    val (s2, Some(res1)) = s1.reserveNext: @unchecked

    // Retiring a Reserved slot is rejected without dropping the reservation or work record.
    assert(s2.sessionRetiredCleanly(slot(0), WorkerSupervisor.init()) == s2)

    val running = s2.markRunning(res1.id, t0)
    running.phase match
      case open: PoolPhase.Open[?] =>
        open.lanes(0) match
          case Lane.Member(sup, _, SlotActivity.Running(wid, _)) =>
            assert(wid == w1)
            assert(sup.state.isInstanceOf[SupervisorState.Busy])
          case other => fail(s"expected Busy Running lane, got $other")
      case other => fail(s"expected Open, got $other")

    // Retiring a Running slot is rejected without dropping active work.
    assert(running.sessionRetiredCleanly(slot(0), WorkerSupervisor.init()) == running)

    val finished = running.finishRunning(w1, WorkerTime.ofMillis(5L))
    finished.phase match
      case open: PoolPhase.Open[?] =>
        open.lanes(0) match
          case Lane.Member(sup, _, _: SlotActivity.Ready) =>
            assert(sup.state.isInstanceOf[SupervisorState.Ready])
          case other => fail(s"expected Ready lane after finishRunning, got $other")
        assert(open.work.isEmpty && open.reservations.isEmpty)
      case other => fail(s"expected Open, got $other")

    // Compile-negative check: impossible state contradictions cannot compile (J215-1 / J215-C9).
    import scala.compiletime.testing.typeChecks
    assert(
      !typeChecks(
        """Lane.Member(WorkerSupervisor.init(), WorkerTime.ofMillis(0L), ResizePhase.Steady(None))"""
      )
    )
    assert(!typeChecks("""PoolPhase.Stopped(Set.empty)"""))
  }
end ManagedPoolStateTest

class ManagedPoolStateLaws extends PropertyTest[Any]:
  import ManagedPoolStateFixtures.*
  override def numSamples = 150
  override def nonRandomSeed = 616L

  "property: generated transition sequences preserve bounds, derived membership, and key fencing" -
    forAll(Gen.long) { seedInit =>
      val t0 = WorkerTime.ofMillis(0L)
      var state =
        keyedState(t0).offerReady(slot(0), SessionGeneration.initial.next, readySupervisor(t0), t0)
      var activeIds = Vector.empty[WorkId]
      var rng = seedInit
      var tick = 1L

      for _ <- 0 until 24 do
        rng = rng * 6364136223846793005L + 1442695040888963407L
        val op = math.floorMod((rng >>> 32).toInt, 8)
        val now = WorkerTime.ofMillis(tick)
        tick += 1L
        op match
          case 0 =>
            val (next, out) = state.submit("atlas", CallPriority.Batch, allowWait = true, now)
            state = next
            out match
              case ManagedPoolState.SubmitOutcome.Admitted(id) => activeIds :+= id
              case ManagedPoolState.SubmitOutcome.Blocked(id) => activeIds :+= id
              case _ => ()
          case 1 =>
            val (next, out) = state.submit("luna", CallPriority.Interactive, allowWait = true, now)
            state = next
            out match
              case ManagedPoolState.SubmitOutcome.Admitted(id) => activeIds :+= id
              case ManagedPoolState.SubmitOutcome.Blocked(id) => activeIds :+= id
              case _ => ()
          case 2 =>
            val (next, resOpt) = state.reserveNext
            state = resOpt.fold(next)(r => next.markRunning(r.id, now))
          case 3 =>
            state.phase match
              case open: PoolPhase.Open[?] =>
                open.work.values
                  .collectFirst { case PureWorkItem(id, _, _, _: WorkState.Running) => id }
                  .foreach { wid =>
                    state = state.finishRunning(wid, now)
                    state = state.offerReady(
                      slot(0),
                      SessionGeneration.initial.next,
                      readySupervisor(now),
                      now
                    )
                  }
              case _ => ()
          case 4 =>
            state = state.beginGrowth(slot(1))
          case 5 =>
            state = state.publishGrowth(
              slot(1),
              SessionGeneration.initial.next,
              readySupervisor(now),
              now
            )
          case 6 =>
            activeIds.headOption.foreach { wid =>
              state = state.removePendingOrWaiter(wid, now)
              activeIds = activeIds.drop(1)
            }
          case _ =>
            state = state.beginRetirement(slot(1), RetirePhase.SlotOnly, now)
        end match

        assert(state.pendingCount >= 0 && state.pendingCount <= state.limits.pending)
        assert(state.waitingCount >= 0 && state.waitingCount <= state.limits.waiters)
        state.phase match
          case open: PoolPhase.Open[?] =>
            val memberCount = open.lanes.count(_.isInstanceOf[Lane.Member])
            assert(
              memberCount >= state.sizing.minimum.value && memberCount <= state.sizing.maximum.value
            )
            assert(state.publishedMembership.exists(_.slots.length == memberCount))
            // Supervisor / activity agreement invariant (J215-C9).
            open.lanes.foreach {
              case Lane.Member(sup, _, SlotActivity.Running(_, _)) =>
                assert(sup.state.isInstanceOf[SupervisorState.Busy])
              case Lane.Member(sup, _, SlotActivity.Ready(_)) =>
                assert(sup.state.isInstanceOf[SupervisorState.Ready])
              case Lane.Member(sup, _, SlotActivity.Reserved(_)) =>
                assert(sup.state.isInstanceOf[SupervisorState.Ready])
              case _ => ()
            }
            // Reservation bijection invariant (J215-C9).
            val laneResIds = open.lanes.collect {
              case Lane.Member(_, _, SlotActivity.Reserved(rid)) => rid
            }.toSet
            val workResIds = open.work.values.collect {
              case PureWorkItem(_, _, _, WorkState.Reserved(rid, _)) => rid
            }.toSet
            assert(open.reservations.keySet == laneResIds && laneResIds == workResIds)
            // Running work ownership bijection (J215-C9).
            val laneRunningIds = open.lanes.collect {
              case Lane.Member(_, _, SlotActivity.Running(wid, _)) => wid
            }.toSet
            val workRunningIds = open.work.values.collect {
              case PureWorkItem(id, _, _, _: WorkState.Running) => id
            }.toSet
            assert(laneRunningIds == workRunningIds)
            val runningOrReservedKeys = open.lanes.collect {
              case Lane.Member(_, _, SlotActivity.Running(wid, _)) => open.work.get(wid).map(_.key)
              case Lane.Member(_, _, SlotActivity.Reserved(rid)) =>
                open.reservations.get(rid).flatMap(r => open.work.get(r.workId)).map(_.key)
            }.flatten
            assert(runningOrReservedKeys.distinct.length == runningOrReservedKeys.length)
          case _ => ()
        end match
      end for
    }
end ManagedPoolStateLaws
