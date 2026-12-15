package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.Result
import moonrockz.lander.TomlConfig
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.collection.immutable.VectorMap

final class ConfigSteps extends ScalaDsl with EN:
  private val nameKey = KeyPath.parse("greeting.name").getOrElse(sys.error("name"))
  private val title = KeyPath.parse("greeting.title").getOrElse(sys.error("title"))
  private val base = Inputs(
    AppName.parse("hello").getOrElse(sys.error("app")),
    Map(nameKey -> "world", title -> "Dr")
  )
  private val file = TomlConfig.parse("[greeting]\nname = \"Grace\"")
  private val explicit = Selection.ExplicitFile("other.toml")
  private var result = Option.empty[Result[ConfigError, Config]]
  private def resolve(input: Inputs): Unit = result = Some(Config.resolve(input))
  private def config =
    result.flatMap(_.toEither.toOption).getOrElse(sys.error("expected configuration"))

  When("I resolve the default greeting")(() => resolve(base))
  When("I resolve the project greeting")(() => resolve(base.copy(file = file)))
  When("I override the selected greeting with {string}") { (value: String) =>
    resolve(
      base.copy(file = file, selection = explicit, env = Map("HELLO_GREETING__NAME" -> value))
    )
  }
  When("I select a missing greeting file")(() => resolve(base.copy(selection = explicit)))
  When("I merge greeting variables in {string} order") { (order: String) =>
    val entries = Vector(
      "HELLO_GREETING" -> """{"name":"Grace"}""",
      "HELLO_GREETING__NAME" -> "Ada",
      "HELLO_GREETING__TITLE" -> "Dr"
    )
    resolve(base.copy(env = VectorMap.from(if order == "parent-first" then entries
    else entries.reverse)))
  }
  When("I replace the greeting with a scalar") { () =>
    resolve(base.copy(env = Map("HELLO_GREETING__NAME" -> "Ada", "HELLO_GREETING" -> "plain")))
  }

  private def check(key: KeyPath, value: String, source: String): Unit =
    val origin = source match
      case "defaults" => Origin.Defaults
      case "hello.toml" => Origin.File(source)
      case variable => Origin.Environment(variable)
    assert(config.text(key) == Result.succeed(Located(value, origin)))

  Then("the chosen name is {string} from {string}") { (text: String, source: String) =>
    check(nameKey, text, source)
  }
  Then("the chosen title is {string} from {string}") { (text: String, source: String) =>
    check(title, text, source)
  }
  Then("configuration fails with missing file {string}") { (path: String) =>
    assert(result.contains(Result.fail(ConfigError.File(path, FileProblem.Missing))))
  }
  Then("the chosen name is an array") { () =>
    assert(config.lookup(nameKey).exists(_.value == Value.Array))
  }
  Then("the configured name is absent")(() => assert(config.lookup(nameKey).isEmpty))
end ConfigSteps
