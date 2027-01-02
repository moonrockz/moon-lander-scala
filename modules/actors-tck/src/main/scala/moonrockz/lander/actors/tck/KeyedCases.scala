package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

private[tck] trait KeyedCases:
  self: ActorPlatformContract =>

  private enum Key:
    case Poll, Expire
  import Key.*

  private def held(runtime: ActorRuntime, policy: MailboxPolicy = MailboxPolicy.default) =
    for
      log <- AtomicRef.init(Vector.empty[String])
      table <- Fiber.Promise.init[ActorTimers[Key, String], Any]
      release <- gate
      actor <- runtime.startTimed[Unit, String, Key]((), policy) { (timers, _, text) =>
        if text == "hold" then
          table
            .completeDiscard(Result.succeed(timers))
            .andThen(release.get)
            .andThen(Next.Continue(()))
        else log.updateAndGet(_ :+ text).andThen(Next.Continue(()))
      }
      _ <- actor.ref.send("hold")
      keys <- table.get
    yield (actor, keys, release, log)

  "R579 Replace by key" in ActorTestClock.run { time =>
    check {
      for
        row <- held(platform)
        (actor, keys, release, log) = row
        _ <- keys.startSingle(Poll, ms(5000), "five")
        _ <- keys.startSingle(Poll, ms(2000), "two")
        _ <- keys.startSingle(Expire, ms(3000), "other key")
        _ <- time.advance(ms(10000))
        _ <- release.completeUnitDiscard.andThen(actor.drain)
        seen <- log.get
      yield assert(seen == Vector("two", "other key"))
    }
  }

  "R579 A single expiry and repeated poll share the table" in ActorTestClock.run { time =>
    check {
      for
        row <- held(platform)
        (actor, keys, release, log) = row
        _ <- keys.startRepeated(Poll, ActorSchedule.fixed(ms(2000)), "poll")
        _ <- keys.startSingle(Expire, ms(5000), "expire")
        _ <- time.advance(ms(7000))
        _ <- release.completeUnitDiscard.andThen(actor.drain)
        seen <- log.get
      yield assert(seen == Vector("poll", "poll", "expire", "poll"))
    }
  }

  "R579 Stale message after replacement" in ActorTestClock.run { time =>
    check {
      for
        row <- held(platform)
        (actor, keys, release, log) = row
        _ <- keys.startRepeated(Poll, ActorSchedule.fixed(ms(1000)), "old")
        _ <- time.advance(ms(4000))
        before <- actor.ref.queuedCount
        _ <- actor.ref.send("a")
        _ <- keys.startRepeated(Poll, ActorSchedule.fixed(ms(3000)), "new")
        _ <- release.completeUnitDiscard
        _ <- time.advance(ms(7000))
        _ <- actor.drain
        seen <- log.get
      yield assert(before == 4 && seen == Vector("a", "new", "new"))
    }
  }

  "R579 Stale message after cancel" in ActorTestClock.run { time =>
    check {
      for
        row <- held(platform)
        (actor, keys, release, log) = row
        _ <- keys.startSingle(Expire, ms(2000), "shutdown")
        _ <- keys.startSingle(Poll, ms(3000), "poll")
        _ <- time.advance(ms(1000)).andThen(actor.ref.send("a"))
        _ <- time.advance(ms(1000)).andThen(actor.ref.send("b"))
        _ <- time.advance(ms(1000))
        before <- actor.ref.queuedCount
        _ <- keys.cancel(Expire)
        _ <- release.completeUnitDiscard
        _ <- time.advance(ms(10000))
        _ <- actor.drain
        seen <- log.get
      yield assert(before == 4 && seen == Vector("a", "b", "poll"))
    }
  }

  "R579 Scheduled sends keep admitted messages" in ActorTestClock.run { time =>
    check {
      for
        row <- held(platform)
        (actor, keys, release, log) = row
        _ <- keys.startSingle(Poll, ms(1000), "keyed")
        timer <- platform.sendAfter(actor.ref, ms(1000), "plain")
        _ <- time.advance(ms(1000))
        before <- actor.ref.queuedCount
        outcome <- timer.cancel
        _ <- keys.cancel(Poll)
        _ <- release.completeUnitDiscard.andThen(actor.drain)
        seen <- log.get
      yield assert(before == 2 && outcome == CancelOutcome.AlreadyFired && seen == Vector("plain"))
    }
  }

  "R579 Actor end stops timers" in ActorTestClock.run { time =>
    check {
      for
        hub <- platform.events
        sub <- hub.subscribe()
        row <- held(hub.runtime)
        (actor, keys, release, _) = row
        _ <- keys.startSingle(Poll, ms(5000), "never")
        _ <- keys.startRepeated(Expire, ActorSchedule.fixed(ms(5000)), "never")
        _ <- release.completeUnitDiscard.andThen(actor.drain)
        _ <- time.advance(ms(60000))
        late <- keys.tryStartRepeated(
          Poll,
          ActorSchedule.fixed(ms(1000)).upTo(MessageCount.one),
          "late"
        )
        _ <- sub.take.andThen(sub.take)
        more <- sub.poll
        pending <- time.pending.map(_.value)
      yield assert(late == TimerStart.Closed && more.isEmpty && pending == 0)
    }
  }

  "R579 A waiting select survives cancellation and a bounded producer gets the space" in ActorTestClock
    .run { time =>
      check {
        for
          table <- Fiber.Promise.init[ActorTimers[Key, String], Any]
          pair <- Fiber.Promise.init[(Maybe[String], Maybe[String], Int), Any]
          actor <- platform.receive[String, Key]() { box =>
            for
              _ <- box.timers.startRepeated(Poll, ActorSchedule.fixed(ms(1000)), "old")
              _ <- table.completeDiscard(Result.succeed(box.timers))
              a <- box.select(_ != "old")
              b <- box.select(_ != "old")
              n <- box.queuedCount.map(_.value)
              _ <- pair.completeDiscard(Result.succeed((a, b, n)))
            yield ()
          }
          keys <- table.get
          _ <- time.advance(ms(3000))
          before <- actor.ref.queuedCount
          _ <- keys.cancel(Poll)
          after <- actor.ref.queuedCount
          _ <- actor.ref.send("a").andThen(actor.ref.send("b"))
          actual <- pair.get
          second <- Fiber.Promise.init[ActorTimers[Key, String], Any]
          answer <- Fiber.Promise.init[Maybe[String], Any]
          full <- platform.receive[String, Key](MailboxPolicy.Bounded(capacity(1))) { box =>
            box.timers
              .startSingle(Poll, ms(1000), "old")
              .andThen(second.completeDiscard(Result.succeed(box.timers)))
              .andThen(box.select(_ != "old"))
              .map(m => answer.completeDiscard(Result.succeed(m)))
          }
          other <- second.get
          _ <- time.advance(ms(1000))
          producer <- Fiber.init(full.ref.send("wanted"))
          _ <- await(full.ref.waitingSenders.map(_ == 1))
          _ <- time.advance(ms(1000))
          blocked <- full.ref.queuedCount
          _ <- other.cancel(Poll)
          _ <- producer.get
          wanted <- answer.get
        yield
          assert(before == 3 && after == 0 && actual == (Present("a"), Present("b"), 0))
          assert(blocked == 1 && wanted.contains("wanted"))
      }
    }

  "R579 A selector cancelling its own candidate cannot claim it" in ActorTestClock.run { time =>
    check {
      for
        release <- gate
        pair <- Fiber.Promise.init[(Maybe[String], Maybe[String]), Any]
        actor <- platform.receive[String, Key]() { box =>
          for
            _ <- box.timers.startRepeated(Poll, ActorSchedule.fixed(ms(1000)), "tick")
            _ <- release.get
            a <- box.select(m =>
              if m == "tick" then box.timers.cancel(Poll).andThen(true) else true
            )
            b <- box.receive
            _ <- pair.completeDiscard(Result.succeed((a, b)))
          yield ()
        }
        _ <- time.awaitPending()
        _ <- time.advance(ms(2000))
        _ <- actor.ref.send("a").andThen(actor.ref.send("b"))
        _ <- release.completeUnitDiscard
        actual <- pair.get
      yield assert(actual == (Present("a"), Present("b")))
    }
  }

  "R579 A failing selector keeps only the unmatched text after cancellation" in ActorTestClock.run {
    time =>
      check {
        for
          release <- gate
          result <- Fiber.Promise.init[(String, Int), Any]
          actor <- platform.receive[String, Key]() { box =>
            for
              _ <- box.timers.startRepeated(Poll, ActorSchedule.fixed(ms(1000)), "tick")
              _ <- release.get
              selected <- Abort.run[Throwable](
                box.select(m =>
                  if m == "a" then
                    box.timers.cancel(Poll).andThen(Abort.fail(new Exception("bad text")))
                  else false
                )
              )
              n <- box.queuedCount.map(_.value)
              _ <- result.completeDiscard(
                Result.succeed(
                  (selected.foldError(_ => "unexpected", _.failureOrPanic.getMessage), n)
                )
              )
            yield ()
          }
          _ <- time.awaitPending()
          _ <- time.advance(ms(2000))
          _ <- actor.ref.send("a")
          _ <- time.advance(ms(1000))
          _ <- release.completeUnitDiscard
          actual <- result.get
        yield assert(actual == ("bad text", 1))
      }
  }

  "R579 Close omits cancelled ticks and drain reports one rejected tick" in ActorTestClock.run {
    time =>
      check {
        for
          hub <- platform.events
          sub <- hub.subscribe()
          row <- held(hub.runtime)
          (actor, keys, release, _) = row
          _ <- keys.startSingle(Poll, ms(1000), "stale")
          _ <- keys.startSingle(Expire, ms(1000), "kept")
          _ <- time.advance(ms(1000))
          _ <- keys.cancel(Poll)
          snapshot <- actor.close
          _ <- release.completeUnitDiscard.andThen(actor.join)
          _ <- sub.take.andThen(sub.take)
          more <- sub.poll
          second <- held(hub.runtime)
          (draining, timers, open, log) = second
          _ <- timers.startSingle(Poll, ms(5000), "rejected")
          _ <- time.advance(ms(1000))
          end <- Fiber.init(draining.drain)
          _ <- await(draining.status.map(_ == ActorStatus.Closing))
          _ <- time.advance(ms(5000))
          _ <- open.completeUnitDiscard.andThen(end.get)
          _ <- sub.take
          event <- sub.take
          _ <- sub.take
          extra <- sub.poll
          seen <- log.get
        yield
          assert(snapshot.contains(Vector("kept")) && more.isEmpty)
          assert(
            event == ActorEvent.Undelivered(
              draining.address,
              Undelivered.Closed
            ) && extra.isEmpty && seen.isEmpty
          )
      }
  }

  "R579 A blocked generation can be withdrawn without losing its neighbour" in ActorTestClock.run {
    time =>
      check {
        for
          row <- held(platform, MailboxPolicy.Bounded(capacity(1)))
          (actor, keys, release, log) = row
          _ <- keys.startSingle(Poll, ms(1000), "waits")
          _ <- keys.startSingle(Expire, ms(2000), "cancelled")
          _ <- time.advance(ms(1))
          _ <- actor.ref.send("a")
          _ <- time.advance(ms(3000))
          full <- actor.ref.queuedCount
          blocked <- actor.ref.waitingSenders
          _ <- keys.cancel(Expire)
          _ <- release.completeUnitDiscard
          _ <- await(log.get.map(_.size == 2))
          _ <- time.advance(ms(3000))
          _ <- actor.drain
          seen <- log.get
        yield assert(full == 1 && blocked == 2 && seen == Vector("a", "waits"))
      }
  }

  "R579 A key is released only after the last queued tick leaves" in ActorTestClock.run { time =>
    check {
      val twice = ActorSchedule.fixed(ms(1000)).upTo(must(MessageCount.of(2)))
      for
        table <- Fiber.Promise.init[ActorTimers[Int, Int], Any]
        release <- gate
        actor <- platform.startTimed[Unit, Int, Int](()) { (timers, _, _) =>
          table
            .completeDiscard(Result.succeed(timers))
            .andThen(release.get)
            .andThen(Next.Continue(()))
        }
        _ <- actor.ref.send(0)
        keys <- table.get
        _ <- Kyo.foreachDiscard((0 until 20).toVector)(n =>
          keys.startSingle(n, ms(1000), 1).andThen(keys.startRepeated(n + 100, twice, 1))
        )
        _ <- time.advance(ms(1000)).andThen(time.advance(ms(1000)))
        retained <- keys.keyCount.map(_.value)
        before <- actor.ref.queuedCount
        _ <- keys.cancel(100)
        after <- actor.ref.queuedCount
        _ <- release.completeUnitDiscard
        _ <- await(keys.keyCount.map(_ == ActorCount.zero))
        _ <- actor.drain
        pending <- time.pending.map(_.value)
      yield assert(retained == 40 && before == 60 && after == 58 && pending == 0)
      end for
    }
  }

  "R579 Fifty successive replacements leave one alarm and cancelling an absent key is harmless" in ActorTestClock
    .run { time =>
      check {
        for
          row <- held(platform)
          (actor, keys, release, log) = row
          _ <- Kyo.foreachDiscard((1 to 50).toVector)(_ => keys.startSingle(Poll, ms(1000), "one"))
          _ <- keys.cancel(Expire)
          pending <- time.pending.map(_.value)
          _ <- time.advance(ms(1000))
          _ <- release.completeUnitDiscard.andThen(actor.drain)
          after <- time.pending.map(_.value)
          seen <- log.get
        yield assert(pending == 1 && seen == Vector("one") && after == 0)
      }
    }

  "R579 Cross-task cancellation at the 64-message batch boundary" in ActorTestClock.run { time =>
    check {
      Kyo.foreachDiscard((61 to 66).toVector) { before =>
        for
          table <- Fiber.Promise.init[ActorTimers[Key, String], Any]
          log <- AtomicRef.init(Vector.empty[String])
          release <- gate
          boundary <- gate
          resume <- gate
          actor <- platform.startTimed[Unit, String, Key](()) { (keys, _, m) =>
            if m == "hold" then
              table
                .completeDiscard(Result.succeed(keys))
                .andThen(release.get)
                .andThen(Next.Continue(()))
            else
              log.updateAndGet(_ :+ m).map { history =>
                if history.size == before then
                  boundary.completeUnitDiscard.andThen(resume.get).andThen(Next.Continue(()))
                else Next.Continue(())
              }
          }
          _ <- actor.ref.send("hold")
          keys <- table.get
          _ <- keys.startSingle(Poll, ms(1000), "tick")
          _ <- Kyo.foreachDiscard(Vector.fill(before)("text"))(actor.ref.send)
          _ <- time.advance(ms(1000))
          _ <- actor.ref.send("last")
          _ <- release.completeUnitDiscard.andThen(boundary.get)
          _ <- keys.cancel(Poll)
          _ <- resume.completeUnitDiscard
          _ <- time.advance(ms(1000))
          _ <- actor.drain
          seen <- log.get
        yield assert(seen == (Vector.fill(before)("text") :+ "last"))
      }
    }
  }
end KeyedCases
