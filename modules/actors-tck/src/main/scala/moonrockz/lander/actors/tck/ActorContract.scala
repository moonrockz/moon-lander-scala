package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

/** Supply any public actor factory. No access to the implementation is required. */
abstract class ActorContract extends Test[Async]:
  def runtime: ActorRuntime

  private def check(body: Unit < (Async & Scope & Abort[ActorError]))(using
      AssertScope
  ): Unit < Async =
    Scope.run(Abort.run[ActorError](body)).map(_.foldError(identity, err => fail(err.toString)))

  private enum Counter:
    case Increment
    case Read(reply: Reply[Int])
    case Label(reply: Reply[String])

  "R76 R78 a suspended increment precedes a typed read and another actor runs independently" in check {
    for
      entered <- Fiber.Promise.init[Unit, Any]
      gate <- Fiber.Promise.init[Unit, Any]
      actor <- runtime.start[Int, Counter](0) { (n, message) =>
        message match
          case Counter.Increment =>
            entered.completeUnitDiscard.andThen(gate.get).andThen(Next.Continue(n + 1))
          case Counter.Read(reply) => reply.send(n).andThen(Next.Continue(n))
          case Counter.Label(reply) => reply.send(s"total $n").andThen(Next.Continue(n))
      }
      other <- runtime.start[Unit, Reply[Int]](())((_, reply) => reply.send(42).andThen(Next.Stop))
      _ <- actor.ref.send(Counter.Increment)
      _ <- entered.get
      _ <- actor.ref.send(Counter.Increment)
      queued <- actor.ref.queuedCount
      independent <- other.ref.ask[Int](identity)
      _ <- gate.completeUnitDiscard
      total <- actor.ref.ask(Counter.Read.apply)
      label <- actor.ref.ask(Counter.Label.apply)
    yield
      assert(actor.address == actor.ref.address && actor.address != other.address)
      assert(queued == 1 && independent == 42 && total == 2 && label == "total 2")
  }

  "R79 closing an idle actor returns an empty snapshot once" in check {
    for
      actor <- runtime.start[Int, Int](0)((s, m) => Next.Continue(s + m))
      empty <- actor.close
      again <- actor.close
      outcome <- actor.join
      closed <- actor.ref.trySend(7)
      failed <- Abort.run[ActorError](actor.ref.tryAsk[Int](_ => 1))
    yield
      assert(empty.contains(Vector.empty) && again.isEmpty)
      assert(outcome == ActorEnd.Completed && closed == Admission.Closed)
      assert(failed.failure.contains(ActorError.Closed))
  }

  private def bounded(n: Int) =
    MailboxPolicy.Bounded(must(MailboxCapacity.of(n)))
  private val limit = must(TimeLimit.ofMillis(50))
  private val finite = WaitPolicy.Within(limit)
  private def gate = Fiber.Promise.init[Unit, Any]

  // Observe public state, yielding to the scheduler between probes, including on Scala.js.
  private def await(condition: => Boolean < Sync): Unit < Async =
    condition.map {
      case true => ()
      case false => Fiber.use(Async.defer(()))(_.get).andThen(await(condition))
    }

  "R77 exact default and non-power-of-two capacity exclude the in-flight message" in check {
    Kyo.foreachDiscard(
      List((MailboxPolicy.default, 128), (bounded(3), 3), (MailboxPolicy.Unbounded, 150))
    ) { (policy, size) =>
      for
        busy <- gate
        release <- gate
        actor <- runtime.start[Int, Int](0, policy)((n, m) =>
          busy.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(n + m))
        )
        _ <- actor.ref.send(0)
        _ <- busy.get
        accepted <- Kyo.foreach((1 to size).toList)(actor.ref.trySend)
        extra <- actor.ref.trySend(size + 1)
        snapshot <- actor.close
        _ <- release.completeUnitDiscard
        end <- actor.join
      yield
        val unbounded = policy == MailboxPolicy.Unbounded
        assert(accepted.forall(_ == Admission.Accepted))
        assert(extra == (if unbounded then Admission.Accepted else Admission.Full))
        assert(snapshot.contains((1 to (if unbounded then size + 1 else size)).toVector))
        assert(end == ActorEnd.Completed)
    }
  }

  "R77 R78 cancelled blocked sends and timed asks leave no orphaned messages" in check {
    for
      busy <- gate
      release <- gate
      seen <- AtomicRef.init(Vector.empty[Int])
      actor <- runtime.start[Unit, Int]((), bounded(1)) { (_, m) =>
        busy.completeUnitDiscard
          .andThen(release.get)
          .andThen(seen.updateAndGet(_ :+ m))
          .andThen(Next.Continue(()))
      }
      _ <- actor.ref.send(1)
      _ <- busy.get
      _ <- actor.ref.send(2)
      producer <- Fiber.init(actor.ref.send(3))
      read <- Fiber.init(actor.ref.ask[Int](_ => 4))
      _ <- await(actor.ref.waitingSenders.map(_ == 2))
      _ <- producer.interruptAwait
      _ <- read.interruptAwait
      accepted <- Fiber.init(actor.ref.send(5))
      _ <- await(actor.ref.waitingSenders.map(_ == 1))
      _ <- release.completeUnitDiscard
      _ <- accepted.get
      end <- actor.drain
      events <- seen.get
    yield
      assert(events == Vector(1, 2, 5))
      assert(end == ActorEnd.Completed)
  }

  "R78 every request has its own single-use reply even when answered out of order" in check {
    for
      first <- Fiber.Promise.init[Reply[Int], Any]
      duplicate <- Fiber.Promise.init[ReplyOutcome, Any]
      actor <- runtime.start[Int, Reply[Int]](0) { (n, reply) =>
        if n == 0 then first.completeDiscard(Result.succeed(reply)).andThen(Next.Continue(1))
        else
          for
            _ <- reply.send(2)
            old <- first.get
            _ <- old.send(1)
            outcome <- old.send(7)
            _ <- duplicate.completeDiscard(Result.succeed(outcome))
          yield Next.Stop
      }
      one <- Fiber.init(actor.ref.ask[Int](identity, WaitPolicy.UntilStopped))
      _ <- first.get
      two <- actor.ref.ask[Int](identity)
      answer <- one.get
      second <- duplicate.get
      end <- actor.join
    yield assert(
      answer == 1 && two == 2 && second == ReplyOutcome.Expired && end == ActorEnd.Completed
    )
  }

  "R78 interrupting an admitted finite ask immediately expires its port and preserves state" in check {
    for
      held <- Fiber.Promise.init[Reply[Int], Any]
      actor <- runtime.start[Int, Reply[Int]](0) { (n, reply) =>
        if n == 0 then held.completeDiscard(Result.succeed(reply)).andThen(Next.Continue(1))
        else reply.send(n).andThen(Next.Stop)
      }
      call <- Fiber.init(actor.ref.ask[Int](identity))
      port <- held.get
      _ <- call.interruptAwait
      late <- port.send(0)
      result <- actor.ref.ask[Int](identity)
    yield assert(late == ReplyOutcome.Expired && result == 1)
  }

  "R78 one virtual deadline spans both a full queue and waiting for a reply" in Clock
    .withTimeControl { time =>
      check {
        for
          busy <- gate
          release <- gate
          held <- Fiber.Promise.init[Reply[Int], Any]
          actor <- runtime.start[Unit, Option[Reply[Int]]]((), bounded(1)) { (_, message) =>
            message match
              case None => busy.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
              case Some(reply) =>
                held.completeDiscard(Result.succeed(reply)).andThen(Next.Continue(()))
          }
          _ <- actor.ref.send(None)
          _ <- busy.get
          _ <- actor.ref.send(None)
          call <- Fiber.init(actor.ref.ask[Int](Some(_), finite))
          _ <- await(actor.ref.waitingSenders.map(_ == 1))
          _ <- time.advance(25.millis, Duration.Zero)
          _ <- release.completeUnitDiscard
          port <- held.get
          _ <- time.advance(24.millis, Duration.Zero)
          before <- call.poll
          _ <- time.advance(1.millis, Duration.Zero)
          timeout <- call.getResult
          expired <- port.send(1)
        yield
          assert(before.isEmpty && timeout.failure.contains(ActorError.TimedOut(limit)))
          assert(expired == ReplyOutcome.Expired)
      }
    }

  "R78 tryAsk expires while the mailbox is full without admitting work" in Clock.withTimeControl {
    time =>
      check {
        for
          busy <- gate
          actor <- runtime.start[Unit, Int]((), bounded(1))((_, _) =>
            busy.completeUnitDiscard.andThen(Async.never)
          )
          _ <- actor.ref.send(1)
          _ <- busy.get
          _ <- actor.ref.send(2)
          call <- Fiber.init(actor.ref.tryAsk[Int](_ => 3, finite))
          _ <- await(actor.ref.waitingSenders.map(_ == 1))
          _ <- time.advance(49.millis, Duration.Zero)
          before <- call.poll
          _ <- time.advance(1.millis, Duration.Zero)
          result <- call.get
          snapshot <- actor.close
          _ <- actor.cancel
        yield assert(before.isEmpty && result.isEmpty && snapshot.contains(Vector(2)))
      }
  }

  "R79 close during drain returns queued work once and keeps the active reply live" in check {
    for
      busy <- gate
      release <- gate
      actor <- runtime.start[Unit, Reply[Int]]((), bounded(1)) { (_, reply) =>
        busy.completeUnitDiscard
          .andThen(release.get)
          .andThen(reply.send(1))
          .andThen(Next.Continue(()))
      }
      active <- Fiber.init(actor.ref.ask[Int](identity))
      _ <- busy.get
      queued <- Fiber.init(actor.ref.ask[Int](identity))
      _ <- await(actor.ref.queuedCount.map(_ == 1))
      blocked <- Fiber.init(actor.ref.ask[Int](identity))
      _ <- await(actor.ref.waitingSenders.map(_ == 1))
      draining <- Fiber.init(actor.drain)
      rejected <- blocked.getResult
      pending <- actor.close
      discarded <- queued.getResult
      again <- actor.close
      stillActive <- active.poll
      stillDraining <- draining.poll
      _ <- release.completeUnitDiscard
      n <- active.get
      end <- draining.get
    yield
      assert(
        rejected.failure.contains(ActorError.Closed) && discarded.failure.contains(
          ActorError.Closed
        )
      )
      assert(pending.exists(_.size == 1) && again.isEmpty)
      assert(stillActive.isEmpty && stillDraining.isEmpty && n == 1 && end == ActorEnd.Completed)
  }

  "R79 R80 interrupted drain and join leave the sealed mailbox and other waiters intact" in check {
    for
      busy <- gate
      release <- gate
      seen <- AtomicRef.init(Vector.empty[Int])
      actor <- runtime.start[Unit, Int]((), onStop = () => seen.updateAndGet(_ :+ 0).unit) { (_, n) =>
        busy.completeUnitDiscard
          .andThen(release.get)
          .andThen(seen.updateAndGet(_ :+ n))
          .andThen(Next.Continue(()))
      }
      _ <- actor.ref.send(1)
      _ <- busy.get
      _ <- actor.ref.send(2)
      other <- Fiber.init(actor.join)
      waiter <- Fiber.init(actor.join)
      draining <- Fiber.init(actor.drain)
      _ <- await(actor.status.map(_ == ActorStatus.Closing))
      _ <- draining.interruptAwait
      _ <- waiter.interruptAwait
      rejected <- actor.ref.trySend(3)
      _ <- release.completeUnitDiscard
      end <- other.get
      again <- actor.join
      status <- actor.status
      log <- seen.get
    yield
      assert(log == Vector(1, 2, 0) && rejected == Admission.Closed)
      assert(end == ActorEnd.Completed && again == end && status == ActorStatus.Ended(end))
  }

  "R80 a failed handler wakes queued and active requests and all joiners with the same cause" in check {
    val cause = new IllegalStateException("failed handler")
    for
      busy <- gate
      release <- gate
      stops <- AtomicInt.init(0)
      actor <- runtime.start[Unit, Reply[Int]]((), onStop = () => stops.incrementAndGet.unit) {
        (_, _) =>
          busy.completeUnitDiscard.andThen(release.get).andThen(Abort.fail(cause))
      }
      active <- Fiber.init(actor.ref.ask[Int](identity))
      _ <- busy.get
      queued <- Fiber.init(actor.ref.ask[Int](identity))
      _ <- await(actor.ref.queuedCount.map(_ == 1))
      draining <- Fiber.init(actor.drain)
      _ <- await(actor.status.map(_ == ActorStatus.Closing))
      _ <- release.completeUnitDiscard
      one <- active.getResult
      two <- queued.getResult
      outcome <- draining.get
      again <- actor.join
      admission <- actor.ref.trySend(_ => ReplyOutcome.Expired)
      count <- stops.get
    yield
      assert(one.failure.contains(ActorError.Failed(cause)) && two.failure == one.failure)
      assert(outcome == ActorEnd.Failed(cause) && again == outcome)
      assert(admission == Admission.Closed && count == 1)
    end for
  }

  "R79 R80 explicit cancellation interrupts work, discards pending asks and runs cleanup once" in check {
    for
      started <- gate
      log <- AtomicRef.init(Vector.empty[String])
      actor <- runtime.start[Unit, Reply[Int]](
        (),
        onStop = () => log.updateAndGet(_ :+ "stopped").unit
      ) { (_, _) =>
        Sync.ensure(log.updateAndGet(_ :+ "released").unit)(
          started.completeUnitDiscard.andThen(Async.never)
        )
      }
      first <- Fiber.init(actor.ref.ask[Int](identity, WaitPolicy.UntilStopped))
      _ <- started.get
      second <- Fiber.init(actor.ref.ask[Int](identity))
      _ <- await(actor.ref.queuedCount.map(_ == 1))
      end <- actor.cancel
      one <- first.getResult
      two <- second.getResult
      again <- actor.cancel
      events <- log.get
    yield
      assert(end == ActorEnd.Cancelled && again == end)
      assert(one.failure.contains(ActorError.Closed) && two.failure == one.failure)
      assert(events == Vector("released", "stopped"))
  }

  "R79 R80 scope exit cancels a live actor and joins its cleanup" in check {
    for
      busy <- gate
      stops <- AtomicInt.init(0)
      actor <- Scope.run {
        for
          owner <- runtime.start[Unit, Int]((), onStop = () => stops.incrementAndGet.unit) { (_, _) =>
            busy.completeUnitDiscard.andThen(Async.never)
          }
          _ <- owner.ref.send(1)
          _ <- busy.get
        yield owner
      }
      count <- stops.get
      status <- actor.status
      closed <- actor.ref.trySend(2)
    yield
      assert(count == 1 && closed == Admission.Closed)
      assert(status == ActorStatus.Ended(ActorEnd.Cancelled))
  }

  "R80 stopping without answering closes an indefinite ask" in check {
    for
      actor <- runtime.start[Unit, Reply[Int]](())((_, _) => Next.Stop)
      answer <- Abort.run[ActorError](actor.ref.ask[Int](identity, WaitPolicy.UntilStopped))
      end <- actor.join
    yield assert(answer.failure.contains(ActorError.Closed) && end == ActorEnd.Completed)
  }

  "R76 R77 concurrent producers deliver each admitted value exactly once across batches" in check {
    for
      seen <- AtomicRef.init(Vector.empty[Int])
      actor <- runtime.start[Unit, Int]((), bounded(3)) { (_, n) =>
        seen.updateAndGet(_ :+ n).andThen(Next.Continue(()))
      }
      _ <- Async.foreachDiscard(1 to 256, 8)(actor.ref.send)
      end <- actor.drain
      values <- seen.get
    yield
      assert(end == ActorEnd.Completed)
      assert(values.sorted == (1 to 256).toVector)
  }

  "R80 cancellation of an idle actor is stable" in check {
    for
      actor <- runtime.start[Int, Int](0)((n, m) => Next.Continue(n + m))
      end <- actor.cancel
      again <- actor.join
    yield assert(end == ActorEnd.Cancelled && again == end)
  }

  "R80 cleanup failure is observable and cannot replace a handler failure" in check {
    val cleanup = new IllegalStateException("cleanup")
    val primary = new IllegalArgumentException("handler")
    def broken(): Unit < Sync = Sync.defer(throw cleanup)
    for
      actor <- runtime.start[Unit, Unit]((), onStop = broken)((_, _) => Next.Stop)
      failed <- runtime.start[Unit, Unit]((), onStop = broken)((_, _) => Abort.fail(primary))
      _ <- actor.ref.send(())
      _ <- failed.ref.send(())
      first <- actor.join
      second <- failed.join
    yield assert(first == ActorEnd.Failed(cleanup) && second == ActorEnd.Failed(primary))
  }
end ActorContract
