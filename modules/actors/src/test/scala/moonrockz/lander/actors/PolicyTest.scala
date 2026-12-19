package moonrockz.lander.actors

import kyo.test.*
import moonrockz.lander.core.TimeLimit

class PolicyTest extends Test[Any]:
  "R77 exact capacity bounds and default" in {
    assert(MailboxCapacity.default.value == 128)
    assert(MailboxCapacity.of(0).failure.contains(InvalidCapacity(0)))
    assert(MailboxCapacity.of(Int.MinValue).failure.contains(InvalidCapacity(Int.MinValue)))
    assert(MailboxCapacity.of(1).exists(_.value == 1))
    assert(MailboxCapacity.of(Int.MaxValue).exists(_.value == Int.MaxValue))
  }
  "R78 the default deadline is thirty seconds" in
    assert(TimeLimit.ofSeconds(30).exists(WaitPolicy.Within(_) == WaitPolicy.default))
