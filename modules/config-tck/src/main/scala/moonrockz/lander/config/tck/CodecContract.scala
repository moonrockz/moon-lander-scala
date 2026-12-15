package moonrockz.lander.config.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName

object CodecFields:
  opaque type ReadPort = Int
  object ReadPort:
    given ConfigDecoder[ReadPort] = ConfigDecoder[Int].emap(n =>
      if n > 0 then Result.succeed(n) else Result.fail(DecodeError("positive port required"))
    )
    def standard: ReadPort = 8080

  opaque type WritePort = Int
  object WritePort:
    def standard: WritePort = 8080
    given ConfigEncoder[WritePort] = ConfigEncoder[Int].contramap(identity)

object CodecFixtures:
  import CodecFields.*
  final case class ReadOnly(port: ReadPort) derives ConfigDecoder
  final case class WriteOnly(port: WritePort, strictMode: Boolean) derives ConfigEncoder
  final case class Record(strictMode: Boolean, count: Long) derives ConfigCodec

/** Independent fixtures for reading, writing and binding with a typed provider. */
abstract class CodecContract extends Test[Any]:
  import CodecFixtures.*
  import CodecFields.*

  def provider: TypedProvider
  private val key = KeyPath.parse("server").getOrElse(sys.error("key"))
  private val app = AppName.parse("check").getOrElse(sys.error("app"))
  "R16 No encoder needed for a checked opaque field or its default" in {
    val binding = Binding[ReadOnly](key)
    val standard = ReadOnly(ReadPort.standard)
    assert(binding.bind(None, Some(standard)).map(_.value) == Result.succeed(standard))
    val input = Inputs(app, Map.empty, env = Map("CHECK_SERVER__PORT" -> "0"))
    val result = provider.section(input, key).flatMap(binding.bind(_, Some(standard)))
    assert(result match
      case Result.Failure(err) =>
        err.message == "server.port: positive port required [environment CHECK_SERVER__PORT]"
      case _ => false)
  }

  "R17 Encode without a decoder" in {
    val encoder = ConfigEncoder
      .derived[WriteOnly]
      .aliased(Map("strictMode" -> "strict_mode"))
      .getOrElse(fail("alias"))
    assert(
      encoder.encode(WriteOnly(WritePort.standard, false)) == ConfigValue.Record(
        Map("port" -> ConfigValue.Whole(8080), "strict_mode" -> ConfigValue.Flag(false))
      )
    )
  }

  "R17–18 Exact independent fixture, aliases, no source metadata or extras" in {
    val mapping = ConfigCodec.derived[Record]
    for invalid <- List("count", "bad.path", "", "a b") do
      assert(mapping.aliased(Map("strictMode" -> invalid)).isFailure)
    assert(mapping.aliased(Map("missing" -> "key")).isFailure)
    val codec = mapping.aliased(Map("strictMode" -> "strict_mode")).getOrElse(fail("mapping"))
    val input = Inputs(
      app,
      Map.empty,
      file = Result.succeed(
        Map(
          "server" -> Value.Table(
            Map(
              "strict_mode" -> Value.Flag(false),
              "count" -> Value.Whole(9007199254740993L),
              "extra" -> Value.Text("unused")
            )
          )
        )
      )
    )
    val bound = provider
      .section(input, key)
      .flatMap(new Binding(key, codec.decoder).bind(_))
      .getOrElse(fail("bind"))
    val expected = ConfigValue.Record(
      Map("strict_mode" -> ConfigValue.Flag(false), "count" -> ConfigValue.Whole(9007199254740993L))
    )
    assert(codec.encode(bound.value) == expected)
    assert(
      codec.decode(ConfigNode.fromValue(expected)) == Result.succeed(
        Record(false, 9007199254740993L)
      )
    )
  }
end CodecContract
