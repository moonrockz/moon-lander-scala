package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit

final class ActorWorkSteps extends ScalaDsl with EN:
  private val delay = TimeLimit.ofMillis(10).getOrElse(sys.error("delay"))
  private val two = FanOutLimit.of(2).getOrElse(sys.error("limit"))
  private val size = PoolSize.of(2).getOrElse(sys.error("pool"))
  private var board = ""
  private var lifecycle = false
  private var partial = false
  private var isolated = false

  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  When("a scheduled board refresh reads three workspaces on two local workers") { () =>
    val result = run {
      Clock.withTimeControl { time =>
        for
          events <- Actors.events
          probe <- events.subscribe()
          workers <- Actors.pool[Int, Int](size)(_ => WorkerSession(n => n * 2))
          ready <- Fiber.Promise.init[String, Any]
          actor <- events.runtime.start[Unit, Unit](()) { (_, _) =>
            Abort
              .run[CoordinationError](
                Actors.mapReduce(Vector(3, 1, 2), two)((_, n, deadline) =>
                  Abort.run[WorkerError](workers.call(n, deadline = deadline))
                )(rows => rows.map(_._2).mkString(","))
              )
              .map { outcome =>
                ready
                  .completeDiscard(Result.succeed(outcome.map(_.reduced).getOrElse("invalid")))
                  .andThen(Next.Stop)
              }
          }
          _ <- Actors.sendAfter(actor.ref, delay, ())
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(10.millis, Duration.Zero)
          values <- ready.get
          _ <- actor.join
          start <- probe.take
          end <- probe.take
          more <- probe.poll
        yield (
          values,
          start == ActorEvent.Started(actor.address) && end == ActorEvent.Ended(
            actor.address,
            ActorEnd.Completed
          ) && more.isEmpty
        )
      }
    }
    board = result._1
    lifecycle = result._2
  }
  Then("the board shows {string} in workspace order") { (expected: String) =>
    assert(board == expected)
  }
  Then("the refresh actor starts and ends once at the same address")(() => assert(lifecycle))

  When("a slow workspace misses the shared board deadline") { () =>
    partial = run {
      Clock.withTimeControl { time =>
        for
          busy <- Fiber.Promise.init[Unit, Any]
          workers <- Actors.pool[Int, Int](size)(_ =>
            WorkerSession(n => if n == 2 then busy.completeUnitDiscard.andThen(Async.never) else n)
          )
          deadline <- Clock.deadline(10.millis)
          call <- Fiber.init(
            Actors.mapReduce(
              Vector(1, 2),
              FanOutLimit.one,
              CompletionPolicy.BestEffort,
              Some(deadline)
            )((_, n, d) => Abort.run[WorkerError](workers.call(n, deadline = d)))(_.map(_._2))
          )
          _ <- busy.get
          _ <- time.advance(10.millis, Duration.Zero)
          result <- call.get
        yield result.reduced == Vector(
          1
        ) && result.report.entries.last.outcome == BranchOutcome.Expired
      }
    }
  }
  Then("the board keeps the ready value and marks the slow workspace expired") { () =>
    assert(partial)
  }

  When("a refresh finishes while one observer has no space") { () =>
    isolated = run {
      for
        events <- Actors.events
        slow <- events.subscribe(MailboxCapacity.of(1).getOrElse(sys.error("capacity")))
        live <- events.subscribe()
        actor <- events.runtime.start[Unit, Unit](())((_, _) => Next.Stop)
        _ <- actor.ref.send(())
        _ <- actor.join
        _ <- actor.ref.trySend(())
        _ <- live.take
        _ <- live.take
        rejection <- live.take
        drops <- slow.dropped
      yield drops == 2 && rejection == ActorEvent.Undelivered(actor.address, Undelivered.Closed)
    }
  }
  Then("the live observer sees the rejected refresh and the stalled observer counts two drops") {
    () => assert(isolated)
  }
end ActorWorkSteps
