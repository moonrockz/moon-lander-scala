package moonrockz.lander.actors.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must
import scala.compiletime.testing.typeChecks

/** Black-box public contract for checked elastic limits and portable rendezvous placement (R614,
  * R615).
  */
abstract class RendezvousAndPolicyContract extends Test[Any]:

  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def slot(n: Int): SlotId = must(SlotId.of(n))

  "R614 Invalid limits: elastic bounds use checked sizes and positive durations" in {
    val low = size(1)
    val high = size(64)
    val threshold = ms(1)
    val cooldown = ms(2)
    val idle = ms(Int.MaxValue)
    val policy = must(ElasticPolicy.of(low, high, threshold, cooldown, idle))
    val elastic: PoolSizing = PoolSizing.Elastic(policy)
    val fixed: PoolSizing = PoolSizing.Fixed(high)
    val equal = must(ElasticPolicy.of(low, low, threshold, cooldown, idle))
    val inverted = ElasticPolicy.of(high, low, threshold, cooldown, idle)

    assert(elastic.minimum == low && elastic.maximum == high)
    assert(policy.threshold == threshold && policy.cooldown == cooldown && policy.idle == idle)
    assert(fixed.minimum == high && fixed.maximum == high)
    assert(equal.minimum == equal.maximum)
    assert(
      inverted.failure match
        case Maybe.Present(ElasticPolicyError.InvertedBounds(min, max)) =>
          min == high && max == low
        case _ => false
    )
    assert(PoolSize.of(0).isFailure && PoolSize.of(65).isFailure)
    assert(TimeLimit.ofMillis(0).isFailure && TimeLimit.ofMillis(-1).isFailure)
  }

  "R615 Invalid slot and membership snapshot rejected" in {
    assert(
      SlotId.of(-1).failure match
        case Maybe.Present(ElasticPolicyError.InvalidSlot(-1)) => true
        case _ => false
    )
    assert(
      SlotId.of(64).failure match
        case Maybe.Present(ElasticPolicyError.InvalidSlot(64)) => true
        case _ => false
    )
    val first = slot(0)
    val last = slot(63)
    val membership = must(Membership.of(Vector(first, last)))
    assert(membership.slots == Vector(first, last))
    assert(must(Membership.of(Vector(last))).select(KeyHash.of(0L)) == last)
    assert(Membership.of(Vector.empty).failure.contains(ElasticPolicyError.EmptyMembership))
    assert(
      Membership.of(Vector(last, first, last)).failure match
        case Maybe.Present(ElasticPolicyError.DuplicateSlot(dup)) => dup == last
        case _ => false
    )
  }

  "R615 Portable selection: rendezvous scores match UTF-8 FNV-1a vectors and unsigned ordering" in {
    val zero = slot(0)
    val one = slot(1)
    val forward = must(Membership.of(Vector(zero, one)))
    val reversed = must(Membership.of(Vector(one, zero)))
    val luna = KeyHash.fnv1a64("luna")
    val atlas = KeyHash.fnv1a64("atlas")
    val zeroKey = KeyHash.of(0L)
    val highBitKey = KeyHash.of(0x8000000000000000L)

    // Verify UTF-8 FNV-1a 64-bit hashes match the exact pinned MoonBit fixture constants (J215-C13).
    assert(luna == KeyHash.of(0xb1ba25adf2988067L))
    assert(atlas == KeyHash.of(0x890c8c80c57b984cL))
    assert(Rendezvous.score(luna, zero).bits == 0x311ec1a0209eba1fL)
    assert(Rendezvous.score(luna, one).bits == 0x2f480aca9b514020L)
    assert(Rendezvous.score(atlas, zero).bits == 0xdc8f499e6c01e756L)
    assert(Rendezvous.score(atlas, one).bits == 0xf9538e9f24e986e1L)
    assert(forward.select(luna) == zero && reversed.select(luna) == zero)
    assert(forward.select(atlas) == one && reversed.select(atlas) == one)

    // High bit set on zero's score vs clear on one's score proves unsigned 64-bit comparison.
    assert(Rendezvous.score(zeroKey, zero).bits == 0xe220a8397b1dcdafL)
    assert(Rendezvous.score(zeroKey, one).bits == 0x6e789e6aa1b965f4L)
    assert(forward.select(zeroKey) == zero && reversed.select(zeroKey) == zero)
    assert(forward.select(highBitKey) == one && reversed.select(highBitKey) == one)

    // Equal-score tie favors the lower stable SlotId.
    val low = slot(1)
    val high = slot(63)
    val tied = Rendezvous.score(zeroKey, low)
    assert(Rendezvous.outranks(tied, low, tied, high))
    assert(!Rendezvous.outranks(tied, high, tied, low))
  }

  "R615 Addition and removal: order-invariant and only the joining slot wins moved keys" in {
    // 1,008 deterministic keys across sparse memberships through all 64 slots (matches upstream).
    var seed = 0xabad1deaL
    var moved = 0
    var stayed = 0
    var slots = Vector(slot(0))
    for n <- 1 until 64 do
      val before = must(Membership.of(slots))
      val joining = slot((n * 37) % 64)
      val nextSlots = slots :+ joining
      val after = must(Membership.of(nextSlots))
      val restored = must(Membership.of(slots.reverse))
      val reversed = must(Membership.of(joining +: slots.reverse))
      for _ <- 0 until 16 do
        seed = seed * 6364136223846793005L + 1442695040888963407L
        val hash = KeyHash.of(seed)
        val oldOwner = before.select(hash)
        val newOwner = after.select(hash)
        assert(reversed.select(hash) == newOwner)
        assert(restored.select(hash) == oldOwner)
        if oldOwner != newOwner then
          assert(newOwner == joining)
          moved += 1
        else stayed += 1
      slots = nextSlots
    end for
    assert(moved > 0 && stayed > 0)
  }

  "R614 R615 R619 consumer boundary: private diagnostic and policy constructors do not compile" in {
    assert(!typeChecks("""new ElasticPolicyError.InvertedBounds(size(1), size(2))"""))
    assert(!typeChecks("""new ElasticPolicyError.InvalidSlot(0)"""))
    assert(!typeChecks("""new ElasticPolicyError.DuplicateSlot(slot(0))"""))
    assert(!typeChecks("""new WorkerConfigError.InvalidRestartCount(1)"""))
    assert(!typeChecks("""new WorkerConfigError.InvalidCallId(1L)"""))
    assert(!typeChecks("""new InvalidServiceName("ok", ServiceNameRule.Empty)"""))
    assert(!typeChecks("""new ServiceError.DuplicateService(must(ServiceName.parse("a")))"""))
    assert(
      !typeChecks(
        """new ServiceError.DuplicatePool(must(ServiceName.parse("a")), must(ServiceName.parse("b")))"""
      )
    )
    assert(!typeChecks("""new ServiceError.UnknownService(must(ServiceName.parse("a")))"""))
    assert(!typeChecks("""val s: RendezvousScore = 0L"""))
    assert(!typeChecks("""val h: KeyHash = WorkerTime.ofMillis(1L)"""))
    assert(
      !typeChecks(
        """ServiceError.DuplicatePool.create(must(ServiceName.parse("a")), must(ServiceName.parse("a")))"""
      )
    )
  }
end RendezvousAndPolicyContract
