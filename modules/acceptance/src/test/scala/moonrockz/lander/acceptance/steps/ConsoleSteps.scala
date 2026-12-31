package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets.UTF_8
import kyo.*
import moonrockz.lander.JvmLogging
import moonrockz.lander.logging.{Arg, ConsoleOutput, ConsoleSettings, Session}

final class ConsoleSteps extends ScalaDsl with EN:
  private val stdout = new ByteArrayOutputStream
  private val stderr = new ByteArrayOutputStream

  private def program(printed: String, value: String): Unit =
    import kyo.AllowUnsafe.embrace.danger
    val out = new PrintStream(stdout, true, UTF_8)
    val io = JvmLogging.consoleIo(out, new PrintStream(stderr, true, UTF_8))
    val run = Scope.run {
      for
        session <- Session.open(Vector(ConsoleOutput.destination(ConsoleSettings(), io)))
        _ <- Sync.defer(out.print(printed))
        _ <- session.logger.category("app").warn("Not found: {File}", Arg(value))
        report <- session.close
      yield assert(report.successful)
    }
    val _ = Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(run).map(_.block(30.seconds))).getOrThrow

  When("a program prints {string} and logs a warning with the value {string}") {
    (printed: String, value: String) => program(printed, value)
  }

  When("a program prints {string} and logs a warning with a value that clears the screen") {
    (printed: String) => program(printed, "\u001b[2J")
  }

  Then("the standard output of the program is {string}") { (text: String) =>
    assert(stdout.toString(UTF_8) == text)
  }

  // The feature gives the text without the escapes of a Gherkin string.
  Then("^its standard error ends with \"(.*)\"$") { (text: String) =>
    assert(stderr.toString(UTF_8).endsWith(text + "\n"), stderr.toString(UTF_8))
  }
end ConsoleSteps
