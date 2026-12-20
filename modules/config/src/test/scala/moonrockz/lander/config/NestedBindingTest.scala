package moonrockz.lander.config

import kyo.{Chunk, Maybe, Result, Schema}
import kyo.test.*

object NestedFixtures:
  final case class Tls(enabled: Boolean, port: Int) derives ConfigCodec
  final case class Service(tls: Tls, tags: Vector[String], ratio: Double) derives ConfigCodec
  final case class Backend(port: Int) derives ConfigCodec
  final case class Target(name: String, level: Int) derives ConfigCodec
  final case class AppSettings(
      service: Service,
      backends: Map[String, Backend],
      targets: Chunk[Target]
  ) derives ConfigCodec
  final case class OptionalParent(tls: Option[Tls]) derives ConfigDecoder
  final case class SecretHolder(token: SecretRef, backup: Option[SecretRef]) derives ConfigDecoder
  final case class PlainToken(token: String) derives ConfigDecoder

  // Kyo Schema fixtures including nested products and multi-payload sealed enum ADTs
  enum RetryMode:
    case Fixed(delayMs: Int)
    case Backoff(host: String)
    case Disabled

  final case class SchemaTls(enabled: Boolean, port: Int)
  final case class SchemaApp(
      tls: SchemaTls,
      mode: RetryMode,
      tags: Chunk[String],
      weights: Map[String, Double]
  )
  final case class TlsOnly(tls: SchemaTls)
  final case class OptionalSlots(
      options: Vector[Option[Int]],
      maybes: Vector[Maybe[Int]],
      byKey: Map[String, Option[Int]],
      note: Option[String]
  )
  given Schema[RetryMode] = Schema.derived
  given Schema[SchemaTls] = Schema.derived
  given Schema[SchemaApp] = Schema.derived
  given Schema[TlsOnly] = Schema.derived
  given Schema[OptionalSlots] = Schema.derived
end NestedFixtures

class NestedBindingTest extends Test[Any]:
  import NestedFixtures.*
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))

  "R82 Root and nested product, collection, map, and Double binding with exact deep origins" in {
    val merged = MixedConfig
      .load(
        Vector(
          RawLayer(
            "base.yaml",
            """service:
              |  tls:
              |    enabled: true
              |    port: 443
              |  tags: [alpha, beta]
              |  ratio: 0.75
              |backends:
              |  ts:
              |    port: 3000
              |targets:
              |  - name: eu
              |    level: 1
              |""".stripMargin
          ),
          RawLayer(
            "override.toml",
            """[service.tls]
              |port = 8443
              |[backends.scala]
              |port = 8080
              |""".stripMargin
          )
        )
      )
      .getOrElse(fail("merge"))

    val bound = Binding.root[AppSettings].bind(merged.root).getOrElse(fail("bind"))
    assert(bound.value.service == Service(Tls(true, 8443), Vector("alpha", "beta"), 0.75))
    assert(bound.value.backends == Map("ts" -> Backend(3000), "scala" -> Backend(8080)))
    assert(bound.value.targets == Chunk(Target("eu", 1)))
    assert(bound.origins(key("service.tls.enabled")) == Origin.File("base.yaml"))
    assert(bound.origins(key("service.tls.port")) == Origin.File("override.toml"))
    assert(bound.origins(key("backends.ts.port")) == Origin.File("base.yaml"))
    assert(bound.origins(key("backends.scala.port")) == Origin.File("override.toml"))

    // Nested ConfigCodec round-trip preserves full structure without extra keys or origins
    val codec = ConfigCodec[AppSettings]
    val encoded = codec.encode(bound.value)
    assert(codec.decode(ConfigNode.fromValue(encoded)) == Result.succeed(bound.value))
  }

  "R82 Deep nested defaults overlay across derives ConfigCodec and Option[Child]" in {
    val defaultService = Service(Tls(false, 443), Vector("default1", "default2"), 1.0)
    val merged = MixedConfig
      .load(
        Vector(
          RawLayer(
            "app.yaml",
            """service:
              |  tls:
              |    enabled: true
              |  tags: [only-one]
              |""".stripMargin
          )
        )
      )
      .getOrElse(fail("merge"))

    val bound = Binding[Service](key("service"))
      .bind(merged.section(key("service")), Some(defaultService))
      .getOrElse(fail("bind"))
    assert(bound.value == Service(Tls(true, 443), Vector("only-one"), 1.0))
    assert(bound.origins(key("service.tls.enabled")) == Origin.File("app.yaml"))
    assert(bound.origins(key("service.tls.port")) == Origin.BindingDefault)
    assert(bound.origins(key("service.tags")) == Origin.File("app.yaml"))
    assert(bound.origins(key("service.ratio")) == Origin.BindingDefault)

    // Option[Child] also overlays partial nested config onto Some(default)
    val optBound = Binding[OptionalParent](key("service"))
      .bind(merged.section(key("service")), Some(OptionalParent(Some(Tls(false, 443)))))
      .getOrElse(fail("opt bind"))
    assert(optBound.value == OptionalParent(Some(Tls(true, 443))))
    assert(optBound.origins(key("service.tls.enabled")) == Origin.File("app.yaml"))
    assert(optBound.origins(key("service.tls.port")) == Origin.BindingDefault)
  }

  "R83 Deep 3-level paths, indexed list paths, quoted map keys, and Double exact-int boundary" in {
    // 3-level nested wrong type reports full path service.tls.port
    val badNested = MixedConfig
      .load(
        Vector(
          RawLayer(
            "bad.yaml",
            """service:
              |  tls:
              |    enabled: true
              |    port: "sentinel-port"
              |  tags: []
              |  ratio: 1.0
              |backends: {}
              |targets: []
              |""".stripMargin
          )
        )
      )
      .getOrElse(fail("load"))
    Binding.root[AppSettings].bind(badNested.root) match
      case Result.Failure(err @ ConfigError.Decode(path, _, sources)) =>
        assert(path == key("service.tls.port"))
        assert(sources == Vector(Origin.File("bad.yaml")))
        assert(!err.message.contains("sentinel-port"))
      case other => fail(s"unexpected: $other")

    // Indexed list failure across appended layers reports targets[1].level with both origins
    val opts = MergeOptions(keyPolicies = Map(key("targets") -> MergePolicy.Append))
    val badList = MixedConfig
      .load(
        Vector(
          RawLayer(
            "app.yaml",
            """service: { tls: { enabled: true, port: 443 }, tags: [], ratio: 1.0 }
              |backends: {}
              |targets:
              |  - name: eu
              |    level: 1
              |""".stripMargin
          ),
          RawLayer("app.toml", "[[targets]]\nname = \"us\"\nlevel = \"sentinel-lvl\"\n")
        ),
        options = opts
      )
      .getOrElse(fail("load"))
    Binding.root[AppSettings].bind(badList.root) match
      case Result.Failure(err @ ConfigError.DecodeAt(path, _, sources)) =>
        assert(path.render == "targets[1].level")
        assert(sources == Vector(Origin.File("app.yaml"), Origin.File("app.toml")))
        assert(!err.message.contains("sentinel-lvl"))
      case other => fail(s"unexpected: $other")

    // Quoted map key with dot renders safely via DecodeAt
    val quotedKey = MixedConfig
      .load(
        Vector(
          RawLayer(
            "quoted.toml",
            """[service]
              |tags = []
              |ratio = 1.0
              |[service.tls]
              |enabled = true
              |port = 443
              |[backends."us.east"]
              |port = "bad"
              |targets = []
              |""".stripMargin
          )
        )
      )
      .getOrElse(fail("load"))
    Binding.root[AppSettings].bind(quotedKey.root) match
      case Result.Failure(ConfigError.DecodeAt(path, _, sources)) =>
        assert(path.render == """backends."us.east".port""")
        assert(sources == Vector(Origin.File("quoted.toml")))
      case other => fail(s"unexpected: $other")

    // Double accepts exact Long in [-2^53, 2^53] and rejects lossy Longs, NaN, and Infinity
    val exactOk =
      MixedConfig.load(Vector(RawLayer("n.toml", "v = 9007199254740992\n"))).getOrElse(fail("ok"))
    val exactNegOk =
      MixedConfig.load(Vector(RawLayer("n.toml", "v = -9007199254740992\n"))).getOrElse(fail("ok"))
    val lossy = MixedConfig
      .load(Vector(RawLayer("n.toml", "v = 9007199254740993\n")))
      .getOrElse(fail("lossy"))
    val lossyNeg = MixedConfig
      .load(Vector(RawLayer("n.toml", "v = -9007199254740993\n")))
      .getOrElse(fail("lossy"))
    val nonFinite =
      MixedConfig.load(Vector(RawLayer("n.toml", "a = nan\nb = inf\n"))).getOrElse(fail("nf"))
    assert(
      ConfigDecoder[Double].decode(exactOk.section(key("v")).get) == Result.succeed(
        9007199254740992.0
      )
    )
    assert(
      ConfigDecoder[Double].decode(exactNegOk.section(key("v")).get) == Result.succeed(
        -9007199254740992.0
      )
    )
    assert(ConfigDecoder[Double].decode(lossy.section(key("v")).get).isFailure)
    assert(ConfigDecoder[Double].decode(lossyNeg.section(key("v")).get).isFailure)
    assert(ConfigDecoder[Double].decode(nonFinite.section(key("a")).get).isFailure)
    assert(ConfigDecoder[Double].decode(nonFinite.section(key("b")).get).isFailure)
  }

  "R83 SecretRef binds cleanly without resolution and rejects non-secret & custom R16 decoders" in {
    val loaded = MixedConfig
      .load(
        Vector(
          RawLayer(
            "secrets.toml",
            """[service]
              |token = { env = "SERVICE_TOKEN" }
              |backup = { file = "backup.key" }
              |""".stripMargin
          )
        )
      )
      .getOrElse(fail("load"))

    val ok = Binding[SecretHolder](key("service"))
      .bind(loaded.section(key("service")))
      .getOrElse(fail("secret bind"))
    assert(
      ok.value == SecretHolder(
        SecretRef.env("SERVICE_TOKEN").getOrElse(fail("env")),
        Some(SecretRef.file("backup.key").getOrElse(fail("file")))
      )
    )
    assert(ok.origins(key("service.token")) == Origin.File("secrets.toml"))

    // String target fails with SecretReference
    Binding[PlainToken](key("service")).bind(loaded.section(key("service"))) match
      case Result.Failure(ConfigError.Decode(path, DecodeError.SecretReference, sources)) =>
        assert(path == key("service.token") && sources == Vector(Origin.File("secrets.toml")))
      case other => fail(s"unexpected: $other")

    // Custom R16 opaque decoder also gets gated with SecretReference
    final case class CustomOpaque(raw: String)
    given ConfigDecoder[CustomOpaque] =
      ConfigDecoder[String].emap(s => Result.succeed(CustomOpaque(s)))
    final case class CustomHolder(token: CustomOpaque) derives ConfigDecoder
    Binding[CustomHolder](key("service")).bind(loaded.section(key("service"))) match
      case Result.Failure(ConfigError.Decode(path, DecodeError.SecretReference, sources)) =>
        assert(path == key("service.token") && sources == Vector(Origin.File("secrets.toml")))
      case other => fail(s"unexpected: $other")
  }

  "R82–83 Kyo SchemaConfig binds nested products, sealed enum ADTs, defaults, and gates secrets" in {
    val merged = MixedConfig
      .load(
        Vector(
          RawLayer(
            "base.yaml",
            """tls:
              |  enabled: true
              |mode:
              |  Fixed:
              |    delayMs: 250
              |tags: [primary]
              |weights:
              |  eu: 1.5
              |""".stripMargin
          ),
          RawLayer("top.toml", "[tls]\nport = 8443\n")
        )
      )
      .getOrElse(fail("merge"))

    val bound = SchemaConfig.bindRoot[SchemaApp](merged.root).getOrElse(fail("schema bind"))
    assert(
      bound.value == SchemaApp(
        SchemaTls(true, 8443),
        RetryMode.Fixed(250),
        Chunk("primary"),
        Map("eu" -> 1.5)
      )
    )
    assert(bound.origins(key("tls.enabled")) == Origin.File("base.yaml"))
    assert(bound.origins(key("tls.port")) == Origin.File("top.toml"))

    // SchemaConfig round-trip through ConfigCodec
    val codec = SchemaConfig.codec[SchemaApp]
    val encoded = codec.encode(bound.value)
    assert(codec.decode(ConfigNode.fromValue(encoded)) == Result.succeed(bound.value))

    // SchemaConfig deep default overlay preserves Origin.BindingDefault for unset nested fields
    val partial = MixedConfig
      .load(Vector(RawLayer("only.yaml", "tls:\n  enabled: true\n")))
      .getOrElse(fail("partial"))
    val defaultApp =
      SchemaApp(SchemaTls(false, 443), RetryMode.Disabled, Chunk("d"), Map("us" -> 2.0))
    val withDefault = SchemaConfig
      .bindRoot[SchemaApp](partial.root, Some(defaultApp))
      .getOrElse(fail("schema default"))
    assert(withDefault.value.tls == SchemaTls(true, 443))
    assert(withDefault.value.mode == RetryMode.Disabled)
    assert(withDefault.origins(key("tls.enabled")) == Origin.File("only.yaml"))
    assert(withDefault.origins(key("tls.port")) == Origin.BindingDefault)

    // SchemaConfig payload-bearing enum default overridden by a DIFFERENT payload-bearing variant
    val variantOverride = MixedConfig
      .load(
        Vector(
          RawLayer(
            "ov.yaml",
            "tls:\n  enabled: true\nmode:\n  Backoff:\n    host: backup\n"
          )
        )
      )
      .getOrElse(fail("variant"))
    val payloadDefault = SchemaApp(
      SchemaTls(false, 443),
      RetryMode.Fixed(500),
      Chunk("d"),
      Map("us" -> 2.0)
    )
    val boundVariant = SchemaConfig
      .bindRoot[SchemaApp](variantOverride.root, Some(payloadDefault))
      .getOrElse(fail("bound variant"))
    assert(boundVariant.value.mode == RetryMode.Backoff("backup"))
    assert(boundVariant.origins(key("mode.Backoff.host")) == Origin.File("ov.yaml"))
    assert(boundVariant.origins(key("tls.port")) == Origin.BindingDefault)

    // SchemaConfig ignores undeclared extra keys (even containing secrets) and omits them from origins
    val withExtra = MixedConfig
      .load(
        Vector(
          RawLayer(
            "extra.yaml",
            "tls:\n  enabled: true\n  port: 8443\nother:\n  flag: true\n  api_token:\n    env: OTHER_TOKEN\n"
          )
        )
      )
      .getOrElse(fail("extra"))
    val tlsOnly = SchemaConfig.bindRoot[TlsOnly](withExtra.root).getOrElse(fail("tls only"))
    assert(tlsOnly.value == TlsOnly(SchemaTls(true, 8443)))
    assert(tlsOnly.origins.keySet == Set(key("tls.enabled"), key("tls.port")))

    // SchemaConfig preserves full DecodePath inside nested enum payload (captureValue)
    val badEnumPayload = MixedConfig
      .load(
        Vector(
          RawLayer(
            "bad-mode.yaml",
            "tls: { enabled: true, port: 443 }\nmode:\n  Fixed:\n    delayMs: \"SENTINEL\"\ntags: []\nweights: {}\n"
          )
        )
      )
      .getOrElse(fail("bad mode"))
    SchemaConfig.bindRoot[SchemaApp](badEnumPayload.root) match
      case Result.Failure(err @ ConfigError.Decode(path, _, sources)) =>
        assert(path == key("mode.Fixed.delayMs"))
        assert(sources == Vector(Origin.File("bad-mode.yaml")))
        assert(!err.message.contains("SENTINEL"))
      case other => fail(s"unexpected: $other")

    // SchemaConfig rejects SecretRef on declared fields before decoding
    val withSecret = MixedConfig
      .load(
        Vector(RawLayer("sec.toml", "[tls]\nenabled = true\nport = { env = \"SECRET_PORT\" }\n"))
      )
      .getOrElse(fail("sec"))
    SchemaConfig.bindRoot[SchemaApp](withSecret.root) match
      case Result.Failure(ConfigError.Decode(path, DecodeError.SecretReference, sources)) =>
        assert(path == key("tls.port") && sources == Vector(Origin.File("sec.toml")))
      case other => fail(s"unexpected: $other")
  }

  "R82 SchemaConfig preserves absent Option and Maybe elements in sequences, maps, and defaults" in {
    val sample = OptionalSlots(
      options = Vector(Some(1), None, Some(2)),
      maybes = Vector(Maybe.Present(10), Maybe.Absent, Maybe.Present(20)),
      byKey = Map("a" -> Some(3), "b" -> None),
      note = None
    )
    val codec = SchemaConfig.codec[OptionalSlots]
    val encoded = codec.encode(sample)
    encoded match
      case ConfigValue.Record(fields) =>
        assert(!fields.contains("note"))
        assert(
          fields("options") == ConfigValue.Sequence(
            Vector(ConfigValue.Whole(1), ConfigValue.Null, ConfigValue.Whole(2))
          )
        )
        assert(
          fields("maybes") == ConfigValue.Sequence(
            Vector(ConfigValue.Whole(10), ConfigValue.Null, ConfigValue.Whole(20))
          )
        )
        assert(
          fields("byKey") == ConfigValue.Record(
            Map("a" -> ConfigValue.Whole(3), "b" -> ConfigValue.Null)
          )
        )
      case other => fail(s"expected record: $other")
    end match

    val roundTripped = codec.decode(ConfigNode.fromValue(encoded))
    assert(roundTripped == Result.succeed(sample))

    // Collection-valued binding default containing None / Maybe.Absent survives default overlay
    val partial = MixedConfig
      .load(Vector(RawLayer("note.yaml", "note: overridden\n")))
      .getOrElse(fail("note"))
    val bound = SchemaConfig
      .bindRoot[OptionalSlots](partial.root, Some(sample))
      .getOrElse(fail("bound optional slots"))
    assert(bound.value == sample.copy(note = Some("overridden")))
    assert(bound.origins(key("note")) == Origin.File("note.yaml"))
    assert(bound.origins(key("options")) == Origin.BindingDefault)
    assert(bound.origins(key("maybes")) == Origin.BindingDefault)

    // Standalone Option[Int] round-trips None via ConfigValue.Null
    val optCodec = SchemaConfig.codec[Option[Int]]
    assert(optCodec.decode(ConfigNode.fromValue(optCodec.encode(None))) == Result.succeed(None))
    assert(
      optCodec.decode(ConfigNode.fromValue(optCodec.encode(Some(7)))) == Result.succeed(Some(7))
    )
  }
end NestedBindingTest
