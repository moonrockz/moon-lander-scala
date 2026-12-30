package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit

final class ActorSchedulingSteps extends ScalaDsl with EN:
  private var received = Vector.empty[String]
  private val second = TimeLimit.ofSeconds(1).getOrElse(sys.error("delay"))
  private val ten = TimeLimit.ofSeconds(10).getOrElse(sys.error("advance"))
  When("a session schedules three one-second polls and ten seconds pass") { () =>
    import kyo.AllowUnsafe.embrace.danger
    received = KyoApp.Unsafe
      .runAndBlock(10.seconds) {
        ActorTestClock.run { time =>
          val three = MessageCount.of(3).getOrElse(sys.error("count"))
          for
            log <- AtomicRef.init(Vector.empty[String])
            actor <- Actors.start[Unit, String](())((_, m) =>
              log.updateAndGet(_ :+ m).andThen(Next.Continue(()))
            )
            _ <- Actors.sendRepeated(actor.ref, ActorSchedule.fixed(second).upTo(three), "poll")
            _ <- time.advance(ten)
            _ <- actor.drain
            seen <- log.get
          yield seen
        }
      }
      .getOrThrow
  }
  Then("the session receives exactly three polls")(() => assert(received == Vector.fill(3)("poll")))

  When("a busy session replaces its queued expiry and keeps a scheduled notification") { () =>
    import kyo.AllowUnsafe.embrace.danger
    received = KyoApp.Unsafe
      .runAndBlock(10.seconds) {
        ActorTestClock.run { time =>
          for
            log <- AtomicRef.init(Vector.empty[String])
            table <- Fiber.Promise.init[ActorTimers[String, String], Any]
            release <- Fiber.Promise.init[Unit, Any]
            actor <- Actors.receive[String, String]() { inbox =>
              for
                _ <- inbox.timers.startSingle("expire", second, "old")
                _ <- table.completeDiscard(Result.succeed(inbox.timers))
                _ <- release.get
                _ <- Kyo.foreachDiscard(Vector(1, 2)) { _ =>
                  inbox.within(ten).map {
                    case Delivery.Message(text) => log.updateAndGet(_ :+ text).unit
                    case _ => Abort.fail(new Exception("expected a message"))
                  }
                }
              yield ()
            }
            timers <- table.get
            timer <- Actors.sendAfter(actor.ref, second, "notification")
            _ <- time.advance(second)
            _ <- timer.cancel
            _ <- timers.startSingle("expire", second, "renewed")
            _ <- time.advance(second)
            _ <- release.completeUnitDiscard.andThen(actor.join)
            seen <- log.get
          yield seen
        }
      }
      .getOrThrow
  }
  Then("the session reads the notification and only the renewed expiry") { () =>
    assert(received == Vector("notification", "renewed"))
  }
end ActorSchedulingSteps
