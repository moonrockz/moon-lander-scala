package moonrockz.lander.config

import kyo.Result
import kyo.test.prop.*
import moonrockz.lander.core.AppName
import scala.collection.immutable.VectorMap

class ConfigLaws extends PropertyTest[Any]:
  private val app = AppName.parse("hello").getOrElse(sys.error("app"))
  private val key = KeyPath.parse("greeting.name").getOrElse(sys.error("key"))

  "KeyPath round-trips segments and rejects an empty or malformed one" -
    forAll(Gen.int) { n =>
      val input = s"app.group_$n.name"
      assert(KeyPath.parse(input).map(_.dotted) == Result.succeed(input))
      for bad <- List("", ".name", "app..name", "app.", s"app.group $n") do
        assert(KeyPath.parse(bad).isFailure)
    }

  "R2/R8 Winning text and origin depend only on priority" -
    forAll(Gen.int) { seed =>
      val value = s"guest-$seed"
      val env =
        VectorMap("HELLO_GREETING__NAME" -> "Ada", "HELLO_GREETING" -> s"""{"name":"$value"}""")
      val base = Inputs(
        app,
        Map(key -> "world"),
        Selection.ExplicitFile("other.toml"),
        Result.succeed(Map("greeting" -> Value.Table(Map("name" -> Value.Text("Grace")))))
      )
      def winner(input: Inputs) = Config.resolve(input).flatMap(_.text(key))
      assert(winner(base) == Result.succeed(Located("Grace", Origin.File("other.toml"))))
      val result = winner(base.copy(env = env))
      assert(result == Result.succeed(Located(value, Origin.Environment("HELLO_GREETING"))))
      assert(result == winner(base.copy(env = VectorMap.from(env.toVector.reverse))))
    }
end ConfigLaws
