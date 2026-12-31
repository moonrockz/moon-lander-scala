package moonrockz.lander.config

import kyo.Result
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

class BindingTest extends Test[Any]:
  final private case class Http(timeout: Option[TimeLimit])
  private val binding = Binding[Http](must(KeyPath.parse("http")))
  private def section(fields: Map[String, ConfigValue]) = Some(
    ConfigNode.fromValue(ConfigValue.Record(fields))
  )
  "R13 Reject malformed options while allowing absence" in {
    assert(binding.bind(section(Map.empty)).map(_.value) == Result.succeed(Http(None)))
    assert(binding.bind(section(Map("timeout" -> ConfigValue.Whole(10)))).isFailure)
    val decoded = List("1m 30s", "90000ms", "90s").map(text =>
      binding
        .bind(section(Map("timeout" -> ConfigValue.Text(text))))
        .map(_.value.timeout.map(_.millis))
    )
    assert(decoded.forall(_ == Result.succeed(Some(90000))))
  }
  "R14 Validation runs once only after successful decoding" in {
    var calls = 0
    def checked(fields: Map[String, ConfigValue]) = binding
      .bind(section(fields))
      .flatMap(b =>
        Validation.validate(b) { input =>
          calls += 1
          Result.succeed(input.value)
        }
      )
    assert(checked(Map("timeout" -> ConfigValue.Text("invalid"))).isFailure && calls == 0)
    assert(checked(Map.empty).map(_.value) == Result.succeed(Http(None)) && calls == 1)
  }
  "R18 Reversible mapping and a hand-written field codec" in {
    final case class Id(raw: Long)
    given ConfigCodec[Id] = ConfigCodec[Long].imap(Id.apply)(_.raw)
    final case class Entry(id: Id) derives ConfigCodec
    val value = Entry(Id(Long.MaxValue))
    val codec = ConfigCodec[Entry]
    val encoded = codec.encode(value)
    assert(encoded == ConfigValue.Record(Map("id" -> ConfigValue.Whole(Long.MaxValue))))
    assert(codec.decode(ConfigNode.fromValue(encoded)) == Result.succeed(value))
  }
end BindingTest
