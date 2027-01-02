package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as _, *}
import scala.compiletime.testing.typeChecks

class GoldenTest extends Test[Any]:
  "JDev.golden R60 GoldenName, ThemeTag, LineNumber, CharCount/CharLimit, GoldenDocument, ExpectedRow/ActualRow, and private GoldenFrame constructor enforce invariants" in {
    assert(GoldenName.parse("a").isDefined)
    assert(GoldenName.parse("a" * GoldenName.maxLength).isDefined)
    assert(GoldenName.parse("gallery-main_v1.dark").isDefined)
    assert(GoldenName.parse("").isEmpty)
    assert(GoldenName.parse("UpperCase").isEmpty)
    assert(GoldenName.parse("../escape").isEmpty)
    assert(GoldenName.parse("a/b").isEmpty)
    assert(GoldenName.parse("a\\b").isEmpty)
    assert(GoldenName.parse(".hidden").isEmpty)
    assert(GoldenName.parse("trailing.").isEmpty)
    assert(GoldenName.parse("foo..bar").isEmpty)
    assert(GoldenName.parse("a" * (GoldenName.maxLength + 1)).isEmpty)
    for bad <- Vector(
        "con",
        "prn",
        "aux",
        "nul",
        "com1",
        "com9",
        "lpt1",
        "lpt9",
        "con.dark",
        "nul.v1"
      )
    do assert(GoldenName.parse(bad).isEmpty, s"expected reserved name '$bad' rejected")

    assert(ThemeTag.parse("dark").isDefined)
    assert(ThemeTag.parse("a" * ThemeTag.maxLength).isDefined)
    assert(ThemeTag.parse("Midnight-1.0_custom").isDefined)
    assert(ThemeTag.parse("").isEmpty)
    assert(ThemeTag.parse("dark\nmode: plain").isEmpty)
    assert(ThemeTag.parse("dark theme").isEmpty)
    assert(ThemeTag.parse("-bad").isEmpty)
    assert(ThemeTag.parse("a" * (ThemeTag.maxLength + 1)).isEmpty)

    assert(LineNumber.parse(0).isEmpty && LineNumber.parse(1).contains(LineNumber.first))
    assert(CharCount.parse(-1).isEmpty && CharCount.parse(0).contains(CharCount.zero))
    assert(GoldenCharLimit.parse(0).isEmpty && GoldenCharLimit.parse(1).isDefined)
    assert(PaletteLimit.parse(0).isEmpty && PaletteLimit.parse(1).isDefined)
    assert(ColumnSum.parse(-1L).isEmpty && ColumnSum.parse(0L).contains(ColumnSum.zero))

    // Compile-time plain-type and swapped-arg rejections
    assert(!typeChecks("""val n: moonrockz.lander.tui.app.GoldenName = "ok" """))
    assert(!typeChecks("""val t: moonrockz.lander.tui.app.ThemeTag = "dark" """))
    assert(!typeChecks("""val ln: moonrockz.lander.tui.app.LineNumber = 1"""))
    assert(
      !typeChecks(
        """moonrockz.lander.tui.app.GoldenError.InvalidHeader(moonrockz.lander.tui.Rows(0))"""
      )
    )
    assert(
      !typeChecks(
        """moonrockz.lander.tui.app.GoldenError.InputTooLarge(moonrockz.lander.tui.app.GoldenCodec.maxInputChars, moonrockz.lander.tui.app.CharCount.zero)"""
      )
    )
    assert(!typeChecks("""moonrockz.lander.tui.app.GoldenError.PaletteLimitExceeded(0)"""))
    assert(
      !typeChecks(
        """moonrockz.lander.tui.app.GoldenError.StyleWidthMismatch(moonrockz.lander.tui.Rows(0), moonrockz.lander.tui.Columns(2), -1L)"""
      )
    )
    assert(
      !typeChecks(
        """val f: moonrockz.lander.tui.app.GoldenFrame = ???; val s: String = moonrockz.lander.tui.app.GoldenCodec.encode(f).toOption.get"""
      )
    )
    assert(
      !typeChecks(
        """moonrockz.lander.tui.app.GoldenRowDiff(moonrockz.lander.tui.Rows(0), "raw", "raw", moonrockz.lander.tui.Columns(0), Vector.empty)"""
      )
    )
    assert(
      !typeChecks(
        """moonrockz.lander.tui.app.GoldenRowDiff(moonrockz.lander.tui.Rows(0), moonrockz.lander.tui.app.ActualRow.sanitize("a"), moonrockz.lander.tui.app.ExpectedRow.sanitize("b"), moonrockz.lander.tui.Columns(0), Vector.empty)"""
      )
    )
    assert(
      !typeChecks(
        """new moonrockz.lander.tui.app.GoldenFrame(moonrockz.lander.tui.Viewport(moonrockz.lander.tui.Columns(1), moonrockz.lander.tui.Rows(1)), moonrockz.lander.tui.app.GoldenMode.PlainText, Vector.empty, None)"""
      )
    )
  }

  "JDev.golden R60 GoldenCodec round-trips PlainText and Styled frames with all 6 Attributes, Ink.Rgb, uppercase hex decode, wide Unicode, pipes, Emphasis.Off, CRLF, and 0x0" in {
    val rgb = Ink.hex("#3a7bd5").toOption.get
    val fullStyle = Style.fg(rgb).bg(Ink.Blue).bold.dim.italic.underline.reverse.strike
    val offStyle = Style.default.set(Attribute.Bold, Emphasis.Off)
    val vp = Viewport(Columns(16), Rows(3))
    val snap = Snapshot(
      vp,
      View(
        Vector(
          Line.styled("東京|🚀|e\u0301", fullStyle) ++ Line.styled("  ", offStyle),
          Line.styled("|pipe|trailing  ", Style.fg(Ink.Cyan).italic.strike),
          Line.plain("plain row")
        )
      )
    )

    val tag = ThemeTag.parse("midnight").get
    for mode <- Vector(GoldenMode.PlainText, GoldenMode.Styled) do
      val frame = GoldenFrame.capture(snap, mode, Some(tag))
      val doc = GoldenCodec.encode(frame).toOption.get
      val encoded = doc.raw
      assert(!encoded.contains("\r"), "encoder must emit LF only")
      assert(encoded.startsWith("# moon-lander-tui-golden v1\n"))
      if mode == GoldenMode.Styled then
        assert(encoded.contains("#3a7bd5"))
        assert(encoded.contains("italic"))
        assert(encoded.contains("strike"))
      assert(GoldenCodec.decode(doc) == Right(frame), s"round-trip failed for $mode")
      // CRLF + uppercase hex tolerance
      val crlfUpper = encoded.replace("\n", "\r\n").replace("#3a7bd5", "#3A7BD5")
      assert(GoldenCodec.decode(crlfUpper) == Right(frame))

    // Zero-dimension viewports round-trip cleanly in both modes
    for zeroVp <- Vector(
        Viewport(Columns(0), Rows(0)),
        Viewport(Columns(0), Rows(2)),
        Viewport(Columns(4), Rows(0))
      )
    do
      for mode <- Vector(GoldenMode.PlainText, GoldenMode.Styled) do
        val zFrame = GoldenFrame.capture(Snapshot(zeroVp, View.empty), mode)
        assert(GoldenCodec.encode(zFrame).flatMap(GoldenCodec.decode) == Right(zFrame))
  }

  "JDev.golden R60 GoldenFrame.fromRows, GoldenCodec.encode, and GoldenCodec.decode reject corrupt, overflowing, and malformed inputs with exact GoldenError values" in {
    // GoldenFrame.fromRows error paths
    val vp2x1 = Viewport(Columns(2), Rows(1))
    assert(
      GoldenFrame.fromRows(vp2x1, GoldenMode.PlainText, Vector.empty) ==
        Left(GoldenError.RowCountMismatch(Rows(1), Rows(0)))
    )
    assert(
      GoldenFrame.fromRows(vp2x1, GoldenMode.PlainText, Vector(CellRow.blank(Columns(3)))) ==
        Left(GoldenError.RowWidthMismatch(Rows(0), Columns(2), Columns(3)))
    )
    val validRow = CellRow.fromLine(Line.styled("東", Style.fg(Ink.Cyan)), Columns(2))
    assert(GoldenFrame.fromRows(vp2x1, GoldenMode.Styled, Vector(validRow)).isRight)
    assert(!typeChecks("""moonrockz.lander.tui.app.CellRow.fromCells(Vector.empty)"""))

    // GoldenCodec.encode rejects frames exceeding viewport limit (512x512) or palette limit (4096)
    val hugeVp = Viewport(Columns(513), Rows(1))
    assert(
      GoldenCodec.encode(GoldenFrame.capture(Snapshot(hugeVp, View.empty), GoldenMode.PlainText)) ==
        Left(GoldenError.ViewportLimitExceeded(hugeVp))
    )
    val manyColorsRows = Vector.tabulate(9) { r =>
      val spans = Vector.tabulate(512) { c =>
        val idx = r * 512 + c
        val hex = f"#${(idx >> 8) & 0xff}%02x${idx & 0xff}%02x01"
        Line.styled("a", Style.fg(Ink.hex(hex).toOption.get))
      }
      spans.reduce(_ ++ _)
    }
    val hugePaletteFrame =
      GoldenFrame.capture(
        Snapshot(Viewport(Columns(512), Rows(9)), View(manyColorsRows)),
        GoldenMode.Styled
      )
    assert(
      GoldenCodec.encode(hugePaletteFrame) ==
        Left(GoldenError.PaletteLimitExceeded(GoldenCodec.maxPaletteEntries))
    )

    // GoldenCodec.decode error paths
    assert(GoldenCodec.decode("") == Left(GoldenError.EmptyInput))
    val overLen = GoldenCodec.maxInputChars.value + 1
    assert(
      GoldenCodec.decode("a" * overLen) ==
        Left(GoldenError.InputTooLarge(CharCount.parse(overLen).get, GoldenCodec.maxInputChars))
    )
    assert(GoldenCodec.decode("garbage\n") == Left(GoldenError.InvalidHeader(LineNumber.first)))
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v2\nviewport: 1x1\nmode: plain\n--- text ---\n|a|\n"
      ) ==
        Left(GoldenError.UnsupportedVersion("v2"))
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: bad\nmode: plain\n--- text ---\n"
      ) match
        case Left(GoldenError.InvalidViewport(_)) => true
        case _ => false
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 999x1\nmode: plain\n--- text ---\n"
      ) ==
        Left(GoldenError.ViewportLimitExceeded(Viewport(Columns(999), Rows(1))))
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 4x1\nmode: fancy\n--- text ---\n|abcd|\n"
      ) ==
        Left(GoldenError.InvalidMode("fancy"))
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 4x1\nmode: plain\nfoo: bar\n--- text ---\n|abcd|\n"
      ) ==
        Left(GoldenError.UnknownHeaderKey("foo", LineNumber.parse(4).get))
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 4x1\nmode: plain\ntheme: bad tag\n--- text ---\n|abcd|\n"
      ) ==
        Left(GoldenError.InvalidThemeTag("bad tag"))
    )
    // Missing '|' delimiters in PlainText mode reports InvalidTextRow (NOT RowCountMismatch)
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 4x2\nmode: plain\n--- text ---\n|abcd|\nefgh\n"
      ) match
        case Left(GoldenError.InvalidTextRow(r, _)) if r == Rows(1) => true
        case _ => false
    )
    // Raw ESC inside a text row fails with InvalidTextRow
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 3x1\nmode: plain\n--- text ---\n|a\u001bb|\n"
      ) match
        case Left(GoldenError.InvalidTextRow(r, _)) if r == Rows(0) => true
        case _ => false
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 4x1\nmode: plain\n--- text ---\n|ab|\n"
      ) ==
        Left(GoldenError.RowWidthMismatch(Rows(0), Columns(4), Columns(2)))
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 2x2\nmode: plain\n--- text ---\n|ab|\n"
      ) ==
        Left(GoldenError.RowCountMismatch(Rows(2), Rows(1)))
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 2x1\nmode: plain\n--- text ---\n|ab|\nextra\n"
      ) ==
        Left(GoldenError.UnexpectedTrailingContent(LineNumber.parse(6).get))
    )
    // InvalidStyleLegend, InvalidStyleRow, StyleWidthMismatch underflow + overflow
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 2x1\nmode: styled\n--- text ---\n|ab|\n--- styles ---\ns0: bogus\nr0: s0*2\n"
      ) match
        case Left(GoldenError.InvalidStyleLegend(ln, _)) if ln == LineNumber.parse(7).get => true
        case _ => false
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 2x1\nmode: styled\n--- text ---\n|ab|\n--- styles ---\ns0: default\nr0: s9*2\n"
      ) match
        case Left(GoldenError.InvalidStyleRow(r, _)) if r == Rows(0) => true
        case _ => false
    )
    assert(
      GoldenCodec.decode(
        "# moon-lander-tui-golden v1\nviewport: 4x1\nmode: styled\n--- text ---\n|abcd|\n--- styles ---\ns0: default\nr0: s0*2\n"
      ) ==
        Left(GoldenError.StyleWidthMismatch(Rows(0), Columns(4), ColumnSum.parse(2L).get))
    )
    val rleOverflow =
      """# moon-lander-tui-golden v1
        |viewport: 2x1
        |mode: styled
        |--- text ---
        ||ab|
        |--- styles ---
        |s0: default
        |r0: s0*2147483648
        |""".stripMargin
    assert(
      GoldenCodec.decode(rleOverflow) ==
        Left(GoldenError.StyleWidthMismatch(Rows(0), Columns(2), ColumnSum.parse(2147483648L).get))
    )
    val wideSplit =
      """# moon-lander-tui-golden v1
        |viewport: 2x1
        |mode: styled
        |--- text ---
        ||東|
        |--- styles ---
        |s0: fg=cyan
        |s1: fg=red
        |r0: s0*1 s1*1
        |""".stripMargin
    assert(
      GoldenCodec.decode(wideSplit) == Left(GoldenError.WideStyleSplit(Rows(0), Columns(0)))
    )
    val hugePalette = new StringBuilder
    hugePalette.append(
      "# moon-lander-tui-golden v1\nviewport: 1x1\nmode: styled\n--- text ---\n|a|\n--- styles ---\n"
    )
    var p = 0
    while p <= GoldenCodec.maxPaletteEntries.value do
      hugePalette.append(s"s$p: default\n")
      p += 1
    hugePalette.append("r0: s0*1\n")
    assert(
      GoldenCodec.decode(hugePalette.toString) ==
        Left(GoldenError.PaletteLimitExceeded(GoldenCodec.maxPaletteEntries))
    )
  }

  "JDev.golden R60 Golden.compare reports Match, ViewportMismatch, ModeMismatch, and display-width-aligned caret Diff for text and style" in {
    val vp = Viewport(Columns(10), Rows(2))
    val f1 = GoldenFrame.capture(
      Snapshot(vp, View(Vector(Line.styled("東京abc   ", Style.fg(Ink.Cyan)), Line.plain("ok")))),
      GoldenMode.Styled
    )
    val f2 = GoldenFrame.capture(
      Snapshot(vp, View(Vector(Line.styled("東京axc   ", Style.fg(Ink.Cyan)), Line.plain("ok")))),
      GoldenMode.Styled
    )
    val f3 = GoldenFrame.capture(
      Snapshot(
        vp,
        View(
          Vector(
            Line.styled("東京", Style.fg(Ink.Cyan)) ++ Line.styled("abc   ", Style.fg(Ink.Red)),
            Line.plain("ok")
          )
        )
      ),
      GoldenMode.Styled
    )
    val fPlain = GoldenFrame.capture(
      Snapshot(vp, View(Vector(Line.plain("東京abc   "), Line.plain("ok")))),
      GoldenMode.PlainText
    )
    val fSmall = GoldenFrame.capture(
      Snapshot(Viewport(Columns(8), Rows(2)), View.empty),
      GoldenMode.Styled
    )

    assert(Golden.compare(f1, f1) == GoldenVerdict.Match)
    assert(
      Golden.compare(f1, fPlain) == GoldenVerdict.ModeMismatch(
        GoldenMode.Styled,
        GoldenMode.PlainText
      )
    )
    assert(
      Golden.compare(f1, fSmall) ==
        GoldenVerdict.ViewportMismatch(vp, Viewport(Columns(8), Rows(2)))
    )

    Golden.compare(f1, f2) match
      case diff @ GoldenVerdict.Diff(rows) =>
        assert(rows.size == 1)
        assert(rows.head.row == Rows(0))
        assert(rows.head.firstDiffColumn == Columns(5))
        assert(rows.head.expected.text == "東京abc   ")
        assert(rows.head.actual.text == "東京axc   ")
        val rendered = diff.render
        assert(rendered.contains(" " * (7 + 5) + "^"))
      case other => fail(s"expected Diff, got $other")

    Golden.compare(f1, f3) match
      case diff @ GoldenVerdict.Diff(rows) =>
        assert(rows.size == 1)
        assert(rows.head.firstDiffColumn == Columns(4))
        assert(rows.head.styleDiffs.nonEmpty)
        assert(rows.head.styleDiffs.head.column == Columns(4))
        assert(diff.render.contains("style:"))
      case other => fail(s"expected style Diff, got $other")
  }
end GoldenTest

class GoldenLaws extends PropertyTest[Any]:
  override def numSamples = 100
  override def nonRandomSeed = 6001L

  "JDev.golden R60 GoldenCodec encode/decode round-trips losslessly across arbitrary Unicode, pipes, all 6 Attributes and Ink.Rgb" -
    forAll(Gen.int) { seed =>
      var s = seed
      def nextInt(bound: Int): Int =
        s = s * 1664525 + 1013904223
        Math.floorMod(s, bound)

      val cols = nextInt(20)
      val rows = nextInt(6)
      val vp = Viewport(Columns(cols), Rows(rows))
      val mode = if nextInt(2) == 0 then GoldenMode.PlainText else GoldenMode.Styled
      val glyphs = Vector("a", "|", " ", "東", "🚀", "e\u0301", "x")
      val rgb = Ink.hex("#1a2b3c").toOption.get
      val styles = Vector(
        Style.default,
        Style.fg(Ink.Cyan).bold,
        Style.fg(rgb).bg(Ink.Blue).italic.strike,
        Style.fg(Ink.Yellow).dim.underline.reverse,
        Style.default.set(Attribute.Bold, Emphasis.Off)
      )

      val lines = Vector.fill(rows) {
        val parts = Vector.fill(nextInt(8)) {
          val g = glyphs(nextInt(glyphs.size))
          val st = styles(nextInt(styles.size))
          Line.styled(g, st)
        }
        if parts.isEmpty then Line.plain("") else parts.reduce(_ ++ _).clip(Columns(cols))
      }
      val tag = Option.when(nextInt(2) == 1)(ThemeTag.parse("dark").get)
      val frame = GoldenFrame.capture(Snapshot(vp, View(lines)), mode, tag)
      val encoded = GoldenCodec.encode(frame)
      assert(encoded.isRight)
      val decoded = encoded.flatMap(GoldenCodec.decode)
      assert(decoded == Right(frame))
      assert(Golden.compare(frame, decoded.toOption.get) == GoldenVerdict.Match)
    }
end GoldenLaws
