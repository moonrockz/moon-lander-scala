package moonrockz.lander.actors

import kyo.test.*
import kyo.test.prop.*
import scala.compiletime.testing.typeChecks

class QueueLimitsTest extends Test[Any]:
  "R551 callers cannot bypass the parser with a tuple or a derived product mirror" in {
    assert(!typeChecks("""val limits: QueueLimits = (0, -1)"""))
    assert(
      !typeChecks("""summon[scala.deriving.Mirror.ProductOf[QueueLimits]].fromProduct((0, -1))""")
    )
  }

  "R551 bounds are independently positive and require no upfront allocation" in {
    List(Int.MinValue, -1, 0).foreach { n =>
      assert(QueueLimits.of(n, 1).failure.contains(InvalidQueueLimits.Pending(n)))
      assert(QueueLimits.of(1, n).failure.contains(InvalidQueueLimits.Waiters(n)))
    }
    List(1, 2, Int.MaxValue).foreach { n =>
      assert(QueueLimits.of(n, 1).exists(_.pending == n))
      assert(QueueLimits.of(1, n).exists(_.waiters == n))
    }
  }
end QueueLimitsTest

class QueueLimitsLaws extends PropertyTest[Any]:
  override def numSamples = 150
  override def nonRandomSeed = 552L
  "R551 changing one bound preserves the other" - forAll(Gen.int) { n =>
    val limit = (n & Int.MaxValue).max(1)
    assert(QueueLimits.of(limit, 1).exists(q => q.pending == limit && q.waiters == 1))
    assert(QueueLimits.of(1, limit).exists(q => q.pending == 1 && q.waiters == limit))
  }
