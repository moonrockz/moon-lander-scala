package moonrockz.lander.logging

import kyo.test.*
import scala.compiletime.testing.typeChecks

/** The pinned scenarios about what `moon-lander-logging-sinks` brings to a program. The compiler
  * answers them: a name that the module does not bring does not compile here.
  */
class SinksTargetParityTest extends Test[Any]:
  "R640 The module of the log on each target" - {
    "Standalone sinks do not import the application host" in {
      assert(typeChecks("Session.open(Vector.empty)"))
      assert(typeChecks("ConsoleOutput.destination(ConsoleSettings(), ???)"))
      assert(typeChecks("FileOutput.destination[String](???, ???)"))
      assert(!typeChecks("moonrockz.lander.hosting.Host"))
      assert(!typeChecks("moonrockz.lander.hosting.ExitCode"))
      assert(!typeChecks("moonrockz.lander.hosting.logging.LoggedHost"))
      assert(!typeChecks("moonrockz.lander.JvmLogging"))
      assert(!typeChecks("moonrockz.lander.config.DecodePath.root"))
      assert(!typeChecks("moonrockz.lander.logging.LoggingConfig"))
    }

    "Portable settings and explicit runtime target limits" in {
      assert(typeChecks("LoggingSettings.standard[LogDirectory]"))
      assert(typeChecks("(report: Delivery) => report.messages"))
      // The console and the files of a runtime compile only on the target of that runtime.
      val jvm = (typeChecks("JvmConsole.consoleIo"), typeChecks("JvmFiles.fileIo()"))
      val node = (typeChecks("NodeConsole.consoleIo"), typeChecks("NodeFiles.fileIo()"))
      val native = (typeChecks("NativeConsole.consoleIo"), typeChecks("NativeFiles.fileIo()"))
      val (onJvm, onNode, onNative) = System.getProperty("java.vm.name") match
        case "Scala.js" => (false, true, false)
        case "Scala Native" => (false, false, true)
        case _ => (true, false, false)
      assert(jvm == (onJvm, onJvm))
      assert(node == (onNode, onNode) && native == (onNative, onNative))
    }
  }
end SinksTargetParityTest
