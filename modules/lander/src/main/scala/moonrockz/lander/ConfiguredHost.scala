package moonrockz.lander

import java.nio.file.Path
import kyo.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.hosting.logging.HostLog
import moonrockz.lander.logging.{Destination, LoggingSettings}

type Configured[A] = moonrockz.lander.hosting.logging.Configured[A, Path]
val Configured: moonrockz.lander.hosting.logging.Configured.type =
  moonrockz.lander.hosting.logging.Configured

/** The program that the factory of `ConfiguredHost.run` builds. */
type Child[S] = moonrockz.lander.hosting.logging.Child[S]
val Child: moonrockz.lander.hosting.logging.Child.type = moonrockz.lander.hosting.logging.Child

/** What the factory of `ConfiguredHost.run` gets. */
type Startup[A] = moonrockz.lander.hosting.logging.Startup[A]

/** Receives the result of a run and the final report of its log session. A run that ended before it
  * opened a session has no report.
  */
type ConfiguredComplete = moonrockz.lander.hosting.logging.ConfiguredComplete

/** JVM selection and reporting for a child whose process belongs to the caller. The run is the one
  * of `moonrockz.lander.hosting.logging.ConfiguredHost`, with the files and the environment of the
  * JVM.
  */
object ConfiguredHost:
  /** @param env
    *   the environment variables, for the configuration and for the options that name one
    * @param line
    *   the options and commands of the program
    */
  def run[A, S](
      app: AppName,
      args: Vector[String],
      base: Path,
      discovery: DiscoveryOptions,
      env: Map[String, String] = sys.env,
      source: SignalSource = SignalSource.Quiet,
      finalizeRun: Finalize = code => code,
      complete: ConfiguredComplete = (_, _, _) => (),
      destinations: LoggingSettings[Path] => Vector[Destination] = settings =>
        JvmLogging.outputs(settings, Reports.machine),
      line: CommandLine = CommandLine.standard
  )(bind: LayeredSnapshot => Result[ConfigError, Configured[A]])(
      factory: Startup[A] => Result[Fault, Child[S]]
  ): RunResult < Async =
    val trace = !Reports.machine && env.get("MOON_LANDER_TRACE").contains("1")
    moonrockz.lander.hosting.logging.ConfiguredHost.run[A, Path, S](
      app,
      Invocation(args, env),
      discovery,
      JvmLogging.consoleIo,
      line,
      Reports.format,
      source,
      event => Launcher.trace(trace, event),
      finalizeRun,
      complete
    )(options => Sync.defer(Abort.get(TomlConfig.discover(base, app, options, env).flatMap(bind))))(
      settings =>
        HostLog(
          destinations(settings),
          JvmLogging.consoleIo,
          Reports.format,
          settings.rules,
          settings.limits
        )
    )(startup => Abort.get(factory(startup)))
  end run
end ConfiguredHost
