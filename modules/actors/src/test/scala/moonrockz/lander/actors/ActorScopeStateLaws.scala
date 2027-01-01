package moonrockz.lander.actors

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

class ActorScopeStateLaws extends PropertyTest[Any]:
  private enum NameSlot derives CanEqual:
    case Alpha, Beta, Gamma

  private enum FaultKind derives CanEqual:
    case Primary0, Primary1, Primary2, Primary3

  private val slotNames: Map[NameSlot, ActorName] = Map(
    NameSlot.Alpha -> must(ActorName.parse("alpha")),
    NameSlot.Beta -> must(ActorName.parse("beta")),
    NameSlot.Gamma -> must(ActorName.parse("gamma"))
  )

  private enum Op:
    case Reserve(name: Option[NameSlot])
    case Release(slot: Int)
    case AddExit
    case RemoveExit(slot: Int)
    case Fail(fault: FaultKind)
    case BeginClose
    case FinishClose

  private val opGen: Gen[Op] = Gen.int.map { n =>
    val q = math.floorDiv(n, 11)
    math.floorMod(n, 11) match
      case 0 | 1 | 2 =>
        val slot = math.floorMod(q, 3) match
          case 0 => NameSlot.Alpha
          case 1 => NameSlot.Beta
          case _ => NameSlot.Gamma
        Op.Reserve(Some(slot))
      case 3 => Op.Reserve(None)
      case 4 | 5 => Op.Release(math.floorMod(q, 8))
      case 6 => Op.AddExit
      case 7 => Op.RemoveExit(math.floorMod(q, 6))
      case 8 =>
        val fault = math.floorMod(q, 4) match
          case 0 => FaultKind.Primary0
          case 1 => FaultKind.Primary1
          case 2 => FaultKind.Primary2
          case _ => FaultKind.Primary3
        Op.Fail(fault)
      case 9 => Op.BeginClose
      case _ => Op.FinishClose
    end match
  }

  private enum ScopeOracle derives CanEqual:
    case Open(members: Map[ActorAddress, Int], exits: Map[SubscriptionId, Int])
    case Failing(fault: FaultKind, members: Map[ActorAddress, Int], exits: Map[SubscriptionId, Int])
    case Closing(failure: Option[FaultKind], token: Int)
    case Closed(failure: Option[FaultKind])

  "R594 R595 R608 J213-5 J214-2 J214-C9 four-state ScopeState preserves bijection, first failure, immutable Closed, and guarded finishClose" -
    forAll(Gen.list(opGen)) { ops =>
      var state: ScopeState[Int, Int, Int] = ScopeState.open[Int, Int, Int]
      var oracle: ScopeOracle = ScopeOracle.Open(Map.empty, Map.empty)
      var nextToken = 1
      var addrHistory = Vector.empty[ActorAddress]
      var exitHistory = Vector.empty[SubscriptionId]
      val errors: Map[FaultKind, Throwable] = Map(
        FaultKind.Primary0 -> new RuntimeException("err-0"),
        FaultKind.Primary1 -> new RuntimeException("err-1"),
        FaultKind.Primary2 -> new RuntimeException("err-2"),
        FaultKind.Primary3 -> new RuntimeException("err-3")
      )
      def toScopeFailure(opt: Option[FaultKind]): ScopeFailure =
        opt.fold[ScopeFailure](ScopeFailure.None)(f => ScopeFailure.Failed(errors(f)))

      for op <- ops do
        op match
          case Op.Reserve(maybeSlot) =>
            val maybeName = maybeSlot.map(slotNames)
            val addr = ActorAddress.next(maybeName)
            val result = state.reserve(addr, addrHistory.size)
            oracle match
              case ScopeOracle.Open(members, exits) =>
                val expectedDuplicate =
                  maybeName.exists(n => members.keys.exists(_.name.contains(n)))
                if expectedDuplicate then
                  assert(result == Left(StartError.NameInUse(maybeName.get)))
                else
                  result match
                    case Right(next) =>
                      state = next
                      oracle = ScopeOracle.Open(members.updated(addr, addrHistory.size), exits)
                      addrHistory = addrHistory :+ addr
                    case Left(err) => fail(s"unexpected reserve failure: $err")
              case _ =>
                assert(result == Left(StartError.ScopeClosed))
            end match

          case Op.Release(slot) =>
            if addrHistory.nonEmpty then
              val victim = addrHistory(math.floorMod(slot, addrHistory.size))
              state = state.release(victim)
              oracle = oracle match
                case ScopeOracle.Open(members, exits) =>
                  ScopeOracle.Open(members - victim, exits)
                case ScopeOracle.Failing(f, members, exits) =>
                  ScopeOracle.Failing(f, members - victim, exits)
                case other => other

          case Op.AddExit =>
            val id = SubscriptionId.next()
            val result = state.addExit(id, exitHistory.size)
            oracle match
              case ScopeOracle.Open(members, exits) =>
                result match
                  case Right(next) =>
                    state = next
                    oracle = ScopeOracle.Open(members, exits.updated(id, exitHistory.size))
                    exitHistory = exitHistory :+ id
                  case Left(err) => fail(s"unexpected addExit failure: $err")
              case _ =>
                assert(result == Left(TopicError.ScopeClosed))

          case Op.RemoveExit(slot) =>
            if exitHistory.nonEmpty then
              val victim = exitHistory(math.floorMod(slot, exitHistory.size))
              state = state.removeExit(victim)
              oracle = oracle match
                case ScopeOracle.Open(members, exits) =>
                  ScopeOracle.Open(members, exits - victim)
                case ScopeOracle.Failing(f, members, exits) =>
                  ScopeOracle.Failing(f, members, exits - victim)
                case other => other

          case Op.Fail(fault) =>
            val err = errors(fault)
            val (next, stopped, detached, transition) = state.fail(err)
            oracle match
              case ScopeOracle.Open(members, exits) =>
                assert(transition == FailureTransition.FirstFailure)
                assert(stopped.toSet == members.values.toSet)
                assert(detached.toSet == exits.values.toSet)
                oracle = ScopeOracle.Failing(fault, members, Map.empty)
              case ScopeOracle.Failing(_, _, _) =>
                assert(transition == FailureTransition.AlreadyRecorded)
                assert(stopped.isEmpty && detached.isEmpty)
              case ScopeOracle.Closing(None, tok) =>
                assert(transition == FailureTransition.FirstFailure)
                assert(stopped.isEmpty && detached.isEmpty)
                oracle = ScopeOracle.Closing(Some(fault), tok)
              case ScopeOracle.Closing(Some(_), _) =>
                assert(transition == FailureTransition.AlreadyRecorded)
                assert(stopped.isEmpty && detached.isEmpty)
              case ScopeOracle.Closed(_) =>
                // Terminal Closed state is strictly immutable (J214-C9).
                assert(transition == FailureTransition.AlreadyRecorded)
                assert(stopped.isEmpty && detached.isEmpty)
                assert(next == state)
            end match
            state = next

          case Op.BeginClose =>
            val (next, action) = state.beginClose {
              val tok = nextToken
              nextToken += 1
              tok
            }
            oracle match
              case ScopeOracle.Open(members, exits) =>
                action match
                  case ScopeCloseAction.StartClosing(entries, exitList, tok) =>
                    assert(entries.toSet == members.values.toSet)
                    assert(exitList.toSet == exits.values.toSet)
                    oracle = ScopeOracle.Closing(None, tok)
                  case other => fail(s"expected StartClosing, got $other")
              case ScopeOracle.Failing(fault, members, exits) =>
                action match
                  case ScopeCloseAction.StartClosing(entries, exitList, tok) =>
                    assert(entries.toSet == members.values.toSet)
                    assert(exitList.toSet == exits.values.toSet)
                    oracle = ScopeOracle.Closing(Some(fault), tok)
                  case other => fail(s"expected StartClosing, got $other")
              case ScopeOracle.Closing(_, tok) =>
                assert(action == ScopeCloseAction.JoinClosing(tok))
              case ScopeOracle.Closed(failure) =>
                assert(action == ScopeCloseAction.AlreadyClosed(toScopeFailure(failure)))
            end match
            state = next

          case Op.FinishClose =>
            val res = state.finishClose
            oracle match
              case ScopeOracle.Closing(failure, _) =>
                res match
                  case Some((next, recorded)) =>
                    assert(recorded == toScopeFailure(failure))
                    oracle = ScopeOracle.Closed(failure)
                    state = next
                  case None => fail("expected Some from finishClose in Closing")
              case _ =>
                // Invalid finishClose outside Closing returns None without mutating state (J214-C9).
                assert(res.isEmpty)
        end match

        (state, oracle) match
          case (ScopeState.Open(reg, exits), ScopeOracle.Open(members, modelExits)) =>
            assert(reg.addresses == members.keySet)
            assert(exits == modelExits)
            assert(state.exitCount.value == modelExits.size)
            val expectedNames = members.keys.flatMap(a => a.name.map(_ -> a)).toMap
            assert(reg.reservedNames == expectedNames)
          case (
                ScopeState.Failing(cause, reg, exits),
                ScopeOracle.Failing(fault, members, modelExits)
              ) =>
            assert(cause eq errors(fault))
            assert(reg.addresses == members.keySet)
            assert(exits == modelExits)
            assert(state.exitCount.value == modelExits.size)
          case (ScopeState.Closing(failure, tok), ScopeOracle.Closing(modelFail, modelTok)) =>
            assert(tok == modelTok)
            assert(failure == toScopeFailure(modelFail))
            assert(state.exitCount == ActorCount.zero)
          case (ScopeState.Closed(failure), ScopeOracle.Closed(modelFail)) =>
            assert(failure == toScopeFailure(modelFail))
            assert(state.exitCount == ActorCount.zero)
          case other =>
            fail(s"state/oracle mismatch: $other")
        end match
      end for
    }

  "R608 R609 J214-C9 J214-C14 upgradeCleanupFailure upgrades only matching primary cause and never mutates Closed" in {
    val p1 = new IllegalStateException("p1")
    val p2 = new IllegalStateException("p2")
    val c1 = new IllegalArgumentException("c1")
    val limit = must(TimeLimit.ofMillis(50))
    val wrappedP1 = CleanupFailed(c1, Some(p1))
    val timedP1 = CleanupTimedOut(limit, Some(p1))
    val wrappedP2 = CleanupFailed(c1, Some(p2))
    val unwrapped = CleanupFailed(c1, None)

    val (failing, _, _, _) = ScopeState.open[Int, Int, Int].fail(p1)
    assert(failing.upgradeCleanupFailure(wrappedP2) == failing)
    assert(failing.upgradeCleanupFailure(unwrapped) == failing)
    assert(
      failing.upgradeCleanupFailure(wrappedP1).recordedFailure == ScopeFailure.Failed(wrappedP1)
    )

    val (closing, _) = failing.beginClose(1)
    assert(closing.upgradeCleanupFailure(timedP1).recordedFailure == ScopeFailure.Failed(timedP1))
    assert(closing.upgradeCleanupFailure(wrappedP2) == closing)

    val (closed, _) = closing.finishClose.get
    assert(closed.upgradeCleanupFailure(wrappedP1) == closed)
    assert(closed.fail(p2)._1 == closed)
  }

  "R595 stale release cannot drop a replacement actor's name reservation" in {
    val counter = must(ActorName.parse("counter"))
    val first = ActorAddress.next(Some(counter))
    val second = ActorAddress.next(Some(counter))
    val s1 = ScopeState.open[String, Unit, Unit].reserve(first, "first").toOption.get
    val s2 = s1.release(first)
    val s3 = s2.reserve(second, "second").toOption.get
    val s4 = s3.release(first)
    s4 match
      case ScopeState.Open(reg, _) =>
        assert(reg.ownerOf(counter).contains(second))
        assert(reg.contains(second) && !reg.contains(first))
      case other => fail(s"expected Open, got $other")
  }

  "R609 J214-4 CleanupOutcome preserves primary cause under cleanup failure and timeout" in {
    val primary = new IllegalStateException("primary")
    val cleanup = new IllegalArgumentException("cleanup")
    val limit = must(TimeLimit.ofMillis(50))

    assert(
      CleanupOutcome.resolve(ReceiveEnd.Finished(1), CleanupResult.Succeeded) == ReceiveEnd
        .Finished(1)
    )
    assert(
      CleanupOutcome.resolve(
        ReceiveEnd.MailboxClosed,
        CleanupResult.Succeeded
      ) == ReceiveEnd.MailboxClosed
    )
    assert(
      CleanupOutcome.resolve(ReceiveEnd.Cancelled, CleanupResult.Succeeded) == ReceiveEnd.Cancelled
    )
    assert(
      CleanupOutcome.resolve(ReceiveEnd.Failed(primary), CleanupResult.Succeeded) == ReceiveEnd
        .Failed(primary)
    )

    assert(
      CleanupOutcome.resolve(ReceiveEnd.Cancelled, CleanupResult.Failed(cleanup)) ==
        ReceiveEnd.Failed(CleanupFailed(cleanup, None))
    )
    assert(
      CleanupOutcome.resolve(ReceiveEnd.Failed(primary), CleanupResult.Failed(cleanup)) ==
        ReceiveEnd.Failed(CleanupFailed(cleanup, Some(primary)))
    )
    assert(
      CleanupOutcome.resolve(ReceiveEnd.Cancelled, CleanupResult.TimedOut(limit)) ==
        ReceiveEnd.Failed(CleanupTimedOut(limit, None))
    )
    assert(
      CleanupOutcome.resolve(ReceiveEnd.Failed(primary), CleanupResult.TimedOut(limit)) ==
        ReceiveEnd.Failed(CleanupTimedOut(limit, Some(primary)))
    )

    assert(CleanupOutcome.resolveInit(primary, CleanupResult.Succeeded) == primary)
    assert(
      CleanupOutcome.resolveInit(primary, CleanupResult.Failed(cleanup)) == CleanupFailed(
        cleanup,
        Some(primary)
      )
    )
    assert(
      CleanupOutcome.resolveInit(primary, CleanupResult.TimedOut(limit)) == CleanupTimedOut(
        limit,
        Some(primary)
      )
    )
  }

  "R594 J213-5 J214-C11 inconsistent ScopeState, LiveRegistry, or plain-int hook counts cannot compile" in {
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
    assert(!typeChecks("""
      val impl = new LocalActorScope.Impl(Actors, LocalActorScope.Hooks.none)
      moonrockz.lander.core.TimeLimit.ofMillis(impl.exitHookCount)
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

    assert(Announcement.Starting.commitStart == (Announcement.Announced, EventAction.EmitStarted))
    assert(Announcement.Announced.commitStart == (Announcement.Announced, EventAction.NoEvent))
    assert(
      Announcement.Announced.abort(AbortOrigin.ScopeClosed) == (
        Announcement.Announced,
        AbortResult.AlreadyAnnounced
      )
    )
    assert(Announcement.Announced.complete == (Announcement.Announced, EventAction.EmitEnded))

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
