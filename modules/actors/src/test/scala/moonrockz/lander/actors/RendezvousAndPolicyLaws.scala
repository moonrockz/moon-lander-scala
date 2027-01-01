package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must
import scala.compiletime.testing.typeChecks

class RendezvousAndPolicyTest extends Test[Any]:
  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def slot(n: Int): SlotId = must(SlotId.of(n))

  "compile-negative: opaque domain roles cannot accept raw primitives or be swapped" in {
    assert(!typeChecks("""val s: SlotId = 0"""))
    assert(!typeChecks("""val c: CallId = 1L"""))
    assert(!typeChecks("""val r: RestartCount = 1"""))
    assert(!typeChecks("""val h: KeyHash = 42L"""))
    assert(!typeChecks("""val sc: RendezvousScore = 42L"""))
    assert(!typeChecks("""val rev: MembershipRevision = 0L"""))
    assert(!typeChecks("""val tg: TimerGeneration = 0L"""))
    assert(!typeChecks("""val t: WorkerTime = 10L"""))
    assert(!typeChecks("""val n: ServiceName = "analysis""""))
    // Swapping WorkerTime for KeyHash or TimerGeneration must not compile (J215-10).
    assert(!typeChecks("""Rendezvous.score(WorkerTime.ofMillis(17L), SlotId.first)"""))
    assert(!typeChecks("""Rendezvous.score(17L, SlotId.first)"""))
    assert(!typeChecks("""val tg: TimerGeneration = WorkerTime.ofMillis(17L)"""))
    // WorkerSpec is not a case class with positional unapply (J215-12).
    assert(!typeChecks("""val WorkerSpec(_, _, _, _, _) = WorkerSpec.default"""))
    // Plain-type and unchecked construction bypasses must not compile (J215-C11).
    val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30)))
    assert(
      !typeChecks("""policy.canGrow(-1, WorkerTime.ofMillis(0L), WorkerTime.ofMillis(0L), None)""")
    )
    assert(
      !typeChecks(
        """policy.canRetire(65, WorkerTime.ofMillis(0L), WorkerTime.ofMillis(0L), None)"""
      )
    )
    assert(!typeChecks("""policy.nextChange(WorkerTime.ofMillis(0L), None, growing = true)"""))
    assert(!typeChecks("""Membership.fromDistinctNonEmpty(Vector.empty)"""))
    assert(
      !typeChecks(
        """ServiceError.DuplicatePool.create(must(ServiceName.parse("a")), must(ServiceName.parse("a")))"""
      )
    )
    // Checked DuplicatePool factory refuses identical service names (J215-C11).
    val a = must(ServiceName.parse("alpha"))
    val b = must(ServiceName.parse("beta"))
    assert(ServiceError.DuplicatePool.reject(a, a).isEmpty)
    assert(ServiceError.DuplicatePool.reject(a, b).isDefined)
  }

  "worker limits reject invalid inputs and saturate monotonic counters safely" in {
    assert(CallId.of(0L).isFailure && CallId.of(-5L).isFailure)
    assert(must(CallId.of(1L)) == CallId.first)
    assert(must(CallId.of(Long.MaxValue)).next == CallId.first)
    assert(RestartCount.of(0).isFailure && RestartCount.of(-1).isFailure)
    val limit = ms(10)
    val count = must(RestartCount.of(1))
    assert(
      RestartBudget
        .of(count, limit, Vector.empty)
        .failure
        .contains(WorkerConfigError.EmptyBackoffSchedule)
    )
    val budget = must(RestartBudget.of(count, limit, Vector(limit)))
    assert(budget.backoffFor(must(RestartCount.of(3))) == limit)

    // Saturation at Long.MaxValue prevents negative wrap (J215-10).
    assert(MembershipRevision.fromNonNegative(Long.MaxValue).next.value == Long.MaxValue)
    assert(WorkerTime.ofMillis(Long.MaxValue - 1L).plus(ms(10)).toMillis == Long.MaxValue)
    // Overflow-safe remainingUntil across full Long range (J215-10).
    assert(
      WorkerTime.ofMillis(Long.MinValue).remainingUntil(WorkerTime.ofMillis(Long.MaxValue)) ==
        Long.MaxValue.millis
    )
    assert(
      WorkerTime.ofMillis(100L).remainingUntil(WorkerTime.ofMillis(50L)) == Duration.Zero
    )
  }

  "growth must separate keys and cannot split a hash collision" in {
    val delay = ms(1)
    val policy = must(ElasticPolicy.of(size(1), size(2), delay, delay, delay))
    val owner = slot(0)
    val candidate = slot(1)
    val luna = KeyHash.of(0xb1ba25adf2988067L)
    val atlas = KeyHash.of(0x890c8c80c57b984cL)
    val otherAtlasSide = KeyHash.of(0x404dab3852af2839L)

    assert(Rendezvous.candidateWins(atlas, candidate, owner))
    assert(!Rendezvous.candidateWins(luna, candidate, owner))
    assert(policy.separates(candidate, owner, atlas, luna))
    assert(policy.separates(candidate, owner, luna, atlas))
    assert(!policy.separates(candidate, owner, atlas, atlas))
    assert(!policy.separates(candidate, owner, atlas, otherAtlasSide))
  }

  "a resize requires both elapsed time and room within the bounds" in {
    val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30)))
    val since = WorkerTime.ofMillis(100L)
    val resizedAt = Some(WorkerTime.ofMillis(95L))

    assert(policy.nextChange(since, None, ResizeDirection.Grow) == WorkerTime.ofMillis(110L))
    assert(policy.nextChange(since, resizedAt, ResizeDirection.Grow) == WorkerTime.ofMillis(115L))
    assert(policy.nextChange(since, resizedAt, ResizeDirection.Retire) == WorkerTime.ofMillis(130L))

    val recent = Some(WorkerTime.ofMillis(111L))
    assert(!policy.canRetire(size(2), WorkerTime.ofMillis(130L), since, recent))
    assert(policy.canRetire(size(2), WorkerTime.ofMillis(131L), since, recent))
    assert(
      policy.nextChange(WorkerTime.ofMillis(Long.MaxValue - 1L), resizedAt, ResizeDirection.Grow) ==
        WorkerTime.ofMillis(Long.MaxValue)
    )
    for t <- List(99L, 109L, 110L, 114L, 115L, 129L, 130L) do
      val now = WorkerTime.ofMillis(t)
      assert(policy.canGrow(size(1), now, since, None) == (t >= 110L))
      assert(policy.canGrow(size(1), now, since, resizedAt) == (t >= 115L))
      assert(!policy.canGrow(size(2), now, since, resizedAt))
      assert(policy.canRetire(size(2), now, since, resizedAt) == (t >= 130L))
      assert(!policy.canRetire(size(1), now, since, resizedAt))
  }

  "ServiceName.parse checks empty, length, first letter, allowed characters, and case sensitivity" in {
    val ok = must(ServiceName.parse("analysis.v2_main-1"))
    assert(ok.value == "analysis.v2_main-1")
    val upper = must(ServiceName.parse("Analysis.v2_main-1"))
    assert(ok != upper)
    val maxOk = must(ServiceName.parse("a" + ("b" * 127)))
    assert(maxOk.value.length == 128)

    assert(
      ServiceName.parse("").failure match
        case Maybe.Present(InvalidServiceName("", ServiceNameRule.Empty)) => true
        case _ => false
    )
    val tooLong = "a" + ("b" * 128)
    assert(
      ServiceName.parse(tooLong).failure match
        case Maybe.Present(InvalidServiceName(in, ServiceNameRule.TooLong)) => in == tooLong
        case _ => false
    )
    assert(
      ServiceName.parse("9analysis").failure match
        case Maybe.Present(InvalidServiceName("9analysis", ServiceNameRule.FirstNotLetter(cp))) =>
          cp == CodePoint.fromChar('9')
        case _ => false
    )
    assert(
      ServiceName.parse("bad/name").failure match
        case Maybe.Present(
              InvalidServiceName("bad/name", ServiceNameRule.InvalidCharacter(cp))
            ) =>
          cp == CodePoint.fromChar('/')
        case _ => false
    )
  }

  "WorkerSpec with* builders update single fields cleanly" in {
    val custom = WorkerSpec.default
      .withRestartPolicy(RestartPolicy.Temporary)
      .withCallTimeout(ms(50))
      .withIdleTimeout(ms(200))
      .withStopGrace(ms(15))
    assert(custom.restartPolicy == RestartPolicy.Temporary)
    assert(custom.callTimeout == ms(50))
    assert(custom.idleTimeout == ms(200))
    assert(custom.stopGrace == ms(15))
    assert(custom.restartBudget == RestartBudget.default)
  }
end RendezvousAndPolicyTest

class RendezvousAndPolicyLaws extends PropertyTest[Any]:
  override def numSamples = 150
  override def nonRandomSeed = 615L

  "SlotId accepts exactly 0..63" - forAll(Gen.int) { raw =>
    val n = (raw % 90) - 10
    assert(SlotId.of(n).isSuccess == (n >= 0 && n < 64))
  }

  "Membership selection is order-invariant across permutations" - forAll(Gen.long, Gen.int) {
    (bits, rawCount) =>
      val count = (rawCount & 7) + 1
      val slots = Vector.tabulate(count)(i => must(SlotId.of((i * 7) % 64)))
      val forward = must(Membership.of(slots))
      val reversed = must(Membership.of(slots.reverse))
      val rotated = must(Membership.of(slots.drop(1) :+ slots.head))
      val hash = KeyHash.of(bits)
      val chosen = forward.select(hash)
      assert(reversed.select(hash) == chosen && rotated.select(hash) == chosen)
  }

  "WorkerTime.remainingUntil is never negative and matches exact difference when in range" -
    forAll(Gen.long, Gen.long) { (rawA, rawB) =>
      val a = rawA % 1_000_000L
      val b = rawB % 1_000_000L
      val rem = WorkerTime.ofMillis(a).remainingUntil(WorkerTime.ofMillis(b))
      if b <= a then assert(rem == Duration.Zero)
      else assert(rem == (b - a).millis)
    }
end RendezvousAndPolicyLaws
