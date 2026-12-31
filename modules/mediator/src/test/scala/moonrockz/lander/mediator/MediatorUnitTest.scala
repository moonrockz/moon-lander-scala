package moonrockz.lander.mediator

import kyo.*
import kyo.test.*
import scala.compiletime.testing.typeChecks
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.{must, mustHave}

class MediatorUnitTest extends Test[Async]:
  "R69 R71 R72 construction and request boundaries are static" in {
    assert(
      typeChecks("""Mediator.sender[Unit,Int,String,Nothing]((_, i) => i.toString).send((), 1)""")
    )
    assert(
      !typeChecks(
        """Mediator.sender[Unit,Int,String,Nothing]((_, i) => i.toString).send((), "1")"""
      )
    )
    assert(!typeChecks("""Mediator.sender[Unit,Int,String,Nothing]((_, i) => i)"""))
    assert(!typeChecks("""Mediator.topic[Unit,Int,Nothing]()"""))
    assert(!typeChecks("""new PublishReport(0, Vector.empty)"""))
    assert(!typeChecks("""MediatorError.TimedOut(0)"""))
  }

  "R72 messages contain only public reason, positions or the validated limit" in {
    val limit = must(TimeLimit.ofMillis(1))
    val report = mustHave(PublishReport.from(Vector(Result.fail("secret"))).toOption)
    assert(MediatorError.Rejected("closed").message == "Request rejected: closed")
    assert(MediatorError.TimedOut(limit).message == "Request timed out after 1 ms")
    assert(
      MediatorError
        .PublishFailed(report)
        .message == "Publish failed: 1 of 1 handlers raised an error (position 1)"
    )
    assert(PublishReport.from(Vector.empty).isEmpty)
    assert(PublishReport.from(Vector(Result.succeed(()))).isEmpty)
  }

  "R70 a failing before hook prevents the handler and success hooks" in {
    val rejected = MediatorError.Rejected("closed")
    for
      t <- AtomicRef.init(Vector.empty[String])
      sender = Mediator
        .sender[Unit, String, String, Nothing]((_, s) => t.updateAndGet(_ :+ s).andThen(s))
        .use(Middleware.after((_, _, _) => t.updateAndGet(_ :+ "after").unit))
        .use(Middleware.before((_, _) => Abort.fail(rejected)))
      result <- Abort.run[MediatorError](sender.send((), "request"))
      seen <- t.get
    yield
      assert(result == Result.fail(rejected))
      assert(seen.isEmpty)
  }
end MediatorUnitTest
