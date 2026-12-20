package moonrockz.lander.config.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName

/** Black-box contract for ordered mixed-format convention layers and ambiguity rules. */
abstract class FormatLayersContract extends Test[Any]:
  def registry: FormatRegistry

  private val app = AppName.parse("acme").getOrElse(sys.error("app"))
  private val dir = VirtualPath.parse("/workspace").getOrElse(sys.error("dir"))
  private def vp(s: String) = VirtualPath.parse(s).getOrElse(sys.error("vp"))
  private def ext(s: String) = FormatExtension.parse(s).getOrElse(sys.error("ext"))
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))

  "R84 Ordered format groups govern precedence independently of registration order" in {
    val gJson = FormatGroup.create(Vector(ext("json"), ext("json5"))).getOrElse(fail("json"))
    val gYaml = FormatGroup.create(Vector(ext("yaml"), ext("yml"))).getOrElse(fail("yaml"))
    val gToml = FormatGroup.create(Vector(ext("toml"))).getOrElse(fail("toml"))
    val ordered = FormatLayers.create(Vector(gJson, gYaml, gToml)).getOrElse(fail("layers"))

    val loaded = MixedDiscovery
      .load(
        app = app,
        directory = dir,
        rootEntries = Vector("acme.json5", "acme.yaml", "acme.toml"),
        files = Map(
          vp("/workspace/acme.json5") -> "{ a: 'json5', b: 'json5', c: 'json5' }",
          vp("/workspace/acme.yaml") -> "b: yaml\nc: yaml\n",
          vp("/workspace/acme.toml") -> "c = \"toml\"\n"
        ),
        registry = registry,
        layers = Some(ordered)
      )
      .getOrElse(fail("load"))

    assert(loaded.section(key("a")).get.value == Value.Text("json5"))
    assert(loaded.section(key("a")).get.sources == Vector(Origin.File("/workspace/acme.json5")))
    assert(loaded.section(key("b")).get.value == Value.Text("yaml"))
    assert(loaded.section(key("b")).get.sources == Vector(Origin.File("/workspace/acme.yaml")))
    assert(loaded.section(key("c")).get.value == Value.Text("toml"))
    assert(loaded.section(key("c")).get.sources == Vector(Origin.File("/workspace/acme.toml")))

    // Intra-group ambiguity fails cleanly without merging
    assert(
      MixedDiscovery.selectCandidates(
        app,
        dir,
        rootEntries = Vector("acme.yaml", "acme.yml"),
        registry = registry,
        layers = Some(ordered)
      ) == Result.fail(ConfigError.Ambiguous(Vector("/workspace/acme.yaml", "/workspace/acme.yml")))
    )
  }
end FormatLayersContract
