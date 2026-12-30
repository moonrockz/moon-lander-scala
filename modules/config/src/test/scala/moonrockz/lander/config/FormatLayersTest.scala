package moonrockz.lander.config

import kyo.Result
import kyo.test.*
import moonrockz.lander.core.AppName
import moonrockz.lander.testkit.must

class FormatLayersTest extends Test[Any]:
  import Names.{fileExtension, key, virtualPath}
  private val app = must(AppName.parse("acme"))
  private val dir = must(VirtualPath.parse("/workspace"))

  "R84 FormatExtension normalizes case and rejects invalid extensions" in {
    assert(fileExtension("YAML").value == "yaml")
    assert(fileExtension("json5").value == "json5")
    assert(
      FormatExtension.parse("") == Result.fail(
        ConfigError.ConventionPolicy("", ConventionRule.EmptyExtension)
      )
    )
    for bad <- List(".", "/", "\\", "a b", "a.b", "a\u0000") do
      assert(
        FormatExtension.parse(bad) == Result.fail(
          ConfigError.ConventionPolicy(bad, ConventionRule.ExtensionCharacters)
        )
      )
  }

  "R84 FormatGroup and FormatLayers reject empty, duplicate, and unregistered extensions" in {
    assert(FormatGroup.create(Vector.empty).isFailure)
    assert(FormatGroup.create(Vector(fileExtension("yaml"), fileExtension("YAML"))).isFailure)
    assert(FormatLayers.create(Vector.empty).isFailure)
    val g1 = must(FormatGroup.create(Vector(fileExtension("yaml"))))
    val g2 = must(FormatGroup.create(Vector(fileExtension("YAML"))))
    assert(g1 == g2)
    assert(FormatLayers.create(Vector(g1)) == FormatLayers.create(Vector(g2)))
    assert(FormatLayers.create(Vector(g1, g2)).isFailure)

    val tomlOnly = FormatRegistry.create(Vector(Formats.toml))
    val layers = must(FormatLayers.create(Vector(g1)))
    assert(
      MixedDiscovery.selectCandidates(
        app,
        dir,
        rootEntries = Vector.empty,
        registry = tomlOnly,
        layers = Some(layers)
      ) == Result.fail(ConfigError.ConventionPolicy("yaml", ConventionRule.UnregisteredExtension))
    )
  }

  "R84 Ordered groups merge JSON -> YAML -> TOML regardless of registration order and reject ambiguity" in {
    val gJson = must(FormatGroup.create(Vector(fileExtension("json"), fileExtension("json5"))))
    val gYaml = must(FormatGroup.create(Vector(fileExtension("yaml"), fileExtension("yml"))))
    val gToml = must(FormatGroup.create(Vector(fileExtension("toml"))))
    val ordered = must(FormatLayers.create(Vector(gJson, gYaml, gToml)))

    // Register formats in reverse order (TOML, YAML, JSON5) to prove registration order never controls precedence
    val revRegistry = FormatRegistry.create(Vector(Formats.toml, Formats.yaml(), Formats.json5))
    val loaded = MixedDiscovery
      .load(
        app = app,
        directory = dir,
        rootEntries = Vector("acme.json", "acme.yaml", "acme.toml"),
        files = Map(
          virtualPath("/workspace/acme.json") -> """{"shared":"json","only_json":1}""",
          virtualPath("/workspace/acme.yaml") -> "shared: yaml\nonly_yaml: 2\n",
          virtualPath("/workspace/acme.toml") -> "shared = \"toml\"\nonly_toml = 3\n"
        ),
        registry = revRegistry,
        layers = Some(ordered)
      )
      .getOrElse(fail("load"))

    assert(loaded.section(key("shared")).get.value == Value.Text("toml"))
    assert(loaded.section(key("shared")).get.sources == Vector(Origin.File("/workspace/acme.toml")))
    assert(loaded.section(key("only_yaml")).get.value == Value.Whole(2))
    assert(
      loaded.section(key("only_yaml")).get.sources == Vector(Origin.File("/workspace/acme.yaml"))
    )
    assert(loaded.section(key("only_json")).get.value == Value.Whole(1))
    assert(
      loaded.section(key("only_json")).get.sources == Vector(Origin.File("/workspace/acme.json"))
    )

    // Intra-group ambiguity (.yaml + .yml)
    assert(
      MixedDiscovery.selectCandidates(
        app,
        dir,
        rootEntries = Vector("acme.yaml", "acme.yml"),
        registry = revRegistry,
        layers = Some(ordered)
      ) == Result.fail(
        ConfigError.Ambiguous(Vector("/workspace/acme.yaml", "/workspace/acme.yml"))
      )
    )

    // Layout ambiguity inside one group (root + hidden + .config) in deterministic order
    assert(
      MixedDiscovery.selectCandidates(
        app,
        dir,
        rootEntries = Vector("acme.toml"),
        hiddenAppEntries = Vector("acme.toml"),
        dotConfigEntries = Vector("config.toml"),
        registry = revRegistry,
        layers = Some(ordered)
      ) == Result.fail(
        ConfigError.Ambiguous(
          Vector(
            "/workspace/acme.toml",
            "/workspace/.acme/acme.toml",
            "/workspace/.config/acme/config.toml"
          )
        )
      )
    )

    // Unordered discovery rejects multiple formats at one location
    assert(
      MixedDiscovery.selectCandidates(
        app,
        dir,
        rootEntries = Vector("acme.toml", "acme.yaml"),
        registry = revRegistry,
        layers = None
      ) == Result.fail(
        ConfigError.Ambiguous(Vector("/workspace/acme.toml", "/workspace/acme.yaml"))
      )
    )
  }
end FormatLayersTest
