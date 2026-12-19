package moonrockz.qualification

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.config.tck.DiscoveryContract
import moonrockz.lander.core.AppName

/** Loaded into config-tck only by the manual report. */
abstract class ProfileContract extends DiscoveryContract:
  "R22/R23 disabled selection strips controls and active overlays fail" in {
    val app = AppName.parse("acme").getOrElse(fail("app"))
    val opts =
      DiscoveryOptions(environments = Some(EnvironmentPolicy()), profiles = Some(ProfilePolicy()))
    val env = Map("ACME_ENVIRONMENT" -> "prod", "ACME_PROFILES" -> "metrics")
    val overlay = "acme.prod.toml"
    val files: Map[String, FileContent] = Map(
      "acme.toml" -> Result.succeed(Map.empty),
      overlay -> Result.succeed(
        Map("profiles" -> Value.Table(Map.empty), "port" -> Value.Whole(8080))
      ),
      "acme.profile.metrics.toml" -> Result.fail(FileProblem.InvalidToml)
    )
    val run = RunSnapshot(env, files, complete = true)
    assert(
      provider.resolve(app, opts, run) == Result.fail(
        ConfigError.Control(overlay, "profiles", "requires standard primary")
      )
    )
    List(
      opts.copy(selection = SelectionMode.Disabled) -> run,
      opts -> run.copy(env = env.updated("ACME_PROFILES", " "))
    ).foreach { (options, input) =>
      provider.resolve(app, options, input) match
        case Result.Success(LoadStep.Done(settings)) =>
          assert(settings.candidates.map(_.request.path) == Vector("acme.toml", overlay))
          assert(settings.section(KeyPath.parse("profiles").getOrElse(fail("key"))).isEmpty)
          assert(
            settings
              .section(KeyPath.parse("port").getOrElse(fail("key")))
              .exists(_.value == Value.Whole(8080))
          )
        case _ => fail("Unexpected read or error")
    }
  }
end ProfileContract

class ProfileTest extends ProfileContract:
  def provider = Discovery
