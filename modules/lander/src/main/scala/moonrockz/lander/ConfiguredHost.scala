package moonrockz.lander

import java.nio.file.Path
import kyo.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.hosting.logging.HostLog
import moonrockz.lander.logging.{Destination, LoggingSettings, Session}

type Configured[A] = moonrockz.lander.hosting.logging.Configured[A, Path]
val Configured: moonrockz.lander.hosting.logging.Configured.type =
  moonrockz.lander.hosting.logging.Configured

/** The program that the factory of `ConfiguredHost.run` builds. */
type Child[S] = moonrockz.lander.hosting.logging.Child[S]
val Child: moonrockz.lander.hosting.logging.Child.type = moonrockz.lander.hosting.logging.Child

/** Receives the result of a run and the final report of its log session. A run that ended before it
  * opened a session has no report.
  */
type ConfiguredComplete = moonrockz.lander.hosting.logging.ConfiguredComplete

/** JVM selection and reporting for a child whose process belongs to the caller. The run is the one
  * of `moonrockz.lander.hosting.logging.ConfiguredHost`, with the files and the environment of the
  * JVM.
  */
object ConfiguredHost:
  /** @param overrides
    *   the options of the application and the configuration key that each of them sets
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
      overrides: Map[OverrideOption, KeyPath] = Map.empty
  )(bind: LayeredSnapshot => Result[ConfigError, Configured[A]])(
      factory: (A, Session) => Result[Fault, Child[S]]
  ): RunResult < Async =
    val trace = !Reports.machine && env.get("MOON_LANDER_TRACE").contains("1")
    moonrockz.lander.hosting.logging.ConfiguredHost.run[A, Path, S](
      app,
      args,
      discovery,
      JvmLogging.consoleIo,
      overrides,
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
    )((settings, session) => Abort.get(factory(settings, session)))
  end run
end ConfiguredHost
