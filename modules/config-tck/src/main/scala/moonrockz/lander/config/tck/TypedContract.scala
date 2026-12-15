package moonrockz.lander.config.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName

/** Provider contract for typed sections, exact values and source attribution. */
abstract class TypedContract extends Test[Any]:
  def provider: TypedProvider
  private val app = AppName.parse("check").getOrElse(sys.error("app"))
  private val base = Inputs(app, Map.empty)
  private val port = KeyPath.parse("server.port").getOrElse(sys.error("key"))
  private val server = KeyPath.parse("server").getOrElse(sys.error("key"))
  final private case class Settings(port: Int) derives ConfigDecoder
  private val binding = Binding[Settings](server)
  "R11–12 Typed default and override retain the selected origin" in {
    val defaults = Settings(8080)
    val missing = provider.section(base, server).flatMap(binding.bind(_, Some(defaults)))
    assert(missing == Result.succeed(Bound(defaults, Map(port -> Origin.BindingDefault))))
    val variable = "CHECK_SERVER__PORT"
    val supplied = base.copy(env = Map(variable -> "8081"))
    val resolved = provider.section(supplied, server).flatMap(binding.bind(_, Some(defaults)))
    assert(
      resolved == Result.succeed(Bound(Settings(8081), Map(port -> Origin.Environment(variable))))
    )
  }

  "R10 Preserve exact JSON integers and reject rounding" in {
    val key = "CHECK_SERVER"
    for raw <- List(
        "9007199254740993",
        Long.MinValue.toString,
        Long.MaxValue.toString,
        "0",
        "-1",
        "9223372036854775808",
        "1.5",
        "1e2",
        "\"8080\""
      )
    do
      val input = base.copy(env = Map(key -> s"""{"port":$raw}"""))
      val value = provider.section(input, port).getOrElse(fail("load")).getOrElse(fail("missing"))
      assert(value.value == raw.toLongOption.fold[Value](if raw.startsWith("\"") then
        Value.Text("8080")
      else Value.Other)(Value.Whole.apply))
    end for
  }

  "R13 and R15 Malformed and non-text time limits" in {
    val decoder = ConfigDecoder[moonrockz.lander.core.TimeLimit]
    def limit(raw: String) = provider
      .section(base.copy(env = Map("CHECK_SERVER__PORT" -> raw)), port)
      .getOrElse(fail("load"))
      .getOrElse(fail("missing"))
    assert(decoder.decode(limit("1m 30s")).map(_.millis) == Result.succeed(90000))
    assert(decoder.decode(limit("5000")).isFailure)
    val bad = decoder.decode(limit("30sentinel"))
    assert(bad.isFailure && !bad.toString.contains("sentinel"))
  }

  "R10–12 Preserve section presence and table provenance" in {
    val empty = Value.Table(Map.empty)
    val file = Origin.File("check.toml")
    def supplied(value: Value, env: Map[String, String] = Map.empty) =
      provider
        .section(base.copy(file = Result.succeed(Map("server" -> value)), env = env), server)
        .getOrElse(fail("resolution"))
    assert(binding.optional(None) == Result.succeed(None))
    assert(binding.bind(None) == Result.fail(ConfigError.UnsetSection(server)))
    for table <- List(empty, Value.Table(Map("extra" -> Value.Flag(false)))) do
      assert(supplied(table).nonEmpty)
      assert(binding.optional(supplied(table)).isFailure)
      assert(
        binding.bind(supplied(table), Some(Settings(1))).map(_.value) == Result.succeed(Settings(1))
      )
    val replaced = supplied(empty, Map("CHECK_SERVER" -> "plain"))
    assert(binding.optional(replaced).isFailure)
    assert(binding.bind(replaced, Some(Settings(1))).isFailure)
    val nested = Value.Table(Map("port" -> Value.Table(Map("a" -> Value.Whole(1)))))
    val a = "CHECK_SERVER__PORT__A"
    val b = "CHECK_SERVER__PORT__B"
    def sources(env: Map[String, String]): Vector[Origin] =
      binding.bind(supplied(nested, env)) match
        case Result.Failure(ConfigError.Decode(at, _, sources)) if at == port => sources
        case _ => fail("expected table error")
    assert(sources(Map(b -> "2")) == Vector(file, Origin.Environment(b)))
    assert(sources(Map(b -> "2", a -> "3")) == Vector(Origin.Environment(a), Origin.Environment(b)))
  }

  "R11 Name the missing member and blame the section's contributors" in {
    val file = Value.Table(Map("min_workers" -> Value.Whole(2)))
    val input = base.copy(file = Result.succeed(Map("server" -> file)))
    val result = provider.section(input, server).flatMap(binding.bind(_))
    val expected = ConfigError.Decode(
      server,
      DecodeError.MissingField("port"),
      Vector(Origin.File("check.toml"))
    )
    assert(result == Result.fail(expected))
    assert(expected.message == "server: missing field port [file check.toml]")
  }

  "R11 Empty sections and rejected empty tables retain only a real supplying origin" in {
    val empty = Value.Table(Map.empty)
    val file = Origin.File("check.toml")
    def read(table: Value) =
      val input = base.copy(file = Result.succeed(Map("server" -> table)))
      provider.section(input, server).flatMap(binding.bind(_))

    val missing = DecodeError.MissingField("port")
    val wrong = DecodeError.Rejected("expected signed 32-bit integer", Some("port"))
    assert(read(empty) == Result.fail(ConfigError.Decode(server, missing, Vector(file))))
    assert(
      read(Value.Table(Map("port" -> empty))) == Result.fail(
        ConfigError.Decode(port, wrong, Vector(file))
      )
    )

    val inMemory = ConfigValue.Record(Map.empty)
    assert(
      binding.bind(Some(ConfigNode.fromValue(inMemory))) ==
        Result.fail(ConfigError.Decode(server, missing, Vector.empty))
    )
    val record = ConfigValue.Record(Map("port" -> inMemory))
    assert(
      binding.bind(Some(ConfigNode.fromValue(record))) ==
        Result.fail(ConfigError.Decode(port, wrong, Vector.empty))
    )
  }

  "R10 Nested JSON null leaves a sibling and no synthetic field" in {
    val input = base.copy(env = Map("CHECK_SERVER" -> """{"limits":{"port":null,"workers":3}}"""))
    val limits = provider
      .section(input, server)
      .getOrElse(fail("resolve"))
      .getOrElse(fail("server"))
      .fields("limits")
    assert(
      limits.fields.keySet == Set("workers") && limits.fields("workers").value == Value.Whole(3)
    )
  }
  "R10 Direct integers keep exact signed boundaries and booleans" in {
    val variable = "CHECK_SERVER__PORT"
    for n <- List(Long.MinValue, Long.MaxValue, 9007199254740993L) do
      val input = base.copy(env = Map(variable -> n.toString))
      val node = provider.section(input, port).getOrElse(fail("load")).getOrElse(fail("node"))
      assert(node.value == Value.Whole(n) && node.sources == Vector(Origin.Environment(variable)))
    val input = base.copy(env = Map(variable -> "FALSE"))
    assert(
      provider.section(input, port).map(_.map(_.value)) == Result.succeed(Some(Value.Flag(false)))
    )
  }
end TypedContract
