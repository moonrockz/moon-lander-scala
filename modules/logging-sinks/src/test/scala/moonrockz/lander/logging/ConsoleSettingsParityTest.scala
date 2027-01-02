package moonrockz.lander.logging

import kyo.{Async, Result, <}
import kyo.test.*

/** A test for each of the two pinned tests of `settings_test.mbt` about colors, and the pinned
  * scenarios about the context in the text of a destination.
  */
class ConsoleSettingsParityTest extends Test[Any]:
  import ConsoleSamples.{sample, unstyled}
  import ConsoleSettingsParityTest.*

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

  "R639 The context in the text of a destination" - {
    "Default console and text output stay unchanged" in
      assert(
        texts(ConsoleSettings(), SinkSettingsParityTest.acme()) == Vector(
          "[14:23:07.024Z INF] Loaded 3\n",
          "2026-10-27T14:23:07.024Z [INF] Loaded 3\n"
        )
      )

    "Opt-in context rendering escapes terminal control characters" in {
      val record = sample(
        Level.Information,
        None,
        "Loaded {Count}",
        Seq(Arg(3)),
        millis = 24,
        context = Vector("RequestId" -> "req-42", "Note" -> "\u001b[2J")
      )
      val file = SinkSettingsParityTest.acme().copy(context = true)
      val shown = "Loaded 3 {RequestId=req-42 Note=\\x1b[2J}\n"
      assert(
        texts(ConsoleSettings(context = true), file, record) ==
          Vector(s"[14:23:07.024Z INF] $shown", s"2026-10-27T14:23:07.024Z [INF] $shown")
      )
      val forced = ConsoleSettings(color = Color.Always, context = true)
      val styled = console(forced, TerminalCapability.Unknown, hint()).render(record)
      assert(unstyled(styled) == s"[14:23:07.024Z INF] $shown" && styled.endsWith("\u001b[0m\n"))
    }
  }
end ConsoleSettingsParityTest

private object ConsoleSettingsParityTest:
  /** The console destination of `settings` on a stream of the kind `kind`. */
  def console(settings: ConsoleSettings, kind: TerminalCapability, colors: ColorHint): Destination =
    val io = new ConsoleIo:
      def terminal(stream: Stream) = kind
      def hint = colors
      def write(stream: Stream, text: String): Result[String, Unit] < Async = Result.unit
    ConsoleOutput.destination(settings, io)

  /** The pinned event `Loaded 3 files from src` as the console destination writes it. */
  def written(settings: ConsoleSettings, kind: TerminalCapability, colors: ColorHint): String =
    console(settings, kind, colors).render(ConsoleSamples.examples(2))

  /** The text of `record` on a redirected console and in a text file. */
  def texts(
      settings: ConsoleSettings,
      file: FileSettings[String],
      record: LogRecord = RecordFormatParityTest.withContext
  ): Vector[String] = Vector(
    console(settings, TerminalCapability.Redirected, hint()).render(record),
    file.render(record)
  )

  def hint(variables: (String, String)*): ColorHint = ColorHint.of(variables.toMap.get)
end ConsoleSettingsParityTest
