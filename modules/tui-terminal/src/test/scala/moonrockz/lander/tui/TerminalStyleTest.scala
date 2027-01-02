package moonrockz.lander.tui

import java.io.{PrintWriter, StringWriter}
import java.nio.charset.{Charset, StandardCharsets}
import kyo.test.*
import scala.compiletime.testing.typeChecks

class TerminalStyleTest extends Test[Any]:
  private def capture(line: Line, palette: Tui.Palette, charset: Charset): String =
    val text = new StringWriter()
    val out = new PrintWriter(text)
    line.spans.foreach(span => TerminalStyle.write(span, palette, charset, out))
    text.toString

  "JT.choose R12 SGR parameters cannot be exchanged with display text" in {
    assert(typeChecks("""val p: Sgr.Parameter = Sgr.color(Ink.Red, Sgr.Layer.Foreground)"""))
    assert(typeChecks("""val p: Sgr.Parameter = Sgr.attribute(Attribute.Bold)"""))
    assert(!typeChecks("""Line.plain(Sgr.color(Ink.Red, Sgr.Layer.Foreground))"""))
    assert(!typeChecks("""Line.plain(Sgr.attribute(Attribute.Bold))"""))
    assert(!typeChecks("""val p: Sgr.Parameter = "31" """))
  }

  "JT.choose R12 SGR resets between runs, mono preserves content and strips all emphasis" in {
    val color = Ink.hex("#00d7ff").toOption.get
    val style = Style.bold.fg(color).bg(Ink.Red).dim.italic.underline.reverse.strike
    val line = Line.styled("x\u001b", style) ++ Line.plain("y")
    assert(
      capture(line, Tui.Palette.Colorful, StandardCharsets.UTF_8) ==
        "\u001b[1;2;3;4;7;9;38;2;0;215;255;41mx?\u001b[0my"
    )
    assert(capture(line, Tui.Palette.Mono, StandardCharsets.UTF_8) == "x?y")
  }

  "JT.read R13 unsupported box glyphs fall back to ASCII without changing column count" in {
    val lines = Table(Vector("x"), Vector(Table.Column[String]("X", identity)))
      .withTheme(TableTheme.rounded)
      .render(Viewport(Columns(40), Rows(8)))
      .lines
    assert(capture(lines.head, Tui.Palette.Mono, StandardCharsets.US_ASCII) == "+---+---+")
    assert(capture(lines(3), Tui.Palette.Mono, StandardCharsets.US_ASCII) == "| 0 | x |")
  }

  "JLayout.unicode R31 unencodable Unicode preserves display column count and distinct scrollbars" in {
    val line = Line.plain("a東京🚀e\u0301…")
    val ascii = capture(line, Tui.Palette.Mono, StandardCharsets.US_ASCII)
    assert(ascii == "a????????")
    assert(ascii.length == line.width.count)
    val utf8 = capture(line, Tui.Palette.Mono, StandardCharsets.UTF_8)
    assert(utf8 == "a東京🚀e\u0301…")

    // Windows-1252 encodes Latin-1 'é' and '…' (1 col each) while falling back combining/wide clusters
    val win1252 = Charset.forName("windows-1252")
    val mixed = Line.plain("é東京🚀e\u0301…")
    val encoded = capture(mixed, Tui.Palette.Mono, win1252)
    assert(encoded == "é???????…")
    assert(encoded.length == mixed.width.count)

    // Dashed vertical/horizontal track glyphs stay distinct from heavy thumb glyphs on US_ASCII
    val vTrack = Line.border(BorderGlyph.parse('┆').toOption.get, Style.default)
    val vThumb = Line.border(BorderGlyph.parse('┃').toOption.get, Style.default)
    val hTrack = Line.border(BorderGlyph.parse('┄').toOption.get, Style.default)
    val hThumb = Line.border(BorderGlyph.parse('━').toOption.get, Style.default)
    assert(capture(vTrack, Tui.Palette.Mono, StandardCharsets.US_ASCII) == ":")
    assert(capture(vThumb, Tui.Palette.Mono, StandardCharsets.US_ASCII) == "|")
    assert(capture(hTrack, Tui.Palette.Mono, StandardCharsets.US_ASCII) == ".")
    assert(capture(hThumb, Tui.Palette.Mono, StandardCharsets.US_ASCII) == "-")
  }

  "JScale.diff R55 TerminalStyle.writeSequence coalesces SGR, handles Emphasis.Off and empty runs, and orders BCE reset before ClearToEol" in {
    import moonrockz.lander.tui.app.TailErase
    def captureSeq(
        spans: Vector[TextRun],
        palette: Tui.Palette,
        charset: Charset = StandardCharsets.UTF_8,
        tail: TailErase = TailErase.KeepTail
    ): String =
      val sw = new StringWriter()
      val pw = new PrintWriter(sw)
      TerminalStyle.writeSequence(spans, palette, charset, pw, tail)
      pw.flush()
      sw.toString

    // 1. Adjacent identical effective styles (including explicit Emphasis.Off + empty intervening span) emit one SGR open and one final reset
    val boldRed = Style.bold.fg(Ink.Red)
    val boldRedOffItalic =
      boldRed.copy(modifiers = boldRed.modifiers + (Attribute.Italic -> Emphasis.Off))
    val emptyStyled =
      TextRun(PrintableCells.sanitize(""), Tone.Normal, Some(Style.default.bg(Ink.Blue)))
    val coalesced = Vector(
      TextRun(PrintableCells.sanitize("ab"), Tone.Normal, Some(boldRed)),
      emptyStyled,
      TextRun(PrintableCells.sanitize("cd"), Tone.Normal, Some(boldRedOffItalic))
    )
    assert(captureSeq(coalesced, Tui.Palette.Colorful) == "\u001b[1;31mabcd\u001b[0m")

    // 2. Purely additive / foreground replacement emits delta SGR without reset
    val deltaSpans = Vector(
      TextRun(PrintableCells.sanitize("a"), Tone.Normal, Some(Style.bold.fg(Ink.Red))),
      TextRun(PrintableCells.sanitize("b"), Tone.Normal, Some(Style.bold.fg(Ink.Green))),
      TextRun(PrintableCells.sanitize("c"), Tone.Normal, Some(Style.bold.underline.fg(Ink.Green)))
    )
    assert(
      captureSeq(deltaSpans, Tui.Palette.Colorful) ==
        "\u001b[1;31ma\u001b[32mb\u001b[4mc\u001b[0m"
    )

    // 3. Attribute removal or background clearing emits single combined \u001b[0;...m
    val resetSpans = Vector(
      TextRun(PrintableCells.sanitize("a"), Tone.Normal, Some(Style.bold.fg(Ink.Red).bg(Ink.Blue))),
      TextRun(PrintableCells.sanitize("b"), Tone.Normal, Some(Style.default.fg(Ink.Red)))
    )
    assert(
      captureSeq(resetSpans, Tui.Palette.Colorful) ==
        "\u001b[1;31;44ma\u001b[0;31mb\u001b[0m"
    )

    // 4. BCE-safe ClearToEol always emits \u001b[0m strictly before \u001b[K (both styled & empty spans)
    val bgRun =
      Vector(TextRun(PrintableCells.sanitize("hi"), Tone.Normal, Some(Style.default.bg(Ink.Blue))))
    assert(
      captureSeq(bgRun, Tui.Palette.Colorful, tail = TailErase.ClearToEol) ==
        "\u001b[44mhi\u001b[0m\u001b[K"
    )
    assert(
      captureSeq(Vector.empty, Tui.Palette.Colorful, tail = TailErase.ClearToEol) ==
        "\u001b[0m\u001b[K"
    )

    // 5. Palette.Mono strips all SGR (zero \u001b[0m) and preserves charset fallback + ClearToEol
    val unicodeRuns = Vector(TextRun(PrintableCells.sanitize("─東京"), Tone.Normal, Some(boldRed)))
    assert(
      captureSeq(unicodeRuns, Tui.Palette.Mono, StandardCharsets.US_ASCII, TailErase.ClearToEol) ==
        "-????\u001b[K"
    )
  }
end TerminalStyleTest
