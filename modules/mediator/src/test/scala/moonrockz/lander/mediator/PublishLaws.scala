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

class MiddlewareLaws extends PropertyTest[Async]:
  "j26.wrap R255 layers enter in attachment order and unwind in reverse" - forAll(Gen.int) { seed =>
    val ids = Vector.range(1, 1 + (seed & 15))
    val base = Mediator.sender[Unit, Vector[Int], Vector[Int], Nothing]((_, path) => path :+ 0)
    val wrapped = ids.foldLeft(base) { (sender, i) =>
      sender.use((_, path, next) => next(path :+ i).map(_ :+ -i))
    }
    for
      observed <- Abort.run[MediatorError](wrapped.send((), Vector.empty))
      original <- Abort.run[MediatorError](base.send((), Vector.empty))
    yield
      assert(observed == Result.succeed(ids ++ Vector(0) ++ ids.reverse.map(i => -i)))
      assert(original == Result.succeed(Vector(0)))
  }

class AdapterLaws extends PropertyTest[Any]:
  "j27.publish R512 R513 optional failures agree with delivery outcomes" - forAll(Gen.int) { mask =>
    val slots = Vector.tabulate[Maybe[Int]]((mask >>> 24) % 25) { index =>
      if (mask & (1 << index)) == 0 then Absent else Present(index)
    }
    val error = MediatorError.fromPublishErrors(slots)
    val expected = slots.zipWithIndex.collect { case (Present(value), i) => (i + 1, value) }
    assert(error.isEmpty == expected.isEmpty)
    error.foreach { e =>
      assert(e.report.handlers == slots.size)
      assert(e.report.failures.map(f => f.position -> f.cause.failureOrPanic) == expected)
    }
  }
