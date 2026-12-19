package moonrockz.lander.config.tck

import kyo.{Chunk, Result, Schema}
import kyo.test.*
import moonrockz.lander.config.*

object NestedContractFixtures:
  final case class Tls(enabled: Boolean, port: Int) derives ConfigCodec
  final case class Backend(port: Int) derives ConfigCodec
  final case class Target(name: String, level: Int) derives ConfigCodec
  final case class RootConfig(
      tls: Tls,
      tags: Vector[String],
      backends: Map[String, Backend],
      targets: Chunk[Target]
  ) derives ConfigCodec

  enum Strategy:
    case Active(workers: Int)
    case Standby(host: String)
    case Passive
  final case class SchemaRoot(tls: Tls, strategy: Strategy)
  given Schema[Tls] = Schema.derived
  given Schema[Strategy] = Schema.derived
  given Schema[SchemaRoot] = Schema.derived
end NestedContractFixtures

/** Black-box contract for nested product, collection, map, root, and Kyo Schema binding. */
abstract class NestedBindingContract extends Test[Any]:
  import NestedContractFixtures.*

  def registry: FormatRegistry
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))

  "R72 Root binding decodes nested products, collections, maps, and deep origins across formats" in {
    val cfg = MixedConfig
      .load(
        Vector(
          RawLayer(
            "base.yaml",
            """tls:
              |  enabled: true
              |  port: 443
              |tags: [v1, v2]
              |backends:
              |  ts:
              |    port: 3000
              |targets:
              |  - name: eu
              |    level: 1
              |""".stripMargin
          ),
          RawLayer("top.toml", "[tls]\nport = 8443\n[backends.scala]\nport = 8080\n")
        ),
        registry = registry
      )
      .getOrElse(fail("load"))

    val bound = Binding.root[RootConfig].bind(cfg.root).getOrElse(fail("bind"))
    assert(bound.value.tls == Tls(true, 8443))
    assert(bound.value.tags == Vector("v1", "v2"))
    assert(bound.value.backends == Map("ts" -> Backend(3000), "scala" -> Backend(8080)))
    assert(bound.value.targets == Chunk(Target("eu", 1)))
    assert(bound.origins(key("tls.enabled")) == Origin.File("base.yaml"))
    assert(bound.origins(key("tls.port")) == Origin.File("top.toml"))
    assert(bound.origins(key("backends.ts.port")) == Origin.File("base.yaml"))
    assert(bound.origins(key("backends.scala.port")) == Origin.File("top.toml"))

    // Codec round-trip
    val codec = ConfigCodec[RootConfig]
    assert(
      codec.decode(ConfigNode.fromValue(codec.encode(bound.value))) == Result.succeed(bound.value)
    )
  }

  "R73 Indexed list decode paths, secret gating, and Kyo Schema ADT binding" in {
    val opts = MergeOptions(keyPolicies = Map(key("targets") -> MergePolicy.Append))
    val bad = MixedConfig
      .load(
        Vector(
          RawLayer(
            "a.yaml",
            "tls: { enabled: true, port: 443 }\ntags: []\nbackends: {}\ntargets:\n  - name: a\n    level: 1\n"
          ),
          RawLayer("b.toml", "[[targets]]\nname = \"b\"\nlevel = \"SENTINEL_BAD\"\n")
        ),
        registry = registry,
        options = opts
      )
      .getOrElse(fail("load"))
    Binding.root[RootConfig].bind(bad.root) match
      case Result.Failure(err @ ConfigError.DecodeAt(path, _, sources)) =>
        assert(path.render == "targets[1].level")
        assert(sources == Vector(Origin.File("a.yaml"), Origin.File("b.toml")))
        assert(!err.message.contains("SENTINEL_BAD"))
      case other => fail(s"unexpected: $other")

    // Kyo Schema ADT binding with deep defaults (including payload-bearing default overridden by another variant)
    val partial = MixedConfig
      .load(
        Vector(
          RawLayer("s.yaml", "tls:\n  enabled: true\nstrategy:\n  Standby:\n    host: backup\n")
        ),
        registry = registry
      )
      .getOrElse(fail("schema load"))
    val bound = SchemaConfig
      .bindRoot[SchemaRoot](partial.root, Some(SchemaRoot(Tls(false, 443), Strategy.Active(2))))
      .getOrElse(fail("schema bind"))
    assert(bound.value == SchemaRoot(Tls(true, 443), Strategy.Standby("backup")))
    assert(bound.origins(key("tls.enabled")) == Origin.File("s.yaml"))
    assert(bound.origins(key("tls.port")) == Origin.BindingDefault)
    assert(bound.origins(key("strategy.Standby.host")) == Origin.File("s.yaml"))
  }
end NestedBindingContract
