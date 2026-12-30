package moonrockz.lander.config.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.testkit.must

/** Black-box contract for ordered mixed-format convention layers and ambiguity rules. */
abstract class FormatLayersContract extends Test[Any]:
  import Names.{fileExtension, key, virtualPath}
  def registry: FormatRegistry

  private val app = must(AppName.parse("acme"))
  private val dir = must(VirtualPath.parse("/workspace"))

  "R84 Ordered format groups govern precedence independently of registration order" in {
    val gJson = must(FormatGroup.create(Vector(fileExtension("json"), fileExtension("json5"))))
    val gYaml = must(FormatGroup.create(Vector(fileExtension("yaml"), fileExtension("yml"))))
    val gToml = must(FormatGroup.create(Vector(fileExtension("toml"))))
    val ordered = must(FormatLayers.create(Vector(gJson, gYaml, gToml)))

    val loaded = MixedDiscovery
      .load(
        app = app,
        directory = dir,
        rootEntries = Vector("acme.json5", "acme.yaml", "acme.toml"),
        files = Map(
          virtualPath("/workspace/acme.json5") -> "{ a: 'json5', b: 'json5', c: 'json5' }",
          virtualPath("/workspace/acme.yaml") -> "b: yaml\nc: yaml\n",
          virtualPath("/workspace/acme.toml") -> "c = \"toml\"\n"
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
