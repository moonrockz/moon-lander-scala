package moonrockz.lander.actors

import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must
import scala.compiletime.testing.typeChecks

class WorkPolicyTest extends Test[Any]:
  "R90 ids count Unicode scalars and reject controls, DEL and lone surrogates" in {
    val max = "🚀" * 128
    assert(BranchId.parse(max).exists(_.text == max))
    assert(BranchId.parse("x").exists(_.text == "x"))
    assert(BranchId.parse(" ").isSuccess)
    assert(BranchId.parse(max + "x").isFailure && BranchId.parse("").isFailure)
    assert(
      BranchId.parse("x" + 31.toChar).isFailure && BranchId.parse(127.toChar.toString).isFailure
    )
    assert(BranchId.parse(0xd800.toChar.toString).isFailure)
    assert(!typeChecks("""Branch[Int]("",1)"""))
  }

  "R90 R97 R100 policy boundaries and typed timer keys" in {
    List(Int.MinValue, -1, 0, 1, 2, 64, 65, Int.MaxValue).foreach { n =>
      assert(FanOutLimit.of(n).isSuccess == (n > 0))
      assert(QuorumCount.of(n).isSuccess == (n > 0))
      assert(MessageCount.of(n).isSuccess == (n > 0))
      assert(PoolSize.of(n).isSuccess == (n >= 1 && n <= 64))
    }
    val three = must(PoolSize.of(3))
    assert(three.slot(-1L) == 0 && three.slot(Long.MinValue) == 2)
    assert(typeChecks("""(t: ActorTimers[Int,String]) => t.cancel(1)"""))
    assert(!typeChecks("""(t: ActorTimers[Int,String]) => t.cancel("1")"""))
  }

  "R97 schedules are repeatable, bounded and lazy" in {
    val one = must(TimeLimit.ofSeconds(1))
    val max = must(TimeLimit.ofSeconds(5))
    val times = must(MessageCount.of(5))
    val delays = ActorSchedule.exponential(one, max).upTo(times)
    assert(delays.delays.map(_.millis).toList == List(1000, 2000, 4000, 5000, 5000))
    assert(delays.delays.toList == delays.delays.toList)
    assert(ActorSchedule.exponential(max, one).delays.take(3).forall(_ == one))
    assert(ActorSchedule.fixed(one).delays.drop(1000).hasNext)
  }
end WorkPolicyTest
