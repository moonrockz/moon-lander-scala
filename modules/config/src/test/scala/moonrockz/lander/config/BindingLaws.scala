package moonrockz.lander.config

import kyo.Result
import kyo.test.prop.*
import moonrockz.lander.core.AppName
import scala.collection.immutable.VectorMap

class BindingLaws extends PropertyTest[Any]:
  final private case class Settings(port: Int, active: Boolean, name: String)
  private val app = AppName.parse("check").getOrElse(sys.error("app"))
  private def path(key: String) = KeyPath.parse(key).getOrElse(sys.error("key"))
  private val binding = Binding[Settings](path("server"))
  "R10–12 Rebinding preserves the default, snapshot and winner across permutations" -
    forAll(Gen.int) { n =>
      val default = Settings(8080, true, "unchanged")
      val entries = Vector(
        "CHECK_SERVER" -> s"""{"port":$n}""",
        "CHECK_SERVER__PORT" -> "42",
        "CHECK_SERVER__ACTIVE" -> "false"
      )
      val expected = Bound(
        Settings(n, false, "unchanged"),
        Map(
          path("server.port") -> Origin.Environment("CHECK_SERVER"),
          path("server.active") -> Origin.Environment("CHECK_SERVER__ACTIVE"),
          path("server.name") -> Origin.BindingDefault
        )
      )
      for order <- entries.permutations do
        val inputs = Inputs(app, Map.empty, env = VectorMap.from(order))
        val section = Config.section(inputs, binding.path).getOrElse(sys.error("snapshot"))
        assert(binding.bind(section, Some(default)) == Result.succeed(expected))
        assert(binding.bind(section, Some(default)) == Result.succeed(expected))
        assert(
          binding.bind(None, Some(default)).map(_.value) == Result.succeed(
            Settings(8080, true, "unchanged")
          )
        )
    }
end BindingLaws
