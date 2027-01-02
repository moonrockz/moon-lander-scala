package moonrockz.lander.hosting.tck

import kyo.{ExitCode as _, *}
import kyo.test.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.{Delivery, Destination, Session, SinkName, SinkTarget}
import moonrockz.lander.testkit.must

/** The completion scenarios of the pinned `enclosing-host-controls` specification, with a real log
  * session. The program is `completion_hosted` of the pinned `logging-sinks-scenarios`: a telemetry
  * service, and a diagnostic service that closes the session in its stop hook.
  */
class CompletionTest extends Test[Async]:
  private val app = must(AppName.parse("completion"))
  private val sink = SinkTarget.Custom(must(SinkName.parse("completion")))
  private def name(raw: String) = must(ServiceName.parse(raw))
  private def exit(n: Int): ExitCode = must(ExitCode.from(n))
  private def never: Unit < Async = Fiber.never.map(_.get)

  /** The pinned `CompletionCase`, with the process code and the callback values of each row. */
  private enum Row(
      val process: Int,
      val reason: String,
      val hooks: Int,
      val commands: Int,
      val selected: Int
  ):
    // A signal is the reason of a stop and never its code: a stop with no fault selects 0.
    case Pending(kind: SignalKind) extends Row(0, "Signal", 0, 0, 0)
    case Startup extends Row(0, "Signal", 1, 0, 0)
    case Running extends Row(0, "Signal", 2, 1, 0)
    case Clean extends Row(0, "Completed", 2, 1, 0)
    case CommandFailure extends Row(1, "Failed", 2, 1, 1)
    case BindingFailure extends Row(2, "Failed", 2, 1, 2)
    case ShutdownTimeout extends Row(1, "Completed", 2, 1, 1)
    case AlreadyClosed extends Row(0, "Completed", 2, 1, 0)
    case Throws extends Row(1, "Completed", 2, 1, 0)
    case ThrowsPending(kind: SignalKind) extends Row(1, "Signal", 0, 0, 0)
  end Row

  /** What the callback of a run saw at its entry. */
  private case class Entry(
      outcome: Outcome,
      selected: Int,
      hooks: Int,
      commands: Int,
      closed: Int,
      /** How many closes the session had at the telemetry stop hook, if that hook ran. */
      telemetryStop: Option[Int],
      delivery: Delivery
  )

  private case class Ran(result: RunResult, entries: Vector[Entry], lines: Vector[String])

  /** A session whose destination keeps its lines and counts its closes. */
  private def session(lines: AtomicRef[Vector[String]], closes: AtomicInt) =
    Session.open(
      Vector(
        Destination(
          sink,
          _.event.message,
          (_, line) => lines.updateAndGet(_ :+ line).unit,
          () => closes.incrementAndGet.unit
        )
      )
    )

  /** The finalizer of a host with a log session. */
  private def drain(open: Session): Finalize = code =>
    open.close.map(d => if d.successful || code.value != 0 then code else exit(1))

  private def run(row: Row): Ran < Async =
    Scope.run {
      for
        lines <- AtomicRef.init(Vector.empty[String])
        closes <- AtomicInt.init
        hooks <- AtomicInt.init
        commands <- AtomicInt.init
        stopped <- AtomicRef.init(Option.empty[Int])
        entries <- AtomicRef.init(Vector.empty[Entry])
        flag <- AtomicRef.init(row match
          case Row.Pending(kind) => Option(kind)
          case Row.ThrowsPending(kind) => Option(kind)
          case _ => None)
        // One read consumes the signal, so the run has to retain it.
        probe = new SignalProbe:
          def read = flag.getAndSet(None)
        open <- session(lines, closes)
        log = open.logger
        _ <- log.info("factory.accepted")
        telemetry = Service[Unit](
          name("telemetry"),
          Map(
            Phase.Start -> (_ =>
              hooks.incrementAndGet
                .andThen(log.info("telemetry.start"))
                .andThen(
                  if row == Row.Startup then
                    flag.set(Some(SignalKind.Terminate)).andThen(Async.sleep(100.millis))
                  else ()
                )
            ),
            Phase.Stop -> (_ => closes.get.map(n => stopped.set(Some(n))))
          )
        )
        diagnostic = Service[Unit](
          name("diagnostic"),
          Map(
            Phase.Start -> (_ => hooks.incrementAndGet.andThen(log.info("diagnostic.start"))),
            Phase.Stop -> (_ =>
              for
                _ <- if row == Row.ShutdownTimeout then never else Kyo.unit
                _ <- log.info("diagnostic.last")
                first <- open.close
                again <- open.close
                _ <- if first == again then Kyo.unit else Abort.fail(HostedCommandError.Failed())
              yield ()
            )
          )
        )
        plan = must(ServicePlan.empty[Unit].add(telemetry).flatMap(_.add(diagnostic)))
        limit =
          if row == Row.ShutdownTimeout then must(TimeLimit.ofMillis(20)) else Shutdown.default
        complete = (
            (outcome, selected) =>
              for
                h <- hooks.get
                c <- commands.get
                closed <- closes.get
                t <- stopped.get
                delivery <- open.status
                _ <- entries.updateAndGet(
                  _ :+ Entry(outcome, selected.value, h, c, closed, t, delivery)
                )
                _ <- row match
                  case Row.Throws | Row.ThrowsPending(_) => Abort.fail(ReportingError.Failed)
                  case _ => Kyo.unit
              yield ()
        ): Complete
        result <- plan
          .enclosing(timeout = limit)
          .run(
            app,
            (),
            SignalSource.External(probe),
            Reporting(finalizeRun = drain(open), complete = complete)
          )(_ => ()) { _ =>
            commands.incrementAndGet.andThen(log.info("command")).andThen {
              row match
                case Row.Running =>
                  Scope
                    .ensure(log.info("command.cleanup"))
                    .andThen(flag.set(Some(SignalKind.Interrupt)))
                    .andThen(never)
                case Row.CommandFailure => Abort.fail(HostedCommandError.Failed())
                case Row.BindingFailure => Abort.fail(HostedCommandError.Usage())
                case Row.AlreadyClosed => open.close.unit
                case _ => Kyo.unit
            }
          }
        seen <- entries.get
        written <- lines.get
      yield Ran(result, seen, written)
    }

  private def check(row: Row)(using AssertScope): Ran < Async =
    run(row).map { ran =>
      assert(ran.entries.size == 1, s"$row: ${ran.entries}")
      val entry = ran.entries.head
      assert(ran.result.selected.value == row.process, s"$row: $ran")
      assert(entry.outcome == ran.result.outcome, s"$row: $ran")
      assert(entry.outcome.reason.productPrefix == row.reason, s"$row: $ran")
      assert(
        (entry.hooks, entry.commands, entry.selected) == (row.hooks, row.commands, row.selected),
        s"$row: $ran"
      )
      // The session was closed one time, with each accepted record written.
      assert(entry.closed == 1 && entry.delivery.successful, s"$row: $ran")
      assert(entry.delivery.written == entry.delivery.accepted, s"$row: $ran")
      assert(ran.lines.size == entry.delivery.accepted.toInt, s"$row: $ran")
      assert(ran.lines.head == "factory.accepted", s"$row: $ran")
      if row.hooks == 2 && row != Row.ShutdownTimeout then
        assert(entry.telemetryStop.contains(1), s"$row: $ran")
      ran
    }

  private val kinds = List(SignalKind.Interrupt, SignalKind.Terminate)

  "R369 Optional application completion reporting" - {
    "Pending enclosing signal" in
      Kyo.foreachDiscard(kinds) { kind =>
        check(Row.Pending(kind)).map { ran =>
          assert(ran.lines == Vector("factory.accepted"))
          assert(ran.result.outcome.reason == StopReason.Signal(kind))
        }
      }

    "Completed or failed run" in {
      for
        _ <- Kyo.foreachDiscard(
          List(Row.Startup, Row.Clean, Row.CommandFailure, Row.BindingFailure)
        )(check(_).unit)
        running <- check(Row.Running)
      yield assert(running.lines.contains("command.cleanup"))
    }

    "Shutdown deadline" in
      check(Row.ShutdownTimeout).map { ran =>
        assert(ran.result.outcome.faults == Vector(Fault.Timeout(must(TimeLimit.ofMillis(20)))))
        assert(!ran.lines.contains("diagnostic.last"))
      }
  }

  "R370 Completion preserves finalization and exit precedence" - {
    "Reporter raises" in
      Kyo.foreachDiscard(Row.Throws :: kinds.map(Row.ThrowsPending(_)))(check(_).unit)

    "A callback that fails keeps each nonzero code (pinned test)" in
      Kyo.foreachDiscard(List(0, 2, 130, 143)) { status =>
        for
          calls <- AtomicInt.init
          result <- ServicePlan
            .empty[Unit]
            .enclosing()
            .run(
              app,
              (),
              reporting = Reporting(
                finalizeRun = _ => exit(status),
                complete = (_, _) => calls.incrementAndGet.map(_ => sys.error("report failed"))
              )
            )(_ => ())(_ => ())
          count <- calls.get
        yield assert(count == 1 && result.selected.value == (if status == 0 then 1 else status))
      }

    "Already closed diagnostics" in
      check(Row.AlreadyClosed).map { ran =>
        // The command closed the session, so no stop hook could write.
        assert(
          ran.lines == Vector("factory.accepted", "telemetry.start", "diagnostic.start", "command")
        )
      }

    "Late signal and cancellation" in Scope.run {
      for
        flag <- AtomicRef.init(Option.empty[SignalKind])
        probe = new SignalProbe:
          def read = flag.get
        started <- Fiber.Promise.init[Unit, Any]
        release <- Fiber.Promise.init[Unit, Any]
        done <- AtomicRef.init(Vector.empty[(StopReason, Int)])
        complete = (
            (outcome, selected) =>
              started.completeUnitDiscard
                .andThen(release.get)
                .andThen(done.updateAndGet(_ :+ (outcome.reason, selected.value)))
                .unit
        ): Complete
        child <- ServicePlan
          .empty[Unit]
          .enclosing()
          .start(app, (), SignalSource.External(probe), Reporting(complete = complete))(_ => ())(
            _ => ()
          )
        waiting <- Fiber.init(child.await)
        _ <- started.get
        _ <- waiting.interruptAwait
        _ <- flag.set(Some(SignalKind.Terminate))
        _ <- release.completeUnitDiscard
        result <- child.await
        seen <- done.get
      yield
        assert(seen == Vector((StopReason.Completed, 0)))
        assert(result.selected.value == 0 && result.outcome.reason == StopReason.Completed)
        assert(result.outcome.signal.isEmpty)
    }

    "Default and embedded consumers" in
      Kyo.foreachDiscard(None :: kinds.map(Option(_))) { signal =>
        Scope.run {
          for
            lines <- AtomicRef.init(Vector.empty[String])
            closes <- AtomicInt.init
            open <- session(lines, closes)
            _ <- open.logger.info("factory.accepted")
            hook = Service[Unit](
              name("telemetry"),
              Map(Phase.Start -> (_ => open.logger.info("telemetry.start")))
            )
            probe = new SignalProbe:
              def read = signal
            result <- must(ServicePlan.empty[Unit].add(hook))
              .enclosing()
              .run(
                app,
                (),
                SignalSource.External(probe),
                Reporting(finalizeRun = drain(open))
              )(_ => ())(_ => open.logger.info("command"))
            written <- lines.get
            closed <- closes.get
            // A run that never suspends, with none of the new controls.
            plain <- ServicePlan.empty[Unit].run(app, ())(_ => ())(_ => ())
          yield
            assert(result.selected.value == 0 && closed == 1)
            assert(result.outcome.signal == signal)
            assert(
              written == (if signal.isEmpty then
                            Vector("factory.accepted", "telemetry.start", "command")
                          else Vector("factory.accepted"))
            )
            assert(plain == Outcome(StopReason.Completed, Vector.empty, None, None))
        }
      }
  }

  "R371 Completion preserves pre-run and embedded contracts" - {
    "No outcome exists" in
      Kyo.foreachDiscard(List("construction", "installation")) { step =>
        val error = new IllegalStateException(step)
        for
          lines <- AtomicRef.init(Vector.empty[String])
          closes <- AtomicInt.init
          calls <- AtomicInt.init
          ended <- Abort.run[Throwable](Scope.run {
            for
              open <- session(lines, closes)
              _ <- open.logger.info("factory.accepted")
              plan <-
                if step == "construction" then Abort.panic(error)
                else Sync.defer(ServicePlan.empty[Unit])
              result <- plan
                .enclosing()
                .run(
                  app,
                  (),
                  SignalSource.Installed(_ => throw error),
                  Reporting(complete = (_, _) => calls.incrementAndGet.unit)
                )(_ => ())(_ => ())
            yield result
          })
          written <- lines.get
          closed <- closes.get
          count <- calls.get
        yield
          val raised = ended match
            case Result.Panic(e) => e eq error
            case Result.Failure(e) => e eq error
            case Result.Success(_) => false
          assert(raised && count == 0, s"$step: $ended")
          assert(closed == 1 && written == Vector("factory.accepted"), step)
        end for
      }
  }
end CompletionTest
