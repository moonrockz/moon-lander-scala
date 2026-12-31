package moonrockz.lander.eventing

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

class PolicyLaws extends PropertyTest[Any]:
  private def millis(n: Int) = must(TimeLimit.ofMillis(n))
  "J2.4.configure R104 counts reject zero and negatives" - forAll(Gen.int) { n =>
    assert(AttemptCount.of(n).isSuccess == (n > 0))
    assert(FailureLimit.of(n).isSuccess == (n > 0))
    assert(BackoffPolicy.of(millis(1), millis(2), n).isSuccess == (n > 0))
  }
  "J2.4.configure R104 exponential growth saturates even for the largest attempt" - forAll(
    Gen.int
  ) { n =>
    val start = (n & Int.MaxValue).max(1)
    val cap = millis(Int.MaxValue)
    val p = must(BackoffPolicy.of(millis(start), cap, 3))
    val actual = Vector.iterate(AttemptCount.first, 6)(_.next).map(p.delay(_).millis)
    assert(actual == Vector.iterate(start, 6)(x => (x.toLong * 3).min(Int.MaxValue.toLong).toInt))
    val last = must(AttemptCount.of(Int.MaxValue))
    assert(last.next == last && p.delay(last) == cap)
    assert(BackoffPolicy.fixed(millis(start)).delay(last).millis == start)
  }
end PolicyLaws
