package moonrockz.lander.programs

import java.nio.file.Path
import kyo.*
import moonrockz.lander.JvmLogging
import moonrockz.lander.hosting.{ProcessSignals, SignalSource}
import moonrockz.lander.logging.{ConsoleIo, FileIo, LogDirectory}
import moonrockz.lander.testkit.must

/** The log programs as a process of the JVM. */
object LogProgram:
  private object Jvm extends Machine[Path]:
    def console: ConsoleIo = JvmLogging.consoleIo
    def files: FileIo[Path] = JvmLogging.fileIo()
    def locate(directory: LogDirectory): Path = Path.of(directory.value)
    def signals: SignalSource = SignalSource.Installed(ProcessSignals.platform)

  def main(arguments: Array[String]): Unit =
    import AllowUnsafe.embrace.danger
    val run = LogPrograms(Jvm).run(must(Program.parse(arguments.toVector)))
    val code = Sync.Unsafe
      .evalOrThrow(Fiber.initUnscoped(run).map(_.block(Duration.Infinity)))
      .getOrThrow
    sys.exit(code.value)
