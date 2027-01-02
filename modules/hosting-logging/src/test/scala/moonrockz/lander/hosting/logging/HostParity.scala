package moonrockz.lander.hosting.logging

import kyo.{ExitCode as _, Stream as _, *}
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must

/** A program for the scenarios of the pinned `host-lifecycle` specification. */
private object HostParity:
  val textFormat = "log.format = \"text\"\n"
  val timeoutKey = must(KeyPath.parse("app.shutdown_timeout"))
  private def option(text: String) = must(OverrideOption.parse(text))
  def optionName(text: String): OptionName = must(OptionName.parse(text))

  /** The option `text` that sets the configuration at `path`. */
  def sets[A](text: String, path: String)(using Setting[A]): Target[A] =
    Target.key(option(text), key(path))

  val format: CliOption[String] = CliOption.Single(Reader.text, sets("log-format", "log.format"))
  def key(text: String) = must(KeyPath.parse(text))

  /** A value of the configuration and the source that it came from. */
  type Found = Option[(Value, Option[String])]
  private def find(snapshot: LayeredSnapshot, path: String): Found =
    snapshot.section(key(path)).map(node => (node.value, node.origin.map(_.source)))

  /** What one run did. `factory` is the log format that the factory read. */
  final case class Ran(
      code: Int,
      faults: Vector[Fault],
      steps: Vector[String],
      out: String,
      err: String,
      snapshot: Option[LayeredSnapshot],
      factory: Found,
      arguments: Option[Parsed]
  ):
    def at(path: String): Found = snapshot.flatMap(find(_, path))
    def found: Found = at("log.format")

  /** A program with all its inputs: the arguments, the variables, the files and the defaults. */
  final case class Acme(
      args: Vector[String] = Vector.empty,
      files: Map[String, String] = Map.empty,
      env: Map[String, String] = Map.empty,
      defaults: Map[String, String] = Map.empty,
      default: Option[EnvironmentName] = None,
      name: String = "acme",
      line: CommandLine = must(CommandLine.of(CommandSpec(options = Vector(format))))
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
        parsed <- AtomicRef.init(Option.empty[Parsed])
        console = new ConsoleIo:
          def terminal(stream: Stream): TerminalCapability = TerminalCapability.Redirected
          def hint: ColorHint = ColorHint.Permitted
          def write(stream: Stream, text: String): Result[String, Unit] < Async =
            shown.updateAndGet(_ :+ (stream, text)).andThen(Result.succeed(()))
        result <- ConfiguredHost.run(
          app,
          Invocation(args, env),
          DiscoveryOptions(environments = Some(EnvironmentPolicy(default))),
          console,
          line
        )(options =>
          for
            _ <- note("load")
            snapshot <- Abort.get(load(options))
            limit <- Abort.get(Shutdown.bind(snapshot, timeoutKey))
            _ <- loaded.set(Some(snapshot))
          yield Configured(Bound(snapshot, Map.empty), limit, LoggingSettings.standard[String])
        )(_ => HostLog(Vector.empty, console)) { startup =>
          built
            .set(find(startup.settings, "log.format"))
            .andThen(parsed.set(Some(startup.arguments)))
            .andThen(factory(startup.settings))
        }
        all <- shown.get
        snapshot <- loaded.get
        seen <- built.get
        arguments <- parsed.get
      yield
        def text(stream: Stream) = all.collect { case (`stream`, text) => text }.mkString
        Ran(
          result.selected.value,
          result.outcome.faults,
          Vector.empty,
          text(Stream.Stdout),
          text(Stream.Stderr),
          snapshot,
          seen,
          arguments
        )
  end Acme
end HostParity
