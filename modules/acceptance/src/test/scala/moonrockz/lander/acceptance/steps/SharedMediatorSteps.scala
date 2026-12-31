package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.mediator.*
import moonrockz.lander.testkit.must

/** An isolated world per scenario. Real time bounds the harness, never the observed dispatch. */
final class SharedMediatorSteps extends ScalaDsl with EN:
  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  private def limit(ms: Int) = must(TimeLimit.ofMillis(ms))
  private var trace = Vector.empty[String]
  private var response = Option.empty[String]
  private var reports = Vector.empty[PublishReport]
  private var expiry = Option.empty[TimeLimit]
  private def record(value: String): Unit < Sync = Sync.defer { trace = trace :+ value }

  When("two middleware layers wrap a request in context {string}") { (context: String) =>
    def layer(name: String, suffix: String): Middleware[String, Unit, String, Nothing] =
      (ctx, request, next) =>
        record(s"$ctx:$name").andThen(next(request)).map { reply =>
          record(s"$ctx:$name-end").andThen(reply + suffix)
        }
    val sender = Mediator
      .sender[String, Unit, String, Nothing]((ctx, _) => record(s"$ctx:handler").andThen("ok"))
      .use(layer("outer", "O"))
      .use(layer("inner", "I"))
    response = Some(run(sender.send(context, ())))
  }
  Then("the contextual trace is {string} and the reply is {string}") {
    (expected: String, reply: String) =>
      assert(trace.mkString(",") == expected)
      assert(response.contains(reply))
  }

  When("immediate subscribers one and three reject a private event") { () =>
    val topic = Mediator
      .topic[Unit, String, Nothing]((_, event) =>
        record("1").andThen(Abort.fail(MediatorError.Rejected(event)))
      )
      .add((_, _) => record("2"))
      .add((_, _) => record("3").andThen(Abort.fail(MediatorError.Rejected("private-cause"))))
      .use((_, event, next) =>
        Abort.run[MediatorError](next(event)).map {
          case Result.Failure(MediatorError.PublishFailed(report)) =>
            Sync.defer { reports = reports :+ report }
          case _ => sys.error("Expected a publish failure")
        }
      )
    run(topic.publish((), "private-event"))
  }
  Then(
    "middleware recovers once after deliveries {string} with redacted failure positions {string}"
  ) { (seen: String, positions: String) =>
    assert(trace.mkString(",") == seen)
    assert(reports.size == 1)
    val report = reports.head
    assert(report.handlers == 3 && report.failures.map(_.position).mkString(",") == positions)
    assert(
      MediatorError.PublishFailed(report).message ==
        "Publish failed: 2 of 3 handlers raised an error (positions 1, 3)"
    )
  }

  private enum Exit:
    case CancelSend, CancelPublish
    case Local(budget: TimeLimit)
    case Whole(budget: TimeLimit)

  private def exercise(exit: Exit): Unit = run {
    Clock.withTimeControl { time =>
      for
        entered <- Fiber.Promise.init[Unit, Any]
        block = (_: Unit, _: Unit) =>
          Sync.ensure(record("stopped"))(
            record("entered").andThen(entered.completeUnitDiscard).andThen(Async.never[Unit])
          )
        cleanup = Middleware.ensuring[Unit, Unit, Unit, Nothing]((_, _) => record("finally"))
        success = Middleware.after[Unit, Unit, Unit, Nothing]((_, _, _) => record("success"))
        sender = Mediator.sender[Unit, Unit, Unit, Nothing](block).use(cleanup).use(success)
        call <- Fiber.init {
          exit match
            case Exit.CancelSend => sender.send((), ())
            case Exit.CancelPublish =>
              Mediator
                .topic[Unit, Unit, Nothing]((_, _) =>
                  record("failed").andThen(Abort.fail(MediatorError.Rejected("first")))
                )
                .add(block)
                .add((_, _) => record("third"))
                .use(cleanup)
                .use(success)
                .publish((), ())
            case Exit.Whole(budget) => sender.use(Middleware.timeout(budget)).send((), ())
            case Exit.Local(budget) =>
              val slow = Mediator
                .sender[Unit, Unit, Unit, Nothing]((_, _) =>
                  record("1").andThen(entered.completeUnitDiscard).andThen(Async.never[Unit])
                )
                .use(Middleware.timeout(budget))
              Mediator
                .topic[Unit, Unit, Nothing](slow.send)
                .add((_, _) => record("2"))
                .publish((), ())
        }
        _ <- entered.get
        _ <- exit match
          case Exit.Local(budget) => time.advance(budget.toKyoDuration, Duration.Zero)
          case Exit.Whole(budget) => time.advance(budget.toKyoDuration, Duration.Zero)
          case _ => call.interruptAwait
        outcome <- call.getResult
      yield (exit, outcome) match
        case (Exit.Local(_), Result.Failure(MediatorError.PublishFailed(report))) =>
          reports = Vector(report)
        case (Exit.Whole(_), Result.Failure(MediatorError.TimedOut(after))) => expiry = Some(after)
        case (Exit.CancelSend | Exit.CancelPublish, Result.Panic(_: Interrupted)) => ()
        case _ => sys.error(s"Unexpected dispatch outcome for $exit")
    }
  }

  When("only the first subscriber has a {int} millisecond deadline") { (ms: Int) =>
    exercise(Exit.Local(limit(ms)))
  }
  Then("deliveries are {string} with a single timeout at position {int} after {int} milliseconds") {
    (seen: String, position: Int, ms: Int) =>
      assert(trace.mkString(",") == seen)
      assert(reports.size == 1 && reports.head.handlers == 2)
      val failures = reports.head.failures
      assert(failures.map(_.position) == Vector(position))
      assert(failures.head.cause == Result.fail(MediatorError.TimedOut(limit(ms))))
  }
  When("a blocked send has a {int} millisecond deadline") { (ms: Int) =>
    exercise(Exit.Whole(limit(ms)))
  }
  Then("the call times out at {int} milliseconds with trace {string}") {
    (ms: Int, expected: String) =>
      assert(expiry.contains(limit(ms)))
      assert(trace.mkString(",") == expected)
  }
  When("the caller cancels a send after handler entry")(() => exercise(Exit.CancelSend))
  When("the first subscriber fails and the caller cancels while the second waits")(() =>
    exercise(Exit.CancelPublish)
  )
  Then("cancellation escapes with trace {string}") { (expected: String) =>
    assert(trace.mkString(",") == expected)
  }
end SharedMediatorSteps
