package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

private[tck] trait ClockCases:
  self: ActorPlatformContract =>
  private def yieldOnce: Unit < Async = Fiber.use[Nothing, Unit, Any, Any](Async.defer(()))(_.get)

  "R573 Receive time limit on the test clock" in ActorTestClock.run { time =>
    check {
      for
        results <- AtomicRef.init(Vector.empty[Delivery[String]])
        expire = platform.receive[String, Unit]() { inbox =>
          inbox.within(ms(5000)).map(d => results.updateAndGet(_ :+ d).unit)
        }
        late <- expire
        _ <- time.awaitPending()
        _ <- time.advance(ms(5000))
        first <- late.join
        early <- expire
        _ <- time.awaitPending()
        _ <- time.advance(ms(4999))
        _ <- early.ref.send("in time")
        second <- early.join
        _ <- time.advance(ms(1))
        seen <- results.get
        pending <- time.pending.map(_.value)
      yield
        assert(first == ActorEnd.Completed && second == first && pending == 0)
        assert(seen == Vector(Delivery.TimedOut(ms(5000)), Delivery.Message("in time")))
    }
  }

  "R573 Ask deadline on the test clock follows the destination across contexts" in ActorTestClock
    .run { time =>
      check {
        for
          silent <- platform.start[Unit, Reply[Int]](())((_, _) => Next.Continue(()))
          result <- ActorTestClock.run { other =>
            for
              asking <- Fiber.init(
                Abort.run[ActorError](silent.ref.ask[Int](identity, WaitPolicy.Within(ms(10000))))
              )
              _ <- time.awaitPending()
              _ <- other.advance(ms(10000))
              _ <- time.advance(ms(9000))
              early <- asking.poll
              _ <- time.advance(ms(1000))
              outcome <- asking.get
            yield (early.isEmpty, outcome)
          }
        yield assert(result._1 && result._2 == Result.fail(ActorError.TimedOut(ms(10000))))
      }
    }

  "R573 Cleanup limit ends at sixty seconds and children inherit time" in ActorTestClock.run { time =>
    check {
      for
        child <- Fiber.Promise.init[Delivery[Unit], Any]
        parent <- platform.receive[Unit, Unit](cleanup =
          ActorCleanup.Within(ms(60000), () => Async.never)
        ) { inbox =>
          platform
            .receive[Unit, Unit]() { nested =>
              nested.within(ms(3000)).map(d => child.completeDiscard(Result.succeed(d)))
            }
            .andThen(inbox.receive.unit)
        }
        _ <- time.awaitPending()
        _ <- time.advance(ms(3000))
        result <- child.get
        _ <- parent.ref.send(())
        _ <- time.awaitPending()
        _ <- time.advance(ms(59000))
        before <- parent.status
        _ <- time.advance(ms(1000))
        end <- parent.join
      yield
        assert(result == Delivery.TimedOut(ms(3000)) && before == ActorStatus.Closing)
        assert(end == ActorEnd.Failed(CleanupTimedOut(ms(60000))))
    }
  }

  "R574 Ordered firing" in ActorTestClock.run { time =>
    check {
      val entries = Vector(
        3 -> "three",
        1 -> "one, first",
        2 -> "two",
        1 -> "one, second",
        1 -> "one, third",
        6 -> "six"
      )
      for
        log <- AtomicRef.init(Vector.empty[String])
        _ <- Kyo.foreachDiscard(entries.zipWithIndex) { case ((seconds, text), index) =>
          platform
            .receive[Unit, Unit]() { inbox =>
              inbox.within(ms(seconds * 1000)).map {
                case Delivery.TimedOut(_) => log.updateAndGet(_ :+ text).unit
                case _ => ()
              }
            }
            .andThen(await(time.pending.map(_.value).map(_ == index + 1)))
        }
        _ <- time.advanceAndAwait(ms(5000)) {
          time.pending.map(_.value).map(left => await(log.get.map(_.size == entries.size - left)))
        }
        seen <- log.get
      yield assert(seen == Vector("one, first", "one, second", "one, third", "two", "three"))
      end for
    }
  }

  "R574 No advance" in ActorTestClock.run { time =>
    check {
      for
        start <- time.now
        log <- AtomicRef.init(Vector.empty[String])
        actor <- platform.start[Unit, String](())((_, m) =>
          log.updateAndGet(_ :+ m).andThen(Next.Continue(()))
        )
        _ <- platform.sendAfter(actor.ref, ms(1000), "second")
        _ <- platform.sendAfter(actor.ref, ms(1), "early")
        _ <- Kyo.foreachDiscard((1 to 200).toVector)(_ => yieldOnce)
        still <- time.now
        before <- log.get
        _ <- time.advance(ms(2000))
        atTwo <- time.now
        _ <- time.advance(ms(1))
        now <- Clock.nowMonotonic
        _ <- actor.drain
        seen <- log.get
      yield
        assert(start == Duration.Zero && still == start && before.isEmpty)
        assert(atTwo == 2.seconds && now == 2001.millis && seen == Vector("early", "second"))
    }
  }

  "R574 One advance includes waits registered by timeout effects" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        _ <- platform.receive[Unit, Unit]() { inbox =>
          Kyo.foreachDiscard(Vector("first at 2", "then at 4", "then at 6"))(text =>
            inbox.within(ms(2000)).andThen(log.updateAndGet(_ :+ text))
          )
        }
        _ <- platform.receive[Unit, Unit]()(
          _.within(ms(3000)).andThen(log.updateAndGet(_ :+ "other at 3")).unit
        )
        _ <- time.awaitPending(must(MessageCount.of(2)))
        _ <- time.advanceAndAwait(ms(5000)) {
          time.now.map(t =>
            if t == 3.seconds then await(log.get.map(_.size == 2))
            else await(time.pending.map(_.value).map(_ == (if t == 2.seconds then 2 else 1)))
          )
        }
        seen <- log.get
      yield assert(seen == Vector("first at 2", "other at 3", "then at 4"))
    }
  }

  "R574 A forty-hop chain settles before the next wait" in ActorTestClock.run { time =>
    check {
      for
        log <- AtomicRef.init(Vector.empty[String])
        last <- platform.start[Unit, Int](())((_, n) =>
          log.updateAndGet(_ :+ s"chain after $n hops").andThen(Next.Stop)
        )
        first <- Kyo.foldLeft((1 to 40).toVector)(last.ref) { (next, _) =>
          platform
            .start[Unit, Int](()) { (_, hops) =>
              Kyo
                .foreachDiscard(Vector.fill(5)(()))(_ => yieldOnce)
                .andThen(Abort.run[ActorError](next.send(hops + 1)))
                .andThen(Next.Stop)
            }
            .map(_.ref)
        }
        _ <- platform.receive[Unit, Unit]()(
          _.within(ms(1000)).andThen(Abort.run[ActorError](first.send(0))).unit
        )
        later <- platform.receive[Unit, Unit]()(
          _.within(ms(1001)).andThen(log.updateAndGet(_ :+ "next wait")).unit
        )
        _ <- time.awaitPending(must(MessageCount.of(2)))
        _ <- time.advanceAndAwait(ms(2000))(last.join.unit)
        _ <- later.join
        seen <- log.get
      yield assert(seen == Vector("chain after 40 hops", "next wait"))
    }
  }

  "R574 A message consumes its wait once and cancellation releases the clock" in ActorTestClock.run {
    time =>
      check {
        for
          seen <- Fiber.Promise.init[(Delivery[String], Maybe[String]), Any]
          actor <- platform.receive[String, Unit]() { inbox =>
            inbox
              .within(ms(5000))
              .map(a => inbox.receive.map(b => seen.completeDiscard(Result.succeed((a, b)))))
          }
          _ <- time.awaitPending()
          _ <- actor.ref.send("a")
          _ <- await(time.pending.map(_ == ActorCount.zero))
          _ <- time.advance(ms(10000))
          _ <- actor.ref.send("b")
          pair <- seen.get
          silent <- platform.start[Unit, Reply[Int]](())((_, _) => Next.Continue(()))
          ask = silent.ref.tryAsk[Int](identity, WaitPolicy.Within(ms(60000)))
          _ <- Scope.run {
            for
              cancel <- Fiber.init(ask)
              keep <- Fiber.init(ask)
              _ <- time.awaitPending(must(MessageCount.of(2)))
              _ <- cancel.interruptAwait
              _ <- await(time.pending.map(_.value == 1))
              _ <- time.advance(ms(60000))
              answer <- keep.get
              _ <- time.pending.map(_.value).map(n => assert(n == 0 && answer.isEmpty))
              _ <- Fiber.init(ask)
              _ <- time.awaitPending()
            yield ()
          }
          _ <- await(time.pending.map(_ == ActorCount.zero))
        yield assert(pair == (Delivery.Message("a"), Present("b")))
      }
  }

  "R574 Concurrent advances serialize and registration follows committed time" in ActorTestClock
    .run { time =>
      check {
        for
          log <- AtomicRef.init(Vector.empty[String])
          actor <- platform.start[Unit, String](())((_, m) =>
            log.updateAndGet(_ :+ m).andThen(Next.Continue(()))
          )
          _ <- platform.sendAfter(actor.ref, ms(1000), "one")
          _ <- platform.sendAfter(actor.ref, ms(5000), "five")
          open <- gate
          resume <- gate
          first <- Fiber.init(
            time.advanceAndAwait(ms(2000))(open.completeUnitDiscard.andThen(resume.get))
          )
          _ <- open.get
          second <- Fiber.init(time.advance(ms(2000)))
          _ <- platform.sendAfter(actor.ref, ms(2000), "three")
          _ <- resume.completeUnitDiscard
          _ <- first.get
          _ <- second.get
          now <- time.now
          _ <- actor.drain
          seen <- log.get
        yield assert(now == 4.seconds && seen == Vector("one", "three"))
      }
    }
end ClockCases
