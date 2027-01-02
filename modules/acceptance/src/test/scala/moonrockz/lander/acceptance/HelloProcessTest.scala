package moonrockz.lander.acceptance

import java.nio.file.Files
import kyo.*
import kyo.test.*
import moonrockz.lander.Launcher
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.CommandError
import moonrockz.lander.testkit.must

/** Test-only application that exercises the same interpreter and exit mapping as hello. */
object FailingCommand:
  def main(args: Array[String]): Unit =
    val app = must(AppName.parse("test"))
    val key = must(KeyPath.parse("message"))
    val status =
      Launcher.run[String](app, Vector.empty)(_ => Bound("sentinel", Map(key -> Origin.Defaults))) {
        value =>
          if args.toVector == Vector("throw") then
            Sync.defer(throw new IllegalStateException(value))
          else Abort.fail(CommandError.Failed)
      }
    sys.exit(status)

class HelloProcessTest extends Test[Any]:
  private val newline = java.lang.System.lineSeparator()
  private val trace = Map("MOON_LANDER_TRACE" -> "1")

  "R6 Preserve UTF-8 text when the process has a C locale" in
    HelloProcess.inDirectory { dir =>
      Files.writeString(dir.resolve("hello.toml"), "greeting.name = '🌙'")
      val result = HelloProcess(dir, env = Map("LC_ALL" -> "C", "LANG" -> "C"))
      assert(result == Output(0, s"Hello, 🌙!$newline", ""))
    }

  "R6 Failed commands emit terminal events exactly once and never print the exception" in
    HelloProcess.inDirectory { dir =>
      for mode <- List("abort", "throw") do
        val result =
          HelloProcess(dir, Vector(mode), trace, "moonrockz.lander.acceptance.FailingCommand")
        assert(result.status == 1)
        assert(result.out.isEmpty)
        assert(
          result.err.linesIterator.toVector == Vector(
            "test message defaults",
            "test Started",
            "test Stopping",
            "test Stopped",
            "Command failed"
          )
        )
    }
  "R1/R2/R7 Retry in the same directory, then override the selected file" in
    HelloProcess.inDirectory { dir =>
      val args = Vector("--config", "other.toml")
      Files.writeString(dir.resolve("hello.toml"), "greeting.name = 'unused'")
      val missing = HelloProcess(dir, args, trace)
      assert(missing == Output(2, "", s"Configuration file other.toml (Missing)$newline"))
      val file = dir.resolve("other.toml")
      Files.writeString(file, "[greeting]\nname = 'Grace'")
      assert(HelloProcess(dir, args) == Output(0, s"Hello, Grace!$newline", ""))
      val env = trace.updated("HELLO_GREETING__NAME", "Ada")
      val result = HelloProcess(dir, Vector("--config=other.toml"), env)
      assert(result.status == 0 && result.out == s"Hello, Ada!$newline")
      assert(
        result.err.linesIterator.toVector == Vector(
          "hello greeting.name environment HELLO_GREETING__NAME",
          "hello Started",
          "hello Stopping",
          "hello Stopped"
        )
      )
      Files.writeString(file, "")
      assert(HelloProcess(dir, args) == Output(0, s"Hello, world!$newline", ""))
    }
  "R4/R5 A bad file cannot override help or leak a value on error" in
    HelloProcess.inDirectory { dir =>
      val file = dir.resolve("hello.toml")
      Files.writeString(file, "greeting.name = 'sentinel")
      val help = HelloProcess(dir, Vector("--help"), trace)
      assert(help.status == 0 && help.out.startsWith("Usage: hello") && help.err.isEmpty)
      val missing = "error: a value is required for '--config' but none was supplied\n\n"
      assert(HelloProcess(dir, Vector("--config"), trace) == Output(2, "", missing + help.out))
      val broken = HelloProcess(dir, env = trace.updated("HELLO_GREETING__NAME", "Ada"))
      assert(broken == Output(2, "", s"Configuration file hello.toml (InvalidToml)$newline"))
      Files.writeString(file, "greeting.name = 82461")
      val typed = HelloProcess(dir, env = trace)
      assert(
        typed == Output(2, "", s"Expected text for greeting.name from file hello.toml$newline")
      )
    }
end HelloProcessTest
