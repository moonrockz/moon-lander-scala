package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

class TimerBoundaryTest extends Test[Async]:
  private def seconds(n: Int) = must(TimeLimit.ofSeconds(n))

  "R578 Two polls arrive by second two and only one more by second ten" in ActorTestClock.run {
    time =>
      Scope.run {
        for
          log <- AtomicRef.init(Vector.empty[String])
          busy <- Fiber.Promise.init[Unit, Any]
          actor <- Actors.receive[String, Unit]() { inbox =>
            def read: Unit < Async = inbox.receive.map {
              case Present(m) => log.updateAndGet(_ :+ m).andThen(read)
              case Absent => ()
            }
            busy.get.andThen(read)
          }
          three = must(MessageCount.of(3))
          timer <- Actors.sendRepeated(
            actor.ref,
            ActorSchedule.fixed(seconds(1)).upTo(three),
            "tick"
          )
          _ <- time.advance(seconds(2))
          count <- actor.ref.queuedCount
          _ <- time.advance(seconds(8))
          outcome <- timer.cancel
          _ <- busy.completeUnitDiscard.andThen(actor.drain)
          seen <- log.get
        yield assert(
          count == 2 && outcome == CancelOutcome.AlreadyFired && seen == Vector.fill(3)("tick")
        )
      }
  }

  "R580 A cancelled registration observer does not consume the next notification" in ActorTestClock
    .run { time =>
      Scope.run {
        for
          observer <- Fiber.init(time.awaitPending())
          _ <- observer.interruptAwait
          waiting <- Fiber.init(time.awaitPending())
          actor <- Actors.receive[Unit, Unit]()(_.within(seconds(1)).unit)
          _ <- waiting.get
          now <- time.now
          _ <- time.advance(seconds(1))
          end <- actor.join
        yield assert(now == Duration.Zero && end == ActorEnd.Completed)
      }
    }
end TimerBoundaryTest
