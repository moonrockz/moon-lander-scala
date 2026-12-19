package moonrockz.lander.config

import kyo.Result
import kyo.test.*
import moonrockz.lander.core.AppName

class FormatLayersTest extends Test[Any]:
  private val app = AppName.parse("acme").getOrElse(sys.error("app"))
  private val dir = VirtualPath.parse("/workspace").getOrElse(sys.error("dir"))
  private def vp(s: String) = VirtualPath.parse(s).getOrElse(sys.error("vp"))
  private def ext(s: String) = FormatExtension.parse(s).getOrElse(sys.error("ext"))
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))

  "R74 FormatExtension normalizes case and rejects invalid extensions" in {
    assert(ext("YAML").value == "yaml")
    assert(ext("json5").value == "json5")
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

  "R74 FormatGroup and FormatLayers reject empty, duplicate, and unregistered extensions" in {
    assert(FormatGroup.create(Vector.empty).isFailure)
    assert(FormatGroup.create(Vector(ext("yaml"), ext("YAML"))).isFailure)
    assert(FormatLayers.create(Vector.empty).isFailure)
    val g1 = FormatGroup.create(Vector(ext("yaml"))).getOrElse(fail("g1"))
    val g2 = FormatGroup.create(Vector(ext("YAML"))).getOrElse(fail("g2"))
    assert(g1 == g2)
    assert(FormatLayers.create(Vector(g1)) == FormatLayers.create(Vector(g2)))
    assert(FormatLayers.create(Vector(g1, g2)).isFailure)

    val tomlOnly = FormatRegistry.create(Vector(Formats.toml))
    val layers = FormatLayers.create(Vector(g1)).getOrElse(fail("layers"))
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

  "R74 Ordered groups merge JSON -> YAML -> TOML regardless of registration order and reject ambiguity" in {
    val gJson = FormatGroup.create(Vector(ext("json"), ext("json5"))).getOrElse(fail("json"))
    val gYaml = FormatGroup.create(Vector(ext("yaml"), ext("yml"))).getOrElse(fail("yaml"))
    val gToml = FormatGroup.create(Vector(ext("toml"))).getOrElse(fail("toml"))
    val ordered = FormatLayers.create(Vector(gJson, gYaml, gToml)).getOrElse(fail("ordered"))

    // Register formats in reverse order (TOML, YAML, JSON5) to prove registration order never controls precedence
    val revRegistry = FormatRegistry.create(Vector(Formats.toml, Formats.yaml(), Formats.json5))
    val loaded = MixedDiscovery
      .load(
        app = app,
        directory = dir,
        rootEntries = Vector("acme.json", "acme.yaml", "acme.toml"),
        files = Map(
          vp("/workspace/acme.json") -> """{"shared":"json","only_json":1}""",
          vp("/workspace/acme.yaml") -> "shared: yaml\nonly_yaml: 2\n",
          vp("/workspace/acme.toml") -> "shared = \"toml\"\nonly_toml = 3\n"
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
