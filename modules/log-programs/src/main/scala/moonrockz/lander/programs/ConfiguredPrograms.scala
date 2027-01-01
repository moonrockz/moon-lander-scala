package moonrockz.lander.programs

import kyo.{ExitCode as _, *}
import moonrockz.lander.config.*
import moonrockz.lander.hosting.*
import moonrockz.lander.hosting.logging.{
  Child,
  Configured,
  ConfiguredComplete,
  ConfiguredHost,
  HostLog
}
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must

/** The programs of `configured.mbt` of `moonrockz/moon-lander`: the settings and the log session of
  * a host come from `acme.toml` in the directory of the program, and `--log-level` sets
  * `logging.level`. The environment of the process is not a source.
  */
final private class ConfiguredPrograms[P](machine: Machine[P]):
  import ConfiguredPrograms.*
  import HostPrograms.*

  def run(scenario: ConfiguredScenario, directory: LogDirectory): ExitCode < Async =
    scenario match
      case ConfiguredScenario.Help => quiet(directory, Vector("--help"))
      case ConfiguredScenario.Bad => quiet(directory, Vector.empty)
      case ConfiguredScenario.CommandLine =>
        hosted(directory, Vector("--log-level", "Debug")) { open =>
          val logger = open.logger.category("morphir.build").withProperty("RunId", "cfg-1")
          Child((), ServicePlan.empty[Unit], _ => logger.debug("CLI override enabled debug"))
        }
      case ConfiguredScenario.Signal => signal(directory)

  /** A program that must end before its session opens. */
  private def quiet(directory: LogDirectory, args: Vector[String]): ExitCode < Async =
    hosted(directory, args)(_ => Child((), ServicePlan.empty[Unit], _ => ()))

  private def hosted(
      directory: LogDirectory,
      args: Vector[String],
      source: SignalSource = SignalSource.Quiet,
      complete: ConfiguredComplete = (_, _, _) => ()
  )(factory: Session => Child[Unit] < (Scope & Sync & Abort[Fault])): ExitCode < Async =
    val root = directory.path
    ConfiguredHost
      .run(
        app("acme"),
        args,
        DiscoveryOptions(),
        machine.console,
        Map(LogLevel -> LoggingLevel),
        source = source,
        complete = complete
      )(options =>
        for
          snapshot <- ConfigFiles.discover(root, app("acme"), options, Map.empty)
          logging <- Abort.get(
            LoggingSettings.bind(snapshot.root.section(LoggingSettings.defaultPath), root)(at =>
              Some(machine.locate(at))
            )
          )
        yield Configured(Bound((), Map.empty), Shutdown.default, logging)
      )(HostLog.of(_, machine.console, () => machine.files))((_, session) => factory(session))
      .map(_.selected)
  end hosted

  /** The reader of a parent gives a signal while the command runs, and the stop hook closes the
    * session.
    */
  private def signal(directory: LogDirectory): ExitCode < Async =
    for
      pending <- PendingSignal.init
      hooks <- AtomicInt.init
      commands <- AtomicInt.init
      closed <- AtomicRef.init(Option.empty[SessionPhase])
      code <- hosted(
        directory,
        Vector.empty,
        SignalSource.External(pending),
        (outcome, code, _) =>
          for
            count <- hooks.get
            commanded <- commands.get
            phase <- closed.get
            _ <- machine.say(
              CompletionPrograms.record(
                outcome,
                code,
                count,
                commanded,
                phase.contains(SessionPhase.Closed)
              )
            )
          yield ()
      ) { open =>
        val diagnostic = service(
          "diagnostic",
          Phase.Start -> (_ => hooks.incrementAndGet.unit),
          Phase.Stop -> (_ =>
            hooks.incrementAndGet
              .andThen(open.close)
              .map(report => closed.set(Some(report.phase)))
          )
        )
        open.logger
          .info("factory.configured")
          .andThen(
            Child(
              (),
              plan(diagnostic),
              _ =>
                commands.incrementAndGet
                  .andThen(open.logger.info("command.running"))
                  .andThen(pending.raise(SignalKind.Interrupt))
                  .andThen(Async.sleep(LongWait))
            )
          )
      }
    yield code
end ConfiguredPrograms

private object ConfiguredPrograms:
  val LogLevel: OverrideOption = must(OverrideOption.parse("log-level"))
  val LoggingLevel: KeyPath = must(KeyPath.parse("logging.level"))
