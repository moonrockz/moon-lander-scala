package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

class ReceiveBoundaryTest extends Test[Async]:
  private val limit = must(TimeLimit.ofMillis(10))
  private val first = Receive.next[Int]
  private val select = Receive.select[Int, Int](n => if n > 0 then Present(n) else Absent)
  private def gate = Fiber.Promise.init[Unit, Any]
  private def mailbox(clock: ActorClock) =
    Sync.defer(
      new Mailbox[Int, Int](
        MailboxPolicy.default,
        new SharedSignal[ReceiveEnd[Int]],
        None,
        PayloadPolicy.omit,
        clock
      )
    )

  // Run the real mailbox transitions but hold back delivery of the expiry notification.
  private def delayed(read: Receive[Int, Int], advance: Duration)(using AssertScope) =
    Clock.withTimeControl { time =>
      Scope.run {
        Abort
          .run[Throwable] {
            for
              firstExpiry <- Fiber.Promise.init[() => Unit < Sync, Any]
              secondParked <- gate
              source <- ActorClock.current
              clock = new ActorClock(source.underlying, None):
                override def awaitReadExpiry(deadline: ReadDeadline)(expire: => Unit < Sync) =
                  firstExpiry.complete(Result.succeed(() => expire)).map {
                    case true => Async.never
                    case false => secondParked.completeUnitDiscard.andThen(Async.never)
                  }
              box <- mailbox(clock)
              result <- Fiber.init(Receive.live(read.within(limit)(Receive.done(-1)), box))
              callback <- firstExpiry.get
              _ <- time.advance(advance, Duration.Zero)
              _ <- box.trySend(7)
              end <- result.get
              queued <- box.queuedCount
              late <- Receive.live(first, box)
              fresh <- Fiber.init(Receive.live(read.within(limit)(Receive.done(-1)), box))
              _ <- secondParked.get.andThen(callback())
              _ <- box.trySend(8)
              next <- fresh.get
              left <- box.queuedCount
            yield
              assert(end == ReceiveEnd.Finished(-1) && queued == 1)
              assert(late == ReceiveEnd.Finished(7) && next == ReceiveEnd.Finished(8) && left == 0)
          }
          .map(_.getOrThrow)
      }
    }

  "R587 Delayed expiry callback at a FIFO deadline" in delayed(first, 10.millis)
  "R587 Delayed expiry callback after a FIFO deadline" in delayed(first, 11.millis)
  "R587 Delayed expiry callback at a selector deadline" in delayed(select, 10.millis)
  "R587 Delayed expiry callback after a selector deadline" in delayed(select, 11.millis)

  "R587 Fractional wait remaining after nonmatch" in ActorTestClock.run { time =>
    Scope.run {
      Abort
        .run[Throwable] {
          for
            clock <- ActorClock.current
            box <- mailbox(clock)
            result <- Fiber.init(Receive.live(select.within(limit)(Receive.done(-1)), box))
            _ <- time.awaitPending()
            _ <- time.advanceBy(9500000.nanos)(())
            _ <- box.trySend(0)
            _ <- time.awaitPending()
            _ <- time.advanceBy(499999.nanos)(())
            before <- result.poll
            _ <- time.advanceBy(1.nanos)(())
            end <- result.get
            leftover <- box.take
          yield assert(before.isEmpty && end == ReceiveEnd.Finished(-1) && leftover == Present(0))
        }
        .map(_.getOrThrow)
    }
  }

  "R586 Closing during projection invalidates the candidate" in
    Abort
      .run[Throwable] {
        for
          clock <- ActorClock.current
          box <- mailbox(clock)
          _ <- box.trySend(7)
          result <- Receive.live(Receive.select[Int, Int](n => box.close.map(_ => Present(n))), box)
        yield assert(result == ReceiveEnd.MailboxClosed)
      }
      .map(_.getOrThrow)

  "R589 Interrupted select releases its alarm and reader" in ActorTestClock.run { time =>
    Scope.run {
      Abort
        .run[Throwable] {
          for
            clock <- ActorClock.current
            box <- mailbox(clock)
            read <- Fiber.init(Receive.live(select.within(limit)(Receive.done(0)), box))
            _ <- time.awaitPending().andThen(read.interruptAwait)
            pending <- time.pending
            _ <- box.trySend(7)
            value <- Receive.live(first, box)
          yield assert(pending == ActorCount.zero && value == ReceiveEnd.Finished(7))
        }
        .map(_.getOrThrow)
    }
  }

  "R587 Elapsed time and a wait deadline cannot trade places" in {
    import scala.compiletime.testing.typeChecks
    assert(typeChecks("(due: WaitBudget, spent: ParkedTime) => WaitRemaining.until(due, spent)"))
    assert(!typeChecks("(due: WaitBudget, spent: ParkedTime) => WaitRemaining.until(spent, due)"))
  }

  "R588 A script alarm requires an absolute deadline" in {
    import scala.compiletime.testing.typeChecks
    assert(
      !typeChecks("""(alarms: ScriptAlarms, alarm: Alarm, limit: TimeLimit, permit: AllowUnsafe) =>
      alarms.add(alarm, limit.toKyoDuration)(using permit)""")
    )
    assert(
      typeChecks("""(alarms: ScriptAlarms, alarm: Alarm, limit: TimeLimit, permit: AllowUnsafe) =>
      alarms.add(alarm, ScriptDeadline.after(alarms.clock, limit))(using permit)""")
    )
  }

  "R589 Cancellation wakes a parked selector without running any fallback" in ActorTestClock.run {
    time =>
      Scope.run {
        for
          clock <- ActorClock.current
          box <- mailbox(clock)
          called <- gate
          fallback = Receive.eval[Int, Int](called.completeUnitDiscard.andThen(-1))
          program = select.within(limit)(fallback).onClosed(fallback).recover(_ => fallback)
          _ <- box.trySend(0)
          reader <- Fiber.init(Receive.live(program, box))
          _ <- time.awaitPending()
          // Keep the supervisor interrupt separate so only the mailbox can wake this reader.
          task <- ActorTask.supervised[Int](Async.never, ActorCleanup.None)
          _ <- box.cancel(task)
          _ <- task.worker.getResult
          outcome <- reader.getResult
          observed <- called.poll
          pending <- time.pending
        yield
          assert(outcome.failure.exists(_.isInstanceOf[Interrupted]))
          assert(observed.isEmpty && pending == ActorCount.zero)
      }
  }

  "R589 Typed completion is committed when an Ended observer runs" in Scope.run {
    Abort
      .run[EventError] {
        for
          clock <- ActorClock.current
          hub = new EventHub
          ended = new SharedSignal[ReceiveEnd[Int]]
          seen <- Fiber.Promise.init[Boolean, Any]
          box = new Mailbox[Int, Int](
            MailboxPolicy.default,
            ended,
            Some(hub),
            PayloadPolicy.omit,
            clock
          )
          target = new EventTarget:
            def offer(event: ActorEvent)(using AllowUnsafe): moonrockz.lander.actors.Admission =
              seen.unsafe.completeDiscard(Result.succeed(ended.isDone))
              moonrockz.lander.actors.Admission.Accepted
          _ <- hub.subscribe(target)
          _ <- box.finish(ReceiveEnd.Finished(42), () => ())
          ready <- seen.get
          status <- box.status
          result <- box.join
        yield
          assert(ready && result == ReceiveEnd.Finished(42))
          assert(status == ActorStatus.Ended(ActorEnd.Completed))
      }
      .map(_.foldError(identity, e => fail(e.toString)))
  }
end ReceiveBoundaryTest
