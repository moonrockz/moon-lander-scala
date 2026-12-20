package moonrockz.lander.config.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*

/** Black-box contract for mixed-format parsing, precedence, provenance, redaction, and secrets. */
abstract class MixedFormatContract extends Test[Any]:
  def registry: FormatRegistry

  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))

  "R79 Equivalent YAML, JSON, JSON5, and TOML layers parse identically and reject bad syntax safely" in {
    val layers = Vector(
      ("app.toml", "[server]\nhost = \"api\"\nport = 8080\nratio = 1.5\ntags = [\"a\", \"b\"]\n"),
      ("app.yaml", "server:\n  host: api\n  port: 8080\n  ratio: 1.5\n  tags: [a, b]\n"),
      ("app.json", """{"server":{"host":"api","port":8080,"ratio":1.5,"tags":["a","b"]}}"""),
      (
        "app.json5",
        "{ /* c */ server: { host: 'api', port: 8080, ratio: 1.5, tags: ['a', 'b'], }, }"
      )
    )
    val trees = layers.map { (path, text) =>
      registry.parse(path, text).getOrElse(fail(s"parse $path"))
    }
    assert(trees.distinct.size == 1)

    // Value-free parse errors with sentinel checks
    val badJson = registry.parse("bad.json", "{\r\n    ! \"SENTINEL_SECRET\"\r\n}")
    assert(badJson match
      case Result.Failure(err @ ConfigError.Parse("JSON5", "bad.json", _, Some(pos))) =>
        pos.line == 2 && pos.column == 5 && !err.message.contains("SENTINEL_SECRET")
      case _ => false)

    val badRoot = registry.parse("root.json", "[1, 2]")
    assert(badRoot == Result.fail(ConfigError.InvalidRoot("JSON5", "root.json", "list")))
  }

  "R80 Scalar replaces object, object replaces scalar, and null overlays preserve lower layers" in {
    val scalarWins = MixedConfig
      .load(
        Vector(
          RawLayer("base.yaml", "server:\n  host: yaml\n  port: 8080\n"),
          RawLayer("mid.json5", "{ server: 'disabled', extra: 1 }"),
          RawLayer("top.toml", "other = true\n")
        ),
        registry = registry
      )
      .getOrElse(fail("scalar wins"))
    assert(scalarWins.section(key("server")).get.value == Value.Text("disabled"))
    assert(scalarWins.section(key("server")).get.sources == Vector(Origin.File("mid.json5")))
    assert(scalarWins.section(key("server.host")).isEmpty)
    assert(scalarWins.section(key("server.port")).isEmpty)

    val objectWins = MixedConfig
      .load(
        Vector(
          RawLayer("base.json", """{"server": "disabled"}"""),
          RawLayer("top.toml", "[server]\nport = 9090\n"),
          RawLayer("null.yaml", "server:\n  port: null\n")
        ),
        registry = registry
      )
      .getOrElse(fail("object wins"))
    assert(objectWins.section(key("server.port")).get.value == Value.Whole(9090))
    assert(objectWins.section(key("server.port")).get.sources == Vector(Origin.File("top.toml")))
  }

  "R80–81 List merge policies retain merge-order origins; redaction and secret isolation hold" in {
    val mk = MergeKeyName.parse("name").getOrElse(fail("mk"))
    val opts = MergeOptions(
      keyPolicies = Map(
        key("plugins") -> MergePolicy.Append,
        key("targets") -> MergePolicy.MergeByKey(mk)
      )
    )
    val loaded = MixedConfig
      .load(
        Vector(
          RawLayer(
            "base.yaml",
            """plugins: [a]
              |targets:
              |  - name: eu
              |    port: 1
              |credentials:
              |  password: "SENTINEL_PASSWORD"
              |  token:
              |    env: FIRST_VAR
              |""".stripMargin
          ),
          RawLayer(
            "top.toml",
            """plugins = ["b"]
              |[[targets]]
              |name = "eu"
              |port = 2
              |[credentials]
              |token = { file = "secret.key" }
              |""".stripMargin
          )
        ),
        registry = registry,
        options = opts
      )
      .getOrElse(fail("loaded"))

    assert(
      loaded.section(key("plugins")).get.sources == Vector(
        Origin.File("base.yaml"),
        Origin.File("top.toml")
      )
    )
    assert(
      loaded.section(key("targets")).get.sources == Vector(
        Origin.File("base.yaml"),
        Origin.File("top.toml")
      )
    )
    assert(
      loaded.section(key("credentials.token")).get.value == Value.Secret(
        SecretRef.file("secret.key").getOrElse(fail("ref"))
      )
    )
    assert(!loaded.redacted().toString.contains("SENTINEL_PASSWORD"))
  }
end MixedFormatContract
