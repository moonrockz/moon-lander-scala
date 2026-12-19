package moonrockz.lander.logging.tck

import kyo.Instant
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.logging.*

class ConsoleTest extends ConsoleContract:
  def render(record: LogRecord, includeContext: Boolean) =
    ConsolePayload.render(record, includeContext)

class ConsolePayloadLaws extends PropertyTest[Any]:
  "R61 text and numeric metadata have one unambiguous separator" - forAll(Gen.int) { n =>
    val event = LogEvent.bind(Level.Information, None, "x\u0000{n}", Seq(Arg(n)))
    val line = ConsolePayload.render(LogRecord(1, Instant.Epoch, event))
    val (text, data) = ConsolePayload.split(line)
    assert(line.count(_ == 0) == 1 && text.endsWith("x\\x00" + n))
    assert(data.contains("{\"n\":" + n + "}"))
  }
