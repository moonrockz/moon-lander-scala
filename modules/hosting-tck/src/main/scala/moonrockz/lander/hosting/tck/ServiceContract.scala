package moonrockz.lander.hosting.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.config.{KeyPath, Origin}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.testkit.must

/** Supply a runner built from the public registrations. No coordinator internals are observed. */
abstract class ServiceContract extends Test[Async]:
  def runner[S](plan: ServicePlan[S]): HostedRunner[S]

  private val app = must(AppName.parse("worker"))
  private val key = must(KeyPath.parse("worker.once"))
  private def name(raw: String) = must(ServiceName.parse(raw))
  private type Trace = AtomicRef[Vector[String]]
  private def note(t: Trace, s: String) = t.updateAndGet(_ :+ s).unit
  private def events(t: Trace)(event: HostEvent) = note(t, event.productPrefix)
  private def plan(entries: Service[Trace]*) =
    runner(
      entries.foldLeft(ServicePlan.empty[Trace])((p, s) =>
        p.add(s).getOrElse(sys.error("duplicate"))
      )
    )
  private def service(id: String, hooks: (Phase, Hook[Trace])*) =
    Service[Trace](name(id), hooks.toMap)
  private def record(id: String) = Service[Trace](
    name(id),
    Phase.values.iterator.map { phase =>
      val hook: Hook[Trace] = ctx => note(ctx.state, s"$id.$phase")
      phase -> hook
    }.toMap
  )

  "R36 R40 passes, shared state, late subscriptions and reverse teardown" in {
    for
      t <- AtomicRef.init(Vector.empty[String])
      out <- plan(record("A"), record("B")).run(app, t, Map(key -> Origin.Defaults))(events(t)) {
        ctx =>
          for
            _ <- ctx.on(Lifetime.Started)(note(ctx.state, "late"))
            _ <- note(ctx.state, "command")
            _ <- ctx.on(Lifetime.Stopping)(note(ctx.state, "stopping-handler"))
            _ <- ctx.on(Lifetime.Stopped)(note(ctx.state, "stopped-handler"))
          yield ()
      }
      trace <- t.get
    yield
      assert(out.reason == StopReason.Completed && out.status == 0)
      assert(
        trace == Vector(
          "Source",
          "A.Starting",
          "B.Starting",
          "A.Start",
          "B.Start",
          "A.Started",
          "B.Started",
          "Started",
          "late",
          "command",
          "Stopping",
          "stopping-handler",
          "B.Stopping",
          "A.Stopping",
          "B.Stop",
          "A.Stop",
          "B.Stopped",
          "A.Stopped",
          "Stopped",
          "stopped-handler"
        )
      )
  }
  "R36 R37 pending signals precede eligibility, readiness requests precede command admission" in {
    val pending: Signals = receive => receive(SignalKind.Terminate).map(_ => true)
    val p = plan(
      service("A", Phase.Stop -> (ctx => note(ctx.state, "close"))),
      service("B", Phase.Start -> (ctx => ctx.on(Lifetime.Started)(ctx.requestStop)))
    )
    for
      t <- AtomicRef.init(Vector.empty[String])
      first <- p.run(app, t, signals = pending)(events(t))(_ => note(t, "command"))
      second <- p.run(app, t)(events(t))(_ => note(t, "command"))
      trace <- t.get
    yield
      assert(first.reason == StopReason.Signal(SignalKind.Terminate) && first.status == 0)
      assert(first.signal.contains(SignalKind.Terminate))
      assert(second.reason == StopReason.Requested && second.status == 0)
      assert(trace == Vector("Stopping", "Stopped", "Started", "Stopping", "close", "Stopped"))
  }
  "R37 sparse eligibility and retry after a failed start" in {
    val p = plan(
      service(
        "A",
        Phase.Start -> (ctx =>
          ctx.state.get.map { trace =>
            if trace.isEmpty then Abort.fail(HostedCommandError.Failed()) else ()
          }
        ),
        Phase.Stop -> (ctx => note(ctx.state, "A"))
      ),
      service("B", Phase.Stop -> (ctx => note(ctx.state, "B"))),
      service("C", Phase.Start -> (_ => ()), Phase.Stop -> (ctx => note(ctx.state, "C")))
    )
    for
      t <- AtomicRef.init(Vector.empty[String])
      failed <- p.run(app, t)(events(t))(_ => note(t, "command"))
      retry <- p.run(app, t)(events(t))(_ => note(t, "command"))
      trace <- t.get
    yield
      assert(
        failed.reason == StopReason.StartFailed(
          Fault.Hook(name("A"), Phase.Start)
        ) && failed.status == 1
      )
      assert(
        retry.status == 0 && trace == Vector(
          "Stopping",
          "B",
          "Stopped",
          "Started",
          "command",
          "Stopping",
          "C",
          "B",
          "A",
          "Stopped"
        )
      )
    end for
  }
  "R38 successful workers leave the command running and failure awaits all gated releases" in Scope
    .run {
      for
        t <- AtomicRef.init(Vector.empty[String])
        success <- Fiber.Promise.init[Unit, Any]
        active <- Fiber.Promise.init[Unit, Any]
        entered <- Fiber.Promise.init[Unit, Any]
        release <- Fiber.Promise.init[Unit, Any]
        run <- Fiber.init(plan(record("A")).run(app, t)(events(t)) { ctx =>
          for
            _ <- Scope.ensure(
              entered.completeUnitDiscard
                .map(_ => release.get)
                .map(_ => note(t, "command released"))
            )
            _ <- ctx.fork(name("short"))(success.completeUnitDiscard)
            _ <- success.get
            _ <- ctx.check
            _ <- ctx.fork(name("sibling")) {
              Scope
                .ensure(note(t, "sibling released"))
                .map(_ => active.completeUnitDiscard)
                .map(_ => Fiber.never.map(_.get))
            }
            _ <- active.get
            _ <- ctx.fork(name("bad"))(Abort.fail(HostedCommandError.Failed()))
            _ <- Fiber.never.map(_.get)
          yield ()
        })
        _ <- entered.get
        pending <- run.poll
        before <- t.get
        _ <- release.completeUnitDiscard
        out <- run.get
        after <- t.get
      yield
        assert(pending.isEmpty && !before.contains("Stopping"))
        assert(out.reason == StopReason.Failed(Fault.Worker(name("bad"))) && out.status == 1)
        assert(after.take(4) == Vector("A.Starting", "A.Start", "A.Started", "Started"))
        assert(after.slice(4, 6).sorted == Vector("command released", "sibling released"))
        assert(after.drop(6) == Vector("Stopping", "A.Stopping", "A.Stop", "A.Stopped", "Stopped"))
    }
  "R38 R39 registration competing with a stop cannot escape the run" in Scope.run {
    for
      t <- AtomicRef.init(Vector.empty[String])
      active <- Fiber.Promise.init[Unit, Any]
      out <- plan().run(app, t)(events(t)) { ctx =>
        for
          _ <- ctx.fork(name("parent")) {
            Scope.ensure(note(t, "parent released")).map(_ => active.completeUnitDiscard).map { _ =>
              ctx.fork(name("child"))(
                Scope
                  .ensure(note(t, "child released"))
                  .map(_ => note(t, "child"))
                  .map(_ => Fiber.never.map(_.get))
              )
            }
          }
          _ <- active.get
          _ <- ctx.requestStop
          _ <- ctx.fork(name("late"))(note(t, "late"))
        yield ()
      }
      trace <- t.get
    yield
      assert(out.reason == StopReason.Requested && out.faults.isEmpty)
      assert(trace.count(_ == "parent released") == 1 && !trace.contains("late"))
      assert(!trace.contains("child") || trace.count(_ == "child released") == 1)
      assert(trace.takeRight(2) == Vector("Stopping", "Stopped"))
  }
  "R39 R42 first cause survives requests, stop checks and a late signal" in {
    var send: SignalKind => Unit < Sync = _ => ()
    val signals: Signals = f => Sync.defer { send = f; true }
    val p = plan(
      service(
        "A",
        Phase.Stopping -> (ctx => ctx.requestStop.map(_ => ctx.requestStop).map(_ => ctx.check)),
        Phase.Stop -> (ctx =>
          ctx.reason.map(r => note(ctx.state, r.toString)).map(_ => send(SignalKind.Terminate))
        ),
        Phase.Stopped -> (ctx => note(ctx.state, "finished"))
      )
    )
    for
      t <- AtomicRef.init(Vector.empty[String])
      out <- p.run(app, t, signals = signals)(events(t))(_ =>
        Abort.fail(HostedCommandError.Failed())
      )
      trace <- t.get
    yield
      assert(
        out.reason == StopReason.Failed(Fault.Command()) && out.faults == Vector(Fault.Command())
      )
      assert(out.signal.contains(SignalKind.Terminate))
      assert(
        out.status == 1 && trace == Vector(
          "Started",
          "Stopping",
          Some(out.reason).toString,
          "finished",
          "Stopped"
        )
      )
    end for
  }
  "R39 a request followed by a hook failure preserves both facts" in {
    val p = plan(
      service(
        "A",
        Phase.Start -> (ctx => ctx.requestStop.map(_ => Abort.fail(HostedCommandError.Failed()))),
        Phase.Stop -> (ctx => note(ctx.state, "wrong"))
      )
    )
    for
      t <- AtomicRef.init(Vector.empty[String])
      out <- p.run(app, t)(events(t))(_ => note(t, "wrong"))
      trace <- t.get
    yield
      assert(out.reason == StopReason.Requested && out.status == 1)
      assert(
        out.faults == Vector(Fault.Hook(name("A"), Phase.Start)) && trace == Vector(
          "Stopping",
          "Stopped"
        )
      )
  }
  "R40 one deadline covers failing and suspended hooks" in Clock.withTimeControl { time =>
    Scope.run {
      for
        t <- AtomicRef.init(Vector.empty[String])
        entered <- Fiber.Promise.init[Unit, Any]
        limit = must(TimeLimit.ofMillis(100))
        p = plan(
          service(
            "A",
            Phase.Stopping -> (_ => Async.sleep(60.millis)),
            Phase.Stop -> (_ => note(t, "wrong"))
          ),
          service(
            "B",
            Phase.Stopping -> (_ => Sync.defer(sys.error("hidden"))),
            Phase.Stop -> (_ => entered.completeUnitDiscard.map(_ => Fiber.never.map(_.get)))
          )
        )
        run <- Fiber.init(p.run(app, t, timeout = limit)(events(t))(_ => ()))
        _ <- time.awaitPendingSleepers(2)
        _ <- time.advance(60.millis, Duration.Zero)
        _ <- entered.get
        _ <- time.advance(39.millis, Duration.Zero)
        before <- run.poll
        _ <- time.advance(1.millis, Duration.Zero)
        out <- run.get
        trace <- t.get
      yield
        assert(before.isEmpty && out.status == 1 && out.reason == StopReason.Completed)
        assert(out.faults == Vector(Fault.Hook(name("B"), Phase.Stopping), Fault.Timeout(limit)))
        assert(trace == Vector("Started", "Stopping", "Stopped"))
    }
  }

  "R36 R37 a failing readiness handler prevents dispatch and still cleans up" in {
    val p = plan(
      service(
        "A",
        Phase.Started -> (ctx => ctx.on(Lifetime.Started)(Abort.fail(HostedCommandError.Failed()))),
        Phase.Stop -> (ctx => note(ctx.state, "close"))
      )
    )
    for
      t <- AtomicRef.init(Vector.empty[String])
      out <- p.run(app, t)(events(t))(_ => note(t, "command"))
      trace <- t.get
    yield
      assert(out.status == 1 && out.faults == Vector(Fault.Observer(Lifetime.Started)))
      assert(trace == Vector("Started", "Stopping", "close", "Stopped"))
  }

  "R38 cancellation waits for an asynchronous worker release before Stopping" in Scope.run {
    for
      t <- AtomicRef.init(Vector.empty[String])
      active <- Fiber.Promise.init[Unit, Any]
      entered <- Fiber.Promise.init[Unit, Any]
      release <- Fiber.Promise.init[Unit, Any]
      run <- Fiber.init(plan().run(app, t)(events(t)) { ctx =>
        for
          _ <- ctx.fork(name("worker")) {
            Scope
              .ensure(
                entered.completeUnitDiscard.map(_ => release.get).map(_ => note(t, "released"))
              )
              .map(_ => active.completeUnitDiscard)
              .map(_ => Fiber.never.map(_.get))
          }
          _ <- active.get
          _ <- ctx.requestStop
          _ <- Fiber.never.map(_.get)
        yield ()
      })
      _ <- entered.get
      pending <- run.poll
      before <- t.get
      _ <- release.completeUnitDiscard
      out <- run.get
      after <- t.get
    yield
      assert(pending.isEmpty && before == Vector("Started"))
      assert(out.reason == StopReason.Requested && out.status == 0)
      assert(after == Vector("Started", "released", "Stopping", "Stopped"))
  }
end ServiceContract
