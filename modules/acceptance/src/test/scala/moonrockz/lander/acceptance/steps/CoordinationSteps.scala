package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

final class CoordinationSteps extends ScalaDsl with EN:
  private def run[A](v: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(v).getOrThrow
  private def id(name: String) = must(BranchId.parse(name))
  private var observed = false
  private var board = ""

  When("four board partitions run on first-available sessions") { () =>
    board = run {
      for
        size <- Abort.get(PoolSize.of(4))
        bounds <- Abort.get(QueueLimits.of(8, 4))
        limit <- Abort.get(FanOutLimit.of(4))
        gate <- Fiber.Promise.init[Unit, Any]
        pool <- Actors.firstAvailable[Int, Int](size, bounds)(_ =>
          WorkerSession(n =>
            (if n < 2 then gate.get else gate.completeUnitDiscard).andThen(n + 100)
          )
        )
        result <- Actors.mapReduce(Vector(0, 1, 2, 3), limit)((_, n, d) =>
          Abort.run[WorkerError](pool.call(n, CallPriority.Interactive, d))
        )(_.map(_._2).mkString(","))
      yield result.reduced
    }
  }
  Then("the board rows are {string} in partition order") { (expected: String) =>
    assert(board == expected)
  }

  When("the board requests alpha, beta and alpha again") { () =>
    val branches = Vector("alpha", "beta", "alpha").map(s => Branch(id(s), s))
    observed = run {
      for
        count <- AtomicInt.init(0)
        outcome <- Abort.run[CoordinationError](
          Actors.gather(branches)((_, _) => count.incrementAndGet.map(n => Result.succeed(n)))
        )
        calls <- count.get
      yield calls == 0 && outcome.failure.contains(CoordinationError.DuplicateBranch(id("alpha")))
    }
  }
  Then("alpha is flagged before any worker is called")(() => assert(observed))

  When("the second board replica wins and the first replies late") { () =>
    import GatherEvent.*
    val ids = Vector("a", "b", "c").map(id)
    val start = GatherState
      .create[String, Int](ids, CompletionPolicy.FirstSuccessful, FanOutLimit.all)
      .getOrElse(sys.error("plan"))
    val (won, actions) = start.step(Start)._1.step(BranchSucceeded(ids(1), 42))
    val (late, ignored) = won.step(BranchSucceeded(ids.head, 99))
    observed = ignored.isEmpty && late.report.succeeded == Vector(ids(1) -> 42) &&
      actions == Vector(
        GatherAction.CancelActive(Vector(ids.head, ids.last)),
        GatherAction.Complete(GatherStatus.Satisfied)
      )
  }
  Then("the board keeps the second reply and cancels the other replicas")(() => assert(observed))

  When("the board has already spent its deadline") { () =>
    observed = run {
      Clock.withTimeControl { time =>
        for
          deadline <- Clock.deadline(5.millis)
          _ <- time.advance(10.millis, Duration.Zero)
          count <- AtomicInt.init(0)
          report <- Actors.gather(
            Vector(Branch(id("first"), 1), Branch(id("second"), 2)),
            deadline = Some(deadline)
          )((_, _) => count.incrementAndGet.map(n => Result.succeed(n)))
          started <- count.get
        yield started == 0 && report.status == GatherStatus.Expired && report.entries.forall(
          _.outcome == BranchOutcome.Expired
        )
      }
    }
  }
  Then("no workspace read starts and every row is expired")(() => assert(observed))
end CoordinationSteps
