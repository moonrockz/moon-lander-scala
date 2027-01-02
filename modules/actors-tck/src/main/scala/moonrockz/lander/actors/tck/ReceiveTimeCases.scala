package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

private[tck] trait ReceiveTimeCases:
  self: ReceiveContract =>
  private enum Login:
    case Noise(text: String)
    case Credentials(pin: Int)
    case Hello(name: String)
  import Login.*
  import ScriptStep.*

  private def hello = Receive.select[Login, String] {
    case Hello(name) => Present(name)
    case _ => Absent
  }
  private def login = hello
    .zipWith(Receive.select[Login, Int] {
      case Credentials(pin) => Present(pin)
      case _ => Absent
    })((name, pin) => s"$name:$pin")
    .within(ms(5000))(Receive.done("timed out"))

  "R582 Two independent steps R583 Unit test of a protocol" in check {
    val program = login
    val input = Vector(Noise("x"), Credentials(7), Hello("ann"), Noise("y"))
    for
      result <- ReceiveTest.runMessages(program, input)
      run <- ReceiveTest.runTest(program, input)
      actor <- runtime.startReceive(program)
      _ <- Kyo.foreachDiscard(input.take(3))(actor.ref.send)
      end <- actor.join
    yield
      assert(result == Present("ann:7") && run.result == result)
      assert(run.remaining == Vector(Noise("x"), Noise("y")))
      assert(end == ReceiveEnd.Finished("ann:7"))
  }

  "R583 Reuse a description concurrently" in check {
    val program = login
    val noise = Vector(Noise("a"), Noise("b"))
    val pair = Receive.next[Int].zip(Receive.next[Int])
    for
      first <- Fiber.init(ReceiveTest.runTest(program, Vector(Noise("x"), Hello("ann"))))
      second <- ReceiveTest.runTest(program, Vector(Hello("ann")), TestEnd.Expire)
      waited <- first.get
      expired <- ReceiveTest.runTest(
        hello.within(ms(10))(Receive.done("timed out")),
        noise,
        TestEnd.Expire
      )
      ab <- ReceiveTest.runMessages(pair, Vector(1, 2))
      cd <- ReceiveTest.runMessages(pair, Vector(3, 4))
    yield
      assert(waited.outcome == TestOutcome.Waiting && waited.remaining == Vector(Noise("x")))
      assert(second.result == Present("timed out") && second.remaining.isEmpty)
      assert(expired.result == second.result && expired.remaining == noise)
      assert(ab == Present((1, 2)) && cd == Present((3, 4)))
    end for
  }

  "R586 Skip an earlier message" in check {
    val next = Receive.next[String]
    val choose = Receive.select[String, String](s => if s == "B" then Present(s) else Absent)
    val program = choose.zip(next).zipWith(next)((p, last) => Vector(p._1, p._2, last))
    val abc = Vector("A", "B", "C")
    for
      fixed <- ReceiveTest.runMessages(program, abc)
      actor <- runtime.startReceive(program)
      _ <- Kyo.foreachDiscard(abc)(actor.ref.send)
      end <- actor.join
    yield
      assert(fixed == Present(Vector("B", "A", "C")))
      assert(end == ReceiveEnd.Finished(Vector("B", "A", "C")))
  }

  "R586 Match after waiting" in ActorTestClock.run { time =>
    check {
      for
        scanned <- gate
        choose = Receive.select[String, String](s =>
          if s == "B" then scanned.completeUnitDiscard.andThen(Absent)
          else if s == "C" then Present(s)
          else Absent
        )
        program = choose
          .within(ms(30))(Receive.done("timeout"))
          .zip(Receive.next[String])
          .zip(Receive.next[String])
        actor <- runtime.startReceive(program)
        _ <- actor.ref.send("A").andThen(actor.ref.send("B"))
        _ <- scanned.get.andThen(time.awaitPending())
        _ <- actor.ref.send("C")
        end <- actor.join
        left <- time.pending
      yield assert(end == ReceiveEnd.Finished((("C", "A"), "B")) && left == ActorCount.zero)
    }
  }

  "R586 Failed projection" in check {
    val error = new Exception("bad")
    val read = Receive.select[String, String](_ => Abort.fail(error))
    for
      run <- ReceiveTest.runTest(read.recover(_ => Receive.next[String]), Vector("bad", "next"))
      actor <- runtime.startReceive(
        read.recover(e => Receive.done(s"recovered ${e.getMessage}")).zip(Receive.next[String])
      )
      _ <- actor.ref.send("bad")
      end <- actor.join
    yield
      assert(run.result == Present("bad") && run.remaining == Vector("next"))
      assert(end == ReceiveEnd.Finished(("recovered bad", "bad")))
  }

  private def blocked(ref: ActorRef[String]): Unit < Async =
    ref.waitingSenders.map(n =>
      if n == 1 then ()
      else Fiber.use[Nothing, Unit, Any, Any](Async.defer(()))(_.get).andThen(blocked(ref))
    )

  private def capacity(
      limit: moonrockz.lander.core.TimeLimit,
      skip: String,
      matching: String,
      fallback: String
  )(using AssertScope) =
    ActorTestClock.run { time =>
      check {
        for
          expired <- gate
          resume <- gate
          choose = Receive.select[String, String](s => if s == matching then Present(s) else Absent)
          read = choose
            .within(limit)(Receive.done(fallback))
            .flatMap(value =>
              Receive.eval[String, String](
                expired.completeUnitDiscard.andThen(resume.get).andThen(value)
              )
            )
          actor <- runtime.startReceive(
            read.zip(Receive.next[String]).zip(choose),
            MailboxPolicy.Bounded(must(MailboxCapacity.of(1)))
          )
          _ <- actor.ref.send(skip)
          full <- actor.ref.trySend(matching)
          producer <- Fiber.init(actor.ref.send(matching))
          _ <- blocked(actor.ref).andThen(time.awaitPending())
          _ <- time.advance(limit).andThen(expired.get)
          queued <- actor.ref.queuedCount
          pending <- producer.poll
          _ <- resume.completeUnitDiscard.andThen(producer.get)
          end <- actor.join
        yield
          assert(full == Admission.Full && pending.isEmpty && queued == 1)
          assert(end == ReceiveEnd.Finished(((fallback, skip), matching)))
      }
    }

  "R586 Select timeout at 20 ms" in capacity(ms(20), "skip", "match", "expired")
  "R586 Count skipped mail before dequeue at 30 ms" in capacity(ms(30), "A", "B", "timed out")

  "R585 Timeout preserves the mailbox" in ActorTestClock.run { time =>
    check {
      val next = Receive.next[String]
      def example(fallback: String, late: String) =
        for
          expired <- gate
          first = next.within(ms(10))(Receive.eval(expired.completeUnitDiscard.andThen(fallback)))
          actor <- runtime.startReceive(first.zip(next))
          _ <- time.awaitPending().andThen(time.advance(ms(10))).andThen(expired.get)
          _ <- actor.ref.send(late)
          end <- actor.join
        yield assert(end == ReceiveEnd.Finished((fallback, late)))
      example("expired", "message").andThen(example("timed out", "late"))
    }
  }

  "R587 Nested budget and equal budgets" in check {
    val next = Receive.next[String]
    val inner = next.within(ms(10))(Receive.done("inner"))
    def expire(program: Receive[String, String]) =
      ReceiveTest.runTest(program, Vector.empty, TestEnd.Expire).map(_.result)
    val nested =
      next.within(ms(10))(next.within(ms(5))(Receive.done("A"))).within(ms(12))(Receive.done("B"))
    for
      longer <- expire(inner.within(ms(20))(Receive.done("outer")))
      shorter <- expire(inner.within(ms(5))(Receive.done("outer")))
      tie <- expire(inner.within(ms(10))(Receive.done("outer")))
      result <- expire(nested)
      scripted <- ReceiveTest.runScript(nested, Vector(Advance(ms(12))))
    yield
      assert(longer == Present("inner") && shorter == Present("outer") && tie == shorter)
      assert(result == Present("B") && scripted.result == result)
  }

  "R587 Work between waits" in ActorTestClock.run { time =>
    check {
      for
        working <- gate
        resume <- gate
        next = Receive.next[String]
        sum = next.flatMap(s =>
          Receive
            .eval[String, Unit](working.completeUnitDiscard.andThen(resume.get))
            .andThen(next.map(s + _))
        )
        actor <- runtime.startReceive(sum.within(ms(30))(Receive.done("timed out")))
        _ <- time.awaitPending().andThen(time.advance(ms(15)))
        _ <- actor.ref.send("a").andThen(working.get)
        _ <- time.advance(ms(60)).andThen(resume.completeUnitDiscard)
        _ <- time.awaitPending().andThen(time.advance(ms(14)))
        _ <- actor.ref.send("b")
        end <- actor.join
      yield assert(end == ReceiveEnd.Finished("ab"))
    }
  }

  "R588 Login deadline" in check {
    val program = login
    val prefix = Vector(Deliver(Hello("ann")), Advance(ms(4999)))
    for
      empty <- ReceiveTest.runScript(program, Vector.empty)
      waiting <- ReceiveTest.runScript(program, prefix)
      before <- ReceiveTest.runScript(
        program,
        prefix ++ Vector(Deliver(Credentials(7)), Advance(ms(60000)))
      )
      at <- ReceiveTest.runScript(program, Vector(Deliver(Hello("ann")), Advance(ms(5000))))
      edge <- ReceiveTest.runScript(
        program,
        prefix ++ Vector(Advance(ms(1)), Deliver(Credentials(7)))
      )
    yield
      assert(empty.outcome == TestOutcome.Waiting && waiting.outcome == empty.outcome)
      assert(before.result == Present("ann:7") && at.result == Present("timed out") && edge == at)
    end for
  }

  "R588 Batch before poll" in check {
    val read = Receive.next[String].zip(Receive.poll[String](Receive.done("nothing")))
    for
      together <- ReceiveTest.runScript(read, Vector(Deliver("a"), Deliver("b")))
      apart <- ReceiveTest.runScript(read, Vector(Deliver("a"), Advance(ms(1)), Deliver("b")))
    yield assert(
      together.result == Present(("a", "b")) && apart.result == Present(("a", "nothing"))
    )
  }

  "R588 Stop the script on completion or error" in ActorTestClock.run { time =>
    check {
      val error = new Exception("bad message")
      val next = Receive.next[String]
      for
        actor <- runtime.startReceive(next)
        _ <- runtime.sendAfter(actor.ref, ms(60000), "due")
        done <- ReceiveTest.runScript(next, Vector(Deliver("done"), Advance(ms(60000))), time)
        failed <- Abort.run[Throwable](
          ReceiveTest.runScript(
            next.andThen(Receive.eval[String, String](Abort.fail(error))),
            Vector(Deliver("bad"), Advance(ms(1000))),
            time
          )
        )
        before <- time.now
        pending <- time.pending
        _ <- time.advance(ms(60000))
        end <- actor.join
      yield
        assert(done.result == Present("done") && failed.failure.contains(error))
        assert(before == Duration.Zero && pending.value == 1 && end == ReceiveEnd.Finished("due"))
      end for
    }
  }

  "R588 Shared clock, split advance and exhaustion during a shared wait" in ActorTestClock.run {
    time =>
      check {
        for
          silent <- runtime.start[Unit, Reply[Int]](())((_, _) => Next.Continue(()))
          log <- AtomicRef.init(Vector.empty[(Duration, Int)])
          asking = Receive
            .next[String]
            .flatMap(s =>
              Receive.eval[String, String](
                Abort
                  .run[ActorError](silent.ref.tryAsk[Int](identity, WaitPolicy.Within(ms(3000))))
                  .map {
                    case Result.Success(Absent) => s"$s: no reply"
                    case _ => Abort.fail(new Exception("expected expiry"))
                  }
              )
            )
          barrier = WorkBarrier(
            ms(3000),
            () => time.awaitPending(),
            () =>
              time.now.map(now => time.pending.map(n => log.updateAndGet(_ :+ (now, n.value)).unit))
          )
          one <- ReceiveTest.runScript(
            asking,
            Vector(Deliver("a"), Advance(ms(3000))),
            time,
            barrier
          )
          split <- ReceiveTest.runScript(
            asking,
            Vector(Deliver("a"), Advance(ms(2000)), Advance(ms(1000))),
            time,
            barrier
          )
          idle <- time.pending
          short <- ReceiveTest.runScript(
            asking,
            Vector(Deliver("a"), Advance(ms(2000))),
            time,
            barrier
          )
          logEntries <- log.get
          pending <- time.pending
        yield
          assert(one.result == Present("a: no reply") && split == one && idle == ActorCount.zero)
          assert(short.outcome == TestOutcome.Waiting && pending == ActorCount.zero)
          assert(logEntries.contains((5.seconds, 1)) && logEntries.contains((6.seconds, 0)))
      }
  }

  "R588 Cancelling a script releases a registered ask" in ActorTestClock.run { time =>
    check {
      for
        entered <- gate
        barrier <- gate
        silent <- runtime.start[Unit, Reply[Int]](())((_, _) => Next.Continue(()))
        ask = Receive.eval[Int, Unit](
          Abort.run[ActorError](silent.ref.tryAsk[Int](identity, WaitPolicy.Within(ms(3000)))).unit
        )
        sync = WorkBarrier(
          ms(3000),
          () => time.awaitPending().andThen(entered.completeUnitDiscard).andThen(barrier.get)
        )
        run <- Fiber.init(ReceiveTest.runScript(ask, Vector(Advance(ms(3000))), time, sync))
        _ <- entered.get.andThen(run.interruptAwait)
        alarms <- time.pending
        now <- time.now
      yield assert(alarms == ActorCount.zero && now == Duration.Zero)
    }
  }

  "R587 R588 A terminal fallback stops inside an advance" in ActorTestClock.run { time =>
    check {
      val read = Receive.next[Int].within(ms(10))(Receive.done(1))
      for
        run <- ReceiveTest.runScript(read, Vector(Advance(ms(100)), Deliver(2)), time)
        now <- time.now
      yield assert(run.result == Present(1) && run.remaining.isEmpty && now == 10.millis)
    }
  }

  "R588 Virtual sleep resumes without a registration barrier" in check {
    val work = Receive.eval[Int, Int](Async.sleep(1.second).andThen(42))
    for
      done <- ReceiveTest.runScript(work, Vector(Advance(ms(1000))))
      short <- ReceiveTest.runScript(work, Vector(Advance(ms(500))))
      split <- ReceiveTest.runScript(work, Vector(Advance(ms(500)), Advance(ms(500))))
    yield assert(
      done.result == Present(42) && split == done && short.outcome == TestOutcome.Waiting
    )
  }

  "R588 A shorter ask settles before an unrelated timer" in ActorTestClock.run { time =>
    check {
      for
        _ <- time.advance(ms(5000))
        silent <- runtime.start[Unit, Reply[Int]](())((_, _) => Next.Continue(()))
        later <- runtime.startReceive(Receive.next[Int])
        _ <- runtime.sendAfter(later.ref, ms(2000), 7)
        ask = Receive.eval[Int, Int](
          Abort.run[ActorError](silent.ref.tryAsk[Int](identity, WaitPolicy.Within(ms(1000)))).map {
            case Result.Success(Absent) => 42
            case _ => Abort.fail(new Exception("expected expiry"))
          }
        )
        sync = WorkBarrier(ms(3000), () => time.awaitPending(must(MessageCount.of(2))))
        run <- ReceiveTest.runScript(ask, Vector(Advance(ms(3000))), time, sync)
        now <- time.now
        pending <- time.pending
        _ <- time.advance(ms(1000))
        end <- later.join
      yield
        assert(run.result == Present(42) && now == 6.seconds && pending.value == 1)
        assert(end == ReceiveEnd.Finished(7))
    }
  }
end ReceiveTimeCases
