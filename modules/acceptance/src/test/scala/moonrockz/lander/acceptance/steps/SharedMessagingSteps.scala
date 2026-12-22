package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.eventing.{AttemptCount, BackoffPolicy}
import moonrockz.lander.mediator.*

/** Fresh per scenario. The timeout guards the test runner against a stalled rendezvous. */
final class SharedMessagingSteps extends ScalaDsl with EN:
  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  private var response = Option.empty[(String, Int)]
  private var rejection = Option.empty[(MediatorError, Int)]
  private var deliveries = Vector.empty[Int]
  private var failures = Vector.empty[Int]
  private var replies = Vector.empty[Int]
  private var delays = Vector.empty[Int]
  private var completed = false

  When("the greeting sender greets {string} with prefix {string}") {
    (name: String, prefix: String) =>
      response = Some(run {
        for
          calls <- AtomicInt.init(0)
          sender = Mediator
            .sender[String, String, String, Nothing]((ctx, who) =>
              calls.incrementAndGet.map(_ => s"$ctx $who")
            )
            .use((_, request, next) => next(request).map(_ + "!"))
          reply <- sender.send(prefix, name)
          count <- calls.get
        yield reply -> count
      })
  }
  Then("the transformed response is {string} after {int} handler call") { (text: String, n: Int) =>
    assert(response.contains(text -> n))
  }

  When("middleware rejects the greeting") { () =>
    rejection = Some(run {
      for
        calls <- AtomicInt.init(0)
        sender = Mediator
          .sender[Unit, Unit, Unit, Nothing]((_, _) => calls.incrementAndGet.unit)
          .use((_, _, _) => Abort.fail(MediatorError.Rejected("closed")))
        result <- Abort.run[MediatorError](sender.send((), ()))
        count <- calls.get
      yield result.failure.getOrElse(sys.error("expected rejection")) -> count
    })
  }
  Then("the rejection reason is {string} after {int} handler calls") { (reason: String, n: Int) =>
    assert(rejection.contains(MediatorError.Rejected(reason) -> n))
  }

  private def publish(concurrent: Boolean): Unit =
    val (seen, error) = run {
      for
        entered <- Fiber.Promise.init[Unit, Any]
        ready <- Fiber.Promise.init[Unit, Any]
        log <- AtomicRef.init(Vector.empty[Int])
        topic = Mediator
          .topic[Unit, Unit, Nothing]((_, _) =>
            log
              .updateAndGet(_ :+ 1)
              .andThen(if concurrent then entered.completeUnitDiscard.andThen(ready.get) else ())
              .andThen(Abort.fail(MediatorError.Rejected("one")))
          )
          .add((_, _) => log.updateAndGet(_ :+ 2).unit)
          .add((_, _) =>
            log
              .updateAndGet(_ :+ 3)
              .andThen(if concurrent then entered.get.andThen(ready.completeUnitDiscard) else ())
              .andThen(Abort.fail(MediatorError.Rejected("three")))
          )
        result <- Abort.run[MediatorError](
          if concurrent then topic.publishConcurrent((), ()) else topic.publish((), ())
        )
        attempted <- log.get
      yield attempted -> result.failure.getOrElse(sys.error("expected publish failure"))
    }
    deliveries = seen
    error match
      case MediatorError.PublishFailed(report) =>
        assert(report.handlers == 3)
        failures = report.failures.map(_.position)
      case other => sys.error(s"Unexpected failure $other")
  end publish

  When("subscribers one and three fail during ordered publication")(() => publish(false))
  When("subscriber one waits for failing subscriber three before failing")(() => publish(true))
  Then("deliveries in order are {string} and failure positions are {string}") {
    (expected: String, positions: String) =>
      assert(deliveries.mkString(",") == expected && failures.mkString(",") == positions)
  }
  Then("sorted deliveries are {string} and failure positions are {string}") {
    (expected: String, positions: String) =>
      assert(deliveries.sorted.mkString(",") == expected && failures.mkString(",") == positions)
  }

  private enum Counter:
    case Read(reply: Reply[Int])

  private def counter(initial: Int) = Actors.start[Int, Counter](initial) { (n, msg) =>
    msg match
      case Counter.Read(reply) => reply.send(n).andThen(Next.Continue(n))
  }

  When("an observed actor stops on its first message") { () =>
    completed = run {
      for
        events <- Actors.events
        probe <- events.subscribe()
        actor <- events.runtime.start[Unit, Unit](())((_, _) => Next.Stop)
        _ <- actor.ref.send(())
        first <- probe.take
        last <- probe.take
      yield first == ActorEvent.Started(actor.address) &&
        last == ActorEvent.Ended(actor.address, ActorEnd.Completed)
    }
  }
  Then("its start precedes a completed end at the same address")(() => assert(completed))

  When("two branches return ten and twenty with the first waiting for the second") { () =>
    replies = run {
      for
        ready <- Fiber.Promise.init[Unit, Any]
        result <- Actors.mapReduce[Int, Nothing, Int, Vector[Int]](
          Vector(10, 20),
          FanOutLimit.of(2).getOrElse(sys.error("limit"))
        )((_, n, _) =>
          if n == 10 then ready.get.map(_ => Result.succeed(n))
          else ready.completeUnitDiscard.map(_ => Result.succeed(n))
        )(_.map(_._2))
      yield
        assert(result.report.status == GatherStatus.Satisfied)
        result.reduced
    }
  }
  Then("gathered values in submission order are {string}") { (s: String) =>
    assert(replies.mkString(",") == s)
  }

  When("three reads are routed in rotation across counters starting at {int} and {int}") {
    (a: Int, b: Int) =>
      replies = run {
        for
          left <- counter(a)
          right <- counter(b)
          route <- Actors.router(Vector(left.ref, right.ref))
          first <- route.ask(Counter.Read.apply)
          second <- route.ask(Counter.Read.apply)
          third <- route.ask(Counter.Read.apply)
        yield Vector(first, second, third)
      }
  }
  Then("the routed replies are {string}")((s: String) => assert(replies.mkString(",") == s))

  private def ms(n: Int) = TimeLimit.ofMillis(n.toLong).getOrElse(sys.error("invalid delay"))

  When("five messages are scheduled with doubling delays from {int} to {int} milliseconds") {
    (start: Int, cap: Int) =>
      val count = MessageCount.of(5).getOrElse(sys.error("count"))
      delays = ActorSchedule
        .exponential(ms(start), ms(cap))
        .upTo(count)
        .delays
        .take(6)
        .map(_.millis)
        .toVector
  }
  Then("the scheduled delays in milliseconds are {string}") { (s: String) =>
    assert(delays.mkString(",") == s)
  }
  When("four retry delays grow by a factor of 3 from {int} to {int} milliseconds") {
    (start: Int, cap: Int) =>
      val policy = BackoffPolicy.of(ms(start), ms(cap), 3).getOrElse(sys.error("policy"))
      delays = Vector.iterate(AttemptCount.first, 4)(_.next).map(policy.delay(_).millis)
  }
  Then("the retry delays in milliseconds are {string}") { (s: String) =>
    assert(delays.mkString(",") == s)
  }
end SharedMessagingSteps
