package moonrockz.lander.actors

import kyo.test.*
import kyo.test.prop.*
import GatherEvent.*
import GatherAction.*
import CompletionPolicy.*
import GatherStatus.*

class GatherStateTest extends Test[Any]:
  private def id(s: String) = BranchId.parse(s).getOrElse(sys.error("id"))
  private val a = id("a")
  private val b = id("b")
  private val c = id("c")
  private val d = id("d")
  private def plan(policy: CompletionPolicy, limit: Int, ids: Vector[BranchId] = Vector(a, b, c)) =
    GatherState
      .create[String, Int](ids, policy, FanOutLimit.of(limit).getOrElse(sys.error("limit")))
      .getOrElse(sys.error("plan"))
  private def quorum(k: Int) = Quorum(QuorumCount.of(k).getOrElse(sys.error("quorum")))

  "R554 BranchId::parse checks empty, length limit and control characters" in {
    import BranchIdRule.*
    for s <- List("a", "x" * 128, "urn:mc:ws:alpha-1/main") do assert(id(s).text == s)
    for (s, rule) <- List(
        "" -> Empty,
        ("x" * 129) -> TooLong,
        "bad\nname" -> ControlCharacter('\n'),
        "bad\u007fname" -> ControlCharacter(127.toChar),
        0xd800.toChar.toString -> InvalidUnicode
      )
    do assert(BranchId.parse(s).failure.contains(CoordinationError.InvalidBranchId(s, rule)))
  }

  "R554 FanOutLimit and QuorumCount check positive boundaries" in {
    assert(FanOutLimit.of(1).exists(_.value == 1) && QuorumCount.of(1).exists(_.value == 1))
    for n <- List(0, -3) do
      assert(FanOutLimit.of(n).failure.contains(CoordinationError.NonPositiveFanOutLimit(n)))
    for n <- List(0, -1) do
      assert(QuorumCount.of(n).failure.contains(CoordinationError.NonPositiveQuorum(n)))
  }

  "R554 GatherState rejects empty branches, duplicates, and oversized quorum" in {
    val ids = Vector(id("alpha"), id("beta"))
    val k = QuorumCount.of(3).getOrElse(fail("count"))
    val two = FanOutLimit.of(2).getOrElse(fail("limit"))
    def create(input: Vector[BranchId], p: CompletionPolicy) =
      GatherState.create[String, Int](input, p, two)
    assert(create(Vector.empty, All).failure.contains(CoordinationError.EmptyBranches))
    assert(
      create(ids :+ ids.head, All).failure.contains(CoordinationError.DuplicateBranch(ids.head))
    )
    assert(create(ids, Quorum(k)).failure.contains(CoordinationError.QuorumExceedsBranches(k, 2)))
  }

  "R558 Replay a late result" in {
    val initial = plan(All, 2)
    val (s1, start) = initial.step(Start)
    assert(
      !initial.isSettled && initial.report.status == Cancelled && start == Vector(
        Launch(a),
        Launch(b)
      )
    )
    assert(
      s1.step(BranchSucceeded(c, 99))._2.isEmpty && s1.step(BranchFailed(d, "unknown"))._2.isEmpty
    )
    val (s2, more) = s1.step(BranchSucceeded(b, 20))
    val (s3, none) = s2.step(BranchSucceeded(c, 30))
    val (s4, done) = s3.step(BranchSucceeded(a, 10))
    assert(more == Vector(Launch(c)) && none.isEmpty && done == Vector(Complete(Satisfied)))
    assert(
      s4.isSettled && s4.report.isSatisfied && s4.report.succeeded == Vector(
        a -> 10,
        b -> 20,
        c -> 30
      )
    )
    val (failed, actions) = s1.step(BranchFailed(a, "boom"))
    assert(actions == Vector(CancelActive(Vector(b)), Complete(Failed)))
    assert(
      failed.report.status == Failed && failed.report.entries == Vector(
        BranchEntry(a, BranchOutcome.Failed("boom")),
        BranchEntry(b, BranchOutcome.Cancelled),
        BranchEntry(c, BranchOutcome.Cancelled)
      )
    )
    val (late, ignored) = failed.step(BranchSucceeded(b, 99))
    assert(ignored.isEmpty && failed.report == late.report)
  }

  "R557 reverse completions still project the first submitted success" in {
    val ids = Vector(a, b, c, d)
    val start = plan(All, 4, ids).step(Start)._1
    val finalState = ids.zip(Vector(1, 2, 3, 4)).reverse.foldLeft(start) { case (s, (key, n)) =>
      s.step(BranchSucceeded(key, n))._1
    }
    assert(finalState.report.firstSuccess.contains(a -> 1))
    assert(finalState.report.succeeded == Vector(a -> 1, b -> 2, c -> 3, d -> 4))
  }

  "R555 cancellation requests follow input order after a refill" in {
    val ids = Vector("z", "b", "g", "a", "w", "x", "c", "r").map(id)
    val state = plan(FirstSuccessful, 6, ids).step(Start)._1
    val (refilled, more) = state.step(BranchFailed(ids(2), "offline"))
    val (_, actions) = refilled.step(BranchSucceeded(ids(4), 42))
    assert(more == Vector(Launch(ids(6))))
    assert(
      actions == Vector(CancelActive(Vector("z", "b", "a", "x", "c").map(id)), Complete(Satisfied))
    )
  }

  "R555 FirstSuccessful cancels slow branches on first success" in {
    val state = plan(FirstSuccessful, 3).step(Start)._1
    val (won, actions) = state.step(BranchSucceeded(b, 42))
    assert(
      actions == Vector(CancelActive(Vector(a, c)), Complete(Satisfied)) && won.report.firstSuccess
        .contains(b -> 42)
    )
    val (one, x) = state.step(BranchFailed(a, "e0"))
    val (two, y) = one.step(BranchFailed(b, "e1"))
    val (three, z) = two.step(BranchFailed(c, "e2"))
    assert(x.isEmpty && y.isEmpty && z == Vector(Complete(Failed)) && three.report.status == Failed)
  }

  "R555 Quorum settles on k successes and fails early when unreachable" in {
    val state = plan(quorum(3), 4, Vector(a, b, c, d)).step(Start)._1
    val (one, x) = state.step(BranchFailed(a, "f0"))
    val (lost, y) = one.step(BranchFailed(b, "f1"))
    assert(
      x.isEmpty && y == Vector(
        CancelActive(Vector(c, d)),
        Complete(Failed)
      ) && lost.report.status == Failed
    )
    val (won, z) = state
      .step(BranchSucceeded(d, 4))
      ._1
      .step(BranchSucceeded(a, 1))
      ._1
      .step(BranchSucceeded(c, 3))
    assert(
      z == Vector(CancelActive(Vector(b)), Complete(Satisfied)) && won.report.succeeded == Vector(
        a -> 1,
        c -> 3,
        d -> 4
      )
    )
    val ids = Vector("alpha", "beta", "gamma").map(id)
    val (doc, actions) = plan(quorum(2), 3, ids)
      .step(Start)
      ._1
      .step(BranchSucceeded(ids(2), 3))
      ._1
      .step(BranchSucceeded(ids.head, 1))
    assert(actions == Vector(CancelActive(Vector(ids(1))), Complete(Satisfied)))
    assert(doc.report.succeeded == Vector(ids.head -> 1, ids(2) -> 3))
  }

  "R555 BestEffort returns partial successes on deadline" in {
    val (done, actions) = plan(BestEffort, 2, Vector(a, b, c, d))
      .step(Start)
      ._1
      .step(BranchSucceeded(a, 10))
      ._1
      .step(BranchFailed(b, "err"))
      ._1
      .step(DeadlineReached)
    assert(
      actions == Vector(CancelActive(Vector(c, d)), Complete(Satisfied)) && done.report.isSatisfied
    )
    assert(
      done.report.entries.map(_.outcome) == Vector(
        BranchOutcome.Succeeded(10),
        BranchOutcome.Failed("err"),
        BranchOutcome.Expired,
        BranchOutcome.Expired
      )
    )
  }

  "R558 active cancellation and prior expiry preserve the reason for settlement" in {
    val state = plan(FirstSuccessful, 2, Vector(a, b)).step(Start)._1
    val (cancel, actions) = state.step(CancelRequested)
    assert(
      cancel.report.status == Cancelled && actions == Vector(
        CancelActive(Vector(a, b)),
        Complete(Cancelled)
      )
    )
    val expired = state.step(BranchExpired(a))._1
    assert(expired.step(BranchCancelled(b))._1.report.status == Expired)
    assert(state.step(BranchCancelled(b))._1.step(BranchExpired(a))._1.report.status == Expired)
    assert(expired.step(BranchFailed(b, "broken"))._1.report.status == Failed)
    assert(
      state.step(BranchFailed(b, "broken"))._1.step(BranchExpired(a))._1.report.status == Failed
    )
  }
end GatherStateTest

class GatherStateLaws extends PropertyTest[Any]:
  override def nonRandomSeed = 558L
  override def numSamples = 200
  "R554 R558 each place is filled once and settled reports absorb late events" - forAll(Gen.int) {
    n =>
      val count = 1 + (n & 15)
      val width = 1 + ((n >>> 4) & 15)
      val ids = Vector.tabulate(count)(i => BranchId.parse(i.toString).getOrElse(fail("id")))
      val limit = FanOutLimit.of(width).getOrElse(fail("limit"))
      val initial = GatherState.create[String, Int](ids, All, limit).getOrElse(fail("plan"))
      val (state, actions) = initial.step(Start)
      assert(actions == ids.take(width).map(Launch(_)))
      val done = ids.zipWithIndex.foldLeft(state) { case (previous, (id, i)) =>
        val (next, more) = previous.step(BranchSucceeded(id, i))
        assert(more.collect { case Launch(x) => x } == ids.lift(i + width).toVector)
        val (same, ignored) = next.step(BranchFailed(id, "duplicate"))
        assert(ignored.isEmpty && same.report == next.report)
        next
      }
      assert(done.isSettled && done.report.succeeded == ids.zipWithIndex)
      assert(done.step(CancelRequested)._1.report == done.report)
  }
end GatherStateLaws
