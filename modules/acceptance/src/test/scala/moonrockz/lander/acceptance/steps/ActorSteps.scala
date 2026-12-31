package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Admission as _, *}
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

final class ActorSteps extends ScalaDsl with EN:
  private enum Counter:
    case Add(amount: Int)
    case Read(reply: Reply[Int])

  private var total = Option.empty[Int]
  private var backlog = Option.empty[(Admission, Int, Admission)]
  private var failed = false

  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  When("I increment a scoped counter by {int} and ask for its total") { (amount: Int) =>
    add(0, amount)
  }
  When("a counter starts at {int} and receives an addition of {int}") { (initial: Int, amount: Int) =>
    add(initial, amount)
  }
  private def add(initial: Int, amount: Int): Unit =
    total = Some(run {
      for
        actor <- Actors.start[Int, Counter](initial) { (n, message) =>
          message match
            case Counter.Add(value) => Next.Continue(n + value)
            case Counter.Read(reply) => reply.send(n).andThen(Next.Continue(n))
        }
        _ <- actor.ref.send(Counter.Add(amount))
        value <- actor.ref.ask(Counter.Read.apply)
      yield value
    })
  Then("the counter replies with {int}")((expected: Int) => assert(total.contains(expected)))

  When("I hold a counter busy and fill its one remaining mailbox slot") { () =>
    backlog = Some(run {
      val one = must(MailboxCapacity.of(1))
      for
        started <- Fiber.Promise.init[Unit, Any]
        release <- Fiber.Promise.init[Unit, Any]
        observed <- AtomicInt.init(0)
        actor <- Actors.start[Int, Int](0, MailboxPolicy.Bounded(one)) { (n, delta) =>
          started.completeUnitDiscard
            .andThen(release.get)
            .andThen(observed.set(n + delta))
            .andThen(Next.Continue(n + delta))
        }
        _ <- actor.ref.send(1)
        _ <- started.get
        _ <- actor.ref.send(1)
        full <- actor.ref.trySend(1)
        _ <- release.completeUnitDiscard
        _ <- actor.drain
        count <- observed.get
        closed <- actor.ref.trySend(1)
      yield (full, count, closed)
      end for
    })
  }
  Then("the next increment is refused and draining processes both admitted increments") { () =>
    assert(backlog.contains((Admission.Full, 2, Admission.Closed)))
  }

  When("the counter fails while handling a read") { () =>
    failed = run {
      val cause = new IllegalStateException("read failed")
      for
        actor <- Actors.start[Unit, Reply[Int]](())((_, _) => Abort.fail(cause))
        read <- Abort.run[ActorError](actor.ref.ask[Int](identity))
        end <- actor.join
      yield read.failure.contains(ActorError.Failed(cause)) && end == ActorEnd.Failed(cause)
    }
  }
  Then("the read and the owner observe the same failure")(() => assert(failed))
end ActorSteps
