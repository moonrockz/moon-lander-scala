package moonrockz.lander

import java.nio.file.Path
import kyo.Result
import moonrockz.lander.config.{ConfigError, ConfigNode, DecodeError, DecodePath}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.*
import scala.util.Try

/** The logging settings and the destinations of the JVM launcher. A program without the host uses
  * `JvmConsole` and `JvmFiles` of `moon-lander-logging-sinks`.
  */
object JvmLogging:
  /** Bind the logging section for the JVM. A relative directory resolves below `base` with the
    * portable rules of `LogDirectory`, and each directory becomes a `Path`. A directory that is not
    * absolute on this platform fails at its `directory` key: a drive form on a POSIX platform, or a
    * POSIX form with no drive on Windows.
    */
  def bind(
      section: Option[ConfigNode],
      base: Path,
      path: DecodePath = LoggingConfig.defaultPath,
      defaults: LoggingSettings[Path] = LoggingSettings.standard[Path],
      unknown: UnknownKeys = UnknownKeys.Reject
  ): Result[ConfigError, LoggingSettings[Path]] =
    AbsolutePath.parse(base.toAbsolutePath.toString) match
      case Result.Success(root) =>
        LoggingConfig.bind(section, root, path, defaults, unknown)(directory =>
          Try(Path.of(directory.value)).toOption.filter(_.isAbsolute)
        )
      case _ =>
        Result.fail(
          ConfigError.DecodeAt(
            path,
            DecodeError("the base directory is not an absolute path"),
            Vector.empty
          )
        )

  /** The destinations of `settings` on the console and the file system of the JVM.
    *
    * @param machine
    *   true when the program writes machine output, which leaves out a console on standard error
    */
  def outputs(settings: LoggingSettings[Path], machine: Boolean): Vector[Destination] =
    val shown = settings.withConsole(
      settings.console.filterNot(c => machine && c.stream == Stream.Stderr)
    )
    LoggingOutputs.of(shown, consoleIo, () => fileIo())

  /** The console of the JVM: `System.out` and `System.err` at the time of each write. */
  val consoleIo: ConsoleIo = JvmConsole.consoleIo

  /** The destination of one file set: the portable file writer on the file system of the JVM. */
  def file(settings: FileSettings[Path]): Destination =
    FileOutput.destination(settings, fileIo())

  /** A new file system port of the JVM. The value remembers the directory that it verified, so one
    * value serves one writer: it refuses a second log directory, and a second ownership while it
    * has one.
    */
  def fileIo(): FileIo[Path] = JvmFiles.fileIo()
end JvmLogging
