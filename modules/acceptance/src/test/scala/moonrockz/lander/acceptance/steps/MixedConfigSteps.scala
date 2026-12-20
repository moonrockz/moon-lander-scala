package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Chunk, Result, Schema}
import moonrockz.lander.Reports
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName

object MixedBddModels:
  final case class Tls(enabled: Boolean, port: Int) derives ConfigCodec
  final case class Backend(port: Int) derives ConfigCodec
  final case class Target(name: String, level: Int) derives ConfigCodec
  final case class AppSettings(
      tls: Tls,
      tags: Vector[String],
      backends: Map[String, Backend],
      targets: Chunk[Target]
  ) derives ConfigCodec

  enum Mode:
    case Active(workers: Int)
    case Passive
  final case class SchemaSettings(tls: Tls, mode: Mode)
  given Schema[Tls] = Schema.derived
  given Schema[Mode] = Schema.derived
  given Schema[SchemaSettings] = Schema.derived
end MixedBddModels

final class MixedConfigSteps extends ScalaDsl with EN:
  import MixedBddModels.*

  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))
  private def ext(s: String) = FormatExtension.parse(s).getOrElse(sys.error("ext"))
  private def vp(s: String) = VirtualPath.parse(s).getOrElse(sys.error("vp"))

  private var discovered = Option.empty[MixedConfig]
  private var replaced = Option.empty[MixedConfig]
  private var boundNested = Option.empty[Bound[AppSettings]]
  private var boundSchema = Option.empty[Bound[SchemaSettings]]
  private var redactedView = Option.empty[Value]
  private var secretBind = Option.empty[Result[ConfigError, Bound[SecretRef]]]
  private var plainSecretBind = Option.empty[Result[ConfigError, Bound[String]]]
  private var indexedFailure = Option.empty[ConfigError]

  When("I discover ordered JSON5, YAML, and TOML layers for {string}") { (name: String) =>
    val app = AppName.parse(name).getOrElse(sys.error("app"))
    val dir = vp("/workspace")
    val gJson = FormatGroup.create(Vector(ext("json"), ext("json5"))).getOrElse(sys.error("g"))
    val gYaml = FormatGroup.create(Vector(ext("yaml"), ext("yml"))).getOrElse(sys.error("g"))
    val gToml = FormatGroup.create(Vector(ext("toml"))).getOrElse(sys.error("g"))
    val layers = FormatLayers.create(Vector(gJson, gYaml, gToml)).getOrElse(sys.error("l"))
    val revRegistry = FormatRegistry.create(Vector(Formats.toml, Formats.yaml(), Formats.json5))
    discovered = Some(
      MixedDiscovery
        .load(
          app = app,
          directory = dir,
          rootEntries = Vector(s"$name.json5", s"$name.yaml", s"$name.toml"),
          files = Map(
            vp(s"/workspace/$name.json5") -> "{ shared: 'json5', from_json5: true }",
            vp(s"/workspace/$name.yaml") -> "shared: yaml\nfrom_yaml: 2\n",
            vp(s"/workspace/$name.toml") -> "shared = \"toml\"\n"
          ),
          registry = revRegistry,
          layers = Some(layers)
        )
        .getOrElse(sys.error("discover"))
    )
  }

  Then("TOML wins shared keys while YAML and JSON5 retain their own origins") { () =>
    val cfg = discovered.getOrElse(sys.error("no discovery"))
    assert(cfg.section(key("shared")).get.value == Value.Text("toml"))
    assert(cfg.section(key("shared")).get.sources == Vector(Origin.File("/workspace/acme.toml")))
    assert(cfg.section(key("from_yaml")).get.value == Value.Whole(2))
    assert(cfg.section(key("from_yaml")).get.sources == Vector(Origin.File("/workspace/acme.yaml")))
    assert(cfg.section(key("from_json5")).get.value == Value.Flag(true))
    assert(
      cfg.section(key("from_json5")).get.sources == Vector(Origin.File("/workspace/acme.json5"))
    )
  }

  When("a YAML object section is overridden by a JSON5 scalar") { () =>
    replaced = Some(
      MixedConfig
        .load(
          Vector(
            RawLayer("base.yaml", "server:\n  host: yaml\n  port: 8080\n"),
            RawLayer("override.json5", "{ server: 'disabled' }")
          )
        )
        .getOrElse(sys.error("replace"))
    )
  }

  Then("the section resolves to the scalar from JSON5 with no stale child origins") { () =>
    val cfg = replaced.getOrElse(sys.error("no replaced"))
    assert(cfg.section(key("server")).get.value == Value.Text("disabled"))
    assert(cfg.section(key("server")).get.sources == Vector(Origin.File("override.json5")))
    assert(cfg.section(key("server.host")).isEmpty)
    assert(cfg.section(key("server.port")).isEmpty)
  }

  When("I bind mixed YAML and TOML layers into nested settings with defaults") { () =>
    val cfg = MixedConfig
      .load(
        Vector(
          RawLayer(
            "base.yaml",
            """tls:
              |  enabled: true
              |tags: [primary]
              |backends:
              |  ts:
              |    port: 3000
              |targets:
              |  - name: eu
              |    level: 1
              |mode:
              |  Active:
              |    workers: 4
              |""".stripMargin
          ),
          RawLayer("override.toml", "[backends.scala]\nport = 8080\n")
        )
      )
      .getOrElse(sys.error("load"))
    val defaults = AppSettings(Tls(false, 443), Vector("fallback"), Map.empty, Chunk.empty)
    boundNested = Some(
      Binding.root[AppSettings].bind(cfg.root, Some(defaults)).getOrElse(sys.error("bind"))
    )
    boundSchema = Some(
      SchemaConfig
        .bindRoot[SchemaSettings](cfg.root, Some(SchemaSettings(Tls(false, 443), Mode.Passive)))
        .getOrElse(sys.error("schema bind"))
    )
  }

  Then("nested fields, collections, maps, and Kyo Schema ADTs retain exact per-leaf origins") {
    () =>
      val b = boundNested.getOrElse(sys.error("no nested"))
      assert(b.value.tls == Tls(true, 443))
      assert(b.value.tags == Vector("primary"))
      assert(b.value.backends == Map("ts" -> Backend(3000), "scala" -> Backend(8080)))
      assert(b.value.targets == Chunk(Target("eu", 1)))
      assert(b.origins(key("tls.enabled")) == Origin.File("base.yaml"))
      assert(b.origins(key("tls.port")) == Origin.BindingDefault)
      assert(b.origins(key("backends.scala.port")) == Origin.File("override.toml"))

      val s = boundSchema.getOrElse(sys.error("no schema"))
      assert(s.value == SchemaSettings(Tls(true, 443), Mode.Active(4)))
      assert(s.origins(key("tls.enabled")) == Origin.File("base.yaml"))
      assert(s.origins(key("tls.port")) == Origin.BindingDefault)
  }

  When("I inspect redacted output, secret references, and an invalid appended target entry") { () =>
    final case class SecBox(token: SecretRef) derives ConfigDecoder
    final case class StrBox(token: String) derives ConfigDecoder

    val opts = MergeOptions(keyPolicies = Map(key("targets") -> MergePolicy.Append))
    val cfg = MixedConfig
      .load(
        Vector(
          RawLayer(
            "a.yaml",
            """tls: { enabled: true, port: 443 }
              |tags: []
              |backends: {}
              |credentials:
              |  password: "SENTINEL_PASSWORD"
              |  token:
              |    env: SERVICE_TOKEN
              |targets:
              |  - name: eu
              |    level: 1
              |""".stripMargin
          ),
          RawLayer("b.toml", "[[targets]]\nname = \"us\"\nlevel = \"SENTINEL_BAD\"\n")
        ),
        options = opts
      )
      .getOrElse(sys.error("load"))

    redactedView = Some(cfg.redacted())
    secretBind = Some(
      Binding[SecBox](key("credentials"))
        .bind(cfg.section(key("credentials")))
        .map(b => Bound(b.value.token, b.origins))
    )
    plainSecretBind = Some(
      Binding[StrBox](key("credentials"))
        .bind(cfg.section(key("credentials")))
        .map(b => Bound(b.value.token, b.origins))
    )
    indexedFailure = Binding.root[AppSettings].bind(cfg.root) match
      case Result.Failure(err) => Some(err)
      case other => sys.error(s"expected failure, got $other")
  }

  Then(
    "sensitive keys are redacted, secret references never resolve on bind, and {string} blames both layers without leaking values"
  ) { (expectedPath: String) =>
    val redacted = redactedView.getOrElse(sys.error("no redacted"))
    assert(!redacted.toString.contains("SENTINEL_PASSWORD"))
    assert(
      secretBind.exists(
        _.map(_.value) == Result.succeed(SecretRef.env("SERVICE_TOKEN").getOrElse(sys.error("ref")))
      )
    )
    assert(plainSecretBind.exists {
      case Result.Failure(ConfigError.Decode(_, DecodeError.SecretReference, _)) => true
      case _ => false
    })
    val err = indexedFailure.getOrElse(sys.error("no err"))
    err match
      case ConfigError.DecodeAt(path, _, sources) =>
        assert(path.render == expectedPath)
        assert(sources == Vector(Origin.File("a.yaml"), Origin.File("b.toml")))
        assert(!err.message.contains("SENTINEL_BAD"))
        val diags = Reports.configuration(err)
        assert(diags.nonEmpty && !diags.head.message.contains("SENTINEL_BAD"))
      case other => sys.error(s"unexpected error: $other")
  }
end MixedConfigSteps
