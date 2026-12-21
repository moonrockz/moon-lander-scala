package moonrockz.lander.actors

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit

class WorkLaws extends PropertyTest[Any]:
  "R90 R100 positive bounds and unsigned selection are exact" - forAll(Gen.int) { n =>
    assert(FanOutLimit.of(n).isSuccess == (n > 0))
    assert(QuorumCount.of(n).isSuccess == (n > 0))
    assert(PoolSize.of(n).isSuccess == (n >= 1 && n <= 64))
    val width = (n & 63) + 1
    val size = PoolSize.of(width).getOrElse(fail("size"))
    val hash = n.toLong * 2147483647L
    val expected = ((BigInt(hash) & ((BigInt(1) << 64) - 1)) % width).toInt
    assert(size.slot(hash) == expected)
  }

  "R97 capped doubling is monotone and a second count only shortens a schedule" - forAll(Gen.int) {
    n =>
      val first = TimeLimit.ofMillis((n & Int.MaxValue).max(1)).getOrElse(fail("first"))
      val cap = TimeLimit.ofMillis(Int.MaxValue).getOrElse(fail("maximum"))
      val a = MessageCount.of(5).getOrElse(fail("count"))
      val b = MessageCount.of(9).getOrElse(fail("count"))
      val delays =
        ActorSchedule.exponential(first, cap).upTo(a).upTo(b).delays.map(_.millis).toVector
      assert(
        delays == Vector.iterate(first.millis, 5)(x =>
          (x.toLong * 2).min(Int.MaxValue.toLong).toInt
        )
      )
  }
end WorkLaws

class ReductionLaws extends PropertyTest[kyo.Async]:
  import kyo.*
  "R91 R93 serial FirstSuccessful keeps exactly the first available row" - forAll(Gen.int) { mask =>
    val inputs = Vector.tabulate(8)(identity)
    val expected = inputs.find(i => (mask & (1 << i)) != 0)
    Abort
      .run[CoordinationError](
        Actors.mapReduce(inputs, FanOutLimit.one, CompletionPolicy.FirstSuccessful) { (_, i, _) =>
          if (mask & (1 << i)) == 0 then Result.fail[String, Int]("offline")
          else Result.succeed[String, Int](i)
        }(_.map(_._2))
      )
      .map { outcome =>
        val result = outcome.getOrElse(fail("valid plan rejected"))
        assert(result.reduced == expected.toVector)
        assert(result.report.status == (if expected.isDefined then GatherStatus.Satisfied
                                        else GatherStatus.Failed))
        val skipped = expected.fold(0)(i => inputs.size - i - 1)
        assert(result.report.entries.count(_.outcome == BranchOutcome.Cancelled) == skipped)
      }
  }
end ReductionLaws
