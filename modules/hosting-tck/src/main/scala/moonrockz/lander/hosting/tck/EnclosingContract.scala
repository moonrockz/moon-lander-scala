package moonrockz.lander.hosting.tck

import kyo.{ExitCode as _, *}
import kyo.test.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.testkit.must

abstract class EnclosingContract extends Test[Async]:
  def runner(plan: ServicePlan[Unit], timeout: TimeLimit): Enclosing[Unit]
  private val app = must(AppName.parse("child"))
  private def code(n: Int) = must(ExitCode.from(n))
  private def service(id: String, hooks: (Phase, Hook[Unit])*) =
    Service(must(ServiceName.parse(id)), hooks.toMap)

  /** The time that a stop has. Most cases run on the real clock and have to end long before it, so
    * a slow machine cannot turn a good stop into `Fault.Timeout`. The case that reaches it moves a
    * virtual clock.
    */
  private val stopLimit = 30.seconds
  private def plan(entries: Service[Unit]*) =
    runner(
      entries.foldLeft(ServicePlan.empty[Unit])((p, s) =>
        p.add(s).getOrElse(sys.error("duplicate"))
      ),
      must(TimeLimit.ofMillis(stopLimit.toMillis))
    )
  private def never: Unit < Async = Fiber.never.map(_.get)
  private type Trace = AtomicRef[Vector[String]]
  private def note(t: Trace, s: String) = t.updateAndGet(_ :+ s).unit
  private def events(t: Trace)(event: HostEvent) = note(t, event.productPrefix)

  "R43 first requests consume the slot even without a code" in
    Kyo
      .foreach(List(None, Some(0), Some(255))) { choice =>
        plan(service("one", Phase.Stop -> (ctx => ctx.control.requestStop(Some(code(9))))))
          .run(app, ())(_ => ())(ctx => ctx.control.stopFromEmbedder(choice.map(code)))
          .map { r =>
            assert(r.outcome.reason == StopReason.Embedder)
            assert(
              r.outcome.application.map(_.value) == choice && r.selected.value == choice
                .getOrElse(0)
            )
          }
      }
      .map(results => assert(results.size == 3))

  "R43 application writes follow chronology while older causes survive cleanup" in
    Kyo
      .foreachDiscard(List(true, false)) { owner =>
        Kyo.foreachDiscard(List(true, false)) { cleanup =>
          val stop: Hook[Unit] = ctx =>
            val write: Unit < Sync = if cleanup then ctx.exit(code(5)) else ()
            write.andThen(ctx.control.stopFromEmbedder(Some(code(9))))
          plan(service("one", Phase.Stop -> stop))
            .run(app, ())(_ => ()) { ctx =>
              ctx
                .exit(code(3))
                .andThen(if owner then ctx.control.stopFromEmbedder(Some(code(4)))
                else ctx.control.requestStop(Some(code(4))))
            }
            .map { r =>
              assert(r.selected.value == (if cleanup then 5 else 4))
              assert(r.outcome.reason == (if owner then StopReason.Embedder
                                          else StopReason.Requested))
            }
        }
      }
      .andThen {
        plan(service("one", Phase.Stop -> (_.control.stopFromEmbedder(Some(code(9))))))
          .run(app, ())(_ => ())(_ => Abort.fail(HostedCommandError.Failed()))
          .map { r =>
            assert(
              r.outcome.reason == StopReason
                .Failed(Fault.Command()) && r.selected.value == 1 && r.outcome.application
                .map(_.value)
                .contains(9)
            )
          }
      }

  "R44 admission gates, stale controls and cancellation of a subordinate task" in Scope.run {
    for
      t <- AtomicRef.init(Vector.empty[String])
      captured <- Fiber.Promise.init[RunControl, Any]
      first <- plan(
        service(
          "one",
          Phase.Start -> (ctx =>
            captured
              .completeDiscard(Result.succeed(ctx.control))
              .andThen(ctx.control.stopFromEmbedder())
          )
        )
      ).run(app, ())(events(t))(_ => note(t, "unexpected"))
      stale <- captured.get
      second <- plan().run(app, ())(events(t)) { ctx =>
        for
          task <- Fiber.init(never)
          _ <- task.interrupt
          _ <- task.getResult
          _ <- stale.requestStop(Some(code(9)))
          stopping <- ctx.control.token.stopRequested
          _ <- if stopping then note(t, "unexpected") else Kyo.unit
        yield ()
      }
      old <- stale.reason
      trace <- t.get
    yield
      assert(old.contains(StopReason.Embedder) && first.selected.value == 0)
      assert(second.outcome.reason == StopReason.Completed && second.selected.value == 0)
      assert(trace == Vector("Stopping", "Stopped", "Started", "Stopping", "Stopped"))
  }

  "R46 a consuming reader prevents startup exactly once and is never inherited" in {
    for
      reads <- AtomicInt.init
      probe = new SignalProbe:
        def read = reads.incrementAndGet.map(n => Option.when(n == 1)(SignalKind.Terminate))
      t <- AtomicRef.init(Vector.empty[String])
      p = plan(service("one", Phase.Start -> (_ => note(t, "start"))))
      first <- p.run(app, (), SignalSource.External(probe))(events(t))(_ => note(t, "wrong"))
      n <- reads.get
      second <- p.run(app, (), SignalSource.External(probe))(events(t))(_ => note(t, "command"))
      trace <- t.get
    yield
      assert(
        first.outcome.reason == StopReason.Signal(
          SignalKind.Terminate
        ) && first.selected.value == 0 && n == 1
      )
      assert(
        second.selected.value == 0 && trace == Vector(
          "Stopping",
          "Stopped",
          "start",
          "Started",
          "command",
          "Stopping",
          "Stopped"
        )
      )
  }

  "R46 suspended work wakes at 50 ms, retains the first signal and stops polling" in Clock
    .withTimeControl { time =>
      Scope.run {
        for
          flag <- AtomicRef.init(Option.empty[SignalKind])
          calls <- AtomicInt.init
          ready <- Fiber.Promise.init[Unit, Any]
          probe = new SignalProbe:
            def read = calls.incrementAndGet.andThen(flag.get)
          p = plan(
            service(
              "one",
              Phase.Stop -> (ctx => flag.set(Some(SignalKind.Terminate)).andThen(ctx.check).unit)
            )
          )
          child <- p.start(app, (), SignalSource.External(probe))(_ => ())(_ =>
            ready.completeUnitDiscard.andThen(never)
          )
          _ <- ready.get
          _ <- time.awaitPendingSleepers(1)
          _ <- flag.set(Some(SignalKind.Interrupt))
          wait <- Fiber.init(child.await)
          _ <- time.advance(49.millis, Duration.Zero)
          before <- wait.poll
          _ <- time.advance(1.millis, Duration.Zero)
          result <- wait.get
          _ <- flag.set(None)
          second <- plan().run(app, (), SignalSource.External(probe))(_ => ())(_ => ())
          count <- calls.get
          _ <- time.advance(500.millis, Duration.Zero)
          after <- calls.get
        yield
          assert(
            before.isEmpty && result.selected.value == 0 && result.outcome.reason == StopReason
              .Signal(SignalKind.Interrupt)
          )
          assert(second.selected.value == 0 && after == count)
      }
    }

  "R44 R46 concurrent controls and changed probes keep separate decisions" in Scope.run {
    for
      first <- Fiber.Promise.init[RunControl, Any]
      second <- Fiber.Promise.init[RunControl, Any]
      level <- AtomicRef.init(Option.empty[SignalKind])
      probe = new SignalProbe:
        def read = level.get
      p = plan(service("one", Phase.Stop -> (_ => level.set(Some(SignalKind.Terminate)))))
      a <- p.start(app, (), SignalSource.External(probe))(_ => ())(ctx =>
        first.completeDiscard(Result.succeed(ctx.control)).andThen(never)
      )
      b <- p.start(app, ())(_ => ())(ctx =>
        second.completeDiscard(Result.succeed(ctx.control)).andThen(never)
      )
      ac <- first.get
      bc <- second.get
      _ <- ac.stopFromEmbedder()
      result <- a.await
      idle <- bc.stopRequested
      _ <- bc.requestStop()
      other <- b.await
    yield
      assert(result.outcome.reason == StopReason.Embedder && result.selected.value == 0)
      assert(result.outcome.signal == Some(SignalKind.Terminate))
      assert(!idle && other.outcome.reason == StopReason.Requested && other.selected.value == 0)
      assert(other.outcome.signal.isEmpty)
  }

  "R47 R48 report, finalize, complete and return keep immutable snapshots" in
    Kyo
      .foreachDiscard(List(0, 1, 2, 3)) { stage =>
        for
          t <- AtomicRef.init(Vector.empty[String])
          signal <- AtomicRef.init(Option.empty[SignalKind])
          // A consuming reader: a read after the outcome would take the signal from its owner.
          probe = new SignalProbe:
            def read = signal.getAndSet(None)
          held <- AtomicRef.init(Option.empty[RunControl])
          // The parent publishes the signal, and then asks the control that it kept. The control
          // answers from its decision: a read of the reader would take the signal away.
          send = (i: Int) =>
            if i != stage then Kyo.unit
            else
              signal.set(Some(SignalKind.Terminate)).andThen(held.get).map {
                case Some(control) => control.stopRequested.map(asked => require(asked))
                case None => sys.error("The command did not run.")
              }
          reporting = Reporting(
            report = _ => note(t, "report").andThen(send(1)),
            finalizeRun = c => note(t, s"finalize ${c.value}").andThen(send(2)).map(_ => code(7)),
            complete = (o, c) => note(t, s"complete ${o.status} ${c.value}").andThen(send(3))
          )
          r <- plan().run(app, (), SignalSource.External(probe), reporting)(events(t))(ctx =>
            held.set(Some(ctx.control))
          )
          trace <- t.get
          owner <- signal.get
        yield
          assert(
            trace == Vector(
              "Started",
              "Stopping",
              "Stopped",
              "report",
              "finalize 0",
              "complete 0 7"
            )
          )
          assert(r.selected.value == 7 && r.outcome.status == 0)
          assert(r.outcome.reason == StopReason.Completed && r.outcome.signal.isEmpty)
          assert(owner == Option.when(stage != 0)(SignalKind.Terminate))
      }
      .andThen {
        val refused: Signals = _ => false
        plan()
          .run(
            app,
            (),
            SignalSource.Installed(refused),
            Reporting(complete = (_, _) => Abort.fail(ReportingError.Failed))
          )(_ => ())(_ => ())
          .map { r =>
            assert(
              r.outcome.reason == StopReason
                .StartFailed(Fault.SignalOwnership) && r.selected.value == 1
            )
          }
      }

  "R48 reporting errors change only zero and never re-enter completion" in
    Kyo
      .foreach(List(0 -> false, 2 -> false, 7 -> false, 130 -> false, 0 -> true)) {
        (status, signalled) =>
          Kyo.foreach(List(true, false)) { finalizeFails =>
            for
              entries <- AtomicRef.init(Vector.empty[Int])
              // A signal stops the run before its command and selects 0, as a stop with no fault.
              source =
                if signalled then
                  SignalSource.External(new SignalProbe:
                    def read = Some(SignalKind.Interrupt))
                else SignalSource.Quiet
              reporting = Reporting(
                finalizeRun = c => if finalizeFails then sys.error("finalize") else c,
                complete = (_, c) =>
                  entries
                    .updateAndGet(_ :+ c.value)
                    .andThen(if finalizeFails then Kyo.unit else Abort.fail(ReportingError.Failed))
              )
              result <- plan().run(app, (), source, reporting)(_ => ())(ctx =>
                if status == 2 then Abort.fail(HostedCommandError.Usage())
                else ctx.exit(code(status))
              )
              seen <- entries.get
            yield seen == Vector(
              if status == 0 && finalizeFails then 1 else status
            ) && result.selected.value == (if status == 0 then 1 else status)
          }
      }
      .map(rows => assert(rows.forall(_.forall(identity))))

  private enum Gate:
    case Release, Stop, Timeout, Drain, Complete

  Gate.values.foreach { stage =>
    s"R44 R48 cancelling the wait at $stage preserves the scope barrier" in Clock.withTimeControl {
      time =>
        Scope.run {
          for
            t <- AtomicRef.init(Vector.empty[String])
            entered <- Fiber.Promise.init[Unit, Any]
            resume <- Fiber.Promise.init[Unit, Any]
            released <- Fiber.Promise.init[Unit, Any]
            ready <- Fiber.Promise.init[RunControl, Any]
            sibling <- Fiber.Promise.init[Unit, Any]
            receive <- Fiber.Promise.init[SignalKind => Unit < Sync, Any]
            execution <- Fiber.Promise.init[Execution, Any]
            cancelled <- Fiber.Promise.init[Unit, Any]
            gate = (at: Gate) =>
              if stage == at then entered.completeUnitDiscard.andThen(resume.get) else Kyo.unit
            signals = new Signals:
              def install(send: SignalKind => Unit < Sync) =
                Scope
                  .ensure(note(t, "lease").andThen(released.completeUnitDiscard))
                  .andThen(receive.completeDiscard(Result.succeed(send)))
                  .map(_ => true)
            reporting = Reporting(
              report = _ => note(t, "report"),
              finalizeRun = c => gate(Gate.Drain).andThen(note(t, "finalize")).map(_ => c),
              complete = (_, c) => gate(Gate.Complete).andThen(note(t, s"complete ${c.value}"))
            )
            p = plan(
              service(
                "A",
                Phase.Stopping -> (_ => note(t, "A.stopping")),
                Phase.Stop -> (_ => note(t, "A.stop")),
                Phase.Stopped -> (_ => note(t, "A.stopped"))
              ),
              service(
                "B",
                Phase.Stopping -> (_ => note(t, "B.stopping")),
                Phase.Stop -> (_ =>
                  note(t, "B.stop").andThen(gate(Gate.Stop)).andThen(gate(Gate.Timeout))
                ),
                Phase.Stopped -> (_ => note(t, "B.stopped"))
              )
            )
            owner <- Fiber.init(Scope.run {
              for
                child <- p.start(app, (), SignalSource.Installed(signals), reporting)(events(t)) {
                  ctx =>
                    for
                      _ <- Scope.ensure(gate(Gate.Release).andThen(note(t, "command")))
                      _ <- ctx.fork(must(ServiceName.parse("side"))) {
                        Scope
                          .ensure(note(t, "sibling"))
                          .andThen(sibling.completeUnitDiscard)
                          .andThen(never)
                      }
                      _ <- sibling.get
                      _ <- ready.completeDiscard(Result.succeed(ctx.control))
                      _ <- if stage == Gate.Drain || stage == Gate.Complete then Kyo.unit else never
                    yield ()
                }
                _ <- execution.completeDiscard(Result.succeed(child))
                wait <- Fiber.init(child.await)
                _ <- entered.get
                _ <- wait.interruptAwait
                _ <- cancelled.completeUnitDiscard
              yield ()
            })
            control <- ready.get
            late = stage == Gate.Drain || stage == Gate.Complete
            _ <-
              if late then Kyo.unit
              else control.stopFromEmbedder().andThen(control.stopFromEmbedder(Some(code(9))))
            _ <- cancelled.get
            before <- owner.poll
            send <- receive.get
            _ <- if late then send(SignalKind.Terminate) else Kyo.unit
            _ <-
              if stage == Gate.Timeout then
                time.awaitPendingSleepers(1).andThen(time.advance(stopLimit, Duration.Zero))
              else resume.completeUnitDiscard
            _ <- owner.get
            lease <- released.poll
            result <- execution.get.map(_.await)
            trace <- t.get
          yield
            val rest = if stage == Gate.Timeout then Vector.empty
            else Vector("A.stop", "B.stopped", "A.stopped")
            val observed = if stage == Gate.Timeout then 1 else 0
            assert(before.isEmpty && lease.isDefined)
            assert(
              trace.head == "Started" && trace.slice(1, 3).sorted == Vector("command", "sibling")
            )
            assert(
              trace.drop(3) == Vector(
                "Stopping",
                "B.stopping",
                "A.stopping",
                "B.stop"
              ) ++ rest ++ Vector("Stopped", "report", "finalize", s"complete $observed", "lease")
            )
            assert(result.outcome.reason == (if late then StopReason.Completed
                                             else StopReason.Embedder))
            val limit = must(TimeLimit.ofMillis(stopLimit.toMillis))
            assert(
              result.outcome.faults ==
                Option.when(stage == Gate.Timeout)(Fault.Timeout(limit)).toVector
            )
            assert(result.selected.value == observed && result.outcome.signal.isEmpty)
        }
    }
  }

  "R44 a request while readiness is being published prevents command admission" in Scope.run {
    for
      captured <- Fiber.Promise.init[RunControl, Any]
      ready <- Fiber.Promise.init[Unit, Any]
      resume <- Fiber.Promise.init[Unit, Any]
      calls <- AtomicInt.init
      p = plan(
        service(
          "one",
          Phase.Start -> (ctx => captured.completeDiscard(Result.succeed(ctx.control)))
        )
      )
      execution <- p.start(app, ()) {
        case HostEvent.Started(_) => ready.completeUnitDiscard.andThen(resume.get)
        case _ => ()
      }(_ => calls.incrementAndGet.unit)
      control <- captured.get
      _ <- ready.get
      _ <- control.stopFromEmbedder()
      _ <- resume.completeUnitDiscard
      result <- execution.await
      n <- calls.get
    yield assert(n == 0 && result.outcome.reason == StopReason.Embedder)
  }

  "R44 leaving an active execution's scope requests shutdown and joins completion" in {
    for
      ready <- Fiber.Promise.init[Unit, Any]
      trace <- AtomicRef.init(Vector.empty[String])
      _ <- Scope.run {
        plan()
          .start(
            app,
            (),
            reporting = Reporting(complete = (o, _) => note(trace, o.reason.toString))
          )(events(trace))(_ => ready.completeUnitDiscard.andThen(never))
          .andThen(ready.get)
      }
      seen <- trace.get
    yield assert(seen == Vector("Started", "Stopping", "Stopped", "Requested"))
  }

  "R48 a retained signal replaces neither the code of the finalizer nor the stop reason" in {
    for
      seen <- AtomicRef.init(Vector.empty[Int])
      source = SignalSource.External(new SignalProbe:
        def read = Some(SignalKind.Interrupt))
      reporting = Reporting(
        finalizeRun = _ => code(7),
        complete = (_, c) => seen.updateAndGet(_ :+ c.value).map(_ => sys.error("complete"))
      )
      result <- plan().run(app, (), source, reporting)(_ => ())(_ => ())
      codes <- seen.get
    yield
      assert(codes == Vector(7) && result.selected.value == 7)
      assert(result.outcome.reason == StopReason.Signal(SignalKind.Interrupt))
  }
end EnclosingContract
