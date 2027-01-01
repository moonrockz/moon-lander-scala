package moonrockz.lander.logging.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.logging.{Stream as _, *}
import moonrockz.lander.logging.Stream
import moonrockz.lander.testkit.must

abstract class ConsoleContract extends Test[Async]:
  def render(record: LogRecord, includeContext: Boolean): String

  "R60 escape controls but preserve tabs and indentation" in {
    val event = LogEvent.bind(
      Level.Warning,
      Some("app"),
      "a\u001b\r\n\t🌙\u0000\u007f\u0080",
      Seq.empty,
      Some(ConsoleContract.Fault("one\ntwo"))
    )
    val expected =
      "1970-01-01T00:00:00.000Z [WRN] app: a\\x1b\\x0d\n    \t🌙\\x00\\x7f\\x80\n    one\n    two"
    assert(render(LogRecord(0, Instant.Epoch, event), false) == expected)
  }

  "R61 preserve duplicate history beside special user fields" in {
    val event = LogEvent.bind(
      Level.Information,
      None,
      "{Count} {Count} {duplicateProperties} {__proto__}",
      Seq(Arg(2), Arg(3), Arg("value"), Arg(Double.NaN))
    )
    val data = ConsolePayload.split(render(LogRecord(0, Instant.Epoch, event), true))._2
    assert(
      data.contains(
        """{"properties":{"Count":3,"duplicateProperties":"value","__proto__":null},"duplicateProperties":{"Count":[2,3]}}"""
      )
    )
  }

  "R62 charge rendered metadata and retain a healthy destination" in Clock.withTimeControl { _ =>
    Scope.run {
      for
        events <- AtomicRef.init(Vector.empty[String])
        closes <- AtomicInt.init
        sink = Destination(
          SinkTarget.Console(Stream.Stderr),
          r => render(r, true),
          (_, line) => events.updateAndGet(_ :+ line).unit,
          () => closes.incrementAndGet.unit
        )
        broken = Destination(
          SinkTarget.Custom(must(SinkName.parse("other"))),
          _ => "",
          (_, _) => Sync.defer(sys.error("fault"))
        )
        limits = must(Limits.create(3, 512, 100, 5.seconds))
        logger <- Session.open(Vector(sink, broken), limits = limits)
        _ <- logger.logger.withProperty("data", "🌙" * 30).info("short")
        _ <- logger.logger.info("one")
        _ <- logger.logger.info("two")
        drained <- logger.drain
        closed <- logger.close
        again <- logger.close
        lines <- events.get
        count <- closes.get
      yield
        assert(lines.map(_.takeRight(3)) == Vector("one", "two"))
        assert(drained.oversized == 1 && drained.failures.nonEmpty)
        assert(again == closed && count == 1)
    }
  }
end ConsoleContract

object ConsoleContract:
  /** An error whose text is exactly `text`. */
  final private class Fault(text: String) extends Exception(text):
    override def toString: String = text
