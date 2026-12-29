package moonrockz.lander.mediator.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.mediator.*

/** Exercise composition through a supplied implementation without inspecting its pipeline. */
abstract class CompositionContract extends Test[Async]:
  /** Factory for the implementation under test. */
  def mediator: Mediator

  final private case class Order(id: String)
  final private case class Refused(id: String)
  private type Trace = AtomicRef[Vector[String]]
  private def trace = AtomicRef.init(Vector.empty[String])
  private def note(t: Trace, s: String) = t.updateAndGet(_ :+ s).unit

  "j27.wrap R525 R532 outer middleware encloses an already decorated order sender" in {
    given Handler[Trace, Order, String, Refused] =
      (t, order) => note(t, "core handler").andThen("placed " + order.id)
    val core = mediator
      .bind[Trace, Order, String, Refused]
      .use((t, q, next) =>
        note(t, "core log in").andThen(next(q)).map(reply => note(t, "core log out").andThen(reply))
      )
    val wrapped =
      mediator.wrapSender(core).use(Middleware.before((t, _) => note(t, "async before")))
    val denied = Refused("a")
    val failed = mediator.sender[Unit, Order, String, Refused]((_, _) => Abort.fail(denied))
    for
      t <- trace
      out <- Abort.run[Refused | MediatorError](wrapped.send(t, Order("a")))
      events <- t.get
      error <- Abort.run[Refused | MediatorError](mediator.wrapSender(failed).send((), Order("a")))
    yield
      assert(out == Result.succeed("placed a"))
      assert(events == Vector("async before", "core log in", "core handler", "core log out"))
      assert(error.failure.exists { case e: Refused => e eq denied; case _ => false })
  }

  private def report(error: Any)(using AssertScope): PublishReport = error match
    case MediatorError.PublishFailed(r) => r
    case _ => fail("expected a publish failure")

  private def original(r: PublishReport)(using AssertScope): Unit =
    assert(r.handlers == 3 && r.failures.map(_.position) == Vector(2))
    assert(r.failures.head.cause == Result.fail(Refused("a")))

  private val coreTrace = Vector("core one", "core two", "core three")
  private def orders = mediator
    .topic[Trace, Order, Refused]((t, _) => note(t, "core one"))
    .add((t, o) => note(t, "core two").andThen(Abort.fail(Refused(o.id))))
    .add((t, _) => note(t, "core three"))

  "j27.wrap R527 a wrapped topic is transparent and add retains the surrounding pipeline" in {
    val wrapped = mediator
      .wrapTopic(orders)
      .use(Middleware.before((t, _) => note(t, "A")))
      .use(Middleware.ensuring((t, _) => note(t, "Z")))
    val extended = wrapped.add((t, _) => note(t, "async two").andThen(Abort.fail(Refused("late"))))
    for
      a <- trace
      b <- trace
      c <- trace
      d <- trace
      seq <- Abort.run[Refused | MediatorError](extended.publish(a, Order("a")))
      par <- Abort.run[Refused | MediatorError](extended.publishConcurrent(b, Order("a")))
      base <- Abort.run[Refused | MediatorError](wrapped.publish(c, Order("a")))
      again <- Abort.run[Refused | MediatorError](wrapped.publishConcurrent(d, Order("a")))
      se <- a.get
      pe <- b.get
      ce <- c.get
      de <- d.get
    yield
      assert(ce == Vector("A") ++ coreTrace ++ Vector("Z") && de == ce)
      assert(se == Vector("A") ++ coreTrace ++ Vector("async two", "Z"))
      assert(pe.filterNot(_ == "async two") == ce && pe.count(_ == "async two") == 1)
      assert(pe.head == "A" && pe.last == "Z")
      original(report(base.failure.get))
      original(report(again.failure.get))
      Vector(seq, par).foreach { result =>
        val r = report(result.failure.get)
        assert(r.handlers == 2 && r.failures.map(_.position) == Vector(1, 2))
        original(report(r.failures.head.cause.failureOrPanic))
        assert(r.failures.last.cause == Result.fail(Refused("late")))
      }
    end for
  }

  "j27.wrap R517 R527 audit overlaps the sequential group and both must finish" in Clock
    .withTimeControl { time =>
      Scope.run {
        for
          t <- trace
          started <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          audited <- Fiber.Promise.init[Unit, Any]
          core = mediator
            .topic[Trace, Order, Refused]((ctx, _) =>
              note(ctx, "one")
                .andThen(started.completeUnitDiscard)
                .andThen(release.get)
                .andThen(note(ctx, "one done"))
            )
            .add((ctx, _) => note(ctx, "two"))
          group = mediator
            .wrapTopic(core)
            .add((ctx, _) =>
              started.get
                .andThen(Async.sleep(1.millis))
                .andThen(note(ctx, "audit"))
                .andThen(audited.completeUnitDiscard)
            )
          call <- Fiber.init(group.publishConcurrent(t, Order("a")))
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(1.millis, Duration.Zero)
          _ <- audited.get
          pending <- call.poll
          early <- t.get
          _ <- release.completeUnitDiscard
          outcome <- call.getResult
          seen <- t.get
        yield
          assert(pending.isEmpty && early == Vector("one", "audit"))
          assert(outcome.isSuccess && seen == Vector("one", "audit", "one done", "two"))
      }
    }

  "j27.wrap R525 R527 unextended success and short circuit preserve the inner pipeline" in {
    val core = mediator
      .topic[Trace, String, Nothing]((t, s) => note(t, s))
      .use(Middleware.before((t, _) => note(t, "core")))
    val wrapped = mediator.wrapTopic(core)
    val cached = wrapped.use((_, _, _) => ())
    for
      t <- trace
      a <- Abort.run[MediatorError](wrapped.publish(t, "one"))
      b <- Abort.run[MediatorError](wrapped.publishConcurrent(t, "two"))
      c <- Abort.run[MediatorError](cached.publish(t, "skip"))
      d <- Abort.run[MediatorError](cached.publishConcurrent(t, "skip"))
      events <- t.get
    yield
      assert(Vector(a, b, c, d).forall(_.isSuccess))
      assert(events == Vector("core", "one", "core", "two"))
  }

  "j27.wrap R527 an inner error passes unchanged and further adds keep one group" in {
    val error = Refused("inner")
    val core = orders.use((_, _, _) => Abort.fail(error))
    val wrapped = mediator.wrapTopic(core)
    val group = wrapped.add((t, _) => note(t, "second")).add((t, _) => note(t, "third"))
    for
      t <- trace
      a <- Abort.run[Refused | MediatorError](wrapped.publish(t, Order("a")))
      b <- Abort.run[Refused | MediatorError](wrapped.publishConcurrent(t, Order("a")))
      out <- Abort.run[Refused | MediatorError](group.publish(t, Order("a")))
      seen <- t.get
    yield
      Vector(a, b).foreach(result =>
        assert(result.failure.exists {
          case e: Refused => e eq error
          case _ => false
        })
      )
      val r = report(out.failure.get)
      assert(r.handlers == 3 && r.failures.map(_.position) == Vector(1))
      assert(r.failures.head.cause == Result.fail(error))
      assert(seen == Vector("second", "third"))
    end for
  }
end CompositionContract
