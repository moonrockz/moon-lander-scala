package moonrockz.lander.logging

import kyo.test.*
import scala.compiletime.testing.typeChecks

/** The pinned scenarios about what `moon-lander-logging` brings to a program. The compiler answers
  * them: a name that the module does not bring does not compile here.
  */
class TargetParityTest extends Test[Any]:
  "R640 The module of the log on each target" - {
    "A library imports only logging" in {
      assert(typeChecks("(log: Logger) => log.info(\"Loaded {Count}\", Arg(3))"))
      assert(typeChecks("Logger.memory"))
      assert(!typeChecks("moonrockz.lander.hosting.Host"))
      assert(!typeChecks("moonrockz.lander.tui.Program"))
    }

    "Standalone sinks do not import the application host" in {
      assert(typeChecks("Session.open(Vector.empty)"))
      assert(typeChecks("ConsoleOutput.destination(ConsoleSettings(), ???)"))
      assert(typeChecks("FileOutput.destination[String](???, ???)"))
      assert(!typeChecks("moonrockz.lander.hosting.Host"))
      assert(!typeChecks("moonrockz.lander.hosting.ExitCode"))
      assert(!typeChecks("moonrockz.lander.hosting.logging.LoggedHost"))
    }

    "Portable settings and explicit runtime target limits" in {
      assert(typeChecks("LoggingSettings.standard[LogDirectory]"))
      assert(typeChecks("(report: Delivery) => report.messages"))
      // The console and the files of a runtime compile only on the target of that runtime.
      val node = (typeChecks("NodeConsole.consoleIo"), typeChecks("NodeFiles.fileIo()"))
      val native = (typeChecks("NativeConsole.consoleIo"), typeChecks("NativeFiles.fileIo()"))
      val (onNode, onNative) = System.getProperty("java.vm.name") match
        case "Scala.js" => (true, false)
        case "Scala Native" => (false, true)
        case _ => (false, false)
      assert(node == (onNode, onNode) && native == (onNative, onNative))
    }
  }
end TargetParityTest
