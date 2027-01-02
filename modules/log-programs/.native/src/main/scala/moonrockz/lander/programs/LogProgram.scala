package moonrockz.lander.programs

import kyo.*
import moonrockz.lander.hosting.{ProcessSignals, SignalSource}
import moonrockz.lander.logging.{ConsoleIo, FileIo, LogDirectory, NativeConsole, NativeFiles}
import moonrockz.lander.testkit.must

/** The log programs as a process of Scala Native. */
object LogProgram:
  private object Native extends Machine[LogDirectory]:
    def console: ConsoleIo = NativeConsole.consoleIo
    def files: FileIo[LogDirectory] = NativeFiles.fileIo()
    def locate(directory: LogDirectory): LogDirectory = directory
    def signals: SignalSource = SignalSource.Installed(ProcessSignals.platform)

  def main(arguments: Array[String]): Unit =
    import AllowUnsafe.embrace.danger
    val run = LogPrograms(Native).run(must(Program.parse(arguments.toVector)))
    val code = Sync.Unsafe
      .evalOrThrow(Fiber.initUnscoped(run).map(_.block(Duration.Infinity)))
      .getOrThrow
    sys.exit(code.value)
