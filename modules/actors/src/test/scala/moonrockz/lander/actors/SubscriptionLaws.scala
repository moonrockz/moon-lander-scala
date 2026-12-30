package moonrockz.lander.actors

import kyo.test.*
import kyo.test.prop.*

class SubscriptionLaws extends PropertyTest[Any]:
  override def numSamples = 150
  override def nonRandomSeed = 566L
  "R566 detaching a handle twice preserves order and cannot reopen a closed registry" - forAll(
    Gen.int
  ) { n =>
    val handles = Vector.fill((n & 31) + 1)(new Object)
    val removed = handles.last
    val open = Subscriptions.Open(handles.init)
    val added = open.attach(removed)
    assert(added.map(_.snapshot) == Right(handles))
    assert(added.map(_.detach(removed).detach(removed)) == Right(open))
    val closed = Subscriptions.Closed.detach(removed)
    assert(closed.snapshot.isEmpty && closed.attach(removed) == Left(EventError.Closed))
  }
end SubscriptionLaws
