package moonrockz.lander.eventing

import kyo.test.*
import scala.compiletime.testing.typeChecks

/** The compiler answers what this module brings: a name that it does not bring does not compile. */
class ActorsIsolationTest extends Test[Any]:
  "@j217.modules R655 Take only the actor part" in {
    assert(typeChecks("DeciderActor"))
    assert(typeChecks("EventServices"))
    assert(typeChecks("moonrockz.lander.actors.Actors"))
    assert(typeChecks("moonrockz.lander.hosting.ServicePlan"))
    assert(!typeChecks("moonrockz.lander.eventing.EventBridge"))
    assert(!typeChecks("moonrockz.lander.mediator.Mediator"))
  }
