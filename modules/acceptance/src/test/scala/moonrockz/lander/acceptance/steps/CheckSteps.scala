package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import java.nio.file.Files
import moonrockz.lander.acceptance.{HelloProcess, Output}

final class CheckSteps extends ScalaDsl with EN:
  private var checks = Vector.empty[Output]

  When("I check server settings with and without a port override") { () =>
    checks = HelloProcess.inDirectory { dir =>
      def run() =
        HelloProcess(dir, env = Map("MOON_LANDER_TRACE" -> "1"), main = "moonrockz.lander.Check")
      val first = run()
      Files.writeString(dir.resolve("check.toml"), "[server]\nport = 8081\n")
      Vector(first, run())
    }
  }

  Then("both checks succeed with the expected port sources") { () =>
    assert(checks.size == 2)
    checks.zip(Vector("binding-default", "file check.toml")).foreach { (check, source) =>
      assert(
        check.status == 0 && check.out.linesIterator.toVector == Vector("Server settings valid"),
        check
      )
      val trace = check.err.linesIterator.toVector
      assert(trace.contains(s"check server.port $source"), trace)
      assert(trace.takeRight(3) == Vector("check Started", "check Stopping", "check Stopped"))
    }
  }

  final private case class Settings(shutdownTimeout: moonrockz.lander.core.TimeLimit, count: Long)
  import moonrockz.lander.config.*
  private val codec = ConfigCodec
    .derived[Settings]
    .aliased(Map("shutdownTimeout" -> "shutdown_timeout"))
    .getOrElse(sys.error("alias"))
  private var encoded = Option.empty[ConfigValue]
  When("I encode settings with a compound deadline and a large counter") { () =>
    val input = ConfigValue.Record(
      Map(
        "shutdown_timeout" -> ConfigValue.Text("1m 30s"),
        "count" -> ConfigValue.Whole(9007199254740993L)
      )
    )
    encoded =
      Some(codec.encode(codec.decode(ConfigNode.fromValue(input)).getOrElse(sys.error("decode"))))
  }
  Then("decoding preserves the deadline and the exact counter") { () =>
    val value = codec
      .decode(ConfigNode.fromValue(encoded.getOrElse(sys.error("missing value"))))
      .getOrElse(sys.error("read"))
    assert(value.shutdownTimeout.millis == 90000 && value.count == 9007199254740993L)
  }
end CheckSteps
