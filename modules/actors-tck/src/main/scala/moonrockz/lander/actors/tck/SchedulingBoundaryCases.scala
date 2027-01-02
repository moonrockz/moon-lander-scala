package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

private[tck] trait SchedulingBoundaryCases:
  self: ActorPlatformContract =>

  "R573 R579 An admitted tick wins a later timeout without waiting for the handler" in ActorTestClock
    .run { time =>
      check {
        for
          result <- Fiber.Promise.init[Delivery[String], Any]
          table <- Fiber.Promise.init[ActorTimers[Unit, String], Any]
          actor <- platform.receive[String, Unit]() { inbox =>
            inbox.timers
              .startSingle((), ms(1), "tick")
              .andThen(table.completeDiscard(Result.succeed(inbox.timers)))
              .andThen(inbox.within(ms(2)))
              .map(d => result.completeDiscard(Result.succeed(d)))
          }
          keys <- table.get
          _ <- time.awaitPending(must(MessageCount.of(2)))
          _ <- time.advanceAndAwait(ms(3))(keys.cancel(()))
          end <- actor.join
          seen <- result.get
          pending <- time.pending
        yield assert(
          end == ActorEnd.Completed && seen == Delivery.Message(
            "tick"
          ) && pending == ActorCount.zero
        )
      }
    }

  "R573 R580 Stopping a reader preserves a cleanup timeout and a primary error wins" in ActorTestClock
    .run { time =>
      check {
        val cleanup = ActorCleanup.Within(ms(50), () => Async.never)
        val original = new Exception("primary")
        for
          ready <- gate
          actor <- platform.receive[Unit, Unit](cleanup = cleanup)(box =>
            ready.completeUnitDiscard.andThen(box.receive.unit)
          )
          _ <- ready.get
          stopping <- Fiber.init(actor.cancel)
          _ <- time.awaitPending()
          _ <- time.advance(ms(50))
          end <- stopping.get
          joined <- actor.join
          status <- actor.status
          failed <- platform.receive[Unit, Unit](cleanup = cleanup)(_ => Abort.fail(original))
          _ <- time.awaitPending()
          _ <- time.advance(ms(50))
          primary <- failed.join
        yield
          assert(
            end == ActorEnd.Failed(
              CleanupTimedOut(ms(50))
            ) && joined == end && status == ActorStatus.Ended(end)
          )
          assert(primary == ActorEnd.Failed(original))
        end for
      }
    }

  "R573 R580 Cancel a timed reader" in ActorTestClock.run { time =>
    check {
      for
        ready <- gate
        result <- Fiber.Promise.init[Maybe[Int], Any]
        actor <- platform.receive[Int, Unit]() { box =>
          for
            _ <- Kyo.foreachDiscard(Vector(box.receive, box.select(_ => true))) { read =>
              Fiber
                .init(read)
                .map(f =>
                  Fiber
                    .use[Nothing, Unit, Any, Any](Async.defer(()))(_.get)
                    .andThen(f.interruptAwait)
                )
            }
            timed <- Fiber.init(box.within(ms(10)))
            _ <- time.awaitPending()
            _ <- timed.interruptAwait
            _ <- ready.completeUnitDiscard
            next <- box.receive
            _ <- result.completeDiscard(Result.succeed(next))
          yield ()
        }
        _ <- ready.get
        _ <- actor.ref.send(7)
        value <- result.get
        left <- time.pending
      yield assert(value.contains(7) && left == ActorCount.zero)
    }
  }

  "R574 R580 Nested controls cannot move or wake each other's Kyo clock" in ActorTestClock.run {
    outer =>
      check {
        Clock.withTimeControl { kyoClock =>
          for
            sleeping <- Fiber.init(Async.sleep(1.second))
            _ <- kyoClock.awaitPendingSleepers(1)
            inner <- ActorTestClock.run(t => t.advance(ms(2000)).andThen(Clock.nowMonotonic))
            start <- Clock.nowMonotonic
            early <- sleeping.poll
            _ <- outer.advance(ms(1000))
            _ <- sleeping.get
            end <- Clock.nowMonotonic
          yield assert(
            inner == 2.seconds && start == Duration.Zero && early.isEmpty && end == 1.second
          )
        }
      }
  }

  "R575 Observed channel and callback admissions survive immediate cancellation" in check {
    for
      delivered <- gate
      queue <- Channel.init[Int](1)
      callback = TimerDestination[Int](_ => delivered.completeUnitDiscard)
      result <- TimerScope.run { owner =>
        for
          timer <- owner.sendAfter(callback, ms(1), 7)
          _ <- delivered.get
          first <- timer.cancel
          queued <- owner.sendAfter(TimerDestination.channel(queue), ms(1), 7)
          _ <- Abort.run[Closed](queue.take)
          second <- queued.cancel
        yield (first, second)
      }
    yield assert(result == (CancelOutcome.AlreadyFired, CancelOutcome.AlreadyFired))
  }
end SchedulingBoundaryCases
