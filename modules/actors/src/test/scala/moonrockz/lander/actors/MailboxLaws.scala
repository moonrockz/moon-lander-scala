package moonrockz.lander.actors

import kyo.test.*
import kyo.test.prop.*

class MailboxLaws extends PropertyTest[Any]:
  "R77 only positive capacities round-trip and errors retain the input" - forAll(Gen.int) { n =>
    val value = MailboxCapacity.of(n)
    if n > 0 then assert(value.exists(_.value == n))
    else assert(value.failure.contains(InvalidCapacity(n)))
  }
