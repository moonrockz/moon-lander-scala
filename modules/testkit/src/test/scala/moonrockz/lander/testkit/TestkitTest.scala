package moonrockz.lander.testkit

import kyo.*
import kyo.test.*

/** The helpers give what they found, and say what was wrong when they cannot. */
class TestkitTest extends Test[Async] with Assertions:

  private val good: Result[String, Int] = Result.succeed(42)
  private val bad: Result[String, Int] = Result.fail("too long")
  private val broken: Result[String, Int] = Result.panic(new IllegalStateException("boom"))

  private def thrown(body: => Any): Option[String] =
    try
      val _ = body
      None
    catch case error: Throwable => Some(error.getMessage)

  "must gives the value, and names the place and the error of a value that is not valid" in {
    assert(must(good) == 42)
    val text = thrown(must(bad))
    assert(text.exists(_.contains("too long")))
    assert(text.exists(_.contains("TestkitTest.scala")))
    assert(thrown(must(broken)).exists(_.contains("boom")))
    assert(mustHave(Some(1)) == 1)
    assert(thrown(mustHave(None)).exists(_.contains("TestkitTest.scala")))
  }

  "succeeded gives the value, and failed gives the typed error" in {
    assert(succeeded(good) == 42)
    assert(failed(bad) == "too long")
  }

  "eventually reads again until the condition holds" in {
    for
      reads <- AtomicInt.init(0)
      seen <- Waits.eventually(reads.incrementAndGet)(_ == 5)
      total <- reads.get
    yield assert(seen == 5 && total == 5)
  }

  "eventually gives the last value when the condition never holds" in {
    for
      reads <- AtomicInt.init(0)
      seen <- Waits.eventually(reads.incrementAndGet, tries = 3)(_ => false)
    yield assert(seen == 4)
  }

  "ends sees a fiber that ends, and gives up on one that does not" in {
    for
      gate <- Fiber.Promise.init[Unit, Any]
      never <- Fiber.Promise.init[Unit, Any]
      ending <- Fiber.initUnscoped(gate.get)
      early <- Waits.ends(ending, tries = 50)
      _ <- gate.completeUnitDiscard
      late <- Waits.ends(ending)
      stuck <- Waits.ends(never, tries = 50)
    yield
      assert(!early && late)
      assert(!stuck)
  }

  "a wait does not move a virtual clock, and advanceUntil moves it no further than it needs" in
    Clock.withTimeControl { control =>
      for
        start <- Clock.now
        _ <- Waits.settle()
        settled <- Clock.now
        _ <- Waits.advanceUntil(control, Clock.now.map(_ >= start + 3.seconds), seconds = 10)
        moved <- Clock.now
        _ <- Waits.advanceUntil(control, false, seconds = 2)
        bounded <- Clock.now
      yield
        assert(settled == start)
        assert(moved == start + 3.seconds)
        assert(bounded == moved + 2.seconds)
    }

  "poll reads again until the condition holds" in {
    for
      reads <- AtomicInt.init(0)
      seen <- Waits.poll(reads.incrementAndGet)(_ == 3)
    yield assert(seen == 3)
  }

  "LongFor runs the steps of a for block in order and stops at the first failure" in {
    import LongFor.*
    for
      seen <- AtomicRef.init(Vector.empty[Int])
      step = (n: Int) => seen.updateAndGet(_ :+ n)
      done <- Abort.run[String] {
        for
          _ <- step(1)
          _ <- step(2)
          _ <- Abort.fail("stop")
          _ <- step(3)
        yield ()
      }
      rows <- seen.get
    yield
      assert(done == Result.fail("stop"))
      assert(rows == Vector(1, 2))
    end for
  }
end TestkitTest
