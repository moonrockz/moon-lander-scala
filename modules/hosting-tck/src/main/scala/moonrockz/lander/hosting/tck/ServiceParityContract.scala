package moonrockz.lander.hosting.tck

import kyo.{ExitCode as _, *}
import kyo.test.*
import moonrockz.lander.config.{ConfigError, FileProblem}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hosting.*

/** The scenarios of the pinned `host-lifecycle` specification about the order of a run, its stop
  * and its exit code, with their source names, and the rows of the pinned tests. Each public entry
  * that runs services has the same answers.
  *
  * A signal that stops a run gives no exit code here, and 130, 131 or 143 in the source.
  */
abstract class ServiceParityContract extends Test[Async]:
  import Steps.*

  def runner[S](plan: ServicePlan[S]): HostedRunner[S]

  private def ran(services: Service[Trace]*)(
      replies: Replies = PartialFunction.empty,
      timeout: TimeLimit = Shutdown.default,
      signals: Signals = Signals.none
  ) = Steps.run(runner(plan(services)), replies, timeout, signals)

  private def ranMasks(masks: Int*)(replies: Replies = PartialFunction.empty) =
    Steps.run(runner(plan(masked(masks)(replies))), replies)

  private def never: Unit < Async = Fiber.never.map(_.get)
  private def hook(id: String, phase: Phase, text: String) =
    Fault.Hook(named(id), phase, Some(PublicText(text)))
  private val whole = Vector(
    "s0.Starting",
    "s1.Starting",
    "s0.Start",
    "s1.Start",
    "s0.Started",
    "s1.Started",
    "event.Started",
    "command",
    "event.Stopping",
    "s1.Stopping",
    "s0.Stopping",
    "s1.Stop",
    "s0.Stop",
    "s1.Stopped",
    "s0.Stopped",
    "event.Stopped"
  )

  "R647 Hosted service order" - {
    import Phase.*
    "Two services start in order" in
      ran(
        service("A", List(Starting, Start, Started))(),
        service("B", List(Starting, Start, Started))()
      )()
        .map { (outcome, steps) =>
          assert(outcome.reason == StopReason.Completed)
          assert(
            steps.take(8) == Vector(
              "A.Starting",
              "B.Starting",
              "A.Start",
              "B.Start",
              "A.Started",
              "B.Started",
              "event.Started",
              "command"
            )
          )
        }

    "Two services stop in reverse order" in
      ran(service("A")(), service("B")())().map { (_, steps) =>
        assert(
          steps.drop(8) == Vector(
            "event.Stopping",
            "B.Stopping",
            "A.Stopping",
            "B.Stop",
            "A.Stop",
            "B.Stopped",
            "A.Stopped",
            "event.Stopped"
          )
        )
      }

    "Service with only a stopping hook" in
      ran(service("log", List(Stopping))())().map { (outcome, steps) =>
        assert(outcome.status == 0)
        assert(
          steps == Vector(
            "event.Started",
            "command",
            "event.Stopping",
            "log.Stopping",
            "event.Stopped"
          )
        )
      }

    "engine table: phase order and absent hooks (pinned test)" in
      Kyo.foreachDiscard(
        List[(Seq[Int], Vector[String])](
          Seq() -> Vector("event.Started", "command", "event.Stopping", "event.Stopped"),
          Seq(0) -> Vector("event.Started", "command", "event.Stopping", "event.Stopped"),
          Seq(1, 2, 4, 8, 16, 32) -> Vector(
            "s0.Starting",
            "s1.Start",
            "s2.Started",
            "event.Started",
            "command",
            "event.Stopping",
            "s3.Stopping",
            "s4.Stop",
            "s5.Stopped",
            "event.Stopped"
          ),
          Seq(63, 63) -> whole
        )
      ) { (masks, expected) =>
        ranMasks(masks*)().map { (outcome, steps) =>
          assert(steps == expected)
          assert(outcome.reason == StopReason.Completed && outcome.status == 0)
        }
      }
  }

  "R648 Services that count as started" - {
    import Phase.*
    "Failure in a starting hook" in
      ran(service("A") { case "A.Starting" => fails("starting") })().map { (outcome, steps) =>
        assert(steps == Vector("A.Starting", "event.Stopping", "event.Stopped"))
        assert(outcome.reason == StopReason.StartFailed(hook("A", Starting, "starting")))
        assert(outcome.status == 1)
      }

    "Start phase does not reach a service without a start hook" in
      ran(
        service("A") { case "A.Starting" => fails("starting") },
        service("B", List(Stopping, Stop, Stopped))()
      )().map { (_, steps) =>
        assert(steps == Vector("A.Starting", "event.Stopping", "event.Stopped"))
      }

    "Second service fails to start" in {
      def one(id: String) = service(id, List(Start, Stop)) { case "B.Start" =>
        fails("unavailable")
      }
      ran(one("A"), one("B"), one("C"))().map { (outcome, steps) =>
        assert(steps == Vector("A.Start", "B.Start", "event.Stopping", "A.Stop", "event.Stopped"))
        assert(outcome.status == 1 && outcome.faults == Vector(hook("B", Start, "unavailable")))
      }
    }

    "Failure after all services started" in {
      def one(id: String) =
        service(id, List(Start, Started, Stop)) { case "B.Started" => fails("late") }
      ran(one("A"), one("B"))().map { (outcome, steps) =>
        assert(!steps.contains("command") && !steps.contains("event.Started"))
        assert(steps.filter(_.endsWith(".Stop")) == Vector("B.Stop", "A.Stop"))
        assert(outcome.status == 1)
      }
    }

    "Stop failure with otherwise clean run" in {
      def one(id: String) = service(id, List(Start, Stop)) { case "B.Stop" => fails("stuck") }
      ran(one("A"), one("B"), one("C"))().map { (outcome, steps) =>
        assert(steps.filter(_.endsWith(".Stop")) == Vector("C.Stop", "B.Stop", "A.Stop"))
        assert(outcome.reason == StopReason.Completed && outcome.status == 1)
        assert(outcome.faults == Vector(hook("B", Stop, "stuck")))
      }
    }

    "engine table: failure in each start phase (pinned test)" in
      Kyo.foreachDiscard(
        List(
          Starting -> Vector("s0.Starting", "s1.Starting", "event.Stopping", "event.Stopped"),
          Start -> Vector(
            "s0.Starting",
            "s1.Starting",
            "s0.Start",
            "s1.Start",
            "event.Stopping",
            "s0.Stopping",
            "s0.Stop",
            "s0.Stopped",
            "event.Stopped"
          ),
          Started -> whole.filterNot(Set("event.Started", "command"))
        )
      ) { (phase, expected) =>
        val target = s"s1.$phase"
        ranMasks(63, 63) { case `target` => fails("1") }.map { (outcome, steps) =>
          assert(steps == expected)
          assert(outcome.reason == StopReason.StartFailed(hook("s1", phase, "1")))
          assert(outcome.faults.size == 1 && outcome.status == 1)
        }
      }

    "no-start services are started only when their starting phase was reached (pinned test)" in
      Kyo.foreachDiscard(
        List(
          Seq(56, 57, 56) -> Vector("s1.Starting"),
          Seq(57, 57, 56) -> Vector("s0.Starting", "s1.Starting")
        )
      ) { (masks, start) =>
        ranMasks(masks*) { case "s1.Starting" => fails("1") }.map { (_, steps) =>
          assert(
            steps == start ++
              Vector("event.Stopping", "s0.Stopping", "s0.Stop", "s0.Stopped", "event.Stopped")
          )
        }
      }

    "engine collects every stop failure and command failure in order (pinned test)" in
      ranMasks(63, 63) {
        case "command" => fails("2")
        case step @ s"$id.Stop$_" if id != "event" => fails(step)
      }.map { (outcome, steps) =>
        assert(steps == whole)
        assert(
          outcome.faults == Fault.Command(Some(PublicText("2"))) +:
            (for phase <- Vector(Stopping, Stop, Stopped); id <- Vector("s1", "s0")
            yield hook(id, phase, s"$id.$phase"))
        )
        assert(outcome.reason == StopReason.Failed(outcome.faults.head) && outcome.status == 1)
      }
  }

  "R649 Lifetime events and stop requests" - {
    "Late registration" in {
      val late: Hook[Trace] = ctx =>
        for
          _ <- ctx.on(Lifetime.Started)(
            note(ctx.state, "late").andThen(ctx.on(Lifetime.Started)(note(ctx.state, "later")))
          )
          _ <- note(ctx.state, "after")
        yield ()
      ran() { case "command" => late }.map { (_, steps) =>
        assert(steps.take(5) == Vector("event.Started", "command", "late", "later", "after"))
        assert(steps.count(_ == "late") == 1 && steps.count(_ == "event.Started") == 1)
      }
    }

    "Command asks to stop" in
      ran(service("A")()) { case "command" => _.requestStop }.map { (outcome, steps) =>
        assert(steps.count(_ == "event.Stopping") == 1 && steps.count(_ == "A.Stop") == 1)
        assert(outcome.reason == StopReason.Requested && outcome.status == 0)
      }

    "Stop request during start" in
      ran(service("A") { case "A.Start" => _.requestStop }, service("B", Seq(Phase.Start))())()
        .map { (outcome, steps) =>
          assert(
            steps == Vector(
              "A.Starting",
              "A.Start",
              "event.Stopping",
              "A.Stopping",
              "A.Stop",
              "A.Stopped",
              "event.Stopped"
            )
          )
          assert(outcome.reason == StopReason.Requested)
        }

    "Stop request after command failure" in {
      val failed = StopReason.Failed(Fault.Command(Some(PublicText("disk full"))))
      for
        seen <- AtomicRef.init(Vector.empty[Option[StopReason]])
        look = (ctx: RunContext[Trace]) => ctx.reason.map(r => seen.updateAndGet(_ :+ r)).unit
        outcome <- ran(service("A") {
          case "A.Stopping" => ctx => look(ctx).andThen(ctx.requestStop)
          case "A.Stop" | "A.Stopped" => look
        }) { case "command" => fails("disk full") }.map(_._1)
        reasons <- seen.get
      yield
        assert(reasons == Vector.fill(3)(Some(failed)) && outcome.reason == failed)
        assert(outcome.status == 1 && outcome.faults.size == 1)
    }

    "Command polls the check" in {
      val poll: Hook[Trace] = ctx =>
        for
          before <- ctx.cancelled
          _ <- note(ctx.state, s"before $before")
          _ <- ctx.check
          _ <- ctx.on(Lifetime.Started)(ctx.requestStop)
          _ <- ctx.check
          _ <- note(ctx.state, "unexpected")
        yield ()
      ran(service("A", Seq(Phase.Stop))()) { case "command" => poll }.map { (outcome, steps) =>
        assert(
          steps == Vector(
            "event.Started",
            "command",
            "before false",
            "event.Stopping",
            "A.Stop",
            "event.Stopped"
          )
        )
        assert(outcome.reason == StopReason.Requested)
        assert(outcome.status == 0 && outcome.faults.isEmpty)
      }
    }

    "Stop hook polls the check" in
      Kyo.foreachDiscard(List(Phase.Stopping, Phase.Stop, Phase.Stopped)) { phase =>
        val target = s"s1.$phase"
        ranMasks(56, 56) {
          case "command" => _.requestStop
          case `target` => _.check
        }.map { (outcome, steps) =>
          assert(steps == whole.dropWhile(_ != "event.Started"))
          assert(outcome.reason == StopReason.Requested)
          assert(outcome.status == 0 && outcome.faults.isEmpty)
        }
      }

    "Command waits on input and output" in {
      val command: Hook[Trace] = ctx =>
        for
          waiting <- Fiber.Promise.init[Unit, Any]
          _ <- ctx.fork(named("owner"))(waiting.get.andThen(ctx.requestStop))
          _ <- Scope.run(
            Scope
              .ensure(note(ctx.state, "released"))
              .andThen(waiting.completeUnitDiscard)
              .andThen(never)
          )
          _ <- note(ctx.state, "unexpected")
        yield ()
      ran() { case "command" => command }.map { (outcome, steps) =>
        assert(
          steps == Vector("event.Started", "command", "released", "event.Stopping", "event.Stopped")
        )
        assert(outcome.status == 0 && outcome.faults.isEmpty)
      }
    }

    "Stop hook reads command state" in {
      val app = Steps.app
      for
        buffer <- AtomicRef.init(Vector.empty[String])
        flushed <- AtomicRef.init((Vector.empty[String], Option.empty[StopReason]))
        flush = Service[AtomicRef[Vector[String]]](
          named("buffer"),
          Map(
            Phase.Stopping -> (ctx =>
              for
                records <- ctx.state.getAndSet(Vector.empty)
                reason <- ctx.reason
                _ <- flushed.set((records, reason))
              yield ()
            )
          )
        )
        plan = ServicePlan.empty[AtomicRef[Vector[String]]].add(flush).getOrElse(fail("plan"))
        _ <- runner(plan).run(app, buffer)(_ => ())(ctx =>
          Kyo.foreachDiscard(List("one", "two", "three"))(r => ctx.state.updateAndGet(_ :+ r).unit)
        )
        seen <- flushed.get
        rest <- buffer.get
      yield
        assert(seen == (Vector("one", "two", "three"), Some(StopReason.Completed)))
        assert(rest.isEmpty)
      end for
    }

    "StopRequested in a start hook is a stop without marking that service (pinned test)" in
      Kyo.foreachDiscard(
        List(
          // The mask of the hooks, the hook that stops the run, and if the service gets `Stop`.
          (17, "s0.Starting", false),
          (19, "s0.Starting", false),
          (18, "s0.Start", false),
          (20, "s0.Started", true),
          (22, "s0.Started", true)
        )
      ) { (mask, target, stops) =>
        ranMasks(mask) { case `target` => ctx => ctx.requestStop.andThen(ctx.check) }.map {
          (outcome, steps) =>
            assert(steps.contains("s0.Stop") == stops && !steps.contains("command"))
            assert(outcome.reason == StopReason.Requested)
            assert(outcome.status == 0 && outcome.faults.isEmpty)
        }
      }

    "request then failure counts failure and follows the failed-start marking rule (pinned test)" in
      Kyo.foreachDiscard(List(Phase.Starting, Phase.Start, Phase.Started)) { phase =>
        val target = s"s0.$phase"
        ranMasks(63, 63) { case `target` => ctx => ctx.requestStop.andThen(fails("0")(ctx)) }.map {
          (outcome, steps) =>
            assert(outcome.reason == StopReason.Requested && outcome.status == 1)
            assert(outcome.faults == Vector(hook("s0", phase, "0")))
            assert(steps.contains("s0.Stop") == (phase == Phase.Started))
            assert(!steps.contains("command"))
        }
      }

    "StopRequested raised directly establishes a requested stop (pinned test)" in
      ran() { case "command" => _ => Abort.fail(HostedCommandError.StopRequested) }.map {
        (outcome, _) =>
          assert(outcome.reason == StopReason.Requested)
          assert(outcome.status == 0 && outcome.faults.isEmpty)
      }

    "a start-phase stop request never marks a later no-start service (pinned test)" in
      Kyo.foreachDiscard(List(63, 7)) { mask =>
        ranMasks(mask, 56) { case "s0.Starting" => _.requestStop }.map { (_, steps) =>
          assert(steps == Vector("s0.Starting", "event.Stopping", "event.Stopped"))
        }
      }

    "stop during no-start starting counts the current service as started (pinned test)" in
      ranMasks(57, 56) { case "s0.Starting" => _.requestStop }.map { (_, steps) =>
        assert(
          steps == Vector(
            "s0.Starting",
            "event.Stopping",
            "s0.Stopping",
            "s0.Stop",
            "s0.Stopped",
            "event.Stopped"
          )
        )
      }

    // A signal that comes late is the first request, so the request after it gives no code.
    "signal requests record identity after a reason without replacing reason or requested code (pinned test)" in
      Kyo.foreachDiscard(
        for
          kind <- SignalKind.values.toList
          command <- List(asks(Some(code(4))), quiet, fails("0"))
        yield (kind, command)
      ) { (kind, command) =>
        for
          signals <- Raised.init
          before <- ran() { case "command" => command }.map(_._1)
          outcome <- ran(service("A") {
            case "A.Stopping" => _ => signals.raise(kind)
            case "A.Stop" => asks(Some(code(9)))
          })({ case "command" => command }, signals = signals).map(_._1)
        yield assert(outcome == before.copy(signal = Some(kind)))
      }

    "started event stop request skips command (pinned test)" in
      ranMasks(63) { case "event.Started" => _.requestStop }.map { (outcome, steps) =>
        assert(steps.contains("event.Started") && !steps.contains("command"))
        assert(steps.contains("s0.Stop") && outcome.reason == StopReason.Requested)
      }
  }

  "R651 Shutdown timeout" - {
    import Phase.*
    val limit = millis(100)
    val long = 10.seconds

    "Slow stop hook" in Clock.withTimeControl { time =>
      Scope.run {
        for
          run <- Fiber.init(
            ran(
              service("A")(),
              service("B") { case "B.Stop" =>
                ctx => Scope.ensure(note(ctx.state, "cancelled")).andThen(Async.sleep(long))
              }
            )(timeout = limit)
          )
          _ <- time.awaitPendingSleepers(2)
          _ <- time.advance(99.millis, Duration.Zero)
          early <- run.done
          _ <- time.advance(1.millis, Duration.Zero)
          result <- run.get
        yield
          val (outcome, steps) = result
          assert(!early)
          assert(steps.takeRight(3) == Vector("B.Stop", "cancelled", "event.Stopped"))
          assert(outcome.reason == StopReason.Completed && outcome.status == 1)
          assert(outcome.faults == Vector(Fault.Timeout(limit)))
      }
    }

    // The source ends this run with 143.
    "Timeout after a signal" in Clock.withTimeControl { time =>
      Scope.run {
        for
          signals <- Raised.init
          run <- Fiber.init(
            ran(service("A") { case "A.Stop" => _ => Async.sleep(long) })(
              { case "command" => _ => signals.raise(SignalKind.Terminate).andThen(never) },
              limit,
              signals
            )
          )
          _ <- time.awaitPendingSleepers(2)
          _ <- time.advance(100.millis, Duration.Zero)
          outcome <- run.get.map(_._1)
        yield
          assert(outcome.reason == StopReason.Signal(SignalKind.Terminate))
          assert(outcome.signal.contains(SignalKind.Terminate))
          assert(outcome.faults == Vector(Fault.Timeout(limit)) && outcome.status == 1)
      }
    }

    "shutdown cancels hooks in every stop phase (pinned test)" in
      Kyo.foreachDiscard(List(Stopping, Stop, Stopped)) { phase =>
        Clock.withTimeControl { time =>
          Scope.run {
            for
              run <- Fiber.init(
                ran(service("A")(), service("B")(Map(s"B.$phase" -> (_ => Async.sleep(long)))))(
                  { case "command" => asks(Some(code(4))) },
                  limit
                )
              )
              _ <- time.awaitPendingSleepers(2)
              _ <- time.advance(100.millis, Duration.Zero)
              result <- run.get
            yield
              val (outcome, steps) = result
              val order = for p <- Vector(Stopping, Stop, Stopped); id <- Vector("B", "A")
              yield s"$id.$p"
              val cut = order.take(order.indexOf(s"B.$phase") + 1)
              assert(
                steps.dropWhile(_ != "event.Stopping") ==
                  ("event.Stopping" +: cut :+ "event.Stopped")
              )
              // The request keeps the reason and its code, and the timeout decides the status.
              assert(outcome.reason == StopReason.Requested && outcome.status == 1)
              assert(outcome.application.map(_.value).contains(4))
              assert(outcome.faults == Vector(Fault.Timeout(limit)))
          }
        }
      }

    "shutdown shares one budget across individually short hooks (pinned test)" in
      Clock.withTimeControl { time =>
        Scope.run {
          for
            run <- Fiber.init(
              ran(
                service("A", Seq(Stop))(),
                service("B", Seq(Stopping, Stop)) { case _ => _ => Async.sleep(200.millis) }
              )(timeout = millis(300))
            )
            _ <- time.awaitPendingSleepers(2)
            _ <- time.advance(200.millis, Duration.Zero)
            _ <- time.awaitPendingSleepers(2)
            _ <- time.advance(100.millis, Duration.Zero)
            result <- run.get
          yield
            assert(result._2.takeRight(3) == Vector("B.Stopping", "B.Stop", "event.Stopped"))
            assert(result._1.faults == Vector(Fault.Timeout(millis(300))))
        }
      }

    "command work and cancellation defers do not spend the shutdown budget (pinned test)" in
      Clock.withTimeControl { time =>
        Scope.run {
          for
            run <- Fiber.init(
              ran(service("A", Seq(Stop)) { case _ => _ => Async.sleep(30.millis) })(
                { case "command" =>
                  ctx =>
                    Scope.run(
                      Scope
                        .ensure(Async.sleep(250.millis).andThen(note(ctx.state, "released")))
                        .andThen(Async.sleep(120.millis))
                        .andThen(ctx.requestStop)
                        .andThen(never)
                    )
                },
                limit
              )
            )
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(120.millis, Duration.Zero)
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(250.millis, Duration.Zero)
            _ <- time.awaitPendingSleepers(2)
            _ <- time.advance(30.millis, Duration.Zero)
            result <- run.get
          yield
            val (outcome, steps) = result
            assert(
              steps.drop(2) == Vector("released", "event.Stopping", "A.Stop", "event.Stopped")
            )
            assert(outcome.status == 0 && outcome.faults.isEmpty)
        }
      }

    "a signal recorded by the timed out hook changes neither reason nor status (pinned test)" in
      Clock.withTimeControl { time =>
        Scope.run {
          for
            signals <- Raised.init
            run <- Fiber.init(
              ran(service("A") { case "A.Stop" =>
                _ => signals.raise(SignalKind.Terminate).andThen(Async.sleep(long))
              })(timeout = limit, signals = signals)
            )
            _ <- time.awaitPendingSleepers(2)
            _ <- time.advance(100.millis, Duration.Zero)
            outcome <- run.get.map(_._1)
          yield
            assert(outcome.reason == StopReason.Completed && outcome.status == 1)
            assert(outcome.signal.contains(SignalKind.Terminate))
        }
      }
  }

  "R654 Each fault says what failed and why" in {
    val started = Lifetime.Started
    def text(reason: String) = Some(PublicText(reason))
    for
      early <- ran(service("A") { case "A.Start" =>
        _.on(started)(Abort.fail(failure("early")))
      })()
      late <- ran() { case "command" => _.on(started)(Abort.fail(failure("late"))) }
      worker <- ran() { case "command" =>
        _.fork(named("w"))(Abort.fail(failure("broken"))).andThen(never)
      }
    yield
      assert(early._1.faults == Vector(Fault.Observer(started, text("early"))))
      assert(late._1.faults == Vector(Fault.Observer(started, text("late"))))
      assert(worker._1.faults == Vector(Fault.Worker(named("w"), text("broken"))))
  }

  "R653 Exit codes" - {
    "Clean run" in
      ran(service("A")())().map((outcome, _) =>
        assert(outcome.status == 0 && outcome.reason == StopReason.Completed)
      )

    "Configuration error" in {
      val error = ConfigError.File("config.toml", FileProblem.Missing)
      ran(service("A")()) { case "command" =>
        _ => Abort.fail(HostedCommandError.Configuration(error))
      }.map { (outcome, steps) =>
        assert(outcome.status == 2 && outcome.faults == Vector(Fault.Configuration(error)))
        assert(steps.contains("A.Stop"))
      }
    }

    "Unhandled command failure" in
      ran(service("A")()) { case "command" => _ => Sync.defer(sys.error("disk full")) }.map {
        (outcome, steps) =>
          assert(outcome.status == 1 && outcome.faults == Vector(Fault.Command()))
          assert(steps.contains("A.Stop"))
      }

    "Application code" in
      Kyo.foreachDiscard(List(3, 0, 1, 2, 130, 143, 131, 255)) { n =>
        ran() { case "command" => _.exit(code(n)) }.map((outcome, _) =>
          assert(outcome.status == n && outcome.faults.isEmpty)
        )
      }

    // The source ends this run with 130. A signal is a reason here and no status.
    "Signal wins over application code" in {
      for
        signals <- Raised.init
        outcome <- ran()(
          { case "command" =>
            ctx =>
              ctx
                .exit(code(3))
                .andThen(signals.raise(SignalKind.Interrupt))
                .andThen(never)
          },
          signals = signals
        ).map(_._1)
      yield
        assert(outcome.reason == StopReason.Signal(SignalKind.Interrupt))
        assert(outcome.status == 3)
    }

    "Application code wins over clean stop" in
      ran(service("A")()) { case "command" => asks(Some(code(4))) }.map((outcome, _) =>
        assert(outcome.reason == StopReason.Requested && outcome.status == 4)
      )

    "configuration and usage failures in every hook and command give 2 (pinned test)" in {
      val missing = ConfigError.File("config.toml", FileProblem.Missing)
      val option = Some(PublicText("bad option"))
      val errors = List(
        HostedCommandError.Configuration(missing) -> Fault.Configuration(missing),
        HostedCommandError.Usage(option) -> Fault.Usage(option)
      )
      val targets = "command" :: Phase.values.toList.map(p => s"s0.$p")
      Kyo.foreachDiscard(for error <- errors; target <- targets yield (error, target)) {
        case ((error, fault), target) =>
          ranMasks(63) { case `target` => _ => Abort.fail(error) }.map((outcome, _) =>
            assert(outcome.status == 2 && outcome.faults == Vector(fault), target)
          )
      }
    }

    "application code is the last set or first request code (pinned test)" in
      Kyo.foreachDiscard(
        List[(Hook[Trace], Hook[Trace], Int)](
          // Set 3, ask with 4, and ask with 9 in a stop hook.
          (ctx => ctx.exit(code(3)).andThen(asks(Some(code(4)))(ctx)), asks(Some(code(9))), 4),
          // The same, and set 5 before the last request.
          (
            ctx => ctx.exit(code(3)).andThen(asks(Some(code(4)))(ctx)),
            ctx => ctx.exit(code(5)).andThen(asks(Some(code(9)))(ctx)),
            5
          ),
          // A first request with no code leaves 3, and no later request gives one.
          (ctx => ctx.exit(code(3)).andThen(ctx.requestStop), asks(Some(code(9))), 3),
          // The last code that the command sets wins.
          (ctx => ctx.exit(code(3)).andThen(ctx.exit(code(7))), quiet, 7)
        )
      ) { (command, stop, expected) =>
        ran(service("A") { case "A.Stop" => stop }) { case "command" => command }.map(
          (outcome, _) => assert(outcome.status == expected)
        )
      }

    "engine table: stop requests in every phase complete the current action (pinned test)" in {
      val after = Set("event.Stopping", "event.Stopped", "s1.Stopping", "s1.Stop", "s1.Stopped")
      val cut = Map(
        "s0.Starting" -> Vector("s0.Starting", "event.Stopping", "event.Stopped"),
        "s0.Start" -> Vector(
          "s0.Starting",
          "s1.Starting",
          "s0.Start",
          "event.Stopping",
          "s0.Stopping",
          "s0.Stop",
          "s0.Stopped",
          "event.Stopped"
        ),
        "s0.Started" -> whole.filterNot(Set("s1.Started", "event.Started", "command")),
        "event.Started" -> whole.filterNot(_ == "command")
      )
      Kyo.foreachDiscard(cut.keys.toList ++ ("command" :: after.toList)) { target =>
        ranMasks(63, 63) { case `target` => asks(Some(code(4))) }.map { (outcome, steps) =>
          assert(steps == cut.getOrElse(target, whole), target)
          assert(outcome.status == 4, target)
          assert(
            outcome.reason == (if after(target) then StopReason.Completed
                               else StopReason.Requested),
            target
          )
        }
      }
    }

    "engine table: first stop request keeps its code and any existing reason (pinned test)" in
      Kyo.foreachDiscard(
        for
          first <- List("s0.Start", "command", "event.Stopping", "s0.Stopping")
          choice <- List(None, Some(4))
        yield (first, choice)
      ) { (first, choice) =>
        ranMasks(63) {
          case `first` => asks(choice.map(code))
          case "s0.Stop" => asks(Some(code(5)))
        }.map { (outcome, _) =>
          val before = first == "s0.Start" || first == "command"
          assert(
            outcome.reason == (if before then StopReason.Requested else StopReason.Completed)
          )
          assert(outcome.application.map(_.value) == choice)
          assert(outcome.status == choice.getOrElse(0))
        }
      }

    "engine table: stop requests preserve the reason throughout stop hooks (pinned test)" in
      Kyo.foreachDiscard(
        List[(Option[String], Int)]((None, 4), (Some("s1.Start"), 1), (Some("command"), 1))
      ) { (broken, status) =>
        for
          seen <- AtomicRef.init(Vector.empty[StopReason])
          stop = (ctx: RunContext[Trace]) =>
            ctx.reason
              .map(reason => seen.updateAndGet(_ ++ reason))
              .map(all => ctx.control.requestStop(Some(code(if all.size == 1 then 4 else 5))))
          outcome <- ranMasks(63, 63) {
            case step if broken.contains(step) => fails("1")
            case s"s$_.Stop$_" => stop
          }.map(_._1)
          reasons <- seen.get
        yield
          assert(reasons == Vector.fill(if broken.contains("s1.Start") then 3
          else 6)(outcome.reason))
          assert(outcome.application.map(_.value).contains(4) && outcome.status == status)
          assert(outcome.faults.size == broken.size)
      }

    "every pair of exit causes respects precedence (pinned test)" in {
      val missing = ConfigError.File("config.toml", FileProblem.Missing)
      val causes: Vector[(Outcome => Outcome, Int)] =
        def fault(f: Fault) =
          (o: Outcome) => o.copy(faults = o.faults :+ f)
        Vector(
          fault(Fault.Configuration(missing)) -> 2,
          fault(Fault.Usage(Some(PublicText("bad option")))) -> 2,
          fault(Fault.Command()) -> 1,
          fault(Fault.Hook(named("a"), Phase.Stop)) -> 1,
          fault(Fault.Timeout(Shutdown.default)) -> 1,
          ((o: Outcome) => o.copy(application = Some(code(7)))) -> 7,
          ((o: Outcome) => o) -> 0
        )
      val clean = Outcome(StopReason.Completed, Vector.empty, None, None)
      val signals = None +: SignalKind.values.toVector.map(Some(_))
      for
        i <- causes.indices
        j <- causes.indices
        signal <- signals
      do
        val outcome = causes(j)._1(causes(i)._1(clean)).copy(signal = signal)
        assert(outcome.status == causes(i.min(j))._2, s"$i $j $signal")
      assert(SignalKind.values.map(_.haltStatus).toList == List(130, 143, 131))
    }
  }
end ServiceParityContract
