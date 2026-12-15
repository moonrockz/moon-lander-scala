package moonrockz.lander.config.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.collection.immutable.VectorMap

/** Extend with a provider to run the text configuration contract on any target. */
abstract class ConfigContract extends Test[Any]:
  def provider: ConfigProvider

  private val app = AppName.parse("my-tool").getOrElse(sys.error("app"))
  private val nameKey = KeyPath.parse("greeting.name").getOrElse(sys.error("name"))
  private val title = KeyPath.parse("greeting.first_name").getOrElse(sys.error("title"))
  private val defaults = Map(nameKey -> "world", title -> "Sam")
  private val file = Map("greeting" -> Value.Table(Map("name" -> Value.Text("Grace"))))
  private val variable = "MY_TOOL_GREETING__NAME"
  private val parent = "MY_TOOL_GREETING"

  private def load(env: Map[String, String]): Config =
    provider.resolve(Inputs(app, defaults, env = env)).getOrElse(sys.error("load"))

  "R1/R2/R4 File overrides only the supplied field" in {
    val input = Inputs(app, defaults, file = Result.succeed(file))
    val config = provider.resolve(input).getOrElse(sys.error("file"))
    assert(config.text(nameKey) == Result.succeed(Located("Grace", Origin.File("my-tool.toml"))))
    assert(config.text(title) == Result.succeed(Located("Sam", Origin.Defaults)))
    assert(config.text(nameKey).map(_.origin.source) == Result.succeed("my-tool.toml"))
    assert(config.text(title).map(_.origin.source) == Result.succeed("defaults"))
  }

  "R1 Missing explicit or invalid implicit input fails before overrides" in {
    val input = Inputs(app, defaults, env = Map(variable -> "Ada"))
    val explicit = input.copy(selection = Selection.ExplicitFile("other.toml"))
    assert(
      provider.resolve(explicit) == Result.fail(ConfigError.File("other.toml", FileProblem.Missing))
    )
    for problem <- FileProblem.values if problem != FileProblem.Missing do
      assert(
        provider.resolve(input.copy(file = Result.fail(problem))) ==
          Result.fail(ConfigError.File("my-tool.toml", problem))
      )
  }

  "R3 Normalized paths, unrelated variables and invalid segments" in {
    val raw = "my_tool___GREETING__FIRST_NAME"
    val config = load(Map(raw -> "Ada", "OTHER_GREETING__NAME" -> "Eve"))
    assert(config.text(title) == Result.succeed(Located("Ada", Origin.Environment(raw))))
    assert(config.text(nameKey) == Result.succeed(Located("world", Origin.Defaults)))
    assert(config.text(title).map(_.origin.source) == Result.succeed("environment"))
    val invalid = "MY_TOOL_GREETING____NAME"
    assert(
      provider.resolve(Inputs(app, defaults, env = Map(invalid -> "secret"))) ==
        Result.fail(ConfigError.InvalidVariable(invalid))
    )
  }

  "R8 Objects preserve siblings and scalar or array parents clear descendants" in {
    val sibling = "MY_TOOL_GREETING__FIRST_NAME"
    val entries = Vector(variable -> "Ada", sibling -> "Dr", parent -> """{"name":"Grace"}""")
    for order <- entries.permutations do
      val config = load(VectorMap.from(order))
      assert(config.text(nameKey) == Result.succeed(Located("Grace", Origin.Environment(parent))))
      assert(config.text(title) == Result.succeed(Located("Dr", Origin.Environment(sibling))))
    for raw <- List("plain", "[]") do
      assert(
        load(Map(variable -> "Ada", parent -> raw)).text(nameKey) == Result.fail(
          ConfigError.Missing(nameKey)
        )
      )
  }

  "R9 Preserve text exactly and classify non-text values without coercion" in {
    for raw <- List(" []", "[not json", "9223372036854775808", "1.5", "", "true ") do
      assert(
        load(Map(variable -> raw)).text(nameKey) == Result.succeed(
          Located(raw, Origin.Environment(variable))
        )
      )
    for (raw, value) <- List(
        "TRUE" -> Value.Bool,
        "+003" -> Value.Integer,
        "-9223372036854775808" -> Value.Integer,
        "[]" -> Value.Array
      )
    do
      val config = load(Map(variable -> raw))
      assert(config.lookup(nameKey).exists(_.value == value))
      assert(
        config.text(nameKey) == Result.fail(
          ConfigError.WrongType(nameKey, Origin.Environment(variable))
        )
      )
  }
end ConfigContract
