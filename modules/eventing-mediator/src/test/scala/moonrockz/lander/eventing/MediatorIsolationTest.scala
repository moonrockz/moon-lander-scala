package moonrockz.lander.eventing

import kyo.test.*
import scala.compiletime.testing.typeChecks

/** The compiler answers what this module brings: a name that it does not bring does not compile. */
class MediatorIsolationTest extends Test[Any]:
  "@j217.modules R650 Take only the mediator part" in {
    assert(typeChecks("EventBridge.sender[Unit, Int, Int, Int, String](???)"))
    assert(typeChecks("EventBridge.step[Int, Int, Int, String](???, 0, 1)"))
    assert(typeChecks("EventBridge.projection[Int, Int](???)((_, _) => ())"))
    assert(typeChecks("moonrockz.lander.mediator.Mediator"))
    assert(!typeChecks("moonrockz.lander.eventing.DeciderActor"))
    assert(!typeChecks("moonrockz.lander.eventing.EventServices"))
    assert(!typeChecks("moonrockz.lander.actors.Actors"))
    assert(!typeChecks("moonrockz.lander.hosting.ServicePlan"))
  }
