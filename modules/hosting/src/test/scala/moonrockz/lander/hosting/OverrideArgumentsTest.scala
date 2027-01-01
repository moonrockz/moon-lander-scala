package moonrockz.lander.hosting

import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.testkit.must

class OverrideArgumentsTest extends Test[Any]:
  private val level = must(OverrideOption.parse("log-level"))
  private val port = must(OverrideOption.parse("port"))
  private val levelKey = must(KeyPath.parse("logging.level"))
  private val portKey = must(KeyPath.parse("server.port"))
  private val overrides = Map(level -> levelKey, port -> portKey)

  private def select(args: String*): Either[Exit, Vector[Override]] =
    Host.select(args.toVector, DiscoveryOptions(), overrides).map(_._1.overrides)

  "R626 each form of an option gives its key a text, in the order of the command line" in {
    val debug = Override(level, levelKey, "Debug")
    assert(select("--log-level", "Debug") == Right(Vector(debug)))
    assert(
      select("--port=-1", "--config", "x.toml", "--log-level=Debug") ==
        Right(Vector(Override(port, portKey, "-1"), debug))
    )
    assert(select("--log-level=") == Right(Vector(Override(level, levelKey, ""))))
    assert(select("--log-level=a=b") == Right(Vector(Override(level, levelKey, "a=b"))))
    assert(select() == Right(Vector.empty))
  }

  "R626 an option with no value, a second value or no declaration is wrong usage" in {
    for args <- Vector(
        Vector("--log-level"),
        Vector("--log-level", ""),
        Vector("--log-level", "--port", "1"),
        Vector("--log-level", "--port=1"),
        Vector("--log-level", "-1"),
        Vector("--log-level", "Debug", "--log-level", "Error"),
        Vector("--log-level=Debug", "--log-level=Debug"),
        Vector("--log-levels", "Debug"),
        Vector("log-level", "Debug")
      )
    do assert(select(args*) == Left(Exit.Usage), args.toString)
    assert(
      Host.select(Vector("--log-level", "Debug"), DiscoveryOptions()) == Left(Exit.Usage)
    )
  }

  "R626 the command line comes after the values that the application gives itself" in {
    val own = Override(port, portKey, "1")
    val selected =
      Host.select(Vector("--port=2"), DiscoveryOptions(overrides = Vector(own)), overrides)
    assert(
      selected.map(_._1.overrides) == Right(Vector(own, Override(port, portKey, "2")))
    )
  }

  "R626 help wins over the values of the other options" in
    assert(select("--log-level", "Debug", "--help") == Left(Exit.Help))
end OverrideArgumentsTest
