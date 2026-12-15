package moonrockz.lander.config

import kyo.Result
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit

object Ports:
  opaque type Port = Int
  object Port:
    def from(n: Int): Result[DecodeError, Port] =
      if n >= 1 && n <= 65535 then Result.succeed(n)
      else Result.fail(DecodeError("port out of range"))
    extension (port: Port) def value: Int = port

object CodecExamples:
  import Ports.Port
  given ConfigDecoder[Port] = ConfigDecoder[Int].emap(Port.from)
  given ConfigEncoder[Port] = ConfigEncoder[Int].contramap(_.value)

  final case class Endpoint(port: Port, timeout: Option[TimeLimit], counter: Long)
      derives ConfigCodec

class ConfigCodecLaws extends PropertyTest[Any]:
  import CodecExamples.*
  import Ports.Port
  private def roundTrip[A](a: A)(using codec: ConfigCodec[A], scope: kyo.test.AssertScope): Unit =
    assert(codec.decode(ConfigNode.fromValue(codec.encode(a))) == Result.succeed(a))

  "R18 Scalar and validated record round trips" -
    forAll(Gen.int) { n =>
      val port = Port.from((n & Int.MaxValue) % 65535 + 1).getOrElse(sys.error("port"))
      val timeout =
        TimeLimit.ofMillis(math.max(1, n & Int.MaxValue).toLong).getOrElse(sys.error("timeout"))
      roundTrip(n)
      roundTrip(n > 0)
      roundTrip(s"input-$n")
      roundTrip(timeout)
      val count = n.toLong << 31
      roundTrip(count)
      roundTrip(Endpoint(port, Some(timeout), count))
      roundTrip(Endpoint(port, None, count))
    }
  "R18 Preserve signed bounds and optional omission" -
    forAll(Gen.oneOf(Long.MinValue, Long.MaxValue, 9007199254740993L)) { count =>
      val port = Port.from(8080).getOrElse(sys.error("port"))
      val record = Endpoint(port, None, count)
      val expected = ConfigValue.Record(
        Map("port" -> ConfigValue.Whole(8080), "counter" -> ConfigValue.Whole(count))
      )
      assert(ConfigCodec[Endpoint].encode(record) == expected)
      roundTrip(record)
    }
end ConfigCodecLaws
