package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.Result
import moonrockz.lander.{Check, TomlConfig}
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName

final class ProfileSteps extends ScalaDsl with EN:
  private val app = AppName.parse("check").getOrElse(sys.error("app"))
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))
  private var result = Option.empty[Result[ConfigError, LoadStep]]
  When("the Production project uses {string} over {string}") { (option: String, variable: String) =>
    val selection = option match
      case "unspecified" => SelectionMode.Unspecified
      case "disabled" => SelectionMode.Disabled
      case other =>
        val raw = if other == "invalid base" then "metrics" else other
        SelectionMode.Selected(ProfileName.list(raw).getOrElse(sys.error("selection")))
    val base = if option == "invalid base" then "profiles.active=42"
    else "mode='base'\nprofiles.include=['common']\nprofiles.groups.production=['common','metrics']"
    val files = Map(
      "check.toml" -> base,
      "check.Production.toml" -> "mode='Production'\nserver.port=8081",
      "check.profile.metrics.toml" -> "mode='metrics'"
    ).view.mapValues(TomlConfig.parseDocument).toMap
    val vars = Map("CHECK_ENVIRONMENT" -> "Production", "CHECK_PROFILES" -> variable)
    result = Some(
      Discovery.resolve(
        app,
        Check.discovery.copy(selection = selection),
        RunSnapshot(vars, files, complete = true)
      )
    )
  }
  Then("active profiles are {string} and the winner is {string}") {
    (names: String, winner: String) =>
      val snapshot = result match
        case Some(Result.Success(LoadStep.Done(s))) => s
        case _ => sys.error("expected completed load")
      val r = snapshot.profiles.getOrElse(sys.error("profiles off"))
      assert(r.active.map(_.value) == (if names == "none" then Vector.empty
                                       else names.split(",").toVector))
      assert(r.active.forall(r.contains))
      val file =
        if winner == "metrics" then "check.profile.metrics.toml" else "check.Production.toml"
      val mode = snapshot.section(key("mode")).getOrElse(sys.error("mode"))
      assert(mode.value == Value.Text(winner) && mode.origin.contains(Origin.File(file)))
      val checked = Check.settings(snapshot).getOrElse(sys.error("settings"))
      assert(
        checked.value.server.port.value == 8081 && checked.origins(key("server.port")) == Origin
          .File("check.Production.toml")
      )
  }
  Then("profile selection fails for {string}") { (message: String) =>
    val expected = message match
      case "empty element" => ConfigError.Control("CHECK_PROFILES", "profiles", "empty element")
      case "expected list" =>
        ConfigError.Control("check.toml", "profiles.active", "expected array of names")
      case _ => sys.error("unexpected rule")
    assert(result.contains(Result.fail(expected)), result)
  }
end ProfileSteps
