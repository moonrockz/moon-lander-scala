package moonrockz.lander.programs

import kyo.Result
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.LogDirectory

/** What a log program does with one session. The names are those of the pinned programs of
  * `moonrockz/moon-lander`.
  */
enum Scenario(val name: String) derives CanEqual:
  /** Three events to the console, a text file and a JSON Lines file. */
  case Standalone extends Scenario("standalone")

  /** A console with styles and two file formats, a clock that goes to the next day, a small size
    * limit, retention, and a burst that is larger than the queue.
    */
  case Fanout extends Scenario("fanout")

  /** A file for errors only and no error, in the log directory `never`. */
  case Quiet extends Scenario("quiet")

  /** More console text than a pipe can hold, and the same records in a file. */
  case Volume extends Scenario("volume")

  /** One event goes to the destinations by its category, and a live switch changes that. */
  case Routing extends Scenario("routing")

  /** The context properties in the console, in text files and in a JSON Lines file. */
  case Context extends Scenario("context")
end Scenario

/** What a program with a host and a log session does. The names are those of the pinned programs.
  */
enum HostScenario(val name: String) derives CanEqual:
  /** Each hook and the command log their names, and the run ends by itself. */
  case Clean extends HostScenario("host-clean")

  /** The command refuses its arguments. */
  case Usage extends HostScenario("host-usage")

  /** The configuration is refused before the first hook. */
  case ConfigFailure extends HostScenario("host-config-failure")

  /** The `start` hook of the service `a` fails. */
  case StartFailure extends HostScenario("host-start-failure")

  /** The `stop` hook of the service `b` needs more time than the shutdown has. */
  case Timeout extends HostScenario("host-timeout")

  /** As `Clean`, with a log directory that cannot be made. */
  case FileFailure extends HostScenario("file-failure")

  /** The reader of a parent gives a signal to a command that only polls. */
  case Probe extends HostScenario("probe-legacy")

  /** As `Probe`, with a log directory that cannot be made. */
  case ProbeFailure extends HostScenario("probe-failure")

  /** A stop hook closes the session before the telemetry stops. */
  case SessionOrdered extends HostScenario("session-ordered")

  /** As `SessionOrdered`, and the telemetry fails after the close. */
  case SessionLateFailure extends HostScenario("session-late-failure")

  /** As `SessionOrdered`, and the start of the service that closes the session fails. */
  case SessionStartFailure extends HostScenario("session-start-failure")

  /** A later service uses all the time of the shutdown before the close. */
  case SessionSkipped extends HostScenario("session-skipped")

  /** The hook that closes the session uses all the time of the shutdown first. */
  case SessionTimedStop extends HostScenario("session-timed-stop")

  /** As `SessionOrdered`, after a signal from the reader of a parent. */
  case SessionSignal extends HostScenario("session-signal")

  /** The command waits for a signal of the process. */
  case Wait extends HostScenario("host-wait")

  /** As `Wait`, and the `stop` hook of the service `b` does not end in time. */
  case SlowStop extends HostScenario("host-slow-stop")

  /** The command computes for ever, and never waits or looks for a stop request. */
  case Busy extends HostScenario("host-busy")

  /** As `SessionOrdered`, with a command that only polls until a signal of the process comes. */
  case SessionPoll extends HostScenario("session-poll")
end HostScenario

/** How a run ends whose completion function prints the result. */
enum CompletionScenario(val name: String) derives CanEqual:
  case EarlyInterrupt extends CompletionScenario("completion-early-int")
  case EarlyTerminate extends CompletionScenario("completion-early-term")

  /** A signal while the first service starts. */
  case Startup extends CompletionScenario("completion-startup")

  /** A signal while the command waits. */
  case Running extends CompletionScenario("completion-running")
  case Clean extends CompletionScenario("completion-clean")
  case CommandFailure extends CompletionScenario("completion-failure")
  case ConfigurationFailure extends CompletionScenario("completion-config")
  case ShutdownTimeout extends CompletionScenario("completion-timeout")

  /** The command closes the session. */
  case AlreadyClosed extends CompletionScenario("completion-closed")

  /** The completion function fails after it printed the result. */
  case ReporterFailure extends CompletionScenario("completion-throws")
  case ReporterFailureInterrupt extends CompletionScenario("completion-throws-int")
  case ReporterFailureTerminate extends CompletionScenario("completion-throws-term")

  /** An early signal and no completion function. */
  case UnreportedInterrupt extends CompletionScenario("completion-default-int")
  case UnreportedTerminate extends CompletionScenario("completion-default-term")
end CompletionScenario

/** A program whose settings and log session come from `acme.toml` in its directory. */
enum ConfiguredScenario(val name: String) derives CanEqual:
  /** The argument `--help`. */
  case Help extends ConfiguredScenario("configured-help")

  /** No argument, for a file that the program must refuse. */
  case Bad extends ConfiguredScenario("configured-bad")

  /** The argument `--log-level Debug`, and one event of that level. */
  case CommandLine extends ConfiguredScenario("configured-cli")

  /** A signal from the reader of a parent while the command runs. */
  case Signal extends ConfiguredScenario("configured-signal")

/** What an owner of the file set `acme` does after its first record. */
enum OwnerMode(val name: String) derives CanEqual:
  /** Write records until somebody ends the process. */
  case Hold extends OwnerMode("hold")

  /** Let a second session of this process try the file set, and then do the same as `Hold`. */
  case Contest extends OwnerMode("contest")

  /** Close the session. */
  case Once extends OwnerMode("once")

/** One run of the program, as its arguments say it. */
enum Program derives CanEqual:
  case Show(scenario: Scenario, directory: LogDirectory)
  case Host(scenario: HostScenario, directory: LogDirectory)
  case Complete(scenario: CompletionScenario, directory: LogDirectory)

  case Configure(scenario: ConfiguredScenario, directory: LogDirectory)

  /** Write `message` as the first record, and print how that went. */
  case Own(mode: OwnerMode, directory: LogDirectory, message: String)

  /** The arguments that `Program.parse` reads as this program. */
  def arguments: Vector[String] = this match
    case Show(scenario, directory) => Vector(scenario.name, directory.value)
    case Host(scenario, directory) => Vector(scenario.name, directory.value)
    case Complete(scenario, directory) => Vector(scenario.name, directory.value)
    case Configure(scenario, directory) => Vector(scenario.name, directory.value)
    case Own(mode, directory, message) => Vector(mode.name, directory.value, message)
end Program

object Program:
  /** Why arguments are no program. */
  enum Invalid derives CanEqual:
    case Shape
    case Directory(text: String)

  private def directory(text: String): Result[Invalid, LogDirectory] =
    AbsolutePath
      .parse(text)
      .mapFailure(_ => Invalid.Directory(text))
      .flatMap(path => LogDirectory.fromAbsolute(path).mapFailure(_ => Invalid.Directory(text)))

  /** The programs that need a log directory only, by name. */
  private val inDirectory: Map[String, LogDirectory => Program] =
    (Scenario.values.map(s => s.name -> (Show(s, _: LogDirectory))) ++
      HostScenario.values.map(s => s.name -> (Host(s, _: LogDirectory))) ++
      CompletionScenario.values.map(s => s.name -> (Complete(s, _: LogDirectory))) ++
      ConfiguredScenario.values.map(s => s.name -> (Configure(s, _: LogDirectory)))).toMap

  def parse(arguments: Vector[String]): Result[Invalid, Program] = arguments match
    case Vector(name, path) =>
      inDirectory.get(name) match
        case Some(program) => directory(path).map(program)
        case None => Result.fail(Invalid.Shape)
    case Vector(name, path, message) =>
      OwnerMode.values.find(_.name == name) match
        case Some(mode) => directory(path).map(Own(mode, _, message))
        case None => Result.fail(Invalid.Shape)
    case _ => Result.fail(Invalid.Shape)
end Program
