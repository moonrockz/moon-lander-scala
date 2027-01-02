package moonrockz.lander.programs

import kyo.*
import moonrockz.lander.hosting.{ProcessSignals, SignalKind, SignalProbe, SignalSource}
import moonrockz.lander.logging.{ConsoleIo, FileIo, LogDirectory, NodeConsole, NodeFiles}
import moonrockz.lander.testkit.must
import scala.scalajs.js

/** The log programs as a process of Node.js. */
object LogProgram:
  private object Node extends Machine[LogDirectory]:
    def console: ConsoleIo = NodeConsole.consoleIo
    def files: FileIo[LogDirectory] = NodeFiles.fileIo()
    def locate(directory: LogDirectory): LogDirectory = directory

    // A loop on the main thread keeps Node.js from its signals. In a worker, the parent has the
    // listeners and puts the number of the signal into shared memory, which a loop can read.
    def signals: SignalSource =
      if isMainThread then SignalSource.Installed(ProcessSignals.platform)
      else SignalSource.External(ParentSignal)

    // The output of a worker goes through the event loop of its parent, and a message does not
    // wait for the event loop of the worker.
    override def ready: Unit < Async =
      if isMainThread then super.ready
      else
        Sync.defer {
          val _ = threads.parentPort.postMessage("ready")
        }
  end Node

  private val threads = js.Dynamic.global.require("node:worker_threads")
  private def isMainThread: Boolean = threads.isMainThread.asInstanceOf[Boolean]

  /** The signal that the parent of this worker wrote: 1 for SIGINT and 2 for SIGTERM. */
  private object ParentSignal extends SignalProbe:
    def read: Option[SignalKind] < Sync = Sync.defer {
      js.Dynamic.global.Atomics
        .exchange(threads.workerData.signal, 0, 0)
        .asInstanceOf[Int] match
        case 1 => Some(SignalKind.Interrupt)
        case 2 => Some(SignalKind.Terminate)
        case _ => None
    }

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
