package moonrockz.lander.mediator.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.logging.{LogEvent, Logger}
import moonrockz.lander.mediator.*
import moonrockz.lander.testkit.must

/** Extend with a factory to exercise a mediator through its public operations. */
abstract class MediatorContract extends Test[Async]:
  /** Factory for the implementation under test. */
  def mediator: Mediator

  private type Trace = AtomicRef[Vector[String]]
  private def trace = AtomicRef.init(Vector.empty[String])
  private def note(t: Trace, s: String) = t.updateAndGet(_ :+ s).unit
  private val limit = must(TimeLimit.ofMillis(50))
  final private case class Closed(detail: String)
  private def report[E](result: Result[E, Unit])(using AssertScope): PublishReport = result match
    case Result.Failure(MediatorError.PublishFailed(value)) => value
    case _ => fail("expected one publish failure")

  "R69 R70 R73 context and middleware span a real suspension" in Scope.run {
    for
      t <- trace
      started <- Fiber.Promise.init[Unit, Any]
      release <- Fiber.Promise.init[Unit, Any]
      base = mediator.sender[Trace, String, String, Nothing] { (ctx, name) =>
        for
          _ <- note(ctx, name)
          _ <- started.completeUnitDiscard
          _ <- release.get
          _ <- note(ctx, "end")
        yield "Hello " + name
      }
      sender = base
        .use(Middleware.ensuring((ctx, _) => note(ctx, "finally")))
        .use((ctx, input, next) =>
          note(ctx, "A").andThen(next(input.trim)).map { reply =>
            note(ctx, "A:" + reply).andThen(reply)
          }
        )
        .use((ctx, input, next) =>
          note(ctx, "B").andThen(next(input)).map { reply =>
            note(ctx, "B:" + reply).andThen(reply + "!")
          }
        )
        .use(Middleware.after((ctx, _, reply) => note(ctx, reply)))
      call <- Fiber.init(sender.send(t, " Ada "))
      _ <- started.get
      before <- t.get
      _ <- release.completeUnitDiscard
      out <- call.getResult
      after <- t.get
    yield
      assert(before == Vector("A", "B", "Ada"))
      assert(out == Result.succeed("Hello Ada!"))
      assert(
        after == before ++ Vector("end", "Hello Ada", "B:Hello Ada", "A:Hello Ada!", "finally")
      )
  }

  "R69 R70 short circuit leaves the original sender and other handlers alone" in {
    val base =
      mediator.sender[Trace, Int, Int, Nothing]((ctx, i) => note(ctx, "handler").andThen(i))
    val cached = base.use((_, _, _) => 42).use(Middleware.before((t, _) => note(t, "unexpected")))
    for
      t <- trace
      first <- Abort.run[MediatorError](cached.send(t, 1))
      before <- t.get
      second <- Abort.run[MediatorError](base.send(t, 2))
      after <- t.get
    yield
      assert(first == Result.succeed(42) && before.isEmpty)
      assert(second == Result.succeed(2) && after == Vector("handler"))
  }

  "R69 R70 R74 R75 failure identity survives logging, deadline and defective cleanup" in Clock
    .withTimeControl { _ =>
      val closed = Closed("private detail")
      for
        log <- Logger.memory
        t <- trace
        sender = mediator
          .sender[Trace, String, String, Closed]((_, _) => Abort.fail(closed))
          .use(Middleware.logging(log))
          .use(Middleware.timeout(limit))
          .use(
            Middleware.ensuring((ctx, _) =>
              note(ctx, "closed").andThen(Sync.defer(throw new RuntimeException("cleanup")))
            )
          )
          .use(Middleware.after((ctx, _, _) => note(ctx, "unexpected")))
        result <- Abort.run[Closed | MediatorError](sender.send(t, "private name"))
        events <- log.events
        observed <- t.get
      yield
        assert(result.failure.exists {
          case e: Closed => e eq closed
          case _ => false
        })
        assert(events.map(_.message) == Vector("Dispatch started", "Dispatch failed"))
        assert(events.forall(e => e.error.isEmpty && e.allProperties.isEmpty))
        assert(observed == Vector("closed"))
      end for
    }

  "R71 R72 R75 sequential publish runs past aborts, local expiry and defects" in {
    val closed = Closed("private")
    val defect = new RuntimeException("sensitive")
    val timeout = MediatorError.TimedOut(limit)
    val first = mediator.topic[Trace, String, Closed]((ctx, event) =>
      note(ctx, event).andThen(Abort.fail(closed))
    )
    val topic = first
      .add((ctx, _) => note(ctx, "second").andThen(Abort.fail(timeout)))
      .add((ctx, _) => note(ctx, "third").andThen(Sync.defer(throw defect)))
      .add((ctx, _) => note(ctx, "last"))
    for
      t <- trace
      result <- Abort.run[Closed | MediatorError](topic.publish(t, "secret"))
      seen <- t.get
      original <- Abort.run[Closed | MediatorError](first.publish(t, "again"))
    yield
      val r = report(result)
      assert(seen == Vector("secret", "second", "third", "last"))
      assert(r.handlers == 4 && r.failures.map(_.position) == Vector(1, 2, 3))
      assert(
        r.failures.map(_.cause) == Vector(
          Result.Failure(closed),
          Result.Failure(timeout),
          Result.Panic(defect)
        )
      )
      assert(r.toString == "Publish failed: 3 of 4 handlers raised an error (positions 1, 2, 3)")
      assert(report(original).handlers == 1)
    end for
  }

  "R70 R71 topic middleware handles the combined failure once" in {
    val topic = mediator
      .topic[Trace, String, Nothing]((t, s) => note(t, s))
      .use((t, event, next) =>
        Abort.run[MediatorError](next(event + "!")).map { result =>
          val r = report(result)
          note(t, r.failures.map(_.position).mkString(","))
        }
      )
      .add((t, _) => note(t, "failed").andThen(Abort.fail(MediatorError.Rejected("public"))))
      .add((t, _) => note(t, "last"))
    for
      t <- trace
      out <- Abort.run[MediatorError](topic.publish(t, "first"))
      seen <- t.get
    yield
      assert(out.isSuccess)
      assert(seen == Vector("first!", "failed", "last", "2"))
  }

  "R70 R71 R73 success hooks enclose all subscribers once in both modes" in {
    val topic = mediator
      .topic[Trace, String, Nothing]((ctx, event) => note(ctx, "one " + event))
      .add((ctx, event) => note(ctx, "two " + event))
      .use(Middleware.before((ctx, _) => note(ctx, "before")))
      .use(Middleware.ensuring((ctx, _) => note(ctx, "finally")))
      .use(Middleware.after((ctx, _, _) => note(ctx, "after")))
    for
      sequential <- trace
      concurrent <- trace
      a <- Abort.run[MediatorError](topic.publish(sequential, "A"))
      b <- Abort.run[MediatorError](topic.publishConcurrent(concurrent, "B"))
      ordered <- sequential.get
      parallel <- concurrent.get
    yield
      assert(a.isSuccess && b.isSuccess)
      assert(ordered == Vector("before", "one A", "two A", "after", "finally"))
      assert(parallel.head == "before" && parallel.takeRight(2) == Vector("after", "finally"))
      assert(parallel.slice(1, parallel.size - 2).sorted == Vector("one B", "two B"))
  }

  "R73 concurrent failures retain slot order and wait for the last success" in Scope.run {
    for
      entered <- Fiber.Promise.init[Unit, Any]
      later <- Fiber.Promise.init[Unit, Any]
      failed <- Fiber.Promise.init[Unit, Any]
      release <- Fiber.Promise.init[Unit, Any]
      t <- trace
      topic = mediator
        .topic[Trace, String, Closed] { (ctx, event) =>
          entered.completeUnitDiscard
            .andThen(later.get)
            .andThen(note(ctx, "one" + event))
            .andThen(failed.completeUnitDiscard)
            .andThen(Abort.fail(Closed("one")))
        }
        .add((ctx, event) => release.get.andThen(note(ctx, "two" + event)))
        .add((ctx, event) =>
          Sync.ensure(later.completeUnitDiscard) {
            entered.get.andThen(note(ctx, "three" + event)).andThen(Abort.fail(Closed("three")))
          }
        )
      call <- Fiber.init(topic.publishConcurrent(t, "!"))
      _ <- failed.get
      pending <- call.poll
      _ <- release.completeUnitDiscard
      out <- call.getResult
      seen <- t.get
    yield
      assert(pending.isEmpty)
      assert(seen == Vector("three!", "one!", "two!"))
      val r = report(out)
      assert(r.handlers == 3 && r.failures.map(_.position) == Vector(1, 3))
      assert(r.failures.map(_.cause.failureOrPanic) == Vector(Closed("one"), Closed("three")))
  }

  private def blocked(t: Trace, entered: Fiber.Promise[Unit, Any], id: String) =
    Sync.ensure(note(t, id))(entered.completeUnitDiscard.andThen(Async.never[Unit]))

  "R74 interrupted send skips after and releases inside out" in Scope.run {
    for
      t <- trace
      log <- Logger.memory
      started <- Fiber.Promise.init[Unit, Any]
      sender = mediator
        .sender[Trace, String, Unit, Nothing]((ctx, id) => blocked(ctx, started, id))
        .use(Middleware.logging(log))
        .use(Middleware.ensuring((ctx, _) => note(ctx, "finally")))
        .use(Middleware.after((ctx, _, _) => note(ctx, "after")))
      call <- Fiber.init(sender.send(t, "handler"))
      _ <- started.get
      _ <- call.interruptAwait
      result <- call.getResult
      events <- t.get
      messages <- log.events
    yield
      assert(result.panic.exists(_.isInstanceOf[Interrupted]))
      assert(events == Vector("handler", "finally"))
      assert(messages.map(_.message) == Vector("Dispatch started", "Dispatch cancelled"))
  }

  "R74 cancellation takes precedence over earlier failures and stops sequential admission" in Scope
    .run {
      for
        t <- trace
        started <- Fiber.Promise.init[Unit, Any]
        topic = mediator
          .topic[Trace, String, Closed]((ctx, _) =>
            note(ctx, "first").andThen(Abort.fail(Closed("first")))
          )
          .add((ctx, _) => blocked(ctx, started, "second"))
          .add((ctx, _) => note(ctx, "third"))
          .use(Middleware.ensuring((ctx, _) => note(ctx, "finally")))
        call <- Fiber.init(topic.publish(t, "event"))
        _ <- started.get
        _ <- call.interruptAwait
        result <- call.getResult
        events <- t.get
      yield
        assert(result.panic.exists(_.isInstanceOf[Interrupted]))
        assert(events == Vector("first", "second", "finally"))
    }

  "R74 cancellation stops both concurrent subscribers" in Scope.run {
    for
      t <- trace
      first <- Fiber.Promise.init[Unit, Any]
      second <- Fiber.Promise.init[Unit, Any]
      left <- Fiber.Promise.init[Unit, Any]
      right <- Fiber.Promise.init[Unit, Any]
      topic = mediator
        .topic[Trace, String, Nothing]((ctx, _) =>
          Sync.ensure(left.completeUnitDiscard)(blocked(ctx, first, "one"))
        )
        .add((ctx, _) => Sync.ensure(right.completeUnitDiscard)(blocked(ctx, second, "two")))
        .use(Middleware.ensuring((ctx, _) => note(ctx, "finally")))
      call <- Fiber.init(topic.publishConcurrent(t, "event"))
      _ <- first.get
      _ <- second.get
      _ <- call.interruptAwait
      result <- call.getResult
      _ <- left.get
      _ <- right.get
      events <- t.get
    yield
      assert(result.panic.exists(_.isInstanceOf[Interrupted]))
      assert(events.sorted == Vector("finally", "one", "two"))
  }

  "R74 R75 whole-call timeout at 50 ms releases pending work" in Clock.withTimeControl { time =>
    Scope.run {
      for
        t <- trace
        started <- Fiber.Promise.init[Unit, Any]
        sender = mediator
          .sender[Trace, String, Unit, Nothing]((ctx, _) => blocked(ctx, started, "handler"))
          .use(Middleware.ensuring((ctx, _) => note(ctx, "outer")))
          .use(Middleware.timeout(limit))
          .use(Middleware.ensuring((ctx, _) => note(ctx, "inner")))
        call <- Fiber.init(sender.send(t, "secret"))
        _ <- started.get
        _ <- time.advance(49.millis, Duration.Zero)
        pending <- call.poll
        before <- t.get
        _ <- time.advance(1.millis, Duration.Zero)
        out <- call.getResult
        seen <- t.get
      yield
        assert(pending.isEmpty && before.isEmpty)
        assert(out == Result.fail(MediatorError.TimedOut(limit)))
        assert(seen == Vector("handler", "inner", "outer"))
    }
  }

  /** Fail a call whose pipeline runs a check at its end. Return whether the call failed, and for
    * each check whether the caller already had that failure.
    *
    * The handler waits until the test holds the call, so the check can ask the call itself. That
    * shows the order on every run, and not only when the caller wins a race.
    */
  private def answeredBefore(
      start: (Unit < Async, Unit < Sync) => Dispatch[Closed, Unit],
      expire: Unit < Async = ()
  ): (Boolean, Vector[Boolean]) < Async =
    for
      entered <- Fiber.Promise.init[Unit, Any]
      go <- Fiber.Promise.init[Unit, Any]
      held <- AtomicRef.init(Maybe.empty[Fiber[Unit, Abort[Closed | MediatorError]]])
      seen <- AtomicRef.init(Vector.empty[Boolean])
      check = held.get.map {
        case Present(call) => call.done.map(done => seen.updateAndGet(_ :+ done).unit)
        case Absent => ()
      }
      call <- Fiber.initUnscoped(start(entered.completeUnitDiscard.andThen(go.get), check))
      _ <- entered.get
      _ <- held.set(Present(call))
      _ <- go.completeUnitDiscard
      _ <- expire
      out <- call.getResult
      // A late check can also come after the result. Wait for it, so it counts as late.
      _ <- untilNonEmpty(seen)
      answered <- seen.get
    yield (out.isFailure, answered)

  private def untilNonEmpty(seen: AtomicRef[Vector[Boolean]]): Unit < Async =
    seen.get.map { now =>
      if now.nonEmpty then ()
      else Fiber.initUnscoped(()).map(_.get).andThen(untilNonEmpty(seen))
    }

  "R74 R523 a finally hook runs before the caller has the failure of a send" in
    answeredBefore((ready, check) =>
      mediator
        .sender[Unit, Unit, Unit, Closed]((_, _) => ready.andThen(Abort.fail(Closed("send"))))
        .use(Middleware.ensuring((_, _) => check))
        .send((), ())
    ).map(result => assert(result == (true, Vector(false))))

  "R74 R523 a finally hook runs before the caller has the failure of a publish" in
    Kyo.foreachDiscard(Vector(false, true)) { concurrent =>
      answeredBefore { (ready, check) =>
        val topic = mediator
          .topic[Unit, Unit, Closed]((_, _) => ready.andThen(Abort.fail(Closed("publish"))))
          .add((_, _) => ())
          .use(Middleware.ensuring((_, _) => check))
        if concurrent then topic.publishConcurrent((), ()) else topic.publish((), ())
      }.map(result => assert(result == (true, Vector(false))))
    }

  "R74 R75 R523 a finally hook around a deadline runs before the caller has the timeout" in Clock
    .withTimeControl { time =>
      answeredBefore(
        (ready, check) =>
          mediator
            .sender[Unit, Unit, Unit, Closed]((_, _) => ready.andThen(Async.never[Unit]))
            .use(Middleware.ensuring((_, _) => check))
            .use(Middleware.timeout(limit))
            .send((), ()),
        expire = time.advance(50.millis, Duration.Zero)
      ).map(result => assert(result == (true, Vector(false))))
    }

  "R70 logging writes the outcome before the caller has the failure" in
    answeredBefore { (ready, check) =>
      val log = new Logger:
        def receive(event: LogEvent) = check
      mediator
        .sender[Unit, Unit, Unit, Closed]((_, _) => ready.andThen(Abort.fail(Closed("send"))))
        .use(Middleware.logging(log))
        .send((), ())
    }.map(result => assert(result == (true, Vector(false))))

  "R75 fast reply and an immediate topic complete under the limit" in Clock.withTimeControl { _ =>
    val sender =
      mediator.sender[Unit, Int, Int, Nothing]((_, i) => i + 1).use(Middleware.timeout(limit))
    val topic = mediator
      .topic[Trace, String, Nothing]((ctx, event) => note(ctx, event))
      .use(Middleware.timeout(limit))
    for
      t <- trace
      reply <- Abort.run[MediatorError](sender.send((), 41))
      done <- Abort.run[MediatorError](topic.publish(t, "ok"))
      events <- t.get
    yield
      assert(reply == Result.succeed(42))
      assert(done.isSuccess && events == Vector("ok"))
  }

  "R71 R73 sequential delivery waits for a suspended subscriber before the next" in Scope.run {
    for
      t <- trace
      started <- Fiber.Promise.init[Unit, Any]
      release <- Fiber.Promise.init[Unit, Any]
      topic = mediator
        .topic[Trace, String, Closed]((ctx, event) =>
          note(ctx, event)
            .andThen(started.completeUnitDiscard)
            .andThen(release.get)
            .andThen(note(ctx, "end"))
            .andThen(Abort.fail(Closed("one")))
        )
        .add((ctx, _) => note(ctx, "second").andThen(Abort.fail(Closed("two"))))
      call <- Fiber.init(topic.publish(t, "start"))
      _ <- started.get
      before <- t.get
      _ <- release.completeUnitDiscard
      result <- call.getResult
      after <- t.get
    yield
      assert(before == Vector("start"))
      assert(after == Vector("start", "end", "second"))
      assert(report(result).failures.map(_.position) == Vector(1, 2))
  }

  "R71 R73 registering an existing publish groups its failures in one slot" in {
    val original = mediator
      .topic[Unit, String, Nothing]((_, _) => ())
      .add((_, _) => Abort.fail(MediatorError.Rejected("two")))
    val group = mediator
      .topic[Unit, String, Nothing](original.publish)
      .add((_, _) => Abort.fail(MediatorError.Rejected("late")))
    for
      sequential <- Abort.run[MediatorError](group.publish((), "event"))
      concurrent <- Abort.run[MediatorError](group.publishConcurrent((), "event"))
    yield Vector(sequential, concurrent).foreach { result =>
      val outer = report(result)
      assert(outer.handlers == 2 && outer.failures.map(_.position) == Vector(1, 2))
      outer.failures.head.cause.failureOrPanic match
        case MediatorError.PublishFailed(inner) =>
          assert(inner.handlers == 2 && inner.failures.map(_.position) == Vector(2))
        case _ => fail("missing nested failure")
    }
  }

  "R75 topic deadline stops the whole pipeline without a partial report" in Clock.withTimeControl {
    time =>
      Scope.run {
        for
          t <- trace
          started <- Fiber.Promise.init[Unit, Any]
          topic = mediator
            .topic[Trace, String, Nothing]((ctx, _) => blocked(ctx, started, "released"))
            .add((ctx, _) => note(ctx, "unexpected"))
            .use(Middleware.timeout(limit))
          call <- Fiber.init(topic.publish(t, "secret"))
          _ <- started.get
          _ <- time.advance(49.millis, Duration.Zero)
          pending <- call.poll
          _ <- time.advance(1.millis, Duration.Zero)
          out <- call.getResult
          seen <- t.get
        yield
          assert(pending.isEmpty)
          assert(out == Result.fail(MediatorError.TimedOut(limit)))
          assert(seen == Vector("released"))
      }
  }

  "j26.exit R256 a real subscriber deadline stays local to its slot" in Clock.withTimeControl {
    time =>
      Scope.run {
        for
          t <- trace
          started <- Fiber.Promise.init[Unit, Any]
          slow = mediator
            .sender[Trace, String, Unit, Nothing]((ctx, name) => blocked(ctx, started, name))
            .use(Middleware.timeout(limit))
          topic = mediator
            .topic[Trace, String, Nothing](slow.send)
            .add((ctx, _) => note(ctx, "next"))
          call <- Fiber.init(topic.publish(t, "first"))
          _ <- started.get
          _ <- time.advance(49.millis, Duration.Zero)
          before <- t.get
          pending <- call.poll
          _ <- time.advance(1.millis, Duration.Zero)
          result <- call.getResult
          seen <- t.get
        yield
          assert(before.isEmpty && pending.isEmpty)
          assert(seen == Vector("first", "next"))
          val r = report(result)
          assert(r.handlers == 2 && r.failures.map(_.position) == Vector(1))
          assert(r.failures.head.cause == Result.fail(MediatorError.TimedOut(limit)))
      }
  }
end MediatorContract
