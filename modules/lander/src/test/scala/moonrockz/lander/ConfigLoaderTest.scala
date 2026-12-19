package moonrockz.lander

import com.google.common.jimfs.{Configuration, Jimfs}
import java.nio.file.Files
import kyo.{Abort, Result, Sync, <}
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.util.Using

class ConfigLoaderTest extends Test[Any]:
  private val app = AppName.parse("acme").getOrElse(sys.error("app"))
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))
  private def ext(s: String) = FormatExtension.parse(s).getOrElse(sys.error("ext"))

  private def runSync[A](effect: A < (Sync & Abort[ConfigError])): Result[ConfigError, A] =
    import kyo.AllowUnsafe.embrace.danger
    Sync.Unsafe.evalOrThrow(Abort.run[ConfigError](effect))

  "R69–70 R74 ConfigLoader discovers and merges JSON5, YAML, and TOML files on Windows/POSIX FS" in
    Using.resource(Jimfs.newFileSystem(Configuration.windows())) { fs =>
      val dir = Files.createDirectories(fs.getPath("C:/project"))
      val _ = Files.writeString(
        dir.resolve("acme.json5"),
        "{ /* base */ server: { host: 'json5', port: 7070 }, legacy: { nested: 1 } }"
      )
      val _ = Files.writeString(
        dir.resolve("acme.yaml"),
        "server:\n  host: yaml\nlegacy: disabled\n"
      )
      val _ = Files.writeString(
        dir.resolve("acme.toml"),
        "[server]\nport = 8080\n"
      )
      val gJson = FormatGroup.create(Vector(ext("json"), ext("json5"))).getOrElse(fail("json"))
      val gYaml = FormatGroup.create(Vector(ext("yaml"), ext("yml"))).getOrElse(fail("yaml"))
      val gToml = FormatGroup.create(Vector(ext("toml"))).getOrElse(fail("toml"))
      val layers = FormatLayers.create(Vector(gJson, gYaml, gToml)).getOrElse(fail("layers"))

      val loaded =
        runSync(ConfigLoader.discover(dir, app, layers = Some(layers))).getOrElse(fail("discover"))
      assert(loaded.section(key("server.host")).get.value == Value.Text("yaml"))
      assert(loaded.section(key("server.host")).get.sources == Vector(Origin.File("acme.yaml")))
      assert(loaded.section(key("server.port")).get.value == Value.Whole(8080))
      assert(loaded.section(key("server.port")).get.sources == Vector(Origin.File("acme.toml")))
      assert(loaded.section(key("legacy")).get.value == Value.Text("disabled"))
      assert(loaded.section(key("legacy.nested")).isEmpty)

      // ConfigLoader.loadFiles merges explicit ordered files and fails cleanly on missing file
      val explicit = runSync(
        ConfigLoader.loadFiles(dir, Vector("acme.json5", "acme.yaml"))
      ).getOrElse(fail("loadFiles"))
      assert(explicit.section(key("server.host")).get.value == Value.Text("yaml"))
      assert(explicit.section(key("server.port")).get.value == Value.Whole(7070))
      assert(
        runSync(ConfigLoader.loadFiles(dir, Vector("absent.yaml"))) == Result.fail(
          ConfigError.File("absent.yaml", FileProblem.Missing)
        )
      )

      // Unregistered FormatLayers extension fails before issuing filesystem I/O (R74)
      val tomlOnly = FormatRegistry.create(Vector(Formats.toml))
      val yamlOnlyLayers = FormatLayers.create(Vector(gYaml)).getOrElse(fail("yaml layers"))
      val closedFs = Jimfs.newFileSystem(Configuration.unix())
      val closedPath = closedFs.getPath("/never-touched")
      closedFs.close()
      assert(
        runSync(
          ConfigLoader.discover(closedPath, app, registry = tomlOnly, layers = Some(yamlOnlyLayers))
        ) == Result.fail(ConfigError.ConventionPolicy("yaml", ConventionRule.UnregisteredExtension))
      )
    }

  "R69 Portable TomlFormat agrees with JVM org.tomlj on representative typed documents" in {
    val samples = Vector(
      "[server]\nhost = \"localhost\"\nport = 8080\nstrict = true\n",
      "\"a.b\" = 1\na.b = 2\nlarge = 9007199254740993\n",
      "[profiles]\nactive = [\"common\", \"metrics\"]\n"
    )
    samples.foreach { text =>
      val jvmParsed = TomlConfig.parseDocument(text).getOrElse(fail("tomlj"))
      val portableParsed = Formats.toml.parse(text, "sample.toml").getOrElse(fail("portable"))
      assert(portableParsed == jvmParsed)
    }
  }

  "R73 Reports.configuration renders root, indexed, quoted-key, and parse errors safely without throwing" in {
    final case class Target(level: Int) derives ConfigDecoder
    final case class Root(targets: Vector[Target], backends: Map[String, Target])
        derives ConfigDecoder

    // Root error when input is not a table
    val rootErr = ConfigError.DecodeAt(
      DecodePath.root,
      DecodeError("expected table"),
      Vector(Origin.File("app.yaml"))
    )
    val rootDiags = Reports.configuration(rootErr)
    assert(rootDiags.size == 1 && rootDiags.head.notes.contains("(root)"))

    // Indexed error targets[1].level
    val indexed = MixedConfig
      .load(
        Vector(
          RawLayer("a.yaml", "targets:\n  - level: 1\n  - level: \"SENTINEL\"\nbackends: {}\n")
        )
      )
      .getOrElse(fail("load"))
    Binding.root[Root].bind(indexed.root) match
      case Result.Failure(err) =>
        val diags = Reports.configuration(err)
        assert(diags.size == 1)
        assert(diags.head.notes.contains("targets[1].level"))
        assert(!diags.head.message.contains("SENTINEL"))
      case other => fail(s"expected failure, got $other")

    // Quoted map key with dot renders safely
    val quoted = MixedConfig
      .load(
        Vector(
          RawLayer("q.toml", "targets = []\n[backends.\"us.east\"]\nlevel = \"SENTINEL\"\n")
        )
      )
      .getOrElse(fail("load"))
    Binding.root[Root].bind(quoted.root) match
      case Result.Failure(err) =>
        val diags = Reports.configuration(err)
        assert(diags.size == 1)
        assert(diags.head.notes.contains("""backends."us.east".level"""))
        assert(!diags.head.message.contains("SENTINEL"))
      case other => fail(s"expected failure, got $other")
  }
end ConfigLoaderTest
