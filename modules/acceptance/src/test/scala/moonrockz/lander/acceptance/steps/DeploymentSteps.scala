package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import java.nio.file.Files
import moonrockz.lander.acceptance.{HelloProcess, Output}

final class DeploymentSteps extends ScalaDsl with EN:
  private var results = Vector.empty[Output]
  private val trace = Map("MOON_LANDER_TRACE" -> "1")
  private def verify(out: Output, port: String, timeout: String): Unit =
    assert(
      out.status == 0 && out.out.linesIterator.toVector == Vector("Server settings valid"),
      out
    )
    assert(
      out.err.linesIterator.toVector == Vector(
        "check server.max_workers binding-default",
        "check server.min_workers binding-default",
        s"check server.port $port",
        s"check server.shutdown_timeout $timeout",
        "check Started",
        "check Stopping",
        "check Stopped"
      ),
      out
    )
  end verify

  When("I select Production with an explicit port override") { () =>
    results = HelloProcess.inDirectory { dir =>
      Files.writeString(
        dir.resolve("check.toml"),
        "server.port=8080\nserver.shutdown_timeout=\"30s\""
      )
      Files.writeString(
        dir.resolve("check.Production.toml"),
        "server.port=8081\nserver.shutdown_timeout=\"90s\""
      )
      Vector(
        HelloProcess(
          dir,
          Vector("--environment", "Production"),
          trace ++ Map("CHECK_SERVER__PORT" -> "8082", "CHECK_ENVIRONMENT" -> "Staging"),
          "moonrockz.lander.Check"
        )
      )
    }
  }
  Then("the variable supplies the port and Production supplies the timeout") { () =>
    verify(results.head, "environment CHECK_SERVER__PORT", "file check.Production.toml")
  }
  When("I check Production with profile overrides and retry an invalid selection") { () =>
    results = HelloProcess.inDirectory { dir =>
      val path = dir.resolve("check.toml")
      Files.writeString(
        path,
        "profiles.include=['common']\nprofiles.default=['development']\nprofiles.groups.production=['common','metrics']\nserver.port=8080\nserver.shutdown_timeout='30s'"
      )
      Files.writeString(dir.resolve("check.Production.toml"), "server.port=8081")
      Files.writeString(dir.resolve("check.profile.metrics.toml"), "server.shutdown_timeout='90s'")
      Files.writeString(dir.resolve("check.profile.development.toml"), "broken")
      def run(args: String*)(variable: String = "development", environment: String = "Production") =
        HelloProcess(
          dir,
          args.toVector,
          trace ++ Map("CHECK_ENVIRONMENT" -> environment, "CHECK_PROFILES" -> variable),
          "moonrockz.lander.Check"
        )
      val checks = Vector(
        run("--profiles", "production")(),
        run("--no-profiles")(),
        run()("secret,,x"),
        run("--profiles=production")("secret,,x")
      )
      Files.writeString(path, "broken")
      checks ++ Vector(
        run("--help")(),
        run("--profiles", "a,,b")(),
        run()(environment = "Local"),
        run("--environment=Local")(),
        run("--environment=")()
      )
    }
  }
  Then("the metrics timeout applies only on selected runs and invalid input starts no command") {
    () =>
      val port = "file check.Production.toml"
      for i <- List(0, 3) do verify(results(i), port, "file check.profile.metrics.toml")
      verify(results(1), port, "file check.toml")
      assert(
        results(4).status == 0 && results(4).out.startsWith("Usage:") && results(4).err.isEmpty
      )
      val wrong = List(
        5 -> "Cannot read --profiles: expected profile names with commas between them",
        7 -> "environment [--environment]: reserved name",
        8 -> "environment [--environment]: empty name"
      )
      for (i, message) <- wrong do
        val expected = Output(2, "", s"error: $message\n\n${results(4).out}")
        assert(results(i) == expected, results(i))
      for (i, text) <- List(2 -> "CHECK_PROFILES", 6 -> "CHECK_ENVIRONMENT") do
        val out = results(i)
        assert(
          out.status == 2 && out.out.isEmpty && out.err.linesIterator.size == 1 && out.err.contains(
            text
          ) && !out.err.contains("secret"),
          out
        )
  }
end DeploymentSteps
