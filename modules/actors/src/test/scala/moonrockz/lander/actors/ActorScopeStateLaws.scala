package moonrockz.lander.actors

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.testkit.must

class ActorScopeStateLaws extends PropertyTest[Any]:
  private val names = Vector("alpha", "beta", "gamma").map(t => must(ActorName.parse(t)))

  private enum Op:
    case Reserve(nameIndex: Option[Int])
    case Release(slot: Int)
    case Close

  private val opGen: Gen[Op] = Gen.int.map { n =>
    math.floorMod(n, 7) match
      case 0 | 1 | 2 => Op.Reserve(Some(math.floorMod(n / 7, 3)))
      case 3 => Op.Reserve(None)
      case 4 | 5 => Op.Release(math.floorMod(n / 7, 8))
      case _ => Op.Close
  }

  "R594 R595 J213-5 ScopeState preserves bijection between reserved names and live members" -
    forAll(Gen.list(opGen)) { ops =>
      var state: ScopeState[Int] = ScopeState.open[Int]
      var modelMembers = Map.empty[ActorAddress, Int]
      var closed = false
      var history = Vector.empty[ActorAddress]

      for op <- ops do
        op match
          case Op.Reserve(idx) =>
            val maybeName = idx.map(names)
            val addr = ActorAddress.next(maybeName)
            val expectedDuplicate =
              maybeName.exists(n => modelMembers.keys.exists(_.name.contains(n)))
            val result = state.reserve(addr, history.size)
            if closed then assert(result == Left(StartError.ScopeClosed))
            else if expectedDuplicate then
              assert(result == Left(StartError.NameInUse(maybeName.get)))
            else
              result match
                case Right(next) =>
                  state = next
                  modelMembers = modelMembers.updated(addr, history.size)
                  history = history :+ addr
                case Left(err) => fail(s"unexpected reserve failure: $err")
          case Op.Release(slot) =>
            if history.nonEmpty then
              val victim = history(math.floorMod(slot, history.size))
              state = state.release(victim)
              if !closed then modelMembers = modelMembers - victim
          case Op.Close =>
            val (next, captured) = state.close
            if closed then assert(captured.isEmpty)
            else assert(captured.toSet == modelMembers.values.toSet)
            state = next
            closed = true
            modelMembers = Map.empty
        end match

        state match
          case ScopeState.Closed =>
            assert(closed)
          case ScopeState.Open(reg) =>
            assert(!closed)
            assert(reg.addresses == modelMembers.keySet)
            val expectedNames =
              modelMembers.keys.flatMap(a => a.name.map(_ -> a)).toMap
            assert(reg.reservedNames == expectedNames)
            for (n, owner) <- reg.reservedNames do
              assert(reg.contains(owner) && owner.name.contains(n))
      end for
    }

  "R595 stale release cannot drop a replacement actor's name reservation" in {
    val counter = must(ActorName.parse("counter"))
    val first = ActorAddress.next(Some(counter))
    val second = ActorAddress.next(Some(counter))
    val s1 = ScopeState.open[String].reserve(first, "first").toOption.get
    val s2 = s1.release(first)
    val s3 = s2.reserve(second, "second").toOption.get
    val s4 = s3.release(first) // stale release of old address
    s4 match
      case ScopeState.Open(reg) =>
        assert(reg.ownerOf(counter).contains(second))
        assert(reg.contains(second) && !reg.contains(first))
      case ScopeState.Closed => fail("scope unexpectedly closed")
  }

  "R594 J213-5 inconsistent ScopeState or LiveRegistry cannot be constructed" in {
    import scala.compiletime.testing.typeChecks
    assert(!typeChecks("""
      val n = moonrockz.lander.testkit.must(ActorName.parse("a"))
      val a = ActorAddress.next(Some(n))
      ScopeState.Open(Map(n -> a), Map.empty[ActorAddress, Int])
    """))
    assert(!typeChecks("""
      val n = moonrockz.lander.testkit.must(ActorName.parse("a"))
      val a = ActorAddress.next(Some(n))
      new LiveRegistry[Int](Map.empty, Map(n -> a))
    """))
  }

  "R594 J213-6 SetupState freezes LIFO order once and rejects late registrations" -
    forAll(Gen.list(Gen.int)) { items =>
      val vec = items.toVector
      val (open, outcomes) =
        vec.foldLeft((SetupState.empty[Int, String], Vector.empty[RegistrationOutcome])) {
          case ((st, acc), n) =>
            val (next, out) = st.register(n)
            (next, acc :+ out)
        }
      assert(outcomes.forall(_ == RegistrationOutcome.Registered))
      val (withHandle, hOut) = open.beginAcquire("inflight-1")
      assert(hOut == RegistrationOutcome.Registered)
      val (frozen, snapshot) = withHandle.freeze
      assert(snapshot.contains((vec.reverse, Set("inflight-1"))))
      assert(frozen.freeze == (SetupState.Frozen, None))
      assert(frozen.register(99) == (SetupState.Frozen, RegistrationOutcome.AlreadyClosed))
      assert(frozen.beginAcquire("late") == (SetupState.Frozen, RegistrationOutcome.AlreadyClosed))
    }

  "R590 R594 J213-3 J213-C8 Announcement guarantees ordered pair or zero events with typed actions" in {
    import scala.compiletime.testing.typeChecks
    assert(!typeChecks("""Announcement.Starting.announce(true)"""))
    assert(!typeChecks("""val bad: LocalActorScope.BatchBudget = -1"""))

    // Normal start: Starting -> Announced (EmitStarted) -> complete (EmitEnded).
    assert(Announcement.Starting.commitStart == (Announcement.Announced, EventAction.EmitStarted))
    assert(Announcement.Announced.commitStart == (Announcement.Announced, EventAction.NoEvent))
    assert(
      Announcement.Announced.abort(AbortOrigin.ScopeClosed) == (
        Announcement.Announced,
        AbortResult.AlreadyAnnounced
      )
    )
    assert(Announcement.Announced.complete == (Announcement.Announced, EventAction.EmitEnded))

    // Aborted before handoff: neither Started nor Ended emitted.
    val aborted = Announcement.Aborted(AbortOrigin.ScopeClosed)
    assert(
      Announcement.Starting.abort(AbortOrigin.ScopeClosed) == (
        aborted,
        AbortResult.AbortedBeforeStart
      )
    )
    assert(aborted.commitStart == (aborted, EventAction.NoEvent))
    assert(aborted.complete == (aborted, EventAction.NoEvent))
    assert(
      Announcement.Starting.complete == (
        Announcement.Aborted(AbortOrigin.CallerCancelled),
        EventAction.NoEvent
      )
    )
  }
end ActorScopeStateLaws
