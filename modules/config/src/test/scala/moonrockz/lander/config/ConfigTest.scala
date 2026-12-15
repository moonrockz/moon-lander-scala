package moonrockz.lander.config

import kyo.Result
import kyo.test.*

class ConfigTest extends Test[Any]:
  "R1 Default origin" in {
    val key = KeyPath.parse("greeting.name").getOrElse(fail("key"))
    val config = Config.defaults(Map(key -> "world"))
    assert(config.text(key) == Result.succeed(Located("world", Origin.Defaults)))
  }

  "R4 Bind after resolution and report only metadata for invalid winners" in {
    val key = KeyPath.parse("name").getOrElse(fail("key"))
    val app = moonrockz.lander.core.AppName.parse("hello").getOrElse(fail("app"))
    val base =
      Inputs(app, Map(key -> "sentinel"), file = Result.succeed(Map("name" -> Value.Integer)))
    val invalid = Config.resolve(base).flatMap(_.text(key))
    val expected = ConfigError.WrongType(key, Origin.File("hello.toml"))
    assert(invalid == Result.fail(expected))
    assert(!expected.message.contains("sentinel"))
    val recovered = Config.resolve(base.copy(env = Map("HELLO_NAME" -> "Ada"))).flatMap(_.text(key))
    assert(recovered == Result.succeed(Located("Ada", Origin.Environment("HELLO_NAME"))))
    assert(Config.defaults(Map.empty).text(key) == Result.fail(ConfigError.Missing(key)))
  }
end ConfigTest
