package moonrockz.lander

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*

class CheckTest extends Test[Any]:
  "R14 Port boundaries, worker limits and independent errors" in {
    def read(port: Int, min: Int, max: Int) =
      Check.settings(
        TomlConfig.parseTyped(s"[server]\nport=$port\nmin_workers=$min\nmax_workers=$max"),
        Map.empty
      )
    for port <- List(1, 65535) do
      val value = read(port, 1, 1).getOrElse(fail("valid settings"))
      assert(value.value.port.value == port && value.value.workers.minimum == 1)
      assert(value.value.shutdownTimeout.millis == 30000)
    for port <- List(0, 65536) do assert(read(port, 1, 1).isFailure)
    for (min, max) <- List((-1, 1), (0, 1), (1, 0), (2, 1)) do assert(read(80, min, max).isFailure)
    assert(read(0, 8, 4) match
      case Result.Failure(ConfigError.Validation(first, Vector(second))) =>
        first.first.value.dotted == "server.port" && second.rest.map(_.value.dotted) == Vector(
          "server.max_workers"
        )
      case _ => false)
  }
  "R10 Exact TOML integers and checked binding" in {
    for n <- List(Long.MinValue, 9007199254740993L, Long.MaxValue) do
      assert(TomlConfig.parseTyped(s"x=$n") == Result.succeed(Map("x" -> Value.Whole(n))))
    for raw <- List("2147483648", "'8080'", "80.5", "true") do
      assert(Check.settings(TomlConfig.parseTyped(s"server.port=$raw"), Map.empty).isFailure)
  }
end CheckTest
