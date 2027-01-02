package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

private[tck] trait SchedulingCases:
  self: ActorPlatformContract =>

  "R94 R98 scheduled delivery starts and ends at one address" in Clock.withTimeControl { time =>
    check {
      for
        channel <- platform.events
        probe <- channel.subscribe()
        actor <- channel.runtime.start[Unit, Int](())((_, _) => Next.Stop)
        timer <- platform.sendAfter(actor.ref, ms(10), 1)
        _ <- time.awaitPendingSleepers(1)
        _ <- time.advance(9.millis, Duration.Zero)
        before <- actor.status
        _ <- time.advance(1.millis, Duration.Zero)
        end <- actor.join
        _ <- timer.join
        late <- timer.cancel
        start <- probe.take
        done <- probe.take
        closed <- actor.ref.trySend(2)
      yield
        assert(
          before == ActorStatus.Running && late == CancelOutcome.AlreadyFired && closed == Admission.Closed
        )
        assert(
          start == ActorEvent.Started(actor.address) && done == ActorEvent.Ended(actor.address, end)
        )
    }
  }

  "R98 scope exit and cancellation before a send preserve an empty mailbox" in Clock
    .withTimeControl { time =>
      check {
        for
          log <- AtomicRef.init(Vector.empty[Int])
          actor <- platform.start[Unit, Int](())((_, n) =>
            log.updateAndGet(_ :+ n).andThen(Next.Continue(()))
          )
          timer <- platform.sendAfter(actor.ref, ms(10), 1)
          _ <- time.awaitPendingSleepers(1)
          stopped <- timer.cancel
          _ <- Scope.run(
            platform.sendAfter(actor.ref, ms(10), 2).andThen(time.awaitPendingSleepers(1))
          )
          _ <- time.advance(10.millis, Duration.Zero)
          _ <- actor.drain
          values <- log.get
          closed <- platform.sendRepeated(actor.ref, ActorSchedule.fixed(ms(5)), 3)
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(5.millis, Duration.Zero)
          _ <- closed.join
          closedOutcome <- closed.cancel
        yield assert(
          stopped == CancelOutcome.Stopped && values.isEmpty && closedOutcome == CancelOutcome.Stopped
        )
      }
    }

  "R97 R98 a repeated send rearms only after admission and obeys the count" in Clock
    .withTimeControl { time =>
      check {
        val twice = must(MessageCount.of(2))
        for
          busy <- gate
          release <- gate
          log <- AtomicRef.init(Vector.empty[Int])
          actor <- platform.start[Unit, Int]((), MailboxPolicy.Bounded(capacity(1))) { (_, n) =>
            busy.completeUnitDiscard
              .andThen(release.get)
              .andThen(log.updateAndGet(_ :+ n))
              .andThen(Next.Continue(()))
          }
          _ <- actor.ref.send(1)
          _ <- busy.get
          _ <- actor.ref.send(2)
          timer <- platform.sendRepeated(actor.ref, ActorSchedule.fixed(ms(10)).upTo(twice), 3)
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(10.millis, Duration.Zero)
          _ <- await(actor.ref.waitingSenders.map(_ == 1))
          _ <- time.advance(50.millis, Duration.Zero)
          _ <- release.completeUnitDiscard
          _ <- time.awaitPendingSleepers(1)
          _ <- await(log.get.map(_.size >= 3))
          _ <- time.advance(9.millis, Duration.Zero)
          early <- log.get
          _ <- time.advance(1.millis, Duration.Zero)
          _ <- timer.join
          _ <- actor.drain
          seen <- log.get
        yield assert(early == Vector(1, 2, 3) && seen == Vector(1, 2, 3, 3))
        end for
      }
    }

  "R99 replacing a fired key removes only its own tick and frees blocked producers" in Clock
    .withTimeControl { time =>
      check {
        for
          table <- Fiber.Promise.init[ActorTimers[String, Int], Any]
          release <- gate
          log <- AtomicRef.init(Vector.empty[Int])
          actor <- platform.startTimed[Unit, Int, String]((), MailboxPolicy.Bounded(capacity(3))) {
            (timers, _, n) =>
              table
                .completeDiscard(Result.succeed(timers))
                .andThen(release.get)
                .andThen(log.updateAndGet(_ :+ n))
                .andThen(Next.Continue(()))
          }
          _ <- actor.ref.send(0)
          keys <- table.get
          _ <- actor.ref.send(1)
          _ <- keys.startSingle("refresh", ms(5), 99)
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(5.millis, Duration.Zero)
          _ <- await(actor.ref.queuedCount.map(_ == 2))
          _ <- actor.ref.send(2)
          blocked <- Fiber.init(actor.ref.send(3))
          _ <- await(actor.ref.waitingSenders.map(_ == 1))
          _ <- keys.startSingle("refresh", ms(5), 4)
          _ <- blocked.get
          _ <- release.completeUnitDiscard
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(5.millis, Duration.Zero)
          _ <- await(log.get.map(_.contains(4)))
          _ <- actor.drain
          seen <- log.get
        yield assert(seen == Vector(0, 1, 2, 3, 4))
      }
    }

  "R99 cancellation removes queued repeats and a blocked tick before space reopens" in Clock
    .withTimeControl { time =>
      check {
        for
          table <- Fiber.Promise.init[ActorTimers[Int, Int], Any]
          release <- gate
          actor <- platform.startTimed[Unit, Int, Int]((), MailboxPolicy.Bounded(capacity(1))) {
            (timers, _, _) =>
              table
                .completeDiscard(Result.succeed(timers))
                .andThen(release.get)
                .andThen(Next.Continue(()))
          }
          _ <- actor.ref.send(0)
          timers <- table.get
          _ <- timers.startRepeated(1, ActorSchedule.fixed(ms(1)), 1)
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(1.millis, Duration.Zero)
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(1.millis, Duration.Zero)
          _ <- await(actor.ref.waitingSenders.map(_ == 1))
          _ <- timers.cancel(1)
          _ <- await(actor.ref.waitingSenders.map(_ == 0))
          admitted <- actor.ref.trySend(2)
          snapshot <- actor.close
          _ <- release.completeUnitDiscard
          _ <- actor.join
        yield assert(admitted == Admission.Accepted && snapshot.contains(Vector(2)))
      }
    }

  "R98 cancelling immediately after final admission leaves the queued tick intact" in Clock
    .withTimeControl { time =>
      check {
        for
          busy <- gate
          actor <- platform.start[Unit, Int](())((_, _) =>
            busy.completeUnitDiscard.andThen(Async.never)
          )
          _ <- actor.ref.send(0)
          _ <- busy.get
          timer <- platform.sendAfter(actor.ref, ms(1), 1)
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(1.millis, Duration.Zero)
          _ <- await(actor.ref.queuedCount.map(_ == 1))
          outcome <- timer.cancel
          snapshot <- actor.close
          _ <- actor.cancel
        yield assert(outcome == CancelOutcome.AlreadyFired && snapshot.contains(Vector(1)))
      }
    }

  "R99 stopping the actor retires pending keyed alarms and forbids later delivery" in Clock
    .withTimeControl { time =>
      check {
        for
          ready <- gate
          table <- Fiber.Promise.init[ActorTimers[Int, Int], Any]
          actor <- platform.startTimed[Unit, Int, Int](()) { (timers, _, n) =>
            table
              .completeDiscard(Result.succeed(timers))
              .andThen(timers.startSingle(n, ms(5), n))
              .andThen(ready.completeUnitDiscard)
              .andThen(Async.never)
          }
          _ <- actor.ref.send(1)
          timers <- table.get
          _ <- ready.get
          _ <- time.awaitPendingSleepers(1)
          more <- Fiber.init(
            Kyo.foreachDiscard((2 to 32).toVector)(n => timers.startSingle(n, ms(5), n))
          )
          end <- actor.cancel
          _ <- more.interruptAwait
          _ <- time.advance(10.millis, Duration.Zero)
          count <- actor.ref.queuedCount
          waiters <- actor.ref.waitingSenders
        yield assert(end == ActorEnd.Cancelled && count == 0 && waiters == 0)
      }
    }

  "R98 cancelling while a scoped timer waits for space retracts its waiter" in Clock
    .withTimeControl { time =>
      check {
        for
          busy <- gate
          release <- gate
          log <- AtomicRef.init(Vector.empty[Int])
          actor <- platform.start[Unit, Int]((), MailboxPolicy.Bounded(capacity(1))) { (_, n) =>
            busy.completeUnitDiscard
              .andThen(release.get)
              .andThen(log.updateAndGet(_ :+ n))
              .andThen(Next.Continue(()))
          }
          _ <- actor.ref.send(1)
          _ <- busy.get
          _ <- actor.ref.send(2)
          timer <- platform.sendAfter(actor.ref, ms(5), 3)
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(5.millis, Duration.Zero)
          _ <- await(actor.ref.waitingSenders.map(_ == 1))
          outcome <- timer.cancel
          pending <- actor.ref.waitingSenders
          _ <- release.completeUnitDiscard
          _ <- actor.drain
          seen <- log.get
        yield assert(outcome == CancelOutcome.Stopped && pending == 0 && seen == Vector(1, 2))
      }
    }
end SchedulingCases
