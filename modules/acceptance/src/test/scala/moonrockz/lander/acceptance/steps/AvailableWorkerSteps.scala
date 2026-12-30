package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.actors.*

final class AvailableWorkerSteps extends ScalaDsl with EN:
  private val limits = QueueLimits.of(1, 1).getOrElse(sys.error("bounds"))
  private def size(n: Int) = PoolSize.of(n).getOrElse(sys.error("size"))
  private var observed = false
  private def run(body: Boolean < (Async & Scope & Abort[Any])): Unit =
    import kyo.AllowUnsafe.embrace.danger
    observed = KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  private def awaitOne(count: => Int < Sync): Unit < Async =
    count.map(n =>
      if n == 1 then () else Fiber.use(Async.defer(()))(_.get).andThen(awaitOne(count))
    )

  When("a slow export holds one of two workers") { () =>
    run {
      for
        busy <- Fiber.Promise.init[Unit, Any]
        release <- Fiber.Promise.init[Unit, Any]
        pool <- Actors.firstAvailable[Int, Int](size(2), limits)(slot =>
          WorkerSession(n =>
            if n == 1 then busy.completeUnitDiscard.andThen(release.get).andThen(slot) else slot
          )
        )
        first <- Fiber.init(pool.call(1))
        _ <- busy.get
        other <- pool.call(2)
        next <- pool.call(3)
        _ <- release.completeUnitDiscard
        slow <- first.get
      yield slow != other && next == other
    }
  }
  Then("the other worker completes both later exports")(() => assert(observed))

  private def saturated(close: Boolean) = run {
    for
      busy <- Fiber.Promise.init[Unit, Any]
      release <- Fiber.Promise.init[Unit, Any]
      pool <- Actors.firstAvailable[Int, Int](size(1), limits)(_ =>
        WorkerSession(n => busy.completeUnitDiscard.andThen(release.get).andThen(n))
      )
      active <- Fiber.init(pool.call(1))
      _ <- busy.get
      pending <- Fiber.init(pool.call(2))
      _ <- awaitOne(pool.pendingCount)
      waiter <- Fiber.init(pool.submit(3, AdmissionPolicy.Suspend))
      _ <- awaitOne(pool.waitingCount)
      reject <- Abort.run[WorkerError](pool.call(4))
      full <- Abort.run[WorkerError](pool.submit(5, AdmissionPolicy.Suspend))
      _ <- if close then pool.shutdown else release.completeUnitDiscard
      results <- Kyo.foreach(List(active, pending, waiter))(_.getResult)
    yield
      if close then results.forall(_.failure.contains(WorkerError.Stopping))
      else
        reject.failure.contains(WorkerError.Busy) && full.failure == reject.failure &&
        results.toList.zip(List(1, 2, 3)).forall((r, n) => r.contains(n))
  }

  When("a pending export and a waiting producer fill both limits")(() => saturated(false))
  Then("extra producers get busy and the waiting producer advances")(() => assert(observed))
  When("the operator closes the export pool at capacity")(() => saturated(true))
  Then("active, pending and suspended exports all receive stopping")(() => assert(observed))

  When("admission for a queued export takes the full twenty milliseconds") { () =>
    run {
      Clock.withTimeControl { time =>
        for
          release <- Fiber.Promise.init[Unit, Any]
          log <- AtomicRef.init(Vector.empty[Int])
          pool <- Actors.firstAvailable[Int, Int](size(1), limits)(_ =>
            WorkerSession(n => log.updateAndGet(_ :+ n).andThen(n), () => release.get)
          )
          pending <- Fiber.init(pool.call(1))
          _ <- awaitOne(pool.pendingCount)
          cutoff <- Clock.deadline(20.millis)
          end <- Clock.deadline(60.seconds)
          timed <- Fiber.init(
            pool.submit(2, AdmissionPolicy.WaitUntil(cutoff), deadline = Some(end))
          )
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(20.millis, Duration.Zero)
          result <- timed.getResult
          _ <- release.completeUnitDiscard
          _ <- pending.get
          calls <- log.get
        yield result.failure.contains(WorkerError.AdmissionTimedOut) && calls == Vector(1)
      }
    }
  }
  Then("admission times out before the request deadline without starting the export") { () =>
    assert(observed)
  }
end AvailableWorkerSteps
