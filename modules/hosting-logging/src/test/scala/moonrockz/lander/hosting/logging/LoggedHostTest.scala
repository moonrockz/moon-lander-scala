package moonrockz.lander.hosting.logging

import kyo.{ExitCode as _, Stream as _, *}
import kyo.test.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must

class LoggedHostTest extends Test[Async]:
  import LoggedHostTest.*

  private def usage: Child[Unit] = child(_ => Abort.fail(HostedCommandError.Usage()))
  private def console(io: ConsoleIo, filter: Option[FilterRules] = None) =
    ConsoleOutput.destination(ConsoleSettings(Stream.Stderr, Color.Never, filter = filter), io)

  "R620 a healthy console on standard error shows a fault one time" in {
    for
      io <- Screen.init()
      result <- LoggedHost.run(app, HostLog(Vector(console(io)), io))(_ => usage)
      lines <- io.lines
    yield
      assert(result.selected.value == 2)
      assert(lines.count(_.contains("Invalid command usage")) == 1, lines.toString)
      assert(lines.last.endsWith("ERR] command.usage Invalid command usage"), lines.toString)
  }

  "R620 a fault goes directly to standard error when the console there does not show it" - {
    def direct(log: Screen => HostLog, program: Session => Child[Unit] < Build = _ => usage)(
        screen: Screen < Sync
    ) =
      for
        io <- screen
        result <- LoggedHost.run(app, log(io))(program)
        lines <- io.lines
      yield (result.selected.value, lines.filter(_ == "Invalid command usage").size, lines)

    "no console destination" in direct(io => HostLog(Vector.empty, io))(Screen.init()).map {
      (code, count, lines) => assert(code == 2 && count == 1, lines.toString)
    }
    "a console on standard output" in direct(io =>
      HostLog(Vector(ConsoleOutput.destination(ConsoleSettings(Stream.Stdout), io)), io)
    )(Screen.init()).map((code, count, lines) => assert(code == 2 && count == 1, lines.toString))
    "a filter that refuses the event" in direct(io =>
      HostLog(Vector(console(io, Some(FilterRules.fromLevel(Level.Critical)))), io)
    )(Screen.init()).map((code, count, lines) => assert(code == 2 && count == 1, lines.toString))
    "a console that failed before" in direct(io => HostLog(Vector(console(io)), io))(
      Screen.init(text => !text.contains("Started"))
    ).map { (code, count, lines) =>
      assert(code == 2 && count == 1, lines.toString)
      assert(lines.takeRight(2) == Vector("Log delivery failed", "  console: write"))
    }
    // The session takes the event, and only its close shows that nobody can read it.
    "a console that fails for the report itself" in direct(io => HostLog(Vector(console(io)), io))(
      Screen.init(text => !text.contains("ERR]"))
    ).map { (code, count, lines) =>
      assert(code == 2 && count == 1, lines.toString)
      assert(
        lines.takeRight(3) ==
          Vector("Invalid command usage", "Log delivery failed", "  console: write")
      )
    }
    // The second console is healthy, and its filter refuses the event.
    "a console that fails for the report beside one that did not take it" in direct(io =>
      HostLog(Vector(console(io), console(io, Some(FilterRules.fromLevel(Level.Critical)))), io)
    )(Screen.init(text => !text.contains("ERR]")))
      .map((code, count, lines) => assert(code == 2 && count == 1, lines.toString))
    "a session that a hook closed" in direct(
      io => HostLog(Vector(console(io)), io),
      session => child(_ => session.close.andThen(Abort.fail(HostedCommandError.Usage())))
    )(Screen.init()).map((code, count, lines) => assert(code == 2 && count == 1, lines.toString))
  }

  "R620 the session tells which destinations took a report" in Scope.run {
    def named(name: String) = SinkTarget.Custom(must(SinkName.parse(name)))
    def output(name: String, write: Destination.Step = (), rules: Option[FilterRules] = None) =
      Destination(named(name), _ => "", (_, _) => write, rules = rules)
    for
      session <- Session.open(
        Vector(
          output("healthy"),
          output("failed", Abort.fail(full)),
          output("strict", rules = Some(FilterRules.fromLevel(Level.Critical)))
        )
      )
      _ <- session.logger.critical("first")
      _ <- session.drain
      took <- session.offer(HostReports.fault(Fault.Usage()).head)
      _ <- session.close
      late <- session.offer(HostReports.fault(Fault.Usage()).head)
    yield
      val names = Vector("healthy", "failed", "strict")
      assert(names.filter(name => took.at(named(name)).isDefined) == Vector("healthy"))
      assert(names.forall(name => late.at(named(name)).isEmpty))
    end for
  }

  "R620 standard error has JSON records only when a program asks for them" in {
    for
      io <- Screen.init()
      _ <- LoggedHost.run(app, HostLog(Vector(console(io)), io, DirectFormat.JsonLines))(_ => usage)
      lines <- io.lines
    yield
      assert(lines.size == 1, lines.toString)
      assert(lines.head.startsWith("{") && lines.head.contains("command.usage"), lines.head)
  }

  "R620 a standard error that is stalled ends the wait of the host at its limit" in
    Clock.withTimeControl { time =>
      Scope.run {
        for
          reached <- Promise.init[Unit, Any]
          io = new Stalled(reached)
          run <- Fiber.init(LoggedHost.run(app, HostLog(Vector.empty, io))(_ => usage))
          _ <- reached.get
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(999.millis, Duration.Zero)
          before <- run.done
          _ <- time.advance(1.millis, Duration.Zero)
          result <- run.get
        yield assert(!before && result.selected.value == 2)
      }
    }

  "R620 a stop hook that does not end stops at the shutdown limit of the run" in
    Clock.withTimeControl { time =>
      Scope.run {
        for
          io <- Screen.init()
          reached <- Promise.init[Unit, Any]
          stop = Service[Unit](
            must(ServiceName.parse("stuck")),
            Map(Phase.Stop -> (_ => reached.completeUnitDiscard.andThen(Fiber.never.map(_.get))))
          )
          run <- Fiber.init(
            LoggedHost.run(
              app,
              HostLog(Vector(console(io)), io),
              timeout = must(TimeLimit.ofMillis(2000))
            )(_ => Child((), must(ServicePlan.empty[Unit].add(stop)), _ => ()))
          )
          _ <- reached.get
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(1999.millis, Duration.Zero)
          before <- run.done
          _ <- time.advance(1.millis, Duration.Zero)
          result <- run.get
          lines <- io.lines
        yield
          assert(!before && result.selected.value == 1)
          assert(
            lines.last.endsWith("ERR] host.timeout Shutdown timed out after 2s"),
            lines.toString
          )
      }
    }

  "R620 a delivery that failed changes the code 0 to 1 and no other code" in
    Kyo
      .foreach(Vector(child(_ => ()) -> 1, usage -> 2)) { (program, expected) =>
        for
          io <- Screen.init()
          seen <- AtomicRef.init(Vector.empty[Int])
          broken = Destination(target, _ => "", (_, _) => Abort.fail(full))
          result <- LoggedHost.run(
            app,
            HostLog(Vector(broken), io),
            finalizeRun = code => seen.updateAndGet(_ :+ code.value).andThen(code),
            complete = (_, code, report) =>
              seen.updateAndGet(_ :+ code.value).map(_ => assert(report.failures.size == 1))
          )(_ => program)
          codes <- seen.get
          lines <- io.lines
        yield
          assert(result.selected.value == expected && codes == Vector(expected, expected))
          assert(lines.takeRight(2) == Vector("Log delivery failed", "  audit: write"))
          // The error text can hold a value of the program.
          assert(!lines.exists(_.contains("disk full")), lines.toString)
      }
      .unit

  "R622 an exception of the factory closes the session and passes out without a result" in {
    val error = new IllegalStateException("deliberate")
    for
      io <- Screen.init()
      events <- AtomicRef.init(Vector.empty[String])
      result <- Abort.run[Throwable](
        LoggedHost.run[Unit](
          app,
          HostLog(Vector(recorder(events)), io),
          complete = (_, _, _) => events.updateAndGet(_ :+ "complete").unit
        )(_.logger.info("built").andThen(throw error))
      )
      seen <- events.get
    yield
      assert(result.failureOrPanic.contains(error))
      assert(seen == Vector("built", "close"))
  }

  "R622 a resource of the factory lives until the result is reported" in {
    for
      io <- Screen.init()
      events <- AtomicRef.init(Vector.empty[String])
      note = (text: String) => events.updateAndGet(_ :+ text).unit
      _ <- LoggedHost.run(
        app,
        HostLog(Vector(recorder(events)), io),
        complete = (_, _, _) => note("complete")
      )(_ => Scope.acquireRelease(note("acquire"))(_ => note("release")).map(_ => child(_ => ())))
      seen <- events.get
    yield assert(
      seen == Vector("acquire", "Started", "Stopping", "Stopped", "close", "complete", "release")
    )
    end for
  }

  "R622 cancelling the run still drains the session" in Scope.run {
    for
      io <- Screen.init()
      events <- AtomicRef.init(Vector.empty[String])
      ready <- Promise.init[Unit, Any]
      closed <- Promise.init[Unit, Any]
      run <- Fiber.init(
        LoggedHost.run(
          app,
          HostLog(Vector(recorder(events)), io),
          complete = (_, _, _) => closed.completeUnitDiscard
        )(session =>
          child(_ =>
            session.logger
              .info("command")
              .andThen(ready.completeUnitDiscard)
              .andThen(Fiber.never.map(_.get))
          )
        )
      )
      _ <- ready.get
      _ <- run.interrupt
      _ <- closed.get
      seen <- events.get
    yield assert(seen == Vector("Started", "command", "Stopping", "Stopped", "close"))
    end for
  }
end LoggedHostTest

object LoggedHostTest:
  private val app = must(AppName.parse("logged"))
  private val target = SinkTarget.Custom(must(SinkName.parse("audit")))
  private val full = SinkFault(SinkOperation.Write, None, "disk full")
  private def child(command: RunContext[Unit] => Work): Child[Unit] =
    Child((), ServicePlan.empty[Unit], command)

  /** A destination that writes down each message and its close. */
  private def recorder(events: AtomicRef[Vector[String]]): Destination =
    Destination(
      target,
      _.event.message,
      (_, text) => events.updateAndGet(_ :+ text).unit,
      () => events.updateAndGet(_ :+ "close").unit
    )

  private trait Plain extends ConsoleIo:
    def terminal(stream: Stream): TerminalCapability = TerminalCapability.Redirected
    def hint: ColorHint = ColorHint.Permitted

  /** A console in memory that fails each write whose text `accepts` refuses. */
  final private class Screen(accepts: String => Boolean, shown: AtomicRef[Vector[String]])
      extends Plain:
    def write(stream: Stream, text: String): Result[String, Unit] < Async =
      if accepts(text) then shown.updateAndGet(_ :+ text).map(_ => Result.succeed(()))
      else Result.fail("closed")
    def lines: Vector[String] < Sync = shown.get.map(_.flatMap(_.linesIterator))
  private object Screen:
    def init(accepts: String => Boolean = _ => true): Screen < Sync =
      AtomicRef.init(Vector.empty[String]).map(new Screen(accepts, _))

  /** A console whose write does not end. */
  final private class Stalled(reached: Promise[Unit, Any]) extends Plain:
    def write(stream: Stream, text: String): Result[String, Unit] < Async =
      reached.completeUnitDiscard.andThen(Fiber.never.map(_.get)).andThen(Result.succeed(()))
end LoggedHostTest
