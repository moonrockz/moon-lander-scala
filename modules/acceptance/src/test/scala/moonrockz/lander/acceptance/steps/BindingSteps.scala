package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.Result
import moonrockz.lander.{Check, TomlConfig}
import moonrockz.lander.config.*
import moonrockz.lander.core.{AppName, TimeLimit}

final class BindingSteps extends ScalaDsl with EN:
  final private case class Ir(layout: String, strict_mode: Boolean)
  final private case class Port(port: Int)
  final private case class Deadline(shutdown_timeout: TimeLimit)
  private var input = Inputs(AppName.parse("check").getOrElse(sys.error("app")), Map.empty)
  private def key(name: String) = KeyPath.parse(name).getOrElse(sys.error("key"))
  private def section(name: String) = Config.section(input, key(name)).getOrElse(sys.error("load"))
  private val ir = Binding[Ir](key("ir"))

  When("I load typed settings {string} with {string}") { (file: String, mode: String) =>
    val env = mode match
      case "no override" => Map.empty[String, String]
      case "null port" => Map("CHECK_SERVER" -> """{"port":null}""")
      case "port b" => Map("CHECK_SERVER__PORT__B" -> "2")
      case "port a and b" => Map("CHECK_SERVER__PORT__B" -> "2", "CHECK_SERVER__PORT__A" -> "3")
      case "maximum four" => Map("CHECK_SERVER__MAX_WORKERS" -> "4")
      case _ => sys.error("unexpected fixture")
    input = input.copy(file = TomlConfig.parseTyped(file.replace('|', '\n')), env = env)
  }

  Then("the IR settings are tree and false") { () =>
    assert(ir.bind(section("ir")).map(_.value) == Result.succeed(Ir("tree", false)))
  }
  Then("the IR defaults tree and true become tree and false") { () =>
    assert(
      ir.bind(section("ir"), Some(Ir("tree", true))).map(_.value) == Result.succeed(
        Ir("tree", false)
      )
    )
  }
  Then("the port fails decoding from {string}") { (expected: String) =>
    Binding[Port](key("server")).bind(section("server")) match
      case Result.Failure(ConfigError.Decode(at, _, sources)) =>
        assert(at.dotted == "server.port")
        assert(
          sources
            .map {
              case Origin.File(path) => path
              case Origin.Environment(variable) => variable
              case other => sys.error(other.toString)
            }
            .mkString(",") == expected
        )
      case _ => sys.error("expected decode failure")
  }

  private def fromFile(name: String, value: Long): Unit =
    val node = section(name).getOrElse(sys.error("missing field"))
    assert(node.value == Value.Whole(value) && node.sources == Vector(Origin.File("check.toml")))

  Then("the port is 8081 and the minimum is 2 from the file") { () =>
    fromFile("server.port", 8081)
    fromFile("server.min_workers", 2)
  }
  Then("the port is absent and the minimum is 2 from the file") { () =>
    assert(section("server.port").isEmpty)
    fromFile("server.min_workers", 2)
  }
  Then("the bound shutdown timeout is 90000 milliseconds") { () =>
    assert(
      Binding[Deadline](key("server"))
        .bind(section("server"))
        .map(_.value.shutdown_timeout.millis) == Result.succeed(90000)
    )
  }
  Then("port and worker validation fails with all three sources") { () =>
    Check.settings(input.file, input.env) match
      case Result.Failure(ConfigError.Validation(port, Vector(workers))) =>
        val file = Origin.File("check.toml")
        assert(port.first == Located(key("server.port"), file) && port.rest.isEmpty)
        assert(workers.first == Located(key("server.min_workers"), file))
        assert(
          workers.rest == Vector(
            Located(key("server.max_workers"), Origin.Environment("CHECK_SERVER__MAX_WORKERS"))
          )
        )
      case _ => sys.error("expected two validation errors")
  }
end BindingSteps
