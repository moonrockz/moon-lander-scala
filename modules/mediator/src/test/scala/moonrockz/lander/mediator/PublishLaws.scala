package moonrockz.lander.mediator

import kyo.*
import kyo.test.*
import kyo.test.prop.*

class PublishLaws extends PropertyTest[Any]:
  "R72 reports contain precisely the failed slots in increasing one-based order" - forAll(Gen.int) {
    mask =>
      val size = (mask >>> 24) % 25
      val slots = Vector.tabulate[Result[String, Unit]](size) { i =>
        if (mask & (1 << i)) == 0 then Result.succeed(()) else Result.fail("secret-" + i)
      }
      val expected = slots.indices.filter(i => slots(i).isFailure)
      val report = PublishReport.from(slots)
      assert(report.isEmpty == expected.isEmpty)
      report.foreach { r =>
        assert(r.handlers == size)
        assert(r.failures.map(_.position) == expected.map(_ + 1))
        assert(r.failures.map(_.cause.failureOrPanic) == expected.map(i => "secret-" + i))
        assert(r.failures.lift(-1).isEmpty && r.failures.lift(expected.size).isEmpty)
        assert(!MediatorError.PublishFailed(r).toString.contains("secret"))
      }
  }
end PublishLaws
