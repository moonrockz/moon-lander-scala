package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.logging.Logger
import moonrockz.lander.mediator.*
import moonrockz.lander.testkit.must

final class MediatorSteps extends ScalaDsl with EN:
  final private case class Greet(name: String)
  final private case class Delivery(
      reply: String,
      received: Vector[(Int, String)],
      error: MediatorError,
      log: Vector[String]
  )
  private var delivery = Option.empty[Delivery]
  private var acknowledgements = Set.empty[String]
  private var expiry = Option.empty[(TimeLimit, Result[MediatorError, String], Int)]

  // Cucumber steps are synchronous. The real-time bound only guards against hangs.
  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  When("I greet {string} and notify three subscribers with a failing second subscriber") {
    (name: String) =>
      delivery = Some(run {
        for
          log <- Logger.memory
          received <- AtomicRef.init(Vector.empty[(Int, String)])
          sender = Mediator
            .sender[String, Greet, String, Nothing]((prefix, q) => s"$prefix ${q.name}")
            .use(Middleware.logging(log))
            .use((_, request, next) => next(request).map(_ + "!"))
          reply <- sender.send("Hello", Greet(name))
          topic = Mediator
            .topic[Unit, String, Nothing]((_, s) => received.updateAndGet(_ :+ (1 -> s)).unit)
            .add((_, s) =>
              received
                .updateAndGet(_ :+ (2 -> s))
                .andThen(Abort.fail(MediatorError.Rejected("closed")))
            )
            .add((_, s) => received.updateAndGet(_ :+ (3 -> s)).unit)
          out <- Abort.run[MediatorError](topic.publish((), reply))
          seen <- received.get
          events <- log.events
        yield Delivery(
          reply,
          seen,
          out.failure.getOrElse(sys.error("expected subscriber failure")),
          events.map(_.message)
        )
      })
  }

  Then("the greeting is {string} and all three received it in order") { (expected: String) =>
    assert(
      delivery.exists(d => d.reply == expected && d.received == Vector(1, 2, 3).map(_ -> expected))
    )
  }

  Then("the failure identifies subscriber two of three without revealing the greeting") { () =>
    assert(delivery.exists { d =>
      d.error match
        case MediatorError.PublishFailed(report) =>
          report.handlers == 3 && report.failures.map(_.position) == Vector(2) &&
          !d.error.message.contains(d.reply) && !d.error.message.contains("closed")
        case _ => false
    })
  }

  Then("the dispatch log records entry and success without the name") { () =>
    assert(delivery.exists(_.log == Vector("Dispatch started", "Dispatch succeeded")))
  }

  When("I send the greeting to two subscribers waiting for each other") { () =>
    acknowledgements = run {
      for
        first <- Fiber.Promise.init[Unit, Any]
        second <- Fiber.Promise.init[Unit, Any]
        acks <- AtomicRef.init(Set.empty[String])
        topic = Mediator
          .topic[Unit, String, Nothing]((_, s) =>
            first.completeUnitDiscard
              .andThen(second.get)
              .andThen(acks.updateAndGet(_ + ("first " + s)))
              .unit
          )
          .add((_, s) =>
            second.completeUnitDiscard
              .andThen(first.get)
              .andThen(acks.updateAndGet(_ + ("second " + s)))
              .unit
          )
        _ <- topic.publishConcurrent((), "Hello Ada!")
        result <- acks.get
      yield result
    }
  }

  Then("both subscribers have acknowledged the greeting") { () =>
    assert(acknowledgements == Set("first Hello Ada!", "second Hello Ada!"))
  }

  When("the greeting service waits past a {int} millisecond limit") { (ms: Int) =>
    val limit = must(TimeLimit.ofMillis(ms))
    expiry = Some(run {
      Clock.withTimeControl { time =>
        for
          released <- AtomicRef.init(0)
          started <- Fiber.Promise.init[Unit, Any]
          sender = Mediator
            .sender[Unit, Greet, String, Nothing]((_, _) =>
              started.completeUnitDiscard.andThen(Async.never[String])
            )
            .use(Middleware.timeout(limit))
            .use(Middleware.ensuring((_, _) => released.updateAndGet(_ + 1).unit))
          call <- Fiber.init(sender.send((), Greet("Ada")))
          _ <- started.get
          _ <- time.advance(limit.toKyoDuration, Duration.Zero)
          result <- call.getResult
          count <- released.get
        yield (limit, result, count)
      }
    })
  }

  Then("the sender reports that limit and releases the service once") { () =>
    assert(expiry.exists { (limit, result, count) =>
      result == Result.fail(MediatorError.TimedOut(limit)) && count == 1
    })
  }
end MediatorSteps
