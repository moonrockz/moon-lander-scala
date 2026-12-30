package moonrockz.lander.actors

import kyo.test.*
import moonrockz.lander.core.TimeLimit
import scala.compiletime.testing.typeChecks

class ScheduleTest extends Test[Any]:
  private def ms(n: Int) = TimeLimit.ofMillis(n).getOrElse(sys.error("duration"))
  private def count(n: Int) = MessageCount.of(n).getOrElse(sys.error("count"))

  "R577 Exponential schedule" in {
    val rule = ActorSchedule.exponential(ms(1000), ms(5000)).upTo(count(5))
    assert(rule.delays.map(_.millis).toVector == Vector(1000, 2000, 4000, 5000, 5000))
    val fresh = ActorSchedule.exponential(ms(1000), ms(8000))
    val stream = fresh.delays
    assert(stream.next() == ms(1000) && stream.next() == ms(2000))
    assert(fresh.delays.next() == ms(1000) && stream.next() == ms(4000))
  }

  "R577 No count limit" in {
    val fixed = ActorSchedule.fixed(ms(1000))
    val delays = fixed.delays
    assert(delays.take(1000).toList == List.fill(1000)(ms(1000)) && delays.next() == ms(1000))
    assert(fixed.upTo(count(1)).delays.toList == List(ms(1000)))
    assert(fixed.upTo(count(3)).delays.size == 3 && fixed.delays.take(10).size == 10)
    assert(fixed.upTo(count(2)).upTo(count(3)).delays.size == 2)
    assert(fixed.upTo(count(3)).upTo(count(2)).delays.size == 2)
    assert(fixed == ActorSchedule.fixed(ms(1000)) && fixed != ActorSchedule.fixed(ms(2000)))
    assert(fixed != fixed.upTo(count(1)) && fixed != ActorSchedule.exponential(ms(1000), ms(1000)))
    assert(MessageCount.of(0).isFailure && MessageCount.of(-1).isFailure)
  }

  "R577 Schedule on all targets R580 checked counts" in {
    assert(
      ActorSchedule.exponential(ms(101), ms(100)) == ActorSchedule.exponential(ms(100), ms(100))
    )
    assert(
      ActorCount.sizeOf(Vector.empty) == ActorCount.zero && ActorCount.sizeOf(List(1)).value == 1
    )
    assert(!typeChecks("""val invalid: ActorCount = -1"""))
    val max = Int.MaxValue
    Vector(
      (100, 199, List(100, 199, 199)),
      (100, 200, List(100, 200, 200)),
      (100, 201, List(100, 200, 201)),
      (100, 100, List(100, 100)),
      (101, 100, List(100, 100)),
      (1073741823, max, List(1073741823, 2147483646, max)),
      (1073741824, max, List(1073741824, max)),
      (max, max, List(max, max))
    ).foreach { (first, cap, expected) =>
      assert(
        ActorSchedule
          .exponential(ms(first), ms(cap))
          .delays
          .take(expected.size)
          .map(_.millis)
          .toList == expected
      )
    }
  }

  "R579 Typed keys" in {
    assert(
      typeChecks("""(t: ActorTimers[String,Int], d: TimeLimit) => t.startSingle("Poll",d,1)""")
    )
    assert(!typeChecks("""(t: ActorTimers[String,Int], d: TimeLimit) => t.startSingle(1,d,1)"""))
  }
end ScheduleTest
