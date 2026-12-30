package moonrockz.lander.signalr.compat

import kyo.test.*
import moonrockz.lander.signalr.HubValue

/** The sample record has the wire form that the .NET and JavaScript fixtures write (`R148`). */
class SampleTest extends Test[Any]:
  /** What `System.Text.Json` writes for the sample of the ASP.NET Core fixture, with the camelCase
    * names of SignalR.
    */
  private val sourceText =
    """{"userName":"ana é 😀","priority":2,"data":"AAH+/w==","sentAt":"2026-12-01T10:15:00.1234567Z",""" +
      """"total":9007199254740991,"grid":[[1,2],[],[-3]]}"""

  private def value(text: String): HubValue =
    HubValue.parseJson(text).getOrElse(sys.error(s"The text is no JSON: $text"))

  "R148 the wire text of the source is read as the sample record" in
    assert(Sample.codec.decode(value(sourceText)).toEither == Right(Sample.standard))

  "R148 the sample record is written with camelCase names, the enum as a number, the bytes as base64, and seven fraction digits" in {
    val written =
      Sample.codec.encode(Sample.standard).getOrElse(sys.error("The sample has no wire form."))
    val text = written.toJsonText
    assert(value(text) == value(sourceText))
    assert(text.contains(""""priority":2"""))
    assert(text.contains(""""data":"AAH+/w==""""))
    assert(text.contains(""""sentAt":"2026-12-01T10:15:00.1234567Z""""))
    assert(text.contains(""""total":9007199254740991"""))
    assert(text.contains(""""grid":[[1,2],[],[-3]]"""))
    assert(Sample.codec.decode(value(text)).toEither == Right(Sample.standard))
  }

  "R148 a record with another enum number, or with no user name, is not read as a sample" in {
    assert(
      Sample.codec
        .decode(value(sourceText.replace(""""priority":2""", """"priority":7""")))
        .isFailure
    )
    assert(Sample.codec.decode(value(sourceText.replace("userName", "name"))).isFailure)
  }
end SampleTest
