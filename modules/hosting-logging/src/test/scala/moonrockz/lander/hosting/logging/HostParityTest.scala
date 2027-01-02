package moonrockz.lander.hosting.logging

import kyo.{ExitCode as _, Stream as _, *}
import kyo.test.*
import moonrockz.lander.config.{Outcome as Read, *}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must

/** The scenarios of the pinned `host-lifecycle` specification about the inputs of a run and its
  * report, with their source names. Each run has all its variables and files as values, so it reads
  * nothing of its process.
  */
class HostParityTest extends Test[Async]:
  import HostParityTest.*

  "R641 Typed services record" - {
    "One services instance for the full run" in {
      for
        calls <- AtomicInt.init
        seen <- AtomicRef.init(Vector.empty[AnyRef])
        keep = (ctx: RunContext[AnyRef]) => seen.updateAndGet(_ :+ ctx.state).unit
        plan = must(
          ServicePlan
            .empty[AnyRef]
            .add("a", Map(Phase.Start -> keep))
            .flatMap(_.add("b", Map(Phase.Stop -> keep)))
        )
        ran <- Acme().run(_ => calls.incrementAndGet.map(_ => Child(new Object, plan, keep)))
        count <- calls.get
        states <- seen.get
      yield
        assert(ran.code == 0 && count == 1 && states.size == 3)
        assert(states.forall(_ eq states.head))
    }

    "Services see the final configuration" in
      Acme(args = Vector("--log-format", "json"), files = Map("acme.toml" -> textFormat))
        .observed()
        .map(ran => assert(ran.factory.contains((Value.Text("json"), Some("overrides")))))
  }

  "R642 Arguments are parsed before configuration" - {
    "Unknown option" in
      Acme(args = Vector("--no-such-option")).observed().map { ran =>
        assert(ran.code == 2 && ran.steps.isEmpty, ran.toString)
        assert(ran.out.isEmpty && ran.err.startsWith("Usage: acme "), ran.toString)
      }

    "Help in an embedded run" in
      Acme(args = Vector("--help")).observed().map { ran =>
        assert(ran.code == 0 && ran.steps.isEmpty && ran.faults.isEmpty, ran.toString)
        assert(ran.out.startsWith("Usage: acme ") && ran.err.isEmpty, ran.toString)
      }

    "Explicit configuration file" in {
      val path = "../configs/project.yaml"
      Host.select(Vector("--config", path), DiscoveryOptions()) match
        case Right((options, None)) =>
          assert(options.primary == Selection.ExplicitFile(path))
        case other => fail(other.toString)
    }

    "Empty environment value" in
      Acme(args = Vector("--environment=")).observed().map { ran =>
        assert(ran.code == 2 && ran.steps.isEmpty, ran.toString)
        assert(ran.err.contains("Usage: acme "), ran.toString)
      }
  }

  "R643 Environment name of a run" - {
    val both = Map("acme.toml" -> textFormat, "acme.Staging.toml" -> "log.format = \"staging\"\n")
    def environment(ran: Ran) = ran.snapshot.flatMap(_.environment).map(_.value)

    "Flag wins over variable" in
      Acme(
        args = Vector("--environment", "Staging"),
        env = Map("ACME_ENVIRONMENT" -> "Production")
      ).observed().map(ran => assert(environment(ran).contains("Staging")))

    "Starting environment is the default" in {
      val default = Some(must(EnvironmentName.parse("Production", "default")))
      for
        named <- Acme(env = Map("ACME_ENVIRONMENT" -> "Staging"), default = default).observed()
        plain <- Acme(default = default).observed()
      yield assert(
        (environment(named), environment(plain)) == (Some("Staging"), Some("Production"))
      )
    }

    "Invalid name" in {
      for
        flag <- Acme(args = Vector("--environment", "../x")).observed()
        variable <- Acme(env = Map("ACME_ENVIRONMENT" -> "local")).observed()
      yield
        assert(flag.code == 2 && flag.steps.isEmpty, flag.toString)
        assert(variable.code == 2 && variable.steps == Vector("load"), variable.toString)
    }

    "Environment files use the resolved name" in
      Acme(args = Vector("--environment", "Staging"), files = both)
        .observed()
        .map(ran => assert(ran.found.contains((Value.Text("staging"), Some("acme.Staging.toml")))))

    "No name gives no environment file" in
      Acme(files = both).observed().map { ran =>
        assert(
          environment(ran).isEmpty && ran.found.contains((Value.Text("text"), Some("acme.toml")))
        )
        assert(ran.snapshot.exists(_.candidates.map(_.request.path) == Vector("acme.toml")))
      }

    "Variable selects the environment file" in
      Acme(env = Map("ACME_ENVIRONMENT" -> "Staging"), files = both)
        .observed()
        .map(ran => assert(ran.found.contains((Value.Text("staging"), Some("acme.Staging.toml")))))
  }

  "R646 The sources of a run" - {
    "Default prefix" in
      Acme(name = "my-tool", env = Map("MY_TOOL_LOG__FORMAT" -> "json"))
        .observed()
        .map(ran => assert(ran.found.contains((Value.Text("json"), Some("environment")))))

    "Variables beat files" in
      Acme(files = Map("acme.toml" -> textFormat), env = Map("ACME_LOG__FORMAT" -> "json"))
        .observed()
        .map(ran => assert(ran.found.contains((Value.Text("json"), Some("environment")))))

    // No value of this run comes from the process, which has other variables and another directory.
    "Explicit settings on every target" in
      Acme(
        files = Map("acme.toml" -> "log.level = \"info\"\n"),
        env = Map("ACME_LOG__FORMAT" -> "json", "HOME" -> "/home/test")
      ).observed().map { ran =>
        assert(ran.found.contains((Value.Text("json"), Some("environment"))))
        assert(ran.at("log.level").contains((Value.Text("info"), Some("acme.toml"))))
        assert(ran.snapshot.exists(_.root.fields.keySet == Set("log")))
      }

    "Map literal" in
      Acme(env = Map("ACME_LOG__FORMAT" -> "json"))
        .observed()
        .map(ran => assert(ran.found.contains((Value.Text("json"), Some("environment")))))

    "Complete tree" in
      Acme(files = Map("acme.toml" -> textFormat))
        .observed()
        .map(ran => assert(ran.found.contains((Value.Text("text"), Some("acme.toml")))))

    "Mapped option overrides a file and a variable" in
      Acme(
        args = Vector("--log-format", "json"),
        files = Map("acme.toml" -> textFormat),
        env = Map("ACME_LOG__FORMAT" -> "yaml")
      ).observed().map(ran => assert(ran.found.contains((Value.Text("json"), Some("overrides")))))

    "No file present" in
      Acme(defaults = Map("log.format" -> "text")).observed().map { ran =>
        assert(ran.code == 0 && ran.found.contains((Value.Text("text"), Some("defaults"))))
        assert(ran.snapshot.exists(_.candidates.map(_.outcome) == Vector(Read.NotFound)))
      }

    "Empty file" in
      Acme(files = Map("acme.toml" -> ""), defaults = Map("log.format" -> "text"))
        .observed()
        .map { ran =>
          assert(ran.code == 0 && ran.found.contains((Value.Text("text"), Some("defaults"))))
          assert(ran.snapshot.exists(_.candidates.map(_.outcome) == Vector(Read.Loaded)))
        }

    "One-key partial file" in
      Acme(
        files = Map("acme.toml" -> "log.level = \"debug\"\n"),
        defaults = Map("log.format" -> "text", "log.level" -> "info")
      ).observed().map { ran =>
        assert(ran.at("log.level").contains((Value.Text("debug"), Some("acme.toml"))))
        assert(ran.found.contains((Value.Text("text"), Some("defaults"))))
      }
  }

  "R651 Shutdown timeout from a named key" - {
    "Timeout from a named key" in
      Clock.withTimeControl { time =>
        Scope.run {
          for
            reached <- Promise.init[Unit, Any]
            stuck = Map[Phase, Hook[Unit]](
              Phase.Stop -> (_ => reached.completeUnitDiscard.andThen(Fiber.never.map(_.get)))
            )
            plan = must(ServicePlan.empty[Unit].add("stuck", stuck))
            run <- Fiber.init(
              Acme(files = Map("acme.toml" -> "app.shutdown_timeout = \"100ms\"\n"))
                .run(_ => Child((), plan, _ => ()))
            )
            _ <- reached.get
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(100.millis, Duration.Zero)
            ran <- run.get
          yield
            assert(ran.faults == Vector(Fault.Timeout(must(TimeLimit.ofMillis(100)))))
            assert(ran.err == "Shutdown timed out after 100ms\n", ran.toString)
        }
      }

    "Named key with no value" in
      Acme().observed().map { ran =>
        val limit = ran.snapshot.map(Shutdown.bind(_, timeoutKey))
        assert(limit.contains(Result.succeed(must(TimeLimit.ofSeconds(30)))))
      }

    "Invalid value at the named key" in
      Acme(files = Map("acme.toml" -> "app.shutdown_timeout = \"0s\"\n")).observed().map { ran =>
        assert(ran.code == 2 && ran.steps == Vector("load"), ran.toString)
        assert(ran.err.contains("app.shutdown_timeout") && !ran.err.contains("0s"), ran.toString)
      }
  }

  "R654 Unhandled failure report" - {
    def failing(body: => Work) =
      Acme().run(_ => Child((), ServicePlan.empty[Unit], _ => body))

    "Default report" in {
      val text = Some(PublicText("build.invalid_timeout"))
      failing(Abort.fail(HostedCommandError.Failed(text))).map { ran =>
        assert(ran.code == 1 && ran.faults == Vector(Fault.Command(text)))
        assert(
          ran.err == "Command failed: build.invalid_timeout\n" && ran.out.isEmpty,
          ran.toString
        )
      }
    }

    "An exception has no text for people" in
      failing(Sync.defer(throw new IllegalStateException("token=hunter2"))).map { ran =>
        assert(ran.code == 1 && ran.faults == Vector(Fault.Command()))
        assert(ran.err == "Command failed\n" && ran.out.isEmpty, ran.toString)
      }

    "Usage text (pinned test)" in
      failing(Abort.fail(HostedCommandError.Usage(Some(PublicText("bad option"))))).map { ran =>
        assert(ran.code == 2 && ran.err == "Invalid command usage: bad option\n", ran.toString)
      }

    "Each fault says what failed and why" in {
      val name = must(ServiceName.parse("db"))
      val why = Some(PublicText("disk full"))
      def text(fault: Fault) = HostReports.fault(fault).map(_.message)
      assert(text(Fault.Hook(name, Phase.Start, why)) == Vector("db Start failed: disk full"))
      assert(text(Fault.Hook(name, Phase.Start)) == Vector("db Start failed"))
      assert(text(Fault.Worker(name, why)) == Vector("db failed: disk full"))
      assert(
        text(Fault.Observer(Lifetime.Started, why)) == Vector("Started handler failed: disk full")
      )
    }

    "custom async report receives failures in order with final code (pinned test)" in
      Kyo.foreachDiscard(List(false, true)) { usage =>
        val first = if usage then HostedCommandError.Usage(Some(PublicText("bad option")))
        else HostedCommandError.Failed(Some(PublicText("0")))
        def broken(text: String): Hook[Unit] =
          _ => Abort.fail(HostedCommandError.Failed(Some(PublicText(text))))
        val plan = must(
          ServicePlan
            .empty[Unit]
            .add("a", Map(Phase.Stop -> broken("1"), Phase.Stopped -> broken("2")))
        )
        val expected = if usage then 2 else 1
        for
          seen <- AtomicRef.init(Vector.empty[(String, Int)])
          reporting = Reporting(report = outcome =>
            val texts = outcome.faults.flatMap(HostReports.fault).map(_.message)
            seen.updateAndGet(_ ++ texts.map(_ -> outcome.status)).unit)
          result <- plan
            .enclosing()
            .run(must(AppName.parse("acme")), (), reporting = reporting)(_ => ())(_ =>
              Abort.fail(first)
            )
          rows <- seen.get
        yield
          val command = if usage then "Invalid command usage: bad option" else "Command failed: 0"
          assert(result.selected.value == expected)
          assert(
            rows == Vector(command, "a Stop failed: 1", "a Stopped failed: 2").map(_ -> expected)
          )
        end for
      }
  }
end HostParityTest

object HostParityTest:
  private val textFormat = "log.format = \"text\"\n"
  private val timeoutKey = must(KeyPath.parse("app.shutdown_timeout"))
  private val format = must(OverrideOption.parse("log-format"))
  private def key(text: String) = must(KeyPath.parse(text))

  /** A value of the configuration and the source that it came from. */
  private type Found = Option[(Value, Option[String])]
  private def find(snapshot: LayeredSnapshot, path: String): Found =
    snapshot.section(key(path)).map(node => (node.value, node.origin.map(_.source)))

  /** What one run did. `factory` is the log format that the factory read. */
  final private case class Ran(
      code: Int,
      faults: Vector[Fault],
      steps: Vector[String],
      out: String,
      err: String,
      snapshot: Option[LayeredSnapshot],
      factory: Found
  ):
    def at(path: String): Found = snapshot.flatMap(find(_, path))
    def found: Found = at("log.format")

  /** A program with all its inputs: the arguments, the variables, the files and the defaults. */
  final private case class Acme(
      args: Vector[String] = Vector.empty,
      files: Map[String, String] = Map.empty,
      env: Map[String, String] = Map.empty,
      defaults: Map[String, String] = Map.empty,
      default: Option[EnvironmentName] = None,
      name: String = "acme"
  ):
    private val app = must(AppName.parse(name))

    private def load(options: DiscoveryOptions): Result[ConfigError, LayeredSnapshot] =
      val content = files.map((path, text) =>
        path -> TomlFormat.parse(text, path).mapFailure(_ => FileProblem.InvalidToml)
      )
      val input =
        RunSnapshot(env, content, complete = true, defaults.map((k, text) => key(k) -> text))
      Discovery.resolve(app, options, input).map {
        case LoadStep.Done(snapshot) => snapshot
        case LoadStep.Need(request, _) => sys.error(s"asks for ${request.path}")
      }

    /** Run a program whose one service, factory and command only write their names. */
    def observed(): Ran < Async =
      AtomicRef.init(Vector.empty[String]).map { steps =>
        def note(step: String) = steps.updateAndGet(_ :+ step).unit
        val plan = must(
          ServicePlan
            .empty[Unit]
            .add(
              "a",
              Map(Phase.Start -> (_ => note("a.start")), Phase.Stop -> (_ => note("a.stop")))
            )
        )
        execute(note, _ => note("factory").andThen(Child((), plan, _ => note("command"))))
          .map(ran => steps.get.map(all => ran.copy(steps = all)))
      }

    def run[S](factory: LayeredSnapshot => Child[S] < Build): Ran < Async =
      execute(_ => (), factory)

    private def execute[S](
        note: String => Unit < Sync,
        factory: LayeredSnapshot => Child[S] < Build
    ): Ran < Async =
      for
        shown <- AtomicRef.init(Vector.empty[(Stream, String)])
        loaded <- AtomicRef.init(Option.empty[LayeredSnapshot])
        built <- AtomicRef.init[Found](None)
        console = new ConsoleIo:
          def terminal(stream: Stream): TerminalCapability = TerminalCapability.Redirected
          def hint: ColorHint = ColorHint.Permitted
          def write(stream: Stream, text: String): Result[String, Unit] < Async =
            shown.updateAndGet(_ :+ (stream, text)).andThen(Result.succeed(()))
        result <- ConfiguredHost.run(
          app,
          args,
          DiscoveryOptions(environments = Some(EnvironmentPolicy(default))),
          console,
          Map(format -> key("log.format"))
        )(options =>
          for
            _ <- note("load")
            snapshot <- Abort.get(load(options))
            limit <- Abort.get(Shutdown.bind(snapshot, timeoutKey))
            _ <- loaded.set(Some(snapshot))
          yield Configured(Bound(snapshot, Map.empty), limit, LoggingSettings.standard[String])
        )(_ => HostLog(Vector.empty, console)) { (snapshot, _) =>
          built.set(find(snapshot, "log.format")).andThen(factory(snapshot))
        }
        all <- shown.get
        snapshot <- loaded.get
        seen <- built.get
      yield
        def text(stream: Stream) = all.collect { case (`stream`, text) => text }.mkString
        Ran(
          result.selected.value,
          result.outcome.faults,
          Vector.empty,
          text(Stream.Stdout),
          text(Stream.Stderr),
          snapshot,
          seen
        )
  end Acme
end HostParityTest
