package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must
import moonrockz.lander.testkit.Waits

private[tck] trait ScheduleParityCases:
  self: ActorPlatformContract =>

  "R578 Count limit" in ActorTestClock.run { time =>
    check {
      val schedule = ActorSchedule.fixed(ms(1000)).upTo(must(MessageCount.of(3)))
      for
        log <- AtomicRef.init(Vector.empty[String])
        actor <- platform.start[Unit, String](())((_, m) =>
          log.updateAndGet(_ :+ m).andThen(Next.Continue(()))
        )
        timer <- platform.sendRepeated(actor.ref, schedule, "tick")
        _ <- time.advance(ms(10000))
        end <- actor.drain
        seen <- log.get
        result <- timer.cancel
      yield
        assert(end == ActorEnd.Completed && result == CancelOutcome.AlreadyFired)
        assert(seen == Vector("tick", "tick", "tick"))
    }
  }

  private def recorder(log: AtomicRef[Vector[String]]) =
    platform.start[Unit, String]((), MailboxPolicy.Unbounded)((_, m) =>
      log.updateAndGet(_ :+ m).andThen(Next.Continue(()))
    )

  "R575 Send after a delay" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        actor <- recorder(log)
        timer <- platform.sendAfter(actor.ref, ms(30000), "expire")
        _ <- time.advance(ms(29999))
        before <- log.get
        _ <- time.advance(ms(1))
        _ <- await(log.get.map(_.nonEmpty))
        _ <- time.advance(ms(300000))
        result <- timer.cancel
        _ <- actor.drain
        seen <- log.get
      yield assert(
        before.isEmpty && result == CancelOutcome.AlreadyFired && seen == Vector("expire")
      )
    }
  }

  "R575 Cancel before the send" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        actor <- recorder(log)
        timer <- platform.sendAfter(actor.ref, ms(30000), "expire")
        _ <- time.advance(ms(29000))
        first <- timer.cancel
        second <- timer.cancel
        _ <- time.advance(ms(300000))
        immediate <- platform.sendAfter(actor.ref, ms(1000), "never").map(_.cancel)
        _ <- time.advance(ms(300000))
        _ <- actor.drain
        seen <- log.get
      yield assert(
        first == CancelOutcome.Stopped && first == second && second == immediate && seen.isEmpty
      )
    }
  }

  "R575 Cancel after the send" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        hold <- gate
        started <- gate
        actor <- platform.start[Unit, String](()) { (_, m) =>
          started.completeUnitDiscard
            .andThen(hold.get)
            .andThen(log.updateAndGet(_ :+ m))
            .andThen(Next.Continue(()))
        }
        _ <- actor.ref.send("hold").andThen(started.get)
        timer <- platform.sendAfter(forwarding(actor.ref), ms(1000), "tick")
        _ <- time.advance(ms(1000))
        before <- actor.ref.queuedCount
        result <- timer.cancel
        after <- actor.ref.queuedCount
        _ <- hold.completeUnitDiscard.andThen(actor.drain)
        seen <- log.get
      yield assert(
        before == 1 && after == 1 && result == CancelOutcome.AlreadyFired && seen == Vector(
          "hold",
          "tick"
        )
      )
    }
  }

  "R575 Scope exit" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        actor <- recorder(log)
        timer <- Scope.run(platform.sendAfter(actor.ref, ms(1000), "expire"))
        outcome <- timer.cancel
        _ <- time.advance(ms(10000))
        target = TimerDestination.actor(actor.ref)
        ended <- TimerScope.run { owner =>
          owner
            .sendAfter(target, ms(1000), "a")
            .andThen(owner.sendRepeated(target, ActorSchedule.fixed(ms(1000)), "b"))
            .andThen(owner)
        }
        one <- Abort.run[ActorError](ended.sendAfter(target, ms(1000), "a"))
        many <- Abort.run[ActorError](
          ended.sendRepeated(target, ActorSchedule.fixed(ms(1000)), "b")
        )
        pending <- time.pending.map(_.value)
        _ <- actor.drain
        seen <- log.get
      yield
        assert(outcome == CancelOutcome.Stopped && seen.isEmpty && pending == 0)
        assert(one == Result.fail(ActorError.Closed) && many == Result.fail(ActorError.Closed))
    }
  }

  "R575 Completed timers release registrations and exit cancels remaining alarms" in ActorTestClock
    .run { time =>
      check {
        for
          actor <- platform.start[Unit, Int]((), MailboxPolicy.Unbounded)((_, _) =>
            Next.Continue(())
          )
          target = TimerDestination.actor(actor.ref)
          counts <- TimerScope.run { owner =>
            for
              _ <- Kyo.foreachDiscard((0 until 50).toVector) { n =>
                owner
                  .sendAfter(target, ms(1000), n)
                  .andThen(owner.sendAfter(target, ms(1000), n).map(_.cancel))
              }
              // A timer leaves the counts just after its `cancel` or scope exit returns.
              before <- Waits.eventually(owner.active.map(_.value))(_ == 50)
              _ <- time.advance(ms(1000))
              _ <- await(owner.active.map(_ == ActorCount.zero))
              empty <- Waits.eventually(time.pending.map(_.value))(_ == 0)
              _ <- owner.sendAfter(target, ms(1000), 1)
              _ <- owner.sendRepeated(target, ActorSchedule.fixed(ms(1000)), 2)
              left <- time.pending.map(_.value)
            yield (before, empty, left)
          }
          after <- Waits.eventually(time.pending.map(_.value))(_ == 0)
        yield assert(counts == (50, 0, 2) && after == 0)
      }
    }

  private def forwarding(ref: ActorRef[String]): ActorRef[String] = new ActorRef[String]:
    export ref.{address, queuedCount, waitingSenders, eventTarget, trySend, send, sendTick, ask}

  "R576 Full mailbox R580 Forward a blocked tick" in ActorTestClock.run { time =>
    check {
      for _ <- Kyo.foreachDiscard(Vector("admit", "cancel")) { action =>
          for
            log <- AtomicRef.init(Vector.empty[String])
            release <- gate
            actor <- platform.start[Unit, String]((), MailboxPolicy.Bounded(capacity(1))) { (_, m) =>
              log.updateAndGet(_ :+ m).andThen(release.get).andThen(Next.Continue(()))
            }
            _ <- actor.ref.send("hold").andThen(await(log.get.map(_.nonEmpty)))
            _ <- time.advance(ms(1))
            _ <- actor.ref.send("queued")
            timer <- platform.sendAfter(forwarding(actor.ref), ms(1000), "tick")
            _ <- time.advance(ms(5000))
            full <- actor.ref.queuedCount
            blocked <- actor.ref.waitingSenders
            _ <- if action == "cancel" then timer.cancel.unit else Async.defer(())
            _ <- release.completeUnitDiscard
            _ <- timer.join
            result <- timer.cancel
            _ <- time.advance(ms(5000))
            _ <- actor.drain
            seen <- log.get
          yield
            assert(full == 1 && blocked == 1)
            if action == "cancel" then
              assert(result == CancelOutcome.Stopped && seen == Vector("hold", "queued"))
            else
              assert(
                result == CancelOutcome.AlreadyFired && seen == Vector("hold", "queued", "tick")
              )
        }
      yield ()
    }
  }

  "R576 Closed target" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        actor <- recorder(log)
        single <- platform.sendAfter(actor.ref, ms(5000), "late")
        repeated <- platform.sendRepeated(actor.ref, ActorSchedule.fixed(ms(1000)), "tick")
        _ <- time.advance(ms(2000))
        _ <- actor.drain
        _ <- time.advance(ms(10000))
        a <- single.cancel
        b <- repeated.cancel
        seen <- log.get
        hub <- platform.events
        sub <- hub.subscribe()
        once <- hub.runtime.start[Unit, String](())((_, _) => Next.Stop)
        _ <- platform.sendRepeated(once.ref, ActorSchedule.fixed(ms(1000)), "tick")
        _ <- time.advanceAndAwait(ms(10000))(once.join.unit)
        _ <- sub.take.andThen(sub.take)
        rejected <- sub.take
        more <- sub.poll
      yield
        assert(a == CancelOutcome.Stopped && b == a && seen == Vector("tick", "tick"))
        assert(
          rejected == ActorEvent.Undelivered(once.address, Undelivered.Closed, None) && more.isEmpty
        )
    }
  }

  "R576 Custom errors fail the scope and contramap delivers twice on live time" in check {
    for
      broken <- ActorTestClock.run { time =>
        val target = TimerDestination[String](text => Abort.fail(new Exception(s"no $text")))
        Abort.run[ActorError](
          TimerScope.run(_.sendAfter(target, ms(1000), "tick").andThen(time.advance(ms(1000))))
        )
      }
      queue <- Channel.init[String](2)
      numbers = TimerDestination.channel(queue).contramap[Int](n => s"number $n")
      _ <- TimerScope.run(
        _.sendRepeated(
          numbers,
          ActorSchedule.fixed(ms(1)).upTo(must(MessageCount.of(2))),
          7
        ).map(_.join)
      )
      first <- queue.take
      second <- queue.take
    yield
      broken match
        case Result.Failure(ActorError.Failed(cause)) => assert(cause.getMessage == "no tick")
        case _ => fail("missing timer failure")
      assert(first == "number 7" && second == first)
  }

  "R578 Backpressure delays the next send" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        release <- gate
        worker <- platform.start[Unit, String]((), MailboxPolicy.Bounded(capacity(1))) { (_, m) =>
          log.updateAndGet(_ :+ m).andThen(release.get).andThen(Next.Continue(()))
        }
        _ <- worker.ref.send("hold").andThen(await(log.get.map(_.nonEmpty)))
        _ <- time.advance(ms(1))
        _ <- worker.ref.send("queued")
        timer <- platform.sendRepeated(worker.ref, ActorSchedule.fixed(ms(10000)), "tick")
        _ <- time.advance(ms(12000))
        blocked <- log.get
        _ <- release.completeUnitDiscard
        _ <- time.awaitPending()
        _ <- await(log.get.map(_.size == 3))
        _ <- time.advance(ms(9999))
        before <- log.get
        _ <- time.advance(ms(1))
        _ <- timer.cancel
        _ <- worker.drain
        seen <- log.get
      yield
        assert(blocked == Vector("hold") && before == Vector("hold", "queued", "tick"))
        assert(seen == (before :+ "tick"))
    }
  }

  "R578 Growing delays share deadline order with fixed sends" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        worker <- recorder(log)
        timer <- platform.sendRepeated(
          worker.ref,
          ActorSchedule.exponential(ms(1000), ms(4000)),
          "try"
        )
        _ <- Kyo.foreachDiscard((1 to 15).toVector)(n =>
          platform.sendAfter(worker.ref, ms(n * 1000), n.toString)
        )
        _ <- time.advance(ms(15000))
        _ <- timer.cancel
        _ <- worker.drain
        seen <- log.get
      yield
        assert(seen.head == "try" && seen.size == 20)
        assert(
          seen.sliding(2).collect { case Vector(n, "try") => n }.toList == List(
            "3",
            "7",
            "11",
            "15"
          )
        )
    }
  }

  "R578 Repeat cancellation by owner, nested scope and handler" in ActorTestClock.run { time =>
    check {
      val second = ActorSchedule.fixed(ms(1000))
      for
        log <- AtomicRef.init(Vector.empty[String])
        worker <- recorder(log)
        timer <- platform.sendRepeated(worker.ref, second, "a")
        _ <- time.advance(ms(2000))
        stopped <- timer.cancel
        _ <- time.advance(ms(5000))
        _ <- Scope.run(
          platform.sendRepeated(worker.ref, second, "b").andThen(time.advance(ms(1000)))
        )
        _ <- time.advance(ms(5000))
        _ <- worker.drain
        seen <- log.get
        handle <- Fiber.Promise.init[ActorTimer, Any]
        ticks <- AtomicRef.init(Vector.empty[String])
        self <- platform.start[Unit, String](()) { (_, m) =>
          ticks.updateAndGet(_ :+ m).map { values =>
            if values.size == 2 then handle.get.map(_.cancel).andThen(Next.Stop)
            else Next.Continue(())
          }
        }
        own <- platform.sendRepeated(self.ref, second, "tick")
        _ <- handle.completeDiscard(Result.succeed(own))
        _ <- time.advanceAndAwait(ms(10000)) {
          await(ticks.get.map(_.nonEmpty))
            .andThen(time.now.map(t => if t == 15.seconds then self.join.unit else ()))
        }
        result <- ticks.get
      yield
        assert(stopped == CancelOutcome.Stopped && seen == Vector("a", "a", "b"))
        assert(result == Vector("tick", "tick"))
      end for
    }
  }

  "R574 R575 Timer sends and a receive limit share one order" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        actor <- recorder(log)
        _ <- platform.sendAfter(actor.ref, ms(3000), "timer at 3")
        _ <- platform.sendAfter(actor.ref, ms(1000), "timer at 1")
        _ <- platform.receive[Unit, Unit]()(
          _.within(ms(2000)).andThen(log.updateAndGet(_ :+ "limit at 2")).unit
        )
        _ <- time.awaitPending(must(MessageCount.of(3)))
        _ <- time.advanceAndAwait(ms(5000))(
          time.pending.map(_.value).map(left => await(log.get.map(_.size == 3 - left)))
        )
        seen <- log.get
      yield assert(seen == Vector("timer at 1", "limit at 2", "timer at 3"))
    }
  }
end ScheduleParityCases
