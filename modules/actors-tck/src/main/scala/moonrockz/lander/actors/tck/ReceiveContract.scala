package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

abstract class ReceiveContract extends Test[Async] with ReceiveDepthCases with ReceiveTimeCases:
  def runtime: ReceiveRuntime & ActorPlatform
  private[tck] def ms(n: Int) = must(TimeLimit.ofMillis(n))
  private[tck] def gate = Fiber.Promise.init[Unit, Any]
  private[tck] def check(body: Unit < (Async & Scope & Abort[Any]))(using
      AssertScope
  ): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  "R581 Finite actor and observed completion" in check {
    val read = Receive.next[Int]
    val sum = read.zipWith(read)(_ + _).zipWith(read)(_ + _)
    for
      replay <- ReceiveTest.runTest(sum, Vector(1, 2, 3))
      events <- runtime.events
      sub <- events.subscribe()
      actor <- events.runtime.startReceive(sum)
      _ <- Kyo.foreachDiscard(Vector(1, 2, 3))(actor.ref.send)
      result <- actor.join
      first <- sub.take
      last <- sub.take
      extra <- sub.poll
      closed <- actor.ref.trySend(4)
    yield
      assert(result == ReceiveEnd.Finished(6) && closed == Admission.Closed)
      assert(replay.outcome == TestOutcome.Finished(6) && replay.remaining.isEmpty)
      assert(first == ActorEvent.Started(actor.ref.address))
      assert(last == ActorEvent.Ended(actor.ref.address, ActorEnd.Completed) && extra.isEmpty)
    end for
  }
  "R585 Receive order" in check {
    val next = Receive.next[String]
    for
      actor <- runtime.startReceive(next.zip(next).zip(next))
      _ <- Kyo.foreachDiscard(Vector("A", "B", "C"))(actor.ref.send)
      end <- actor.join
    yield assert(end == ReceiveEnd.Finished((("A", "B"), "C")))
  }

  "R581 No receive outside a receive value" in {
    import scala.compiletime.testing.typeChecks
    assert(typeChecks("""(actor: ReceiveActor[Int, Int]) => actor.ref.send(1)"""))
    assert(!typeChecks("""(actor: ReceiveActor[Int, Int]) => actor.receive"""))
    assert(!typeChecks("""(actor: Actor[Int]) => actor.receive"""))
    assert(!typeChecks("""(ctx: ActorContext[Int]) => ctx.receive"""))
    assert(!typeChecks("""(ref: ActorRef[Int]) => ref.receive"""))
    assert(!typeChecks("""Receive.receiveN[Int](0)(_ => ())"""))
  }

  "R581 Async work between receives" in check {
    val next = Receive.next[Int]
    val sum = next.flatMap(a =>
      Receive
        .eval[Int, Unit](Fiber.use[Nothing, Unit, Any, Any](Async.defer(()))(_.get))
        .andThen(next.map(_ + a))
    )
    for
      fixed <- ReceiveTest.runTest(sum, Vector(1, 2, 3))
      actor <- runtime.startReceive(sum)
      _ <- actor.ref.send(1).andThen(actor.ref.send(2))
      end <- actor.join
    yield
      assert(fixed.result == Present(3) && fixed.remaining == Vector(3))
      assert(end == ReceiveEnd.Finished(3))
  }

  "R582 State loop" in check {
    val sum = Receive.loop[Option[Int], Int](0)((s, m) =>
      m.fold(Next.Stop: Next[Int])(i => Next.Continue(s + i))
    )
    val repeated = Receive.loop[Int, Int](0)((s, i) => Next.Continue(s + i))
    for
      run <- ReceiveTest.runTest(sum, Vector(Some(1), Some(2), Some(3), None, Some(9)))
      closed <- ReceiveTest.runTest(repeated, Vector(1, 2), TestEnd.Close)
      again <- ReceiveTest.runTest(repeated, Vector(5), TestEnd.Close)
    yield
      assert(run.result == Present(6) && run.remaining == Vector(Some(9)))
      assert(closed.result == Present(3) && again.result == Present(5))
  }

  "R582 Count and closure" in check {
    for
      seen <- AtomicRef.init(Vector.empty[String])
      record = (m: String) => seen.updateAndGet(_ :+ m).unit
      two = Receive.receiveN[String](must(MessageCount.of(2)))(record)
      all <- ReceiveTest.runTest(Receive.receiveAll(record), Vector("a", "b"), TestEnd.Close)
      some <- ReceiveTest.runTest(two, Vector("a", "b", "c"))
      early <- ReceiveTest.runTest(two, Vector("d"), TestEnd.Close)
      log <- seen.get
    yield
      assert(all.result.isDefined && early.result.isDefined && some.result.isDefined)
      assert(some.remaining == Vector("c") && log == Vector("a", "b", "a", "b", "d"))
  }

  "R582 Recover from a step error" in check {
    val error = new Exception("unreadable")
    val next = Receive.next[Int]
    val failing = next.andThen(Receive.eval[Int, Int](Abort.fail(error)))
    val recovered = failing.recover(_ => next.map(_ * 2))
    val sum =
      Receive.loop[Int, Int](0)((s, i) => if i < 0 then Abort.fail(error) else Next.Continue(s + i))
    for
      actor <- runtime.startReceive(recovered)
      _ <- actor.ref.send(1).andThen(actor.ref.send(21))
      end <- actor.join
      exit <- ReceiveTest.runTest(sum.recover(_ => next.map(_ * 100)), Vector(1, -1, 2, 3))
    yield
      assert(end == ReceiveEnd.Finished(42))
      assert(exit.result == Present(200) && exit.remaining == Vector(3))
  }

  "R582 Recovery has a boundary" in check {
    val next = Receive.next[String]
    def failOn(text: String) = Receive.eval[String, String](Abort.fail(new Exception(text)))
    for
      failure <- Abort.run[Throwable](ReceiveTest.runMessages(next.flatMap(failOn), Vector("x")))
      outside <- Abort.run[Throwable](
        ReceiveTest.runMessages(
          next.recover(_ => Receive.done("caught")).flatMap(failOn),
          Vector("a")
        )
      )
      inside <- ReceiveTest.runMessages(
        next.flatMap(failOn).recover(e => next.map(s => s"${e.getMessage} then $s")),
        Vector("a", "b")
      )
      constant <- ReceiveTest.runMessages(Receive.done[String, Int](7).map(_ * 3), Vector.empty)
      drop <- ReceiveTest.runMessages(next.andThen(Receive.done(7)), Vector("drop"))
    yield
      assert(
        failure.failure.exists(_.getMessage == "x") && outside.failure.exists(_.getMessage == "a")
      )
      assert(inside == Present("a then b") && constant == Present(21) && drop == Present(7))
    end for
  }

  "R585 Poll after close" in check {
    val poll = Receive.poll[String](Receive.done("empty"))
    val read = Receive.next[String].onClosed(Receive.done("closed"))
    for
      empty <- ReceiveTest.runMessages(poll, Vector.empty)
      first <- ReceiveTest.runMessages(poll, Vector("first"))
      closed <- ReceiveTest.runTest(
        poll.onClosed(Receive.done("closed")),
        Vector.empty,
        TestEnd.Close
      )
      bare <- ReceiveTest.runTest(poll, Vector.empty, TestEnd.Close)
      after <- ReceiveTest.runTest(read, Vector.empty, TestEnd.Close)
      before <- ReceiveTest.runTest(read, Vector("message"), TestEnd.Close)
      actor <- runtime.startReceive(Receive.next[String])
      stopped <- actor.drain
    yield
      assert(empty == Present("empty") && first == Present("first"))
      assert(closed.result == Present("closed") && bare.outcome == TestOutcome.MailboxClosed)
      assert(after.result == closed.result && before.result == Present("message"))
      assert(stopped == ReceiveEnd.MailboxClosed)
    end for
  }

  "R589 Interrupted work" in check {
    for
      entered <- gate
      block <- gate
      caught <- gate
      actor <- Scope.run {
        val program = Receive
          .next[Int]
          .flatMap(n =>
            Receive.eval[Int, Int](entered.completeUnitDiscard.andThen(block.get).andThen(n))
          )
          .recover(_ => Receive.eval(caught.completeUnitDiscard.andThen(0)))
        runtime.startReceive(program).map(a => a.ref.send(1).andThen(entered.get).andThen(a))
      }
      result <- actor.join
      recovery <- caught.poll
    yield assert(result == ReceiveEnd.Cancelled && recovery.isEmpty)
  }

  "R589 Join waits for cleanup" in check {
    for
      entered <- gate
      release <- gate
      cleanup = ActorCleanup.Within(
        ms(30000),
        () => entered.completeUnitDiscard.andThen(release.get)
      )
      actor <- runtime.startReceive(Receive.done[Int, Int](7), cleanup = cleanup)
      _ <- entered.get
      first <- Fiber.init(actor.join)
      second <- Fiber.init(actor.join)
      _ <- first.interruptAwait
      pending <- second.poll
      _ <- release.completeUnitDiscard
      value <- second.get
      again <- actor.join
    yield assert(pending.isEmpty && value == ReceiveEnd.Finished(7) && again == value)
  }

  "R589 Unhandled step error" in check {
    val error = new Exception("step")
    val release = new Exception("cleanup")
    val cleanup = ActorCleanup.Within(ms(30000), () => Abort.fail(release))
    for
      sibling <- runtime.startReceive(Receive.next[Int])
      failed <- runtime.startReceive(Receive.eval[Int, Int](Abort.fail(error)), cleanup = cleanup)
      first <- failed.join
      second <- failed.join
      dirty <- runtime.startReceive(Receive.done[Int, Int](1), cleanup = cleanup)
      finalResult <- dirty.join
      _ <- sibling.ref.send(42)
      ok <- sibling.join
    yield
      assert(first == ReceiveEnd.Failed(error) && second == first && ok == ReceiveEnd.Finished(42))
      assert(finalResult == ReceiveEnd.Failed(release))
  }
end ReceiveContract
