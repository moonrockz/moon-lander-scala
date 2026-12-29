package moonrockz.lander.mediator.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.mediator.*

/** Source examples exercised with the same public sender and topic API on every target. */
abstract class DispatchContract extends Test[Async]:
  /** Factory for the implementation under test. */
  def mediator: Mediator

  final private case class Ping(text: String)
  final private case class Stop(code: Int)
  final private case class Login(user: String, password: String)
  final private case class Closed(reason: String)
  private type Trace = AtomicRef[Vector[String]]
  private def trace = AtomicRef.init(Vector.empty[String])
  private def log(t: Trace, s: String) = t.updateAndGet(_ :+ s).unit
  private def pause = Fiber.initUnscoped(()).map(_.get)
  private def attempt[A](body: => Dispatch[Closed, A]) = Abort.run[Closed | MediatorError](body)
  private def around[Q, R](name: String): Middleware[Trace, Q, R, Closed] =
    (t, q, next) => log(t, name + " in").andThen(next(q)).map(r => log(t, name + " out").andThen(r))

  "j27.bind R500 R501 R502 R504 R505 R507 R508 ping and stop have separate typed routes" in {
    val ping = mediator.sender[Trace, Ping, String, Closed]((t, q) =>
      log(t, "ping handler").andThen("Pong: " + q.text)
    )
    val stop = mediator.sender[Trace, Stop, Int, Closed]((t, q) =>
      log(t, s"stop handler ${q.code}").andThen(q.code)
    )
    val hello = Ping("Hello")
    for
      t <- trace
      reply <- attempt(ping.send(t, hello))
      before <- t.get
      code <- attempt(stop.send(t, Stop(3)))
      after <- t.get
      a <- trace
      logged <- attempt(ping.use(around("log")).send(a, hello))
      single <- a.get
      b <- trace
      nested <- attempt(ping.use(around("A")).use(around("B")).send(b, hello))
      both <- b.get
      c <- trace
      cached <- attempt(ping.use((_, _, _) => "cached").send(c, hello))
      empty <- c.get
      loud <- attempt(ping.use((_, q, next) => next(q).map(_ + "!")).send(c, hello))
    yield
      assert(reply == Result.succeed("Pong: Hello") && before == Vector("ping handler"))
      assert(code == Result.succeed(3) && after == before :+ "stop handler 3")
      assert(logged == reply && single == Vector("log in", "ping handler", "log out"))
      assert(nested == reply && both == Vector("A in", "B in", "ping handler", "B out", "A out"))
      assert(cached == Result.succeed("cached") && empty.isEmpty)
      assert(loud == Result.succeed("Pong: Hello!"))
    end for
  }

  "j27.bind R501 R502 R514 R515 echo calls once and a suspended rejection keeps its identity" in {
    val closed = Closed("Hello")
    for
      t <- trace
      echo = mediator.sender[Trace, Ping, String, Closed]((ctx, q) =>
        pause.andThen(log(ctx, q.text)).andThen("Echo: " + q.text)
      )
      out <- attempt(echo.send(t, Ping("Hello")))
      seen <- t.get
      reject = mediator.sender[Unit, Ping, String, Closed]((_, _) =>
        pause.andThen(Abort.fail(closed))
      )
      denied <- attempt(reject.send((), Ping("Hello")))
    yield
      assert(out == Result.succeed("Echo: Hello") && seen == Vector("Hello"))
      assert(denied.failure.exists { case error: Closed => error eq closed; case _ => false })
  }

  "j27.bind R506 R514 R524 service reads follow the caller across waits and repeated dispatch" in {
    final case class Services(greeting: AtomicRef[String])
    for
      first <- AtomicRef.init("Hi").map(Services(_))
      second <- AtomicRef.init("two").map(Services(_))
      seen <- AtomicRef.init(Vector.empty[Services])
      greetings <- trace
      base = mediator.sender[Services, Ping, String, Closed]((ctx, q) =>
        pause.andThen(seen.updateAndGet(_ :+ ctx)).andThen(ctx.greeting.get).map(_ + " " + q.text)
      )
      watched = base.use(
        Middleware.before((ctx, _) => pause.andThen(ctx.greeting.get).map(s => log(greetings, s)))
      )
      ann = Ping("Ann")
      hi <- attempt(watched.send(first, ann))
      _ <- first.greeting.set("Hello")
      hello <- attempt(watched.send(first, ann))
      words <- greetings.get
      _ <- first.greeting.set("one")
      one <- attempt(base.send(first, ann))
      two <- attempt(base.send(second, ann))
      contexts <- seen.get
      _ <- first.greeting.set("Hi")
      events <- trace
      topic = mediator
        .topic[Services, Ping, Closed]((c, _) => c.greeting.get.map(s => log(events, s)))
        .add((c, _) => c.greeting.get.map(s => log(events, s + "!")))
      sent <- attempt(topic.publish(first, ann))
      values <- events.get
    yield
      assert(hi == Result.succeed("Hi Ann") && hello == Result.succeed("Hello Ann"))
      assert(words == Vector("Hi", "Hello"))
      assert(one == Result.succeed("one Ann") && two == Result.succeed("two Ann"))
      assert(
        contexts.length == 4 && contexts.take(3).forall(_ eq first) && (contexts.last eq second)
      )
      assert(sent.isSuccess && values == Vector("Hi", "Hi!"))
    end for
  }

  "j27.wrap R504 R505 R522 R523 successful, bypassed and recovered greetings have distinct traces" in {
    val plain = mediator.sender[Trace, String, String, Closed]((t, name) =>
      pause.andThen(log(t, "handler")).andThen("Hi " + name)
    )
    val closed = Closed("closed")
    val failed = mediator.sender[Trace, String, String, Closed]((t, _) =>
      pause.andThen(log(t, "handler")).andThen(Abort.fail(closed))
    )
    val hooked = plain
      .use(Middleware.before((t, q) => pause.andThen(log(t, "before " + q))))
      .use(Middleware.after((t, _, r) => pause.andThen(log(t, "after " + r))))
    def check(
        sender: Sender[Trace, String, String, Closed],
        reply: Result[Closed | MediatorError, String],
        expected: String*
    )(using AssertScope): Unit < Async =
      for
        t <- trace
        out <- attempt(sender.send(t, "Ann"))
        events <- t.get
      yield
        assert(out == reply)
        assert(events == expected.toVector)
    val hi = Result.succeed("Hi Ann")
    val cleanup =
      Middleware.ensuring[Trace, String, String, Closed]((t, q) => log(t, "finally " + q))
    val success = Middleware.after[Trace, String, String, Closed]((t, _, _) => log(t, "unexpected"))
    val recovered = failed.use((_, q, next) =>
      Abort.run[Closed](next(q)).map {
        case Result.Failure(e) => "fallback " + e.reason
        case other => Abort.get(other)
      }
    )
    for
      _ <- check(plain.use(around("A")), hi, "A in", "handler", "A out")
      _ <- check(plain, hi, "handler")
      _ <- check(hooked, hi, "before Ann", "handler", "after Hi Ann")
      _ <- check(plain.use(cleanup), hi, "handler", "finally Ann")
      _ <- check(failed.use(cleanup).use(success), Result.fail(closed), "handler", "finally Ann")
      _ <- check(failed.use(around("A")), Result.fail(closed), "A in", "handler")
      _ <- check(
        plain.use(around("A")).use(around("B")),
        hi,
        "A in",
        "B in",
        "handler",
        "B out",
        "A out"
      )
      _ <- check(plain.use((_, _, _) => "Hi from cache"), Result.succeed("Hi from cache"))
      _ <- check(plain.use((_, _, _) => pause.andThen("cached")), Result.succeed("cached"))
      _ <- check(
        plain.use((_, q, next) => next(q.toUpperCase)),
        Result.succeed("Hi ANN"),
        "handler"
      )
      _ <- check(
        plain.use((_, q, next) => next(q).map(_ + "!")),
        Result.succeed("Hi Ann!"),
        "handler"
      )
      _ <- check(
        plain.use((_, q, next) => next(q.toUpperCase).map(_ + "!")),
        Result.succeed("Hi ANN!"),
        "handler"
      )
      _ <- check(recovered, Result.succeed("fallback closed"), "handler")
    yield ()
    end for
  }

  "j27.bind R502 R512 login distinguishes validation, rejection and application failure" in {
    for
      calls <- AtomicInt.init
      login = mediator.sender[Unit, Login, String, Closed] { (_, q) =>
        q.user match
          case "" => Abort.fail(MediatorError.Rejected("user is empty"))
          case "bo" => Abort.fail(Closed(q.user))
          case name => calls.incrementAndGet.andThen("welcome " + name)
      }
      checked = login.use(
        Middleware.before((_, q) =>
          if q.password.length < 8 then Abort.fail(MediatorError.Rejected("password is too short"))
          else ()
        )
      )
      refused <- attempt(checked.send((), Login("ann", "hunter2")))
      before <- calls.get
      ok <- attempt(checked.send((), Login("ann", "correct horse")))
      after <- calls.get
      unknown <- attempt(
        login
          .use((_, _, _) => Abort.fail(MediatorError.Rejected("unknown user")))
          .send((), Login("ann", "hunter2-secret"))
      )
      empty <- attempt(login.send((), Login("", "x")))
      locked <- attempt(login.send((), Login("bo", "x")))
    yield
      assert(refused == Result.fail(MediatorError.Rejected("password is too short")) && before == 0)
      assert(ok == Result.succeed("welcome ann") && after == 1)
      assert(unknown.failure.get.toString == "Request rejected: unknown user")
      assert(empty == Result.fail(MediatorError.Rejected("user is empty")))
      assert(locked == Result.fail(Closed("bo")))
  }

  private def report(out: Result[Closed | MediatorError, Unit])(using AssertScope): PublishReport =
    out match
      case Result.Failure(MediatorError.PublishFailed(value)) => value
      case _ => fail("expected one aggregate")

  "j27.publish R503 R509 R510 ordered delivery keeps all registered positions and causes" in {
    def delivery(failures: Vector[(Int, String)])(using AssertScope): Unit < Async =
      def slot(name: String, index: Int): (Trace, String) => Dispatch[Closed, Unit] =
        (t, who) =>
          log(t, name + " " + who).andThen {
            failures.find(_._1 == index) match
              case Some((_, why)) => Abort.fail(Closed(why))
              case None => ()
          }
      val first = mediator.topic[Trace, String, Closed](slot("one", 1))
      val both = first.add(slot("two", 2))
      val all = both.add(slot("three", 3))
      for
        t <- trace
        out <- attempt(all.publish(t, "Ann"))
        seen <- t.get
        other <- trace
        _ <- attempt(first.publish(other, "Ann"))
        _ <- attempt(both.publish(other, "Ann"))
        prior <- other.get
      yield
        assert(seen == Vector("one Ann", "two Ann", "three Ann"))
        assert(prior == Vector("one Ann", "one Ann", "two Ann"))
        if failures.isEmpty then assert(out == Result.succeed(()))
        else
          val r = report(out)
          assert(r.handlers == 3)
          assert(r.failures.map(_.position) == failures.map(_._1))
          assert(r.failures.map(_.cause) == failures.map(f => Result.fail(Closed(f._2))))
          val text = if failures.size == 1 then
            "Publish failed: 1 of 3 handlers raised an error (position 2)"
          else "Publish failed: 2 of 3 handlers raised an error (positions 2, 3)"
          assert(r.toString == text)
      end for
    end delivery
    Kyo.foreachDiscard(
      Vector(
        Vector.empty,
        Vector(2 -> "Ann"),
        Vector(2 -> "two"),
        Vector(2 -> "two", 3 -> "three"),
        Vector(2 -> "second", 3 -> "third")
      )
    )(delivery)
  }

  "j27.publish R510 R513 middleware cannot clear a failure or leak subscriber secrets" in {
    val topic = mediator
      .topic[Unit, String, Closed]((_, _) => ())
      .add((_, token) => Abort.fail(Closed("handler-secret-key" + "ann" + token)))
    val reraised = mediator
      .topic[Unit, String, Closed]((_, _) => Abort.fail(Closed("only")))
      .use((_, q, next) =>
        attempt(next(q)).map { result =>
          val r = report(result)
          val copy = scala.collection.mutable.ArrayBuffer.from(r.failures)
          copy.clear()
          Abort.get(result)
        }
      )
    for
      failure <- attempt(topic.publish((), "event-secret-token"))
      out <- attempt(reraised.publish((), "Ann"))
    yield
      assert(
        failure.failure.get.toString == "Publish failed: 1 of 2 handlers raised an error (position 2)"
      )
      val r = report(out)
      assert(r.handlers == 1 && r.failures.map(_.position) == Vector(1))
      assert(r.toString == "Publish failed: 1 of 1 handlers raised an error (position 1)")
  }

  "j27.publish R504 R505 R511 R522 topic layers enclose all slots and recover once per call" in {
    val one = mediator.topic[Trace, String, Closed]((t, _) => log(t, "one"))
    val two = one.add((t, _) => log(t, "two"))
    val wrapped = two.use(around("A")).use(around("B"))
    for
      t <- trace
      a <- attempt(wrapped.publish(t, "Ann"))
      b <- attempt(one.publish(t, "Ann"))
      c <- attempt(one.use((_, _, _) => ()).publish(t, "Ann"))
      seen <- t.get
      caught <- AtomicRef.init(Vector.empty[PublishReport])
      guarded = one
        .add((ctx, _) => log(ctx, "two").andThen(Abort.fail(Closed("second"))))
        .use((_, q, next) =>
          attempt(next(q)).map(out => caught.updateAndGet(_ :+ report(out)).unit)
        )
      u <- trace
      seq <- attempt(guarded.publish(u, "Ann"))
      before <- u.get
      par <- attempt(guarded.publishConcurrent(u, "Ann"))
      events <- u.get
      reports <- caught.get
    yield
      assert(Vector(a, b, c, seq, par).forall(_.isSuccess))
      assert(seen == Vector("A in", "B in", "one", "two", "B out", "A out", "one"))
      assert(before == Vector("one", "two") && events.drop(2).sorted == before)
      assert(reports.size == 2)
      reports.foreach { r =>
        assert(r.handlers == 2 && r.failures.map(_.position) == Vector(2))
        assert(r.failures.head.cause == Result.fail(Closed("second")))
      }
    end for
  }

  "j27.publish R516 R518 sequential delivery completes each suspended Ann subscriber in order" in {
    def slot(name: String, broken: Boolean = false): (Trace, String) => Dispatch[Closed, Unit] =
      (t, s) =>
        log(t, name + " start " + s)
          .andThen(pause)
          .andThen(log(t, name + " end " + s))
          .andThen(if broken then Abort.fail(Closed(name)) else ())
    val first = mediator.topic[Trace, String, Closed](slot("one"))
    val ok = first.add(slot("two"))
    val all = first.add(slot("two", true)).add(slot("three"))
    for
      t <- trace
      a <- attempt(ok.publish(t, "Ann"))
      before <- t.get
      u <- trace
      b <- attempt(all.publish(u, "Ann"))
      after <- u.get
      v <- trace
      c <- attempt(first.use(around("A")).use(around("B")).publish(v, "Ann"))
      ordered <- v.get
    yield
      assert(
        a.isSuccess && before == Vector(
          "one start Ann",
          "one end Ann",
          "two start Ann",
          "two end Ann"
        )
      )
      assert(after == before ++ Vector("three start Ann", "three end Ann"))
      val r = report(b)
      assert(r.handlers == 3 && r.failures.map(_.position) == Vector(2))
      assert(r.failures.head.cause == Result.fail(Closed("two")))
      assert(
        c.isSuccess && ordered == Vector(
          "A in",
          "B in",
          "one start Ann",
          "one end Ann",
          "B out",
          "A out"
        )
      )
    end for
  }

  "j27.bind R501 R502 R504 R506 R525 immediate services, failure, recovery and cleanup" in {
    val hello = mediator.sender[String, Ping, String, Closed]((g, q) => g + ": " + q.text)
    val denied = Closed("closed")
    val failure = mediator.sender[Trace, Ping, String, Closed]((_, _) => Abort.fail(denied))
    val cleaned = failure
      .use(Middleware.ensuring((t, q) => log(t, "finally " + q.text)))
      .use(Middleware.after((t, _, _) => log(t, "unexpected")))
    val recovered = failure.use((_, q, next) =>
      Abort.run[Closed](next(q)).map {
        case Result.Failure(e) => "Sorry: " + e.reason
        case other => Abort.get(other)
      }
    )
    val echo = mediator.sender[Trace, Ping, String, Closed]((ctx, q) =>
      log(ctx, "echo").andThen("Echo: " + q.text)
    )
    val ping = mediator
      .sender[Trace, Ping, String, Closed]((ctx, q) =>
        log(ctx, "core handler").andThen("Pong: " + q.text)
      )
      .use(around("core log"))
    for
      t <- trace
      ann <- attempt(hello.send("Hello", Ping("Ann")))
      a <- attempt(failure.use(around("A")).send(t, Ping("Hello")))
      b <- attempt(cleaned.send(t, Ping("Bo")))
      c <- attempt(recovered.send(t, Ping("Ann")))
      d <- attempt(echo.send(t, Ping("Hello")))
      out <- attempt(mediator.wrapSender(ping).send(t, Ping("Hello")))
      seen <- t.get
    yield
      assert(ann == Result.succeed("Hello: Ann"))
      assert(a == Result.fail(denied) && b == a)
      assert(c == Result.succeed("Sorry: closed") && d == Result.succeed("Echo: Hello"))
      assert(out == Result.succeed("Pong: Hello"))
      assert(
        seen == Vector("A in", "finally Bo", "echo", "core log in", "core handler", "core log out")
      )
    end for
  }
end DispatchContract
