package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.mediator.*

final class ShipmentNotificationSteps extends ScalaDsl with EN:
  final private case class Shipment(id: String)
  final private case class Observation(original: PublishReport, extended: PublishReport, id: String)
  private var observed = Option.empty[Observation]

  private def report(error: Any): PublishReport = error match
    case MediatorError.PublishFailed(value) => value
    case _ => sys.error("expected a shipment report")

  When("I extend the shipment notifications for {string} with a failing audit subscriber") {
    (id: String) =>
      import kyo.AllowUnsafe.embrace.danger
      given Handler[Unit, String, Shipment, Nothing] = (_, key) => Shipment(key)
      val shipments = Mediator.bind[Unit, String, Shipment, Nothing]
      val core = Mediator
        .topic[Unit, Shipment, String]((_, _) => ())
        .add((_, shipment) => Abort.fail(shipment.id))
        .add((_, _) => ())
      val original = Mediator.wrapTopic(core)
      val extended = original.add((_, _) => Abort.fail("audit"))
      observed = Some(
        KyoApp.Unsafe
          .runAndBlock(10.seconds) {
            for
              shipment <- shipments.send((), id)
              both <- Abort.run[String | MediatorError](extended.publishConcurrent((), shipment))
              old <- Abort.run[String | MediatorError](original.publish((), shipment))
            yield Observation(report(old.failure.get), report(both.failure.get), id)
          }
          .getOrThrow
      )
  }

  private def checkOriginal(value: PublishReport, id: String): Unit =
    assert(value.handlers == 3 && value.failures.map(_.position) == Vector(2))
    assert(value.failures.head.cause == Result.fail(id))

  Then("the original notification still reports subscriber two of three") { () =>
    val result = observed.get
    checkOriginal(result.original, result.id)
  }

  Then("the extended report groups that failure before the audit failure") { () =>
    val result = observed.get
    val outer = result.extended
    assert(outer.handlers == 2 && outer.failures.map(_.position) == Vector(1, 2))
    checkOriginal(report(outer.failures.head.cause.failureOrPanic), result.id)
    assert(outer.failures.last.cause == Result.fail("audit"))
  }
end ShipmentNotificationSteps
