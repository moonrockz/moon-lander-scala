package moonrockz.lander.hosting.logging

import kyo.{ExitCode as _, Stream as _, *}
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.diagnostics.Canonical
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must
import scala.compiletime.testing.typeCheckErrors

class ConfiguredHostTest extends Test[Async]:
  import ConfiguredHostTest.*

  "R628 help shows each option of the application and reads no configuration" in
    run(Vector("--log-level", "Debug", "--help"), load = _ => throw new AssertionError("loaded"))
      .map { seen =>
        assert(seen.code == 0 && seen.reason == StopReason.Requested)
        assert(
          seen.shown == Vector(
            Stream.Stdout -> """Usage: acme [options]
              |
              |Options:
              |  -h, --help                   Show help information.
              |  --config <config>            The primary configuration file.
              |  --environment <environment>  The environment name, for example Staging.
              |  --profiles <profiles>        Select ordered configuration profiles, separated by commas.
              |  --no-profiles                Disable configuration profiles.
              |  --log-level <log-level>      The lowest level that the log keeps.
              |""".stripMargin
          ),
          seen.toString
        )
        assert(seen.report.isEmpty && seen.sessions == 0)
      }

  "R628 a run that is refused before its session opens tells why and ends with 2" - {
    val error = ConfigError.File("acme.toml", FileProblem.InvalidToml)
    for (name, args, text) <- Vector(
        (
          "wrong usage",
          Vector("--unknown", "x"),
          "error: unexpected argument '--unknown' found\n\nUsage: acme "
        ),
        (
          "a wrong name",
          Vector("--environment=local"),
          "error: environment [--environment]: reserved name"
        ),
        ("a refused configuration", Vector.empty, "Configuration file acme.toml (InvalidToml)")
      )
    do
      name in run(args, load = _ => Abort.fail(error)).map { seen =>
        assert(seen.code == 2 && seen.report.isEmpty && seen.sessions == 0, seen.toString)
        assert(seen.shown.size == 1 && seen.shown.head._1 == Stream.Stderr, seen.toString)
        assert(seen.shown.head._2.startsWith(text), seen.toString)
      }
    end for
  }

  "R628 standard error has one JSON record in each line when a program asks for them" in
    run(Vector("--environment=local"), format = DirectFormat.JsonLines).map { seen =>
      val lines = seen.shown.flatMap(_._2.linesIterator)
      assert(lines.size == 2 && lines.forall(_.startsWith("{")), seen.toString)
      assert(lines(0).contains("config.control") && lines(1).contains("command.usage"))
    }

  "R685 a record of wrong usage has the message" in
    run(Vector("--unknown"), format = DirectFormat.JsonLines).map { seen =>
      val lines = seen.shown.flatMap(_._2.linesIterator)
      assert(lines.size == 1 && lines.head.contains("command.usage"), seen.toString)
      assert(lines.head.contains("unexpected argument '--unknown' found"), seen.toString)
    }

  "R628 no text for people can be written as a record" in {
    val failed = ConfigError.File("acme.toml", FileProblem.InvalidToml)
    val usage = Host
      .select(app, Invocation(Vector("--unknown"), Map.empty), DiscoveryOptions())
      .swap
      .getOrElse(fail("accepts --unknown"))
    for exit <- Vector(usage, Exit.ConfigurationFailed(failed), Exit.CommandFailed) do
      Preflight.notice(exit, DirectFormat.JsonLines) match
        case Some(notice: Preflight.Notice.Records) =>
          val lines = notice.output.linesIterator.toVector
          assert(lines == notice.records.map(Canonical.encode), exit.toString)
        case other => fail(s"$exit gives $other")
    assert(typeCheckErrors("""Preflight.Notice.Records("Command failed")""").nonEmpty)
    assert(typeCheckErrors("""Preflight.Notice.Records(Vector.empty)""").isEmpty)
  }

  "R628 an ignored profile selection is a note before the run" in
    run(Vector("--profiles", "metrics")).map { seen =>
      assert(seen.code == 0)
      assert(
        seen.shown.head ==
          Stream.Stderr -> "Profile selection ignored because profiles are off\n",
        seen.toString
      )
    }

  "R628 the settings and the command line reach the program and its report" in
    run(Vector("--log-level=Debug")).map { seen =>
      assert(seen.code == 0 && seen.reason == StopReason.Completed)
      assert(seen.settings == Vector(Vector(Override(level, levelKey, Value.Text("Debug")))))
      assert(seen.report.exists(_.successful) && seen.sessions == 1)
    }

  "R628 Post-config session preserves drain, signal, and completion guarantees" - {
    val stuck: Hook[Unit] = _ => Async.sleep(1.hour)
    val interrupt = SignalSource.External(new SignalProbe:
      def read: Option[SignalKind] < Sync = Some(SignalKind.Interrupt))
    def plan(hooks: (Phase, Hook[Unit])*) =
      must(ServicePlan.empty[Unit].add(Service(must(ServiceName.parse("a")), hooks.toMap)))
    def program(plan: ServicePlan[Unit], command: Work = ()) = Child((), plan, _ => command)
    val fine = program(ServicePlan.empty[Unit])

    for (name, source, build, code, reason) <- Vector[
        (String, SignalSource, Child[Unit] < Build, Int, StopReason)
      ](
        ("a clean end", SignalSource.Quiet, fine, 0, StopReason.Completed),
        ("a signal", interrupt, fine, 0, StopReason.Signal(SignalKind.Interrupt)),
        (
          "a factory that fails",
          SignalSource.Quiet,
          Abort.fail(Fault.Source),
          1,
          StopReason.StartFailed(Fault.Source)
        ),
        (
          "a command that fails",
          SignalSource.Quiet,
          program(ServicePlan.empty[Unit], Abort.fail(HostedCommandError.Failed())),
          1,
          StopReason.Failed(Fault.Command())
        ),
        (
          "a hook that fails",
          SignalSource.Quiet,
          program(plan(Phase.Stop -> (_ => Abort.fail(HostedCommandError.Failed())))),
          1,
          StopReason.Completed
        ),
        (
          "a shutdown that runs out of time",
          SignalSource.Quiet,
          program(plan(Phase.Stop -> stuck)),
          1,
          StopReason.Completed
        )
      )
    do
      name in {
        for
          written <- AtomicRef.init(Vector.empty[String])
          results <- AtomicRef.init(Vector.empty[(ExitCode, Option[Delivery])])
          screen = new Output(_ => ())
          destination = Destination(
            SinkTarget.Custom(must(SinkName.parse("audit"))),
            _.event.message,
            (_, text) => written.updateAndGet(_ :+ text).unit,
            () => written.updateAndGet(_ :+ "close").unit
          )
          result <- ConfiguredHost.run(
            app,
            Invocation(Vector.empty, Map.empty),
            DiscoveryOptions(),
            screen,
            source = source,
            complete = (_, code, report) => results.updateAndGet(_ :+ (code, report)).unit
          )(options => configured(options).copy(timeout = must(TimeLimit.ofMillis(50))))(_ =>
            HostLog(Vector(destination), screen)
          )(startup => startup.session.logger.info("factory").andThen(build))
          lines <- written.get
          completed <- results.get
        yield
          assert(result.selected.value == code && result.outcome.reason == reason, result.toString)
          assert(lines.head == "factory" && lines.count(_ == "close") == 1, lines.toString)
          assert(lines.last == "close", lines.toString)
          assert(completed.size == 1 && completed.head._1 == result.selected)
          assert(
            completed.head._2.exists(report =>
              report.phase == SessionPhase.Closed && report.successful &&
                report.destinations.forall(_.counts.confirmed == report.accepted)
            ),
            completed.toString
          )
      }
    end for
  }

  "R628 the sources of the settings are events of the run, and the finalizer sees each code" in {
    val origin = Origin.Argument(level)
    def shifted(code: ExitCode): ExitCode = must(ExitCode.from(code.value + 40))
    for
      events <- AtomicRef.init(Vector.empty[HostEvent])
      screen = new Output(_ => ())
      start = (args: Vector[String]) =>
        ConfiguredHost.run(
          app,
          Invocation(args, Map.empty),
          DiscoveryOptions(),
          screen,
          observe = event => events.updateAndGet(_ :+ event).unit,
          finalizeRun = code => shifted(code)
        )(options =>
          configured(options).copy(settings = Bound(Vector.empty, Map(levelKey -> origin)))
        )(_ => HostLog(Vector.empty, screen))(_ => Child((), ServicePlan.empty[Unit], _ => ()))
      refused <- start(Vector("--unknown"))
      before <- events.get
      ran <- start(Vector.empty)
      after <- events.get
    yield
      assert(refused.selected.value == 42 && before.isEmpty)
      assert(ran.selected.value == 40)
      assert(after.headOption.contains(HostEvent.Source(app, levelKey, origin)), after.toString)
    end for
  }

  "R628 the shutdown limit comes from the configuration" in
    Clock.withTimeControl { time =>
      Scope.run {
        for
          reached <- Promise.init[Unit, Any]
          screen = new Output(_ => ())
          stuck = Service[Unit](
            must(ServiceName.parse("stuck")),
            Map(Phase.Stop -> (_ => reached.completeUnitDiscard.andThen(Fiber.never.map(_.get))))
          )
          run <- Fiber.init(
            ConfiguredHost.run(
              app,
              Invocation(Vector.empty, Map.empty),
              DiscoveryOptions(),
              screen
            )(options => configured(options))(_ => HostLog(Vector.empty, screen))(_ =>
              Child((), must(ServicePlan.empty[Unit].add(stuck)), _ => ())
            )
          )
          _ <- reached.get
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(1000.millis, Duration.Zero)
          result <- run.get
        yield assert(result.outcome.faults.contains(Fault.Timeout(must(TimeLimit.ofMillis(1000)))))
      }
    }

  "R628 a stalled output does not keep a program that only shows its usage" in
    Clock.withTimeControl { time =>
      Scope.run {
        for
          reached <- Promise.init[Unit, Any]
          stalled = new Output(_ => reached.completeUnitDiscard.andThen(Fiber.never.map(_.get)))
          run <- Fiber.init(
            ConfiguredHost.run(
              app,
              Invocation(Vector("--help"), Map.empty),
              DiscoveryOptions(),
              stalled
            )(_ => configured(DiscoveryOptions()))(_ => HostLog(Vector.empty, stalled))(_ =>
              Child((), ServicePlan.empty[Unit], _ => ())
            )
          )
          _ <- reached.get
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(HostLog.DirectLimit, Duration.Zero)
          result <- run.get
        yield assert(result.selected.value == 0)
      }
    }
end ConfiguredHostTest

object ConfiguredHostTest:
  private val app = must(AppName.parse("acme"))
  private val level = must(OverrideOption.parse("log-level"))
  private val levelKey = must(KeyPath.parse("logging.level"))
  private val line = must(
    CommandLine.of(
      CommandSpec(options =
        Vector(
          CliOption.Single(
            Reader.text,
            Target.key(level, levelKey),
            Details(about = Some("The lowest level that the log keeps."))
          )
        )
      )
    )
  )

  /** What one run did. */
  final private case class Seen(
      code: Int,
      reason: StopReason,
      shown: Vector[(Stream, String)],
      report: Option[Delivery],
      sessions: Int,
      settings: Vector[Vector[Override]]
  )

  private def configured(options: DiscoveryOptions): Configured[Vector[Override], String] =
    Configured(
      Bound(options.overrides, Map.empty),
      must(TimeLimit.ofMillis(1000)),
      LoggingSettings.standard[String]
    )

  final private class Output(wrote: ((Stream, String)) => Unit < Async) extends ConsoleIo:
    def terminal(stream: Stream): TerminalCapability = TerminalCapability.Redirected
    def hint: ColorHint = ColorHint.Permitted
    def write(stream: Stream, text: String): Result[String, Unit] < Async =
      wrote((stream, text)).andThen(Result.succeed(()))

  private def run(
      args: Vector[String],
      format: DirectFormat = DirectFormat.Text,
      load: DiscoveryOptions => Configured[Vector[Override], String] <
        (Async & Abort[ConfigError]) = configured(_)
  ): Seen < Async =
    for
      shown <- AtomicRef.init(Vector.empty[(Stream, String)])
      reports <- AtomicRef.init(Option.empty[Delivery])
      sessions <- AtomicInt.init
      settings <- AtomicRef.init(Vector.empty[Vector[Override]])
      console = new Output(one => shown.updateAndGet(_ :+ one).unit)
      result <- ConfiguredHost.run(
        app,
        Invocation(args, Map.empty),
        DiscoveryOptions(),
        console,
        line,
        format,
        complete = (_, _, report) => reports.set(report)
      )(load)(_ => HostLog(Vector.empty, console, format)) { startup =>
        sessions.incrementAndGet
          .andThen(settings.updateAndGet(_ :+ startup.settings))
          .andThen(Child((), ServicePlan.empty[Unit], _ => ()))
      }
      all <- shown.get
      report <- reports.get
      count <- sessions.get
      values <- settings.get
    yield Seen(result.selected.value, result.outcome.reason, all, report, count, values)
end ConfiguredHostTest
