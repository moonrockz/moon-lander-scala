package moonrockz.lander

import com.google.common.jimfs.{Configuration, Jimfs}
import java.nio.file.Files
import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.util.Using

class DiscoveryTest extends Test[Any]:
  private val app = AppName.parse("check").getOrElse(sys.error("app"))
  private val env = Map("CHECK_ENVIRONMENT" -> "Production", "CHECK_PROFILES" -> "metrics")
  "R19–21 Select exact adjacent names even with Windows case folding" in
    Using.resource(Jimfs.newFileSystem(Configuration.windows())) { fs =>
      val dir = Files.createDirectories(fs.getPath("C:/project"))
      val stage = Files.createDirectory(dir.resolve("stage"))
      def load(opts: DiscoveryOptions = Check.discovery) = TomlConfig.discover(dir, app, opts, env)
      def write(file: String, content: String): Unit =
        val _ = Files.writeString(stage.resolve(file), content)
      def explicit(file: String) =
        load(Check.discovery.copy(primary = Selection.ExplicitFile("stage\\" + file)))
      Files.writeString(dir.resolve("check.Production.toml"), "broken")
      assert(load().getOrElse(fail("no primary")).candidates.size == 1)
      assert(
        explicit("check.toml") == Result.fail(
          ConfigError.File("stage/check.toml", FileProblem.Missing)
        )
      )
      write("check.toml", "server.port=8080")
      write("check.production.toml", "broken")
      write("check.profile.inactive.toml", "broken")
      write("check.profile.metrics.toml", "server.shutdown_timeout='90s'")
      assert(Files.exists(stage.resolve("check.Production.toml")))
      val checked =
        explicit("check.toml").flatMap(Check.settings).getOrElse(fail("case mismatch")).value
      assert(checked.server.port.value == 8080 && checked.server.shutdownTimeout.millis == 90000)
      assert(checked.snapshot.candidates(1).outcome == Outcome.NotFound)
      Files.delete(stage.resolve("check.production.toml"))
      write("check.Production.toml", "server.port=8081")
      assert(
        explicit("check.toml").flatMap(Check.settings).map(_.value.server.port.value) == Result
          .succeed(8081)
      )
      write("other.toml", "server.port=9000")
      assert(explicit("other.toml").getOrElse(fail("custom")).candidates.size == 1)
      write("other.toml", "profiles.active=[]")
      assert(explicit("other.toml").isFailure)
      write("check.profile.metrics.toml", "broken")
      assert(
        TomlConfig.discover(
          dir,
          app,
          Check.discovery.copy(primary = Selection.ExplicitFile("stage/check.toml")),
          env.updated("CHECK_SERVER__PORT", "8082")
        ) == Result.fail(
          ConfigError.File("stage/check.profile.metrics.toml", FileProblem.InvalidToml)
        )
      )
    }
  "R20 and R23 Validate before each read and parse only selected files once" in {
    def run(
        base: String,
        vars: Map[String, String],
        overlay: String = "",
        opts: DiscoveryOptions = Check.discovery
    ) =
      val requests = Vector.newBuilder[String]
      val result = TomlConfig.drive(Discovery.resolve(app, opts, RunSnapshot(vars))) { req =>
        requests += req.path
        TomlConfig.parseDocument(if req.layer == FileLayer.Primary then base else overlay)
      }
      (requests.result(), result)
    val invalid = run("broken", env.updated("CHECK_ENVIRONMENT", "local"))
    assert(invalid._1.isEmpty && invalid._2.isFailure)
    for text <- List(
        "active=42",
        "include=[true]",
        "active=['ok', 3]",
        "groups.a=['BAD']",
        "groups=[]",
        "default={env='SECRET'}",
        "bogus=[]",
        "active=[{env='SECRET'}]"
      )
    do
      val (paths, result) = run("[profiles]\n" + text, env)
      assert(
        paths == Vector("check.toml") && result.isFailure && !result.toString.contains("SECRET")
      )
    end for
    val control = "profiles.include=['other']"
    val (read, result) = run("", env - "CHECK_ENVIRONMENT", control)
    assert(read == Vector("check.toml", "check.profile.metrics.toml") && result.isFailure)
    val off = Check.discovery.copy(selection = SelectionMode.Disabled)
    val (paths, disabled) = run("profiles.active=42", env, control, off)
    assert(paths == Vector("check.toml", "check.Production.toml"))
    assert(
      disabled
        .getOrElse(fail("disabled"))
        .section(KeyPath.parse("profiles").getOrElse(fail("key")))
        .isEmpty
    )
    assert(run("profiles.active=42", env, "broken", off)._2.isFailure)
    val (all, valid) = run("profiles.include=['common']", env)
    assert(
      valid.isSuccess && all == Vector(
        "check.toml",
        "check.Production.toml",
        "check.profile.common.toml",
        "check.profile.metrics.toml"
      )
    )
  }
end DiscoveryTest
