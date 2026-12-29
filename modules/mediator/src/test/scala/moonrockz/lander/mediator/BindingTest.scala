package moonrockz.lander.mediator

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import scala.compiletime.testing.typeChecks

class BindingTest extends Test[Any]:
  final case class Ping(text: String)
  final case class Stop(code: Int)

  "j27.bind R500 R508 R514 R532 missing, ambiguous and mismatched bindings fail at compile time" in {
    assert(typeChecks("""
      given Handler[Unit,Ping,String,Nothing] = (_,p) => "Pong: " + p.text
      val send: Dispatch[Nothing,String] = Mediator.bind[Unit,Ping,String,Nothing].send((),Ping("Hello"))
    """))
    assert(!typeChecks("""Mediator.bind[Unit,Ping,String,Nothing]"""))
    assert(!typeChecks("""
      given first: Handler[Unit,Ping,String,Nothing] = (_,p) => p.text
      given second: Handler[Unit,Ping,String,Nothing] = (_,p) => p.text
      Mediator.bind[Unit,Ping,String,Nothing]
    """))
    assert(!typeChecks("""Mediator.sender[Unit,Ping,String,Nothing]()"""))
    assert(
      !typeChecks(
        """Mediator.sender[Unit,Ping,String,Nothing]((_,p) => p.text).send((), Stop(3))"""
      )
    )
    assert(
      !typeChecks(
        """Mediator.sender[Int,Ping,String,Nothing]((_,p) => p.text).send("ctx", Ping("Hello"))"""
      )
    )
    assert(!typeChecks("""Mediator.register("ping", (p: Ping) => p.text)"""))
    assert(!typeChecks("""Mediator.send("ping", Ping("Hello"))"""))
  }

  "j27.publish R512 R513 only supported factories expose matchable errors" in {
    assert(!typeChecks("""new MediatorError.Rejected("closed")"""))
    assert(!typeChecks("""(t: TimeLimit) => new MediatorError.TimedOut(t)"""))
    assert(!typeChecks("""(r: PublishReport) => new MediatorError.PublishFailed(r)"""))
    assert(!typeChecks("""new PublishReport.Failure(0,Result.Failure("invalid"))"""))
    Vector(1, 50, Int.MaxValue).foreach { ms =>
      val limit = TimeLimit.ofMillis(ms).getOrElse(fail("fixture"))
      val error: MediatorError = MediatorError.TimedOut(limit)
      assert(error.message == s"Request timed out after $ms ms")
      error match
        case MediatorError.TimedOut(actual) => assert(actual == limit)
        case _ => fail("expected timeout")
    }
    assert(MediatorError.fromPublishErrors(Vector.empty).isEmpty)
    assert(MediatorError.fromPublishErrors(Vector(Absent)).isEmpty)
  }

  "j27.publish R510 R512 R513 snapshots keep counts, causes and display after both arrays change" in {
    val slots = Array[Maybe[String]](Present("first"), Absent, Present("last"))
    val error = MediatorError.fromPublishErrors(slots.toVector).get
    val report = error.report
    slots(0) = Absent
    val copy = report.failures.toArray
    copy(0) = copy(1)
    assert(report.handlers == 3 && report.failures.length == 2)
    assert(report.failures.map(_.position) == Vector(1, 3))
    assert(report.failures.map(_.cause.failureOrPanic) == Vector("first", "last"))
    assert(report.failures.lift(-1).isEmpty && report.failures.lift(2).isEmpty)
    assert(error.message == "Publish failed: 2 of 3 handlers raised an error (positions 1, 3)")
    val only = MediatorError.fromPublishErrors(Vector(Present("only"))).get
    assert(only.report.handlers == 1 && only.report.failures.head.position == 1)
    assert(only.report.failures.head.cause == Result.fail("only"))
    assert(only.message == "Publish failed: 1 of 1 handlers raised an error (position 1)")
  }
end BindingTest
