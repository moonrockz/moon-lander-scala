package moonrockz.lander.logging

import kyo.*
import kyo.test.*
import kyo.test.prop.*

/** A test for each pinned test of `formatting/format_test.mbt`, for the two of
  * `formatting/context_format_test.mbt` about text, and for the two of `settings_test.mbt` about
  * colors.
  */
class ConsoleParityTest extends Test[Any]:
  import ConsoleSamples.*

  "a raw text is no visible line, and a visible line has no control character but TAB" in {
    import scala.compiletime.testing.typeChecks
    assert(typeChecks("""val line: VisibleLine = VisibleLine.of("text")"""))
    assert(!typeChecks("""val line: VisibleLine = "text" """))
    assert(VisibleLine.of("a\tb\n\u001b[2J").text == "a\tb\\x0a\\x1b[2J")
    assert(VisibleLine.split("a\r\n\u009b").map(_.text) == Vector("a\\x0d", "\\x9b"))
  }

  "R604 formatting/format_test.mbt" - {
    "plain console output matches the examples byte for byte" in {
      val output = examples.map(Format.console(_, Theme.Plain)).mkString
      assert(
        output ==
          """[14:23:07.012Z TRC] workspace.discovery: Inspecting /work/acme/src
            |[14:23:07.018Z DBG] config.loader: Selected environment Development
            |[14:23:07.024Z INF] workspace.loader: Loaded 3 files from src
            |[14:23:07.035Z WRN] config.loader: Configuration file optional.toml was not found
            |[14:23:07.041Z ERR] build.compiler: Compilation failed for app.mbt
            |    CompilerError: Unknown identifier calculate_total
            |      at app.mbt:42
            |[14:23:07.049Z CRT] app: Startup failed; shutting down
            |""".stripMargin.replace("\r\n", "\n")
      )
    }

    "a console event without a category has no category separator" in {
      val record = sample(
        Level.Information,
        None,
        "Loaded {Count} files from {Path}",
        Seq(Arg(3), Arg("src")),
        millis = 24
      )
      assert(Format.console(record) == "[14:23:07.024Z INF] Loaded 3 files from src\n")
      assert(Format.text(record) == "2026-10-27T14:23:07.024Z [INF] Loaded 3 files from src\n")
    }

    "text file output matches the examples byte for byte" in {
      val summary = sample(
        Level.Information,
        Some("build.summary"),
        "Build summary:\nCompiled {Modules} modules\nCompleted in {Millis} ms",
        Seq(Arg(12), Arg(840)),
        millis = 1100
      )
      val output = (examples.slice(2, 5) :+ summary).map(Format.text(_)).mkString
      assert(
        output ==
          """2026-10-27T14:23:07.024Z [INF] workspace.loader: Loaded 3 files from src
            |2026-10-27T14:23:07.035Z [WRN] config.loader: Configuration file optional.toml was not found
            |2026-10-27T14:23:07.041Z [ERR] build.compiler: Compilation failed for app.mbt
            |    CompilerError: Unknown identifier calculate_total
            |      at app.mbt:42
            |2026-10-27T14:23:08.100Z [INF] build.summary: Build summary:
            |    Compiled 12 modules
            |    Completed in 840 ms
            |""".stripMargin.replace("\r\n", "\n")
      )
    }

    "control characters become visible text before any style" in {
      val record = sample(
        Level.Warning,
        Some("cat\u001b]0;title\u0007"),
        "Value {Input}\r\nnext\tline\u007f",
        Seq(Arg("\u001b[2Jcleared\u009b31m\u0000"))
      )
      val plain = Format.console(record, Theme.Plain)
      assert(
        plain == "[14:23:07.000Z WRN] cat\\x1b]0;title\\x07: " +
          "Value \\x1b[2Jcleared\\x9b31m\\x00\\x0d\n    next\tline\\x7f\n"
      )
      assert(unstyled(Format.console(record, Theme.Literate)) == plain)
      val text = Format.text(record)
      assert(!text.contains("\u001b") && !text.contains("\r"))
      assert(text.contains("\\x1b[2Jcleared"))
    }

    "an error with CR LF line ends shows the CR and indents each line" in {
      val record =
        sample(Level.Error, None, "Failed", Seq.empty, error = Some(Fault("first\r\nsecond")))
      assert(
        Format.text(record) ==
          "2026-10-27T14:23:07.000Z [ERR] Failed\n    first\\x0d\n    second\n"
      )
    }

    "literate output styles each part and plain output has none" in {
      def styled(code: String, text: String) = s"\u001b[${code}m$text\u001b[0m"
      assert(
        Format.console(examples(2), Theme.Literate) ==
          styled("90", "[14:23:07.024Z ") + styled("97", "INF") + styled("90", "]") + " " +
          styled("90", "workspace.loader:") + " " + styled("37", "Loaded ") + styled("95", "3") +
          styled("37", " files from ") + styled("96", "src") + "\n"
      )
      assert(!Format.console(examples(2), Theme.Plain).contains("\u001b"))
    }

    "each JSON type of a value has its own style" in {
      val record = sample(
        Level.Information,
        None,
        "{N}{S}{T}{F}{Z}{A}{O}",
        Seq(
          Arg(1.5),
          Arg("s"),
          Arg(true),
          Arg(false),
          Arg(LogValue.empty),
          Arg(LogValue.encode(Vector(1))),
          Arg(LogValue.encode(Map("k" -> 1)))
        )
      )
      val literate = Format.console(record, Theme.Literate)
      Vector(
        "95" -> "1.5",
        "96" -> "s",
        "94" -> "true",
        "94" -> "false",
        "34" -> "null",
        "92" -> "[1]",
        "92" -> "{\"k\":1}"
      ).foreach((code, text) => assert(literate.contains(s"\u001b[${code}m$text\u001b[0m"), text))
      assert(unstyled(literate) == Format.console(record, Theme.Plain))
    }

    "each level code has its own emphasis" in {
      val lines = examples.map(Format.console(_, Theme.Literate))
      Vector(
        "90" -> "TRC",
        "37" -> "DBG",
        "97" -> "INF",
        "93" -> "WRN",
        "97;41" -> "ERR",
        "1;97;41" -> "CRT"
      ).zip(lines).foreach { case ((code, level), line) =>
        assert(line.contains(s"\u001b[${code}m$level\u001b[0m"), level)
      }
      assert(
        lines(4).contains(
          "\n    \u001b[91mCompilerError: Unknown identifier calculate_total\u001b[0m" +
            "\n    \u001b[91m  at app.mbt:42\u001b[0m\n"
        )
      )
    }

    "literate output without styles equals plain output for each event" in {
      val more = Vector(
        sample(Level.Information, None, "Multi\nline {Value}\n", Seq(Arg("a\nb")), millis = 1),
        sample(Level.Information, Some("empty"), "", Seq.empty)
      )
      (examples ++ more).foreach { record =>
        val literate = Format.console(record, Theme.Literate)
        val plain = Format.console(record, Theme.Plain)
        assert(unstyled(literate) == plain && !plain.contains("\u001b"))
        assert(closed(literate) && literate.endsWith("\n"))
      }
    }

    "a value with a line break continues on an indented line" in {
      val record =
        sample(Level.Information, Some("c"), "Multi\nline {Value}\n", Seq(Arg("a\nb")))
      assert(
        Format.console(record) ==
          "[14:23:07.000Z INF] c: Multi\n    line a\n    b\n    \n"
      )
    }
  }

  "R604 formatting/context_format_test.mbt" - {
    "console and text formatting omit context by default and render escaped context on opt-in" in {
      val record = sample(
        Level.Information,
        Some("morphir.build"),
        "Loaded {Count} files",
        Seq(Arg(3)),
        millis = 24,
        context = Vector("RequestId" -> "req-42", "Note" -> "\u001b[2J\r")
      )
      assert(
        Format.console(record) == "[14:23:07.024Z INF] morphir.build: Loaded 3 files\n"
      )
      assert(
        Format.text(record) == "2026-10-27T14:23:07.024Z [INF] morphir.build: Loaded 3 files\n"
      )
      val plain = Format.console(record, Theme.Plain, includeContext = true)
      assert(
        plain == "[14:23:07.024Z INF] morphir.build: Loaded 3 files " +
          "{RequestId=req-42 Note=\\x1b[2J\\x0d}\n"
      )
      assert(
        Format.text(record, includeContext = true) ==
          "2026-10-27T14:23:07.024Z [INF] morphir.build: Loaded 3 files " +
          "{RequestId=req-42 Note=\\x1b[2J\\x0d}\n"
      )
      val literate = Format.console(record, Theme.Literate, includeContext = true)
      assert(literate.endsWith("\u001b[0m\n") && unstyled(literate) == plain)
    }

    "context block stays on first event line and escapes LF in context values" in {
      val record = sample(
        Level.Information,
        None,
        "Line 1\nLine 2",
        Seq.empty,
        millis = 24,
        context = Vector("Note" -> "first\nsecond", "RequestId" -> "req-7")
      )
      val plain = Format.console(record, Theme.Plain, includeContext = true)
      assert(
        plain == "[14:23:07.024Z INF] Line 1 {Note=first\\x0asecond RequestId=req-7}\n" +
          "    Line 2\n"
      )
      assert(unstyled(Format.console(record, Theme.Literate, includeContext = true)) == plain)
      assert(
        Format.text(record, includeContext = true) ==
          "2026-10-27T14:23:07.024Z [INF] Line 1 {Note=first\\x0asecond RequestId=req-7}\n" +
          "    Line 2\n"
      )
    }
  }

  "R604 A property contains an ANSI sequence" in {
    val attack = "\u001b[2J\u001b]0;title\u0007"
    val record = sample(Level.Information, Some("app"), "Name {Name}", Seq(Arg(attack)))
    val shown = "app: Name \\x1b[2J\\x1b]0;title\\x07\n"
    assert(Format.console(record) == s"[14:23:07.000Z INF] $shown")
    assert(Format.text(record) == s"2026-10-27T14:23:07.000Z [INF] $shown")
    // With styles, the only escape characters are the ones of the formatter.
    val literate = Format.console(record, Theme.Literate)
    assert(unstyled(literate) == Format.console(record) && closed(literate))
    JsonProperties.values.foreach { layout =>
      val line = Format.json(record, layout)
      assert(!line.exists(c => c.isControl && c != '\n'), line)
      val properties = ujson.read(line)("properties")
      val value = layout match
        case JsonProperties.OrderedArray => properties(0)("value")
        case JsonProperties.NamedObject => properties("Name")
      assert(value.str == attack)
    }
  }

  "R604 the context comes before the error text" in {
    val record = sample(
      Level.Error,
      None,
      "Failed",
      Seq.empty,
      error = Some(Fault("why")),
      context = Vector("RequestId" -> "req-7")
    )
    assert(
      Format.console(record, includeContext = true) ==
        "[14:23:07.000Z ERR] Failed {RequestId=req-7}\n    why\n"
    )
  }

  "R605 Styled values are distinct from text" in {
    val record = sample(
      Level.Information,
      None,
      "Saved {Name} {Count} {Done} {Next}",
      Seq(Arg("main.mbt"), Arg(3), Arg(true), Arg(LogValue.empty))
    )
    val styled = Format.console(record, Theme.Literate)
    val plain = Format.console(record, Theme.Plain)
    def part(code: Int, text: String) = s"\u001b[${code}m$text\u001b[0m"
    assert(
      styled.endsWith(
        part(37, "Saved ") + part(96, "main.mbt") + part(37, " ") + part(95, "3") +
          part(37, " ") + part(94, "true") + part(37, " ") + part(34, "null") + "\n"
      ),
      styled
    )
    assert(plain == "[14:23:07.000Z INF] Saved main.mbt 3 true null\n")
    assert(unstyled(styled) == plain)
  }

  "R605 settings_test.mbt" - {
    import TerminalCapability.*

    "Redirected and unknown terminals stay plain" in {
      Vector(Redirected, Unknown).foreach { terminal =>
        val line = written(ConsoleSettings(), terminal, hint())
        assert(line == "[14:23:07.024Z INF] workspace.loader: Loaded 3 files from src\n")
      }
      assert(written(ConsoleSettings(), ColorTerminal, hint()).contains('\u001b'))
    }

    "NO_COLOR and explicit force" in {
      val refused = hint("NO_COLOR" -> "1")
      def styled(color: Color, terminal: TerminalCapability) =
        written(ConsoleSettings(color = color), terminal, refused).contains('\u001b')
      Vector(ColorTerminal, PlainTerminal, Redirected, Unknown).foreach { terminal =>
        assert(!styled(Color.Auto, terminal) && !styled(Color.Never, terminal))
        assert(styled(Color.Always, terminal))
      }
    }

    "Auto colors need a color terminal, no NO_COLOR and a terminal that is not dumb" in {
      val none = hint()
      assert(Color.Auto.styles(ColorTerminal, none))
      Vector(PlainTerminal, Redirected, Unknown).foreach { terminal =>
        assert(!Color.Auto.styles(terminal, none) && Color.Always.styles(terminal, none))
      }
      assert(!Color.Auto.styles(ColorTerminal, hint("NO_COLOR" -> "1")))
      assert(Color.Auto.styles(ColorTerminal, hint("NO_COLOR" -> "")))
      assert(!Color.Auto.styles(ColorTerminal, hint("TERM" -> "dumb")))
      assert(Color.Auto.styles(ColorTerminal, hint("TERM" -> "xterm-256color")))
      assert(Color.Always.styles(ColorTerminal, hint("NO_COLOR" -> "1")))
      assert(!Color.Never.styles(ColorTerminal, none))
    }

    "a console renders Literate only when its color mode permits styles" in {
      val none = hint()
      val auto = ConsoleSettings()
      assert(auto.renderTheme(ColorTerminal, none) == Theme.Literate)
      assert(auto.renderTheme(Redirected, none) == Theme.Plain)
      assert(auto.renderTheme(Unknown, none) == Theme.Plain)
      val forced = ConsoleSettings(moonrockz.lander.logging.Stream.Stdout, Color.Always)
      assert(forced.renderTheme(Unknown, none) == Theme.Literate)
      assert(forced.copy(theme = Theme.Plain).renderTheme(ColorTerminal, none) == Theme.Plain)
      val plain = ConsoleSettings(color = Color.Never)
      assert(plain.renderTheme(ColorTerminal, none) == Theme.Plain)
    }
  }
end ConsoleParityTest

class ConsoleFormatLaws extends PropertyTest[Any]:
  import ConsoleSamples.*

  // Characters with a rule of their own, and some without one.
  private val texts = Gen.string.map(text =>
    text.zipWithIndex
      .map((c, i) => if i % 3 == 0 then special(c.toInt % special.length) else c)
      .mkString
  )

  "R604 no input adds a style, a control character or a line without its indent" -
    forAll(texts, texts, texts) { (category, value, fault) =>
      val record = sample(
        Level.Error,
        Some(category),
        value + "{Value}",
        Seq(Arg(fault)),
        error = Some(Fault(fault)),
        context = Vector(category -> value)
      )
      val plain = Format.console(record, Theme.Plain, includeContext = true)
      val literate = Format.console(record, Theme.Literate, includeContext = true)
      assert(!plain.exists(c => c.isControl && c != '\n' && c != '\t'))
      assert(plain.endsWith("\n"))
      assert(plain.dropRight(1).split("\n", -1).drop(1).forall(_.startsWith("    ")))
      assert(unstyled(literate) == plain && closed(literate))
      assert(
        Format.text(record, includeContext = true).drop("2026-10-27T14:23:07.000Z [ERR] ".length) ==
          plain.drop("[14:23:07.000Z ERR] ".length)
      )
    }

  private lazy val special = "\u001b\n\r\t\u0000\u007f\u009b[m{}\ud83c"
end ConsoleFormatLaws

private object ConsoleSamples:
  /** An error whose text is exactly `text`. */
  final class Fault(text: String) extends Exception(text):
    override def toString: String = text

  /** An event at 2026-10-27T14:23:07 and `millis` milliseconds. */
  def sample(
      level: Level,
      category: Option[String],
      template: String,
      args: Seq[Arg],
      millis: Long = 0,
      error: Option[Throwable] = None,
      context: Vector[(String, String)] = Vector.empty
  ): LogRecord =
    val time = Instant.fromJava(java.time.Instant.ofEpochMilli(1793110987000L + millis))
    val event = LogEvent
      .bind(level, category, template, args, error)
      .enrich(context.map((name, value) => Property.of(name, value)))
    LogRecord(1, time, event)

  /** The console events of the pinned examples, from `TRC` to `CRT`. */
  val examples: Vector[LogRecord] = Vector(
    sample(
      Level.Trace,
      Some("workspace.discovery"),
      "Inspecting {Path}",
      Seq(Arg("/work/acme/src")),
      12
    ),
    sample(
      Level.Debug,
      Some("config.loader"),
      "Selected environment {Environment}",
      Seq(Arg("Development")),
      18
    ),
    sample(
      Level.Information,
      Some("workspace.loader"),
      "Loaded {Count} files from {Path}",
      Seq(Arg(3), Arg("src")),
      24
    ),
    sample(
      Level.Warning,
      Some("config.loader"),
      "Configuration file {File} was not found",
      Seq(Arg("optional.toml")),
      35
    ),
    sample(
      Level.Error,
      Some("build.compiler"),
      "Compilation failed for {File}",
      Seq(Arg("app.mbt")),
      41,
      Some(Fault("CompilerError: Unknown identifier calculate_total\n  at app.mbt:42"))
    ),
    sample(Level.Critical, Some("app"), "Startup failed; shutting down", Seq.empty, 49)
  )

  /** The pinned event `Loaded 3 files from src` as the console destination writes it. */
  def written(settings: ConsoleSettings, kind: TerminalCapability, colors: ColorHint): String =
    val io = new ConsoleIo:
      def terminal(stream: moonrockz.lander.logging.Stream) = kind
      def hint = colors
      def write(stream: moonrockz.lander.logging.Stream, text: String) = Result.unit
    ConsoleOutput.destination(settings, io).render(examples(2))

  def hint(variables: (String, String)*): ColorHint = ColorHint.of(variables.toMap.get)

  /** `text` without its ANSI styles. */
  def unstyled(text: String): String = text.replaceAll("\u001b\\[[0-9;]*m", "")

  /** True when each style has its end before the next line feed. */
  def closed(text: String): Boolean =
    text.split("\n", -1).forall { line =>
      "\u001b\\[([0-9;]*)m".r
        .findAllMatchIn(line)
        .map(_.group(1))
        .toVector
        .lastOption
        .forall(_ == "0")
    }
end ConsoleSamples
