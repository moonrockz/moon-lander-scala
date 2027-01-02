package moonrockz.lander.eventing

import kyo.test.*
import scala.compiletime.testing.typeChecks

/** The compiler answers what this module brings: a name that it does not bring does not compile. */
class BaseIsolationTest extends Test[Any]:
  "@j217.modules R655 Take only the base" in {
    assert(typeChecks("StoreErrorKind.classify(???)"))
    assert(typeChecks("FailurePolicy.RetryForever(???).decide(AttemptCount.first)"))
    assert(typeChecks("EventingObserver.silent.record(???)"))
    assert(typeChecks("Decision.step[Int, Int, Int, String](???, 0, 1)"))
    assert(typeChecks("Reactions.projection[Int, Int](???)((_, _) => ())"))
    assert(!typeChecks("moonrockz.lander.eventing.EventBridge"))
    assert(!typeChecks("moonrockz.lander.eventing.DeciderActor"))
    assert(!typeChecks("moonrockz.lander.eventing.EventServices"))
    assert(!typeChecks("moonrockz.lander.mediator.Mediator"))
    assert(!typeChecks("moonrockz.lander.actors.Actors"))
    assert(!typeChecks("moonrockz.lander.hosting.ServicePlan"))
  }
