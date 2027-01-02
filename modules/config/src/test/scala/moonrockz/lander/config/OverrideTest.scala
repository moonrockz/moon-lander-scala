package moonrockz.lander.config

import kyo.Result
import kyo.test.*
import moonrockz.lander.core.AppName
import moonrockz.lander.testkit.must

class OverrideTest extends Test[Any]:
  private val app = must(AppName.parse("check"))
  private val port = must(OverrideOption.parse("server-port"))
  private def key(text: String) = must(KeyPath.parse(text))
  private val file: FileContent =
    Result.succeed(
      Map("server" -> Value.Table(Map("port" -> Value.Whole(1), "host" -> Value.Whole(1))))
    )

  private def resolve(options: DiscoveryOptions, env: Map[String, String] = Map.empty) =
    Discovery
      .resolve(app, options, RunSnapshot(env, Map("check.toml" -> file), complete = true))
      .map {
        case LoadStep.Done(snapshot) => snapshot
        case LoadStep.Need(request, _) => sys.error(s"unexpected request $request")
      }

  "R626 an option name is lowercase words that the host does not use itself" in {
    for text <- Vector("log-level", "v", "port2", "a-1-b") do
      val option = must(OverrideOption.parse(text))
      assert(option.name == text && option.flag == s"--$text")
    for text <- Vector(
        "",
        "-",
        "--log",
        "log-",
        "log--level",
        "Log",
        "2x",
        "log_level",
        "log=x",
        "é"
      )
    do
      assert(
        OverrideOption.parse(text) == Result.fail(OverrideOption.Invalid.Shape(text)),
        text
      )
    end for
    for text <- Vector(
        "config",
        "environment",
        "help",
        "isolated",
        "no-profiles",
        "profiles",
        "project",
        "version"
      )
    do
      assert(OverrideOption.parse(text) == Result.fail(OverrideOption.Invalid.Reserved(text)), text)
  }

  "R626 a value of the command line wins over the files and the environment" in {
    val values = Vector(Override(port, key("server.port"), Value.Whole(3)))
    val snapshot = must(
      resolve(DiscoveryOptions(overrides = values), Map("CHECK_SERVER__PORT" -> "2"))
    )
    val server = snapshot.section(key("server")).getOrElse(fail("no section"))
    assert(server.fields("port").value == Value.Whole(3))
    assert(server.fields("host").value == Value.Whole(1))
    val origin = server.fields("port").origin.getOrElse(fail("no origin"))
    assert(origin == Origin.Argument(port))
    assert(origin.label == "option --server-port" && origin.source == "overrides")
  }

  "R626 the last of two values for one key wins" in {
    val other = must(OverrideOption.parse("port"))
    val snapshot = must(
      resolve(
        DiscoveryOptions(overrides =
          Vector(
            Override(port, key("server.port"), Value.Whole(3)),
            Override(other, key("server.port"), Value.Whole(4))
          )
        )
      )
    )
    val found = snapshot.section(key("server.port")).getOrElse(fail("no value"))
    assert(found.value == Value.Whole(4) && found.origin.contains(Origin.Argument(other)))
  }

  "R626 an option does not select a profile" in {
    val values = Vector(Override(port, key("profiles.active"), Value.Text("x")))
    val enabled = DiscoveryOptions(profiles = Some(ProfilePolicy()), overrides = values)
    assert(
      resolve(enabled).failure.contains(
        ConfigError.Control("option --server-port", "profiles", "requires standard primary")
      )
    )
    val disabled = must(resolve(enabled.copy(selection = SelectionMode.Disabled)))
    assert(disabled.section(key("profiles")).isEmpty)
  }
end OverrideTest
