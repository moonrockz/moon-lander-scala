package moonrockz.lander.programs

import kyo.*
import moonrockz.lander.logging.{ConsoleIo, FileIo, LogDirectory, NodeConsole, NodeFiles}
import moonrockz.lander.testkit.must
import scala.scalajs.js

/** The log programs as a process of Node.js. */
object LogProgram:
  private object Node extends Machine[LogDirectory]:
    def console: ConsoleIo = NodeConsole.consoleIo
    def files: FileIo[LogDirectory] = NodeFiles.fileIo()
    def locate(directory: LogDirectory): LogDirectory = directory

  // Node.js gives the arguments of a program in `process.argv` and not to `main`.
  def main(@scala.annotation.unused none: Array[String]): Unit =
    import AllowUnsafe.embrace.danger
    val process = js.Dynamic.global.process
    val arguments = process.argv.asInstanceOf[js.Array[String]].toVector.drop(2)
    // The process ends by itself, with this code, when its last write is done.
    val run = LogPrograms(Node)
      .run(must(Program.parse(arguments)))
      .map(code => Sync.defer(process.exitCode = code.value))
    Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(run)).unsafe.onComplete {
      case Result.Success(_) => ()
      case failed =>
        process.exitCode = 1
        val _ = process.stderr.write(s"$failed\n")
    }
end LogProgram
