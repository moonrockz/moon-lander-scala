package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.actors.AdmissionPolicy.*
import moonrockz.lander.testkit.must

private[tck] trait AvailableCases:
  self: ActorPlatformContract =>

  private def limits(pending: Int, waiters: Int = 1) =
    must(QueueLimits.of(pending, waiters))

  "R550 first finisher takes the third job and warm slots rotate by readiness" in check {
    for
      slow <- gate
      fast <- gate
      seen <- AtomicRef.init(Vector.empty[(Int, Int)])
      starts <- AtomicInt.init(0)
      pool <- platform.firstAvailable[Int, Int](size(2), limits(1)) { slot =>
        WorkerSession(
          n =>
            seen
              .updateAndGet(_ :+ (slot -> n))
              .andThen(
                if n == 1 then slow.get else if n == 2 then fast.get else ()
              )
              .andThen(slot),
          () => starts.incrementAndGet.unit
        )
      }
      cold <- starts.get
      one <- Fiber.init(pool.call(1))
      _ <- await(seen.get.map(_.size == 1))
      two <- Fiber.init(pool.call(2))
      _ <- await(seen.get.map(_.size == 2))
      three <- Fiber.init(pool.call(3))
      _ <- await(pool.pendingCount.map(_ == 1))
      _ <- fast.completeUnitDiscard
      b <- two.get
      c <- three.get
      _ <- slow.completeUnitDiscard
      a <- one.get
      d <- pool.call(4)
      e <- pool.call(5)
      count <- starts.get
    yield assert(cold == 0 && count == 2 && a != b && b == c && d == b && e == a)
  }

  "R550 R553 cancellation detaches and shared priority preserves batch order" in check {
    for
      slow <- gate
      fast <- gate
      seen <- AtomicRef.init(Vector.empty[(Int, Int)])
      stops <- AtomicInt.init(0)
      pool <- platform.firstAvailable[Int, Int](size(2), limits(3)) { slot =>
        WorkerSession(
          n =>
            seen
              .updateAndGet(_ :+ (slot -> n))
              .andThen(
                if n == 1 then slow.get else if n == 2 then fast.get else ()
              )
              .andThen(slot),
          release = () => stops.incrementAndGet.unit
        )
      }
      one <- Fiber.init(pool.call(1))
      _ <- await(seen.get.map(_.size == 1))
      _ <- one.interruptAwait
      two <- Fiber.init(pool.call(2))
      _ <- await(seen.get.map(_.size == 2))
      three <- Fiber.init(pool.call(3))
      _ <- await(pool.pendingCount.map(_ == 1))
      four <- Fiber.init(pool.call(4))
      _ <- await(pool.pendingCount.map(_ == 2))
      five <- Fiber.init(pool.call(5, CallPriority.Interactive))
      _ <- await(pool.pendingCount.map(_ == 3))
      _ <- fast.completeUnitDiscard
      b <- two.get
      _ <- five.get.andThen(three.get).andThen(four.get)
      log <- seen.get
      _ <- slow.completeUnitDiscard
      _ <- pool.shutdown
      released <- stops.get
    yield assert(log == Vector((1 - b, 1), (b, 2), (b, 5), (b, 3), (b, 4)) && released == 2)
  }

  "R550 both shared tiers are FIFO and equal calls keep separate places" in check {
    for
      hold <- gate
      log <- AtomicRef.init(Vector.empty[Int])
      pool <- platform.firstAvailable[Int, Int](size(1), limits(5))(_ =>
        WorkerSession(n => log.updateAndGet(_ :+ n).andThen(hold.get).andThen(n))
      )
      first <- Fiber.init(pool.call(1))
      _ <- await(log.get.map(_.nonEmpty))
      queued <- Kyo.foreach(List(3, 4, 5, 6, 6).zipWithIndex) { (n, index) =>
        val priority = if n < 5 then CallPriority.Batch else CallPriority.Interactive
        Fiber.init(pool.call(n, priority)).map { call =>
          await(pool.pendingCount.map(_ == index + 1)).andThen(call)
        }
      }
      _ <- hold.completeUnitDiscard
      _ <- first.get
      replies <- Kyo.foreach(queued)(_.get)
      calls <- log.get
    yield
      assert(calls == Vector(1, 5, 6, 6, 3, 4))
      assert(replies.toList == List(3, 4, 5, 6, 6))
  }

  "R551 waiting producers cannot barge and cancellation returns each place once" in check {
    for
      hold <- gate
      log <- AtomicRef.init(Vector.empty[Int])
      pool <- platform.firstAvailable[Int, Int](size(1), limits(1, 2))(_ =>
        WorkerSession(n => log.updateAndGet(_ :+ n).andThen(hold.get).andThen(n))
      )
      first <- Fiber.init(pool.call(1))
      _ <- await(log.get.map(_.nonEmpty))
      queued <- Fiber.init(pool.call(2))
      _ <- await(pool.pendingCount.map(_ == 1))
      cancelled <- Fiber.init(pool.submit(3, Suspend))
      _ <- await(pool.waitingCount.map(_ == 1))
      next <- Fiber.init(pool.submit(4, Suspend))
      _ <- await(pool.waitingCount.map(_ == 2))
      busy <- Abort.run[WorkerError](pool.submit(5, Suspend))
      _ <- cancelled.interruptAwait
      last <- Fiber.init(pool.submit(6, Suspend))
      _ <- await(pool.waitingCount.map(_ == 2))
      _ <- queued.interruptAwait
      rejected <- Abort.run[WorkerError](pool.call(7))
      pending <- pool.pendingCount
      waiting <- pool.waitingCount
      _ <- hold.completeUnitDiscard
      _ <- first.get.andThen(next.get).andThen(last.get)
      calls <- log.get
    yield
      assert(busy.failure.contains(WorkerError.Busy) && rejected.failure == busy.failure)
      assert(pending == 1 && waiting == 1 && calls == Vector(1, 4, 6))
  }

  "R552 either admission cutoff wins at the boundary and only the request survives promotion" in Clock
    .withTimeControl { time =>
      check {
        for
          hold <- gate
          log <- AtomicRef.init(Vector.empty[Int])
          pool <- platform.firstAvailable[Int, Int](size(1), limits(1, 2))(_ =>
            WorkerSession(n => log.updateAndGet(_ :+ n).andThen(hold.get).andThen(n))
          )
          first <- Fiber.init(pool.call(1))
          _ <- await(log.get.map(_.nonEmpty))
          queued <- Fiber.init(pool.call(2))
          _ <- await(pool.pendingCount.map(_ == 1))
          _ <- Kyo.foreachDiscard(List(true, false)) { admissionFirst =>
            for
              early <- Clock.deadline(20.millis)
              late <- Clock.deadline(60.seconds)
              admission = if admissionFirst then early else late
              request = if admissionFirst then late else early
              waiter <- Fiber.init(pool.submit(3, WaitUntil(admission), deadline = Some(request)))
              _ <- await(pool.waitingCount.map(_ == 1))
              _ <- time.awaitPendingSleepers(1)
              _ <- time.advance(19.millis, Duration.Zero)
              before <- pool.waitingCount
              _ <- time.advance(1.millis, Duration.Zero)
              outcome <- waiter.getResult
              after <- pool.waitingCount
            yield
              assert(before == 1 && after == 0)
              assert(outcome.failure.contains(WorkerError.AdmissionTimedOut))
          }
          cutoff <- Clock.deadline(10.millis)
          deadline <- Clock.deadline(30.millis)
          promoted <- Fiber.init(pool.submit(5, WaitUntil(cutoff), deadline = Some(deadline)))
          _ <- await(pool.waitingCount.map(_ == 1))
          _ <- queued.interruptAwait
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(10.millis, Duration.Zero)
          pending <- pool.pendingCount
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(20.millis, Duration.Zero)
          expired <- promoted.getResult
          _ <- hold.completeUnitDiscard
          _ <- first.get
          past <- Abort.run[WorkerError](
            pool.submit(6, WaitUntil(deadline), deadline = Some(deadline))
          )
          calls <- log.get
        yield
          assert(past.failure.contains(WorkerError.AdmissionTimedOut))
          assert(
            pending == 1 && expired.failure.contains(WorkerError.Expired) && calls == Vector(1)
          )
      }
    }

  "R552 expiry frees capacity while a late handshake remains reusable" in Clock.withTimeControl {
    time =>
      check {
        for
          init <- gate
          starts <- AtomicInt.init(0)
          log <- AtomicRef.init(Vector.empty[Int])
          pool <- platform.firstAvailable[Int, Int](size(1), limits(1))(_ =>
            WorkerSession(
              n => log.updateAndGet(_ :+ n).andThen(n),
              () => starts.incrementAndGet.andThen(init.get)
            )
          )
          end <- Clock.deadline(50.millis)
          first <- Fiber.init(pool.call(1, deadline = Some(end)))
          _ <- await(starts.get.map(_ == 1))
          busy <- Abort.run[WorkerError](pool.call(2))
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(50.millis, Duration.Zero)
          expiry <- first.getResult
          left <- pool.pendingCount
          _ <- init.completeUnitDiscard
          value <- pool.call(3)
          count <- starts.get
          calls <- log.get
        yield
          assert(
            busy.failure.contains(WorkerError.Busy) && expiry.failure.contains(WorkerError.Expired)
          )
          assert(left == 0 && value == 3 && count == 1 && calls == Vector(3))
      }
  }

  "R552 execution timeout beats a simultaneous reply and retires without replay" in Clock
    .withTimeControl { time =>
      check {
        for
          stopped <- AtomicInt.init(0)
          log <- AtomicRef.init(Vector.empty[Int])
          pool <- platform.firstAvailable[Int, Int](size(1), limits(1))(_ =>
            WorkerSession(
              n =>
                log
                  .updateAndGet(_ :+ n)
                  .andThen(if n == 1 then Async.sleep(10.millis) else ())
                  .andThen(n),
              release = () => stopped.incrementAndGet.unit
            )
          )
          end <- Clock.deadline(10.millis)
          active <- Fiber.init(pool.call(1, deadline = Some(end)))
          _ <- time.awaitPendingSleepers(2)
          _ <- time.advance(9.millis, Duration.Zero)
          before <- active.poll
          _ <- time.advance(1.millis, Duration.Zero)
          outcome <- active.getResult
          recovered <- pool.call(2)
          count <- stopped.get
          calls <- log.get
        yield
          assert(before.isEmpty && outcome.failure.contains(WorkerError.TimedOut))
          assert(recovered == 2 && calls == Vector(1, 2) && count == 1)
      }
    }

  "R553 failed startup charges only the live priority head and a failed invocation is never replayed" in check {
    val error = new Exception("session failed")
    for
      init <- gate
      starts <- AtomicInt.init(0)
      stops <- AtomicInt.init(0)
      log <- AtomicRef.init(Vector.empty[Int])
      pool <- platform.firstAvailable[Int, Int](size(1), limits(2))(_ =>
        WorkerSession(
          n => log.updateAndGet(_ :+ n).andThen(if n == 3 then Abort.fail(error) else n),
          () =>
            starts.incrementAndGet.map(i =>
              if i == 1 then init.get.andThen(Abort.fail(error)) else ()
            ),
          () => stops.incrementAndGet.unit
        )
      )
      batch <- Fiber.init(pool.call(1))
      _ <- await(starts.get.map(_ == 1))
      urgent <- Fiber.init(pool.call(2, CallPriority.Interactive))
      _ <- await(pool.pendingCount.map(_ == 2))
      _ <- init.completeUnitDiscard
      startup <- urgent.getResult
      a <- batch.get
      failure <- Abort.run[WorkerError](pool.call(3))
      b <- pool.call(4)
      calls <- log.get
      count <- stops.get
    yield
      assert(
        startup.failure.contains(WorkerError.Failed(error)) && startup.failure == failure.failure
      )
      assert(a == 1 && b == 4 && calls == Vector(1, 3, 4) && count == 2)
    end for
  }

  "R553 stop seals active, pending and suspended work and joins unfinished starts" in check {
    for
      started <- gate
      busy <- gate
      stops <- AtomicInt.init(0)
      starts <- AtomicInt.init(0)
      pool <- platform.firstAvailable[Int, Int](size(2), limits(1)) { _ =>
        WorkerSession(
          _ => busy.completeUnitDiscard.andThen(Async.never),
          () =>
            starts.incrementAndGet.map(n =>
              if n == 1 then () else started.completeUnitDiscard.andThen(Async.never)
            ),
          () => stops.incrementAndGet.unit
        )
      }
      a <- Fiber.init(pool.call(1))
      _ <- busy.get
      b <- Fiber.init(pool.call(2))
      _ <- started.get
      c <- Fiber.init(pool.submit(3, Suspend))
      _ <- await(pool.waitingCount.map(_ == 1))
      _ <- pool.shutdown.andThen(pool.shutdown)
      results <- Kyo.foreach(List(a, b, c))(_.getResult)
      past <- Abort.run[WorkerError](pool.call(4))
      pending <- pool.pendingCount
      waiting <- pool.waitingCount
      count <- stops.get
    yield
      assert(
        results.forall(_.failure.contains(WorkerError.Stopping)) && past.failure.contains(
          WorkerError.Stopping
        )
      )
      assert(pending == 0 && waiting == 0 && count == 2)
  }
  "R551 R552 dispatch at the exact deadline skips the expired job and admits the next producer" in Clock
    .withTimeControl { time =>
      check {
        for
          log <- AtomicRef.init(Vector.empty[Int])
          pool <- platform.firstAvailable[Int, Int](size(1), limits(1))(_ =>
            WorkerSession(n =>
              log
                .updateAndGet(_ :+ n)
                .andThen(if n == 1 then Async.sleep(30.millis) else ())
                .andThen(n)
            )
          )
          first <- Fiber.init(pool.call(1))
          _ <- time.awaitPendingSleepers(1)
          end <- Clock.deadline(30.millis)
          second <- Fiber.init(pool.call(2, deadline = Some(end)))
          _ <- time.awaitPendingSleepers(2)
          third <- Fiber.init(pool.submit(3, Suspend))
          _ <- await(pool.waitingCount.map(_ == 1))
          _ <- time.advance(29.millis, Duration.Zero)
          before <- pool.pendingCount
          _ <- time.advance(1.millis, Duration.Zero)
          a <- first.get
          b <- second.getResult
          c <- third.get
          seen <- log.get
        yield
          assert(before == 1 && a == 1 && b.failure.contains(WorkerError.Expired))
          assert(c == 3 && seen == Vector(1, 3))
      }
    }

  "R552 R553 a detached invocation retains its deadline and releases before reuse" in Clock
    .withTimeControl { time =>
      check {
        for
          busy <- gate
          stopped <- AtomicInt.init(0)
          pool <- platform.firstAvailable[Int, Int](size(1), limits(1))(_ =>
            WorkerSession(
              n => if n == 1 then busy.completeUnitDiscard.andThen(Async.never) else stopped.get,
              release = () => stopped.incrementAndGet.unit
            )
          )
          end <- Clock.deadline(10.millis)
          first <- Fiber.init(pool.call(1, deadline = Some(end)))
          _ <- busy.get
          _ <- time.awaitPendingSleepers(1)
          _ <- first.interruptAwait
          next <- Fiber.init(pool.call(2))
          _ <- await(pool.pendingCount.map(_ == 1))
          _ <- time.advance(9.millis, Duration.Zero)
          before <- stopped.get
          _ <- time.advance(1.millis, Duration.Zero)
          after <- next.get
        yield assert(before == 0 && after == 1)
      }
    }

end AvailableCases
