package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.Instant
import moonrockz.lander.TomlConfig
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.logging.*

final class BrowserSteps extends ScalaDsl with EN:
  final private case class Server(port: Int)
  private var settings = Vector.empty[Bound[Server]]

  When("I bind hosted Acme settings with and without the supplied port") { () =>
    val app = AppName.parse("acme").getOrElse(sys.error("bad app"))
    val binding = Binding[Server](KeyPath.parse("server").getOrElse(sys.error("bad path")))
    val file = TomlConfig.parseDocument("[server]\nport=8080\n")
    settings = Vector(Map("ACME_SERVER__PORT" -> "9090"), Map.empty[String, String]).map { env =>
      val input = Inputs(app, Map.empty, Selection.ExplicitFile("/defaults/acme.toml"), file, env)
      Config
        .section(input, binding.path)
        .flatMap(node => binding.bind(node))
        .getOrElse(sys.error("Acme binding failed"))
    }
  }
  Then("the page observes {int} from {string} and {int} from {string}") {
    (overridePort: Int, variable: String, defaultPort: Int, path: String) =>
      assert(settings.map(_.value.port) == Vector(overridePort, defaultPort))
      assert(
        settings.map(_.origins.values.toVector) == Vector(
          Vector(Origin.Environment(variable)),
          Vector(Origin.File(path))
        )
      )
  }
  Then("the console payload exposes only the numeric setting count") { () =>
    settings.foreach { bound =>
      val event = LogEvent.bind(
        Level.Information,
        None,
        "Loaded {Count} settings",
        Seq(Arg(bound.origins.size))
      )
      val (text, data) =
        ConsolePayload.split(ConsolePayload.render(LogRecord(1, Instant.Epoch, event)))
      assert(text.endsWith("Loaded 1 settings") && !text.contains(bound.value.port.toString))
      assert(data.contains("""{"Count":1}"""))
    }
  }
end BrowserSteps
