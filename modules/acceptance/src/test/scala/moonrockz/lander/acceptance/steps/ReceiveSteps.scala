package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Admission as _, *}
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

final class ReceiveSteps extends ScalaDsl with EN:
  private var sum = Option.empty[(ReceiveEnd[Int], Admission)]
  When("I send one, two and three to a finite sum receive") { () =>
    import kyo.AllowUnsafe.embrace.danger
    val one = Receive.next[Int]
    sum = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          for
            actor <- Actors.startReceive(one.zipWith(one)(_ + _).zipWith(one)(_ + _))
            _ <- Kyo.foreachDiscard(Vector(1, 2, 3))(actor.ref.send)
            value <- actor.join
            finalSend <- actor.ref.trySend(4)
          yield (value, finalSend)
        }
        .getOrThrow
    )
  }
  Then("joining gives six and a fourth send is closed") { () =>
    assert(sum.contains((ReceiveEnd.Finished(6), Admission.Closed)))
  }

  private enum Login:
    case Noise(text: String)
    case Credentials(pin: Int)
    case Hello(name: String)

  private var login = Option.empty[TestRun[Login, String]]
  When("I replay credentials before the greeting between two noise messages") { () =>
    import kyo.AllowUnsafe.embrace.danger
    import Login.*
    val greeting = Receive.select[Login, String] {
      case Hello(name) => Present(name)
      case _ => Absent
    }
    val credentials = Receive.select[Login, Int] {
      case Credentials(pin) => Present(pin)
      case _ => Absent
    }
    val program = greeting.zipWith(credentials)((name, pin) => s"$name:$pin")
    login = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          ReceiveTest.runTest(program, Vector(Noise("x"), Credentials(7), Hello("ann"), Noise("y")))
        }
        .getOrThrow
    )
  }
  Then("the login gives ann and pin seven and retains both noise messages in order") { () =>
    assert(
      login.exists(r =>
        r.result == Present("ann:7") && r.remaining == Vector(Login.Noise("x"), Login.Noise("y"))
      )
    )
  }

  private var recovered = Option.empty[ReceiveEnd[Int]]
  When("the sum fails after one hundred thousand ones and recovery reads the next input") { () =>
    import kyo.AllowUnsafe.embrace.danger
    val error = new Exception("end of batch")
    val program = Receive
      .loop[Int, Int](0) { (total, n) =>
        if total == 100000 && n == -1 then Abort.fail(error)
        else Next.Continue(total + n)
      }
      .recover(_ => Receive.next[Int])
    recovered = Some(
      KyoApp.Unsafe
        .runAndBlock(30.seconds) {
          for
            actor <- Actors.startReceive(program)
            _ <- Kyo.foreachDiscard(0 until 100000)(_ => actor.ref.send(1))
            _ <- actor.ref.send(-1).andThen(actor.ref.send(42))
            value <- actor.drain
          yield value
        }
        .getOrThrow
    )
  }
  Then("joining gives the recovery value forty two") { () =>
    assert(recovered.contains(ReceiveEnd.Finished(42)))
  }

  private var shared = Option.empty[(TestOutcome[String], Vector[(Duration, Int)])]
  When("a receive asks a silent actor and advances two seconds then one") { () =>
    import kyo.AllowUnsafe.embrace.danger
    import ScriptStep.*
    val limit = must(TimeLimit.ofSeconds(3))
    shared = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          ActorTestClock.run { time =>
            for
              silent <- Actors.start[Unit, Reply[Int]](())((_, _) => Next.Continue(()))
              log <- AtomicRef.init(Vector.empty[(Duration, Int)])
              barrier = WorkBarrier(
                limit,
                () => time.awaitPending(),
                () =>
                  time.now
                    .map(at => time.pending.map(n => log.updateAndGet(_ :+ (at, n.value)).unit))
              )
              ask = Receive
                .next[String]
                .flatMap(text =>
                  Receive.eval[String, String](
                    Abort
                      .run[ActorError](silent.ref.tryAsk[Int](identity, WaitPolicy.Within(limit)))
                      .map {
                        case Result.Success(Absent) => s"$text: no reply"
                        case _ => Abort.fail(new Exception("expected expiry"))
                      }
                  )
                )
              script = Vector(
                Deliver("a"),
                Advance(must(TimeLimit.ofSeconds(2))),
                Advance(must(TimeLimit.ofSeconds(1)))
              )
              run <- ReceiveTest.runScript(ask, script, time, barrier)
              entries <- log.get
            yield (run.outcome, entries)
          }
        }
        .getOrThrow
    )
  }
  Then("the shared ask has one alarm at two seconds and none after timeout") { () =>
    assert(
      shared.contains((TestOutcome.Finished("a: no reply"), Vector((2.seconds, 1), (3.seconds, 0))))
    )
  }
end ReceiveSteps
