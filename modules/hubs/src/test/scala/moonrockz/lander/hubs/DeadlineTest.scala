package moonrockz.lander.hubs

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.testkit.Limits
import moonrockz.lander.testkit.Waits.{eventually, settle}

/** Unit tests for the time bound that the SignalR server and client put on each wait, on a virtual
  * clock (`R125`, `R130`, `R136`).
  */
class DeadlineTest extends Test[Async]:
  private val fiveSeconds: TimeLimit = Limits.seconds(5)

  "work that ends before the limit gives its value" in
    Deadline.within(fiveSeconds)(Sync.defer(42)).map(value => assert(value == Present(42)))

  "work that passes the limit gives nothing at the limit, not one millisecond before, and is interrupted first" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          started <- Fiber.Promise.init[Unit, Any]
          never <- Fiber.Promise.init[Int, Any]
          interrupted <- AtomicBoolean.init(false)
          bound <- Fiber.init(
            Deadline.within(fiveSeconds)(
              Sync.ensure(interrupted.set(true))(started.completeUnitDiscard.andThen(never.get))
            )
          )
          _ <- started.get
          _ <- control.advance(4999.millis, Duration.Zero)
          _ <- settle()
          early <- bound.poll
          _ <- control.advance(1.millis, Duration.Zero)
          out <- bound.get
          // The interrupt took effect before the call returned.
          wasInterrupted <- interrupted.get
        yield
          assert(early.isEmpty)
          assert(out == Absent)
          assert(wasInterrupted)
      }
    }

  "work that ends one millisecond before the limit gives its value" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          bound <- Fiber.init(
            Deadline.within(fiveSeconds)(Async.sleep(4999.millis).andThen("done"))
          )
          _ <- control.awaitPendingSleepers(2)
          _ <- control.advance(4999.millis, Duration.Zero)
          out <- bound.get
        yield assert(out == Present("done"))
      }
    }

  "the timer is armed before the work starts, so a clock that moves when the work starts still ends the bound" in
    Clock.withTimeControl { control =>
      Scope.run {
        def once: Maybe[Int] < (Scope & Async) =
          for
            started <- Fiber.Promise.init[Unit, Any]
            never <- Fiber.Promise.init[Int, Any]
            bound <- Fiber.init(
              Deadline.within(fiveSeconds)(started.completeUnitDiscard.andThen(never.get))
            )
            _ <- started.get
            // No other wait: the first effect of the work is the only signal the test has.
            _ <- control.advance(5.seconds, Duration.Zero)
            out <- bound.get
          yield out
        Kyo.foreach(1 to 200)(_ => once).map(results => assert(results.forall(_ == Absent)))
      }
    }

  "a timer whose work ended does not stay pending" in
    Clock.withTimeControl { control =>
      Scope.run {
        def timerPending: Boolean < (Scope & Async) =
          for
            waiter <- Fiber.init(control.awaitPendingSleepers(1))
            _ <- settle()
            seen <- waiter.poll
            _ <- waiter.interrupt
          yield seen.nonEmpty
        for
          _ <- Kyo.foreachDiscard(1 to 20)(_ => Deadline.within(fiveSeconds)(Sync.defer(1)))
          // Kyo wakes the caller before it cancels the timer, so the last one can still be pending
          // for an instant. The clock does not move, so a timer that nobody cancels stays.
          stays <- eventually(timerPending, tries = 200)(!_)
        yield assert(!stays)
      }
    }

  "an interrupt of the caller interrupts the work" in
    Scope.run {
      for
        started <- Fiber.Promise.init[Unit, Any]
        never <- Fiber.Promise.init[Int, Any]
        interrupted <- Fiber.Promise.init[Unit, Any]
        bound <- Fiber.init(
          Deadline.within(fiveSeconds)(
            Sync.ensure(interrupted.completeUnitDiscard)(
              started.completeUnitDiscard.andThen(never.get)
            )
          )
        )
        _ <- started.get
        _ <- bound.interrupt
        _ <- interrupted.get
      yield assert(true)
    }

  "a fiber that the work starts stays alive after the bound returns" in
    Scope.run {
      for
        release <- Fiber.Promise.init[Unit, Any]
        child <- Deadline.within(fiveSeconds)(Fiber.initUnscoped(release.get.andThen("alive")))
        _ <- release.completeUnitDiscard
        value <- child.fold(Maybe.empty[String]: Maybe[String] < Async)(_.get.map(Maybe(_)))
      yield assert(value == Present("alive"))
    }
end DeadlineTest
