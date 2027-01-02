package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*

private[tck] trait WorkerCases:
  self: ActorPlatformContract =>

  "R101 bounded priority queues remove only the cancelled call" in check {
    for
      busy <- gate
      release <- gate
      log <- AtomicRef.init(Vector.empty[Int])
      workers <- platform.pool[Int, Int](size(1), capacity(3)) { _ =>
        WorkerSession(n =>
          busy.completeUnitDiscard.andThen(release.get).andThen(log.updateAndGet(_ :+ n)).andThen(n)
        )
      }
      active <- Fiber.init(workers.call(1))
      _ <- busy.get
      cancelled <- Fiber.init(workers.call(2))
      _ <- await(workers.pendingCount.map(_ == 1))
      batch <- Fiber.init(workers.call(3))
      _ <- await(workers.pendingCount.map(_ == 2))
      urgent <- Fiber.init(workers.call(4, CallPriority.Interactive))
      _ <- await(workers.pendingCount.map(_ == 3))
      rejected <- Abort.run[WorkerError](workers.call(5))
      _ <- cancelled.interruptAwait
      left <- workers.pendingCount
      later <- Fiber.init(workers.call(6, CallPriority.Interactive))
      _ <- await(workers.pendingCount.map(_ == 3))
      _ <- release.completeUnitDiscard
      _ <- active.get
      _ <- urgent.get
      _ <- later.get
      _ <- batch.get
      seen <- log.get
    yield
      assert(left == 2 && rejected.failure.contains(WorkerError.Busy))
      assert(seen == Vector(1, 4, 6, 3))
  }

  "R100 router preserves a rejected turn and the selected actor's reply" in check {
    for
      bad <- Abort.run[InvalidPoolSize](platform.router[Int](Vector.empty))
      busy <- gate
      release <- gate
      a <- platform.start[Unit, Int]((), MailboxPolicy.Bounded(capacity(1)))((_, _) =>
        busy.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
      )
      b <- platform.start[Unit, Int](())((_, _) => Next.Stop)
      route <- platform.router(Vector(a.ref, b.ref))
      pinned <- platform.router(Vector(a.ref, b.ref), Routing.Keyed[Int](_ => 0L))
      _ <- a.ref.send(0)
      _ <- busy.get
      _ <- pinned.send(1)
      full <- route.trySend(2)
      empty <- b.status
      accepted <- route.trySend(3)
      _ <- b.join
      refused <- pinned.trySend(4)
      _ <- release.completeUnitDiscard
      left <- platform.start[Unit, Reply[Int]](())((_, p) => p.send(1).andThen(Next.Continue(())))
      right <- platform.start[Unit, Reply[Int]](())((_, p) => p.send(2).andThen(Next.Continue(())))
      router <- platform.router(Vector(left.ref, right.ref))
      values <- Kyo.foreach(Vector(1, 2, 3))(_ => router.ask[Int](identity))
    yield
      assert(bad.failure.contains(InvalidPoolSize(0)) && values == Vector(1, 2, 1))
      assert(
        full == Admission.Full && empty == ActorStatus.Running && accepted == Admission.Accepted && refused == Admission.Full
      )
  }

  "R102 session failure retires only the affected slot without replay" in check {
    val cause = new RuntimeException("broken")
    for
      starts <- AtomicRef.init(Vector.empty[Int])
      calls <- AtomicRef.init(Vector.empty[Int])
      stops <- AtomicInt.init(0)
      workers <- platform.pool[Int, Int](size(2)) { index =>
        WorkerSession(
          n => calls.updateAndGet(_ :+ n).andThen(if n < 0 then Abort.fail(cause) else n * 2),
          () => starts.updateAndGet(_ :+ index).unit,
          () => stops.incrementAndGet.unit
        )
      }
      initial <- starts.get
      _ <- workers.call(1)
      _ <- workers.call(2)
      broken <- Abort.run[WorkerError](workers.call(-1))
      good <- workers.call(21)
      recovered <- workers.call(3)
      _ <- workers.shutdown
      _ <- workers.shutdown
      closed <- Abort.run[WorkerError](workers.call(4))
      seen <- calls.get
      opened <- starts.get
      released <- stops.get
    yield
      assert(initial.isEmpty && broken.failure.contains(WorkerError.Failed(cause)))
      assert(good == 42 && recovered == 6 && closed.failure.contains(WorkerError.Stopping))
      assert(opened == Vector(0, 1, 0) && released == 3 && seen == Vector(1, 2, -1, 21, 3))
    end for
  }

  "R102 shutdown interrupts active sessions and rejects pending callers" in check {
    for
      busy <- gate
      stopped <- AtomicInt.init(0)
      workers <- platform.pool[Int, Int](size(1))(_ =>
        WorkerSession(
          _ => busy.completeUnitDiscard.andThen(Async.never),
          release = () => stopped.incrementAndGet.unit
        )
      )
      first <- Fiber.init(workers.call(1))
      _ <- busy.get
      second <- Fiber.init(workers.call(2))
      _ <- await(workers.pendingCount.map(_ == 1))
      _ <- workers.shutdown
      one <- first.getResult
      two <- second.getResult
      count <- stopped.get
    yield assert(
      count == 1 && one.failure.contains(WorkerError.Stopping) && two.failure == one.failure
    )
  }

  "R103 waiting calls expire independently of a blocked active worker" in Clock.withTimeControl {
    time =>
      check {
        for
          busy <- gate
          release <- gate
          log <- AtomicRef.init(Vector.empty[Int])
          workers <- platform.pool[Int, Int](size(1))(_ =>
            WorkerSession(n =>
              log
                .updateAndGet(_ :+ n)
                .andThen(busy.completeUnitDiscard)
                .andThen(release.get)
                .andThen(n)
            )
          )
          active <- Fiber.init(workers.call(1))
          _ <- busy.get
          deadline <- Clock.deadline(10.millis)
          waiting <- Fiber.init(workers.call(2, deadline = Some(deadline)))
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(9.millis, Duration.Zero)
          before <- waiting.poll
          _ <- time.advance(1.millis, Duration.Zero)
          expired <- waiting.getResult
          left <- workers.pendingCount
          _ <- release.completeUnitDiscard
          result <- active.get
          past <- Abort.run[WorkerError](workers.call(3, deadline = Some(deadline)))
          seen <- log.get
        yield
          assert(before.isEmpty && left == 0 && result == 1 && seen == Vector(1))
          assert(expired.failure.contains(WorkerError.Expired) && past.failure == expired.failure)
      }
  }

  "R103 deadline includes initialization and beats a simultaneous reply" in Clock.withTimeControl {
    time =>
      check {
        for
          starts <- AtomicInt.init(0)
          stops <- AtomicInt.init(0)
          invoked <- AtomicRef.init(Vector.empty[Int])
          workers <- platform.pool[Int, Int](size(1)) { _ =>
            WorkerSession(
              n =>
                invoked
                  .updateAndGet(_ :+ n)
                  .andThen(if n == 2 then Async.sleep(10.millis).andThen(n) else n),
              () => starts.incrementAndGet.map(n => if n == 1 then Async.never else ()),
              () => stops.incrementAndGet.unit
            )
          }
          first <- Clock.deadline(10.millis)
          startup <- Fiber.init(workers.call(1, deadline = Some(first)))
          _ <- await(starts.get.map(_ == 1))
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(10.millis, Duration.Zero)
          expired <- startup.getResult
          second <- Clock.deadline(10.millis)
          slow <- Fiber.init(workers.call(2, deadline = Some(second)))
          _ <- time.awaitPendingSleepers(2)
          _ <- time.advance(10.millis, Duration.Zero)
          timeout <- slow.getResult
          recovered <- workers.call(3)
          seen <- invoked.get
          retired <- stops.get
        yield
          assert(
            expired.failure.contains(WorkerError.Expired) && timeout.failure.contains(
              WorkerError.TimedOut
            )
          )
          assert(recovered == 3 && seen == Vector(2, 3) && retired == 2)
      }
  }
end WorkerCases
