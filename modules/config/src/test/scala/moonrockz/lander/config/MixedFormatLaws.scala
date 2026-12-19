package moonrockz.lander.config

import kyo.{Chunk, Result, Schema}
import kyo.test.prop.*

class MixedFormatLaws extends PropertyTest[Any]:
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))

  "R69–70 Cross-format equivalence, table-merge associativity, and empty-table value identity" -
    forAll(Gen.int, Gen.int, Gen.boolean) { (a, b, flag) =>
      val port = (a & Int.MaxValue) % 60000 + 1
      val workers = (b & Int.MaxValue) % 64 + 1
      val toml = s"[server]\nport = $port\nworkers = $workers\nenabled = $flag\n"
      val yaml = s"server:\n  port: $port\n  workers: $workers\n  enabled: $flag\n"
      val json5 = s"{ server: { port: $port, workers: $workers, enabled: $flag } }"

      val t = Formats.toml.parse(toml, "a.toml").getOrElse(sys.error("t"))
      val y = Formats.yaml().parse(yaml, "a.yaml").getOrElse(sys.error("y"))
      val j = Formats.json5.parse(json5, "a.json5").getOrElse(sys.error("j"))
      assert(t == y && y == j)

      // Empty-table overlay preserves table value identically
      val withEmpty = MixedConfig
        .load(Vector(RawLayer("a.toml", toml), RawLayer("empty.yaml", "")))
        .getOrElse(sys.error("empty"))
      val withoutEmpty =
        MixedConfig.load(Vector(RawLayer("a.toml", toml))).getOrElse(sys.error("base"))
      assert(withEmpty.root.toValue == withoutEmpty.root.toValue)
      assert(
        withEmpty.section(key("server.port")).get.sources == Vector(Origin.File("a.toml"))
      )

      // Table merge associativity across three layers: (L1 + L2) + L3 == L1 + (L2 + L3)
      val l1 = Value.Table(Map("a" -> Value.Whole(port.toLong), "b" -> Value.Whole(1)))
      val l2 = Value.Table(Map("b" -> Value.Whole(workers.toLong), "c" -> Value.Flag(flag)))
      val l3 = Value.Table(Map("c" -> Value.Flag(!flag), "d" -> Value.Text("end")))
      val leftAssoc = ConfigNode.empty
        .overlay(l1, Origin.File("1.json"), 1)
        .overlay(l2, Origin.File("2.yaml"), 2)
        .overlay(l3, Origin.File("3.toml"), 3)
      val l23 = ConfigNode.empty
        .overlay(l2, Origin.File("2.yaml"), 2)
        .overlay(l3, Origin.File("3.toml"), 3)
        .toValue
      val rightAssoc = ConfigNode.empty
        .overlay(l1, Origin.File("1.json"), 1)
        .overlay(l23, Origin.File("23"), 2)
      assert(leftAssoc.toValue == rightAssoc.toValue)
    }

  "R70–71 Scalar-over-object clears stale origins; null overlay and redaction are idempotent" -
    forAll(Gen.int) { n =>
      val value = s"scalar-$n"
      val scalarWins = MixedConfig
        .load(
          Vector(
            RawLayer("base.yaml", s"server:\n  port: $n\n  password: secret-$n\n"),
            RawLayer("top.json5", s"""{ server: "$value" }""")
          )
        )
        .getOrElse(sys.error("scalar"))
      assert(scalarWins.section(key("server")).get.value == Value.Text(value))
      assert(scalarWins.section(key("server")).get.sources == Vector(Origin.File("top.json5")))
      assert(scalarWins.section(key("server.port")).isEmpty)

      // Null overlay idempotence preserves base value and origin
      val baseOnly = MixedConfig
        .load(Vector(RawLayer("base.toml", s"[server]\nport = $n\npassword = \"p$n\"\n")))
        .getOrElse(sys.error("base"))
      val withNull = MixedConfig
        .load(
          Vector(
            RawLayer("base.toml", s"[server]\nport = $n\npassword = \"p$n\"\n"),
            RawLayer("null.yaml", "server:\n  port: null\n")
          )
        )
        .getOrElse(sys.error("null"))
      assert(withNull.root.toValue == baseOnly.root.toValue)
      assert(withNull.section(key("server.port")).get.sources == Vector(Origin.File("base.toml")))

      // Redaction idempotence & non-mutation
      val r1 = Redaction.redact(baseOnly.root)
      val r2 = Redaction.redactValue(r1)
      assert(r1 == r2)
      assert(baseOnly.section(key("server.password")).get.value == Value.Text(s"p$n"))
    }
end MixedFormatLaws

object NestedLawModels:
  final case class Child(code: Int, active: Boolean) derives ConfigCodec
  final case class Parent(
      child: Child,
      items: Vector[Child],
      tags: Chunk[String],
      mapping: Map[String, Int],
      ratio: Double
  ) derives ConfigCodec

  given Schema[Child] = Schema.derived
  given Schema[Parent] = Schema.derived

class NestedBindingLaws extends PropertyTest[Any]:
  import NestedLawModels.*

  "R72 Generated nested products, collections, maps, and Doubles round-trip through ConfigCodec and SchemaConfig" -
    forAll(Gen.int, Gen.boolean) { (n, flag) =>
      val ratio = ((n % 1000).toDouble) / 10.0
      val model = Parent(
        child = Child(n, flag),
        items = Vector(Child(n, flag), Child(n ^ 1, !flag)),
        tags = Chunk(s"t-$n", "stable"),
        mapping = Map("a" -> n, "b" -> (n % 100)),
        ratio = ratio
      )
      val codec = ConfigCodec[Parent]
      val encoded = codec.encode(model)
      assert(codec.decode(ConfigNode.fromValue(encoded)) == Result.succeed(model))

      val schemaCodec = SchemaConfig.codec[Parent]
      val schemaEncoded = schemaCodec.encode(model)
      assert(schemaCodec.decode(ConfigNode.fromValue(schemaEncoded)) == Result.succeed(model))
    }
end NestedBindingLaws
