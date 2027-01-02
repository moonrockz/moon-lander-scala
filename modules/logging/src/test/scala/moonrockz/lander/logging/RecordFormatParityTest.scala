package moonrockz.lander.logging

import ConsoleSamples.{examples, sample, unstyled, Fault}
import kyo.*
import kyo.test.*

/** A test for each pinned test of `formatting/json_test.mbt` that has a Scala equivalent, and for
  * the pinned scenarios about the records of a log file and about their context.
  */
class RecordFormatParityTest extends Test[Any]:
  import RecordFormatParityTest.*

  "R637 The records of a log file" - {
    "Structured values survive JSON output" in {
      val record = sample(
        Level.Error,
        Some("app"),
        "{Number} {Order} {Name} {Name}",
        Seq(Arg(2.5), order, Arg("first"), Arg("second")),
        error = Some(Fault("line one\nline two"))
      )
      val line = Format.json(record)
      assert(line.count(_ == '\n') == 1 && line.endsWith("}\n"))
      val decoded = ujson.read(line)
      assert(decoded("schemaVersion").num == 1)
      assert(
        decoded("properties") == ujson.Arr(
          property("Number", ujson.Num(2.5)),
          property("Order", orderJson),
          property("Name", ujson.Str("first")),
          property("Name", ujson.Str("second"))
        )
      )
      assert(decoded("error").str == "line one\nline two")
    }

    "Named JSON output" in {
      val record = sample(
        Level.Warning,
        Some("app"),
        "{Name} {Count} {Name}",
        Seq(Arg("first"), Arg(3), Arg("second")),
        millis = 24
      )
      val (array, named) =
        (ujson.read(Format.json(record)), ujson.read(Format.json(record, Named)))
      assert(named("schemaVersion").num == 2)
      assert(named("properties") == ujson.Obj("Name" -> "second", "Count" -> 3))
      assert(named("duplicateProperties") == ujson.Obj("Name" -> ujson.Arr("first", "second")))
      // The policy changes only the version and the properties.
      Vector("timestamp", "level", "category", "messageTemplate", "message", "error")
        .foreach(key => assert(named(key) == array(key), key))
      assert(named("timestamp").str == "2026-10-27T14:23:07.024Z")
    }

    "Human-readable file output" in
      assert(
        Format.text(examples(4)) ==
          "2026-10-27T14:23:07.041Z [ERR] build.compiler: Compilation failed for app.mbt\n" +
          "    CompilerError: Unknown identifier calculate_total\n" +
          "      at app.mbt:42\n"
      )

    "JSON Lines output matches the examples byte for byte (pinned test)" in {
      assert(Format.json(examples(2)) == loaded)
      assert(
        Format.json(examples(4)) ==
          """{"schemaVersion":1,"timestamp":"2026-10-27T14:23:07.041Z","level":"Error",""" +
          """"category":"build.compiler","messageTemplate":"Compilation failed for {File}",""" +
          """"message":"Compilation failed for app.mbt","properties":[{"name":"File","value":"app.mbt"}],""" +
          """"error":"CompilerError: Unknown identifier calculate_total\n  at app.mbt:42"}""" + "\n"
      )
    }

    "a record without category or properties has null and an empty array (pinned test)" in
      assert(
        Format.json(sample(Level.Debug, None, "Plain", Seq.empty)) ==
          """{"schemaVersion":1,"timestamp":"2026-10-27T14:23:07.000Z","level":"Debug",""" +
          """"category":null,"messageTemplate":"Plain","message":"Plain","properties":[],""" +
          """"error":null}""" + "\n"
      )

    "decoding the line recovers every value in order (pinned test)" in {
      val fault = "line one\nline two\ttab \"quoted\" \\"
      val record = sample(
        Level.Critical,
        Some("cat/egory"),
        "{Order} {Name} {Name} {Word}\n{Escape}",
        Seq(order, Arg("first"), Arg("second"), Arg("héllo ✓ 😀"), Arg("\u001b[31mred\r\n")),
        error = Some(Fault(fault))
      )
      val line = Format.json(record)
      assert(line.split("\n", -1).length == 2 && line.endsWith("}\n"))
      assert(line.startsWith("{\"schemaVersion\":1,"))
      assert(!line.exists("\u001b\r\ufeff".contains(_)))
      assert(line.contains("\\u001b[31mred\\r\\n"))
      val decoded = ujson.read(line)
      assert(
        decoded.obj.keys.toVector == Vector(
          "schemaVersion",
          "timestamp",
          "level",
          "category",
          "messageTemplate",
          "message",
          "properties",
          "error"
        )
      )
      assert(decoded("level").str == "Critical" && decoded("category").str == "cat/egory")
      assert(decoded("message").str == record.event.message)
      assert(decoded("messageTemplate").str == record.event.template)
      assert(decoded("error").str == fault)
      assert(
        decoded("properties") == ujson.Arr(
          property("Order", orderJson),
          property("Name", "first"),
          property("Name", "second"),
          property("Word", "héllo ✓ 😀"),
          property("Escape", "\u001b[31mred\r\n")
        )
      )
    }

    "a number that is not finite is null (pinned test, without the number text)" in {
      val record = sample(
        Level.Information,
        None,
        "{A} {B}",
        Seq(Arg(Double.NaN), Arg(Double.PositiveInfinity))
      )
      assert(
        Format.json(record).contains("""[{"name":"A","value":null},{"name":"B","value":null}]""")
      )
    }
  }

  "R638 The context in the records of a log file" - {
    "JSON Lines v1 includes context before event properties" in {
      val decoded = ujson.read(Format.json(withContext))
      assert(decoded("schemaVersion").num == 1)
      assert(
        decoded("properties") ==
          ujson.Arr(property("RequestId", "req-42"), property("Count", ujson.Num(3)))
      )
    }

    "Event without context keeps identical JSON Lines output" in {
      assert(Format.json(examples(2)) == loaded)
      assert(
        Format.json(examples(2), Named) == loaded
          .replace("\"schemaVersion\":1", "\"schemaVersion\":2")
          .replace(
            """[{"name":"Count","value":3},{"name":"Path","value":"src"}]""",
            """{"Count":3,"Path":"src"}"""
          )
      )
    }
  }

  "R639 The context in the text of a destination" - {
    "Default console and text output stay unchanged" in {
      val bare = sample(Level.Information, None, "Loaded {Count}", Seq(Arg(3)), millis = 24)
      destinations(context = false)
        .foreach(render => assert(render(withContext) == render(bare)))
      assert(
        destinations(context = false).map(_(withContext)) == Vector(
          "[14:23:07.024Z INF] Loaded 3\n",
          "2026-10-27T14:23:07.024Z [INF] Loaded 3\n"
        )
      )
    }

    "Opt-in context rendering escapes terminal control characters" in {
      val record = sample(
        Level.Information,
        None,
        "Loaded {Count}",
        Seq(Arg(3)),
        millis = 24,
        context = Vector("RequestId" -> "req-42", "Note" -> "\u001b[2J")
      )
      val shown = "Loaded 3 {RequestId=req-42 Note=\\x1b[2J}\n"
      assert(
        destinations(context = true).map(_(record)) ==
          Vector(s"[14:23:07.024Z INF] $shown", s"2026-10-27T14:23:07.024Z [INF] $shown")
      )
      val styled = Format.console(record, Theme.Literate, includeContext = true)
      assert(unstyled(styled) == s"[14:23:07.024Z INF] $shown" && styled.endsWith("\u001b[0m\n"))
    }
  }
end RecordFormatParityTest

private object RecordFormatParityTest:
  val Named: JsonProperties = JsonProperties.NamedObject

  /** The pinned JSON line of `Loaded 3 files from src`. */
  val loaded: String =
    """{"schemaVersion":1,"timestamp":"2026-10-27T14:23:07.024Z","level":"Information",""" +
      """"category":"workspace.loader","messageTemplate":"Loaded {Count} files from {Path}",""" +
      """"message":"Loaded 3 files from src",""" +
      """"properties":[{"name":"Count","value":3},{"name":"Path","value":"src"}],"error":null}""" +
      "\n"

  /** The pinned nested value of the property `Order`. */
  val order: Arg =
    Arg(LogValue.encode(OrderJson(1, Vector(Some(OrderLineJson("a", 2.5)), None), ok = true)))
  val orderJson: ujson.Value =
    ujson.read("""{"id":1,"lines":[{"sku":"a","qty":2.5},null],"ok":true}""")

  def property(name: String, value: ujson.Value): ujson.Value =
    ujson.Obj("name" -> name, "value" -> value)

  /** The pinned event of the scenarios about the context. */
  val withContext: LogRecord = sample(
    Level.Information,
    None,
    "Loaded {Count}",
    Seq(Arg(3)),
    millis = 24,
    context = Vector("RequestId" -> "req-42")
  )

  /** How a plain console and a text file write a record. */
  def destinations(context: Boolean): Vector[LogRecord => String] = Vector(
    Format.console(_, Theme.Plain, context),
    SinkSettingsParityTest.acme().copy(context = context).render(_)
  )
end RecordFormatParityTest

final case class OrderLineJson(sku: String, qty: Double) derives Schema
final case class OrderJson(id: Int, lines: Vector[Option[OrderLineJson]], ok: Boolean)
    derives Schema
