package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class SyntaxHighlightTest extends Test[Any]:
  private def offset(i: Int): ClusterOffset = ClusterOffset.parse(i).get
  private def lineIdx(i: Int): LineIndex = LineIndex.parse(i).get
  private def byteOff(i: Int): Utf8ByteOffset = Utf8ByteOffset.parse(i).get

  "JScale.syntax R53 syntax opaque types and checked ranges reject invalid construction and argument swaps" in {
    assert(LanguageId.parse("").isEmpty && LanguageId.parse("   ").isEmpty)
    assert(LanguageId.parse("Scala").contains(LanguageId.scala))
    assert(HighlighterId.parse("").isEmpty && HighlighterId.parse("lexical:scala").isDefined)
    assert(
      CaptureName
        .parse("")
        .isEmpty && CaptureName.parse("@keyword.function").map(_.value).contains("keyword.function")
    )
    assert(
      Utf8ByteOffset.parse(-1).isEmpty && Utf8ByteOffset.parse(0).contains(Utf8ByteOffset.zero)
    )
    assert(NestDepth.parse(0).isEmpty && NestDepth.one.increment.decrement.contains(NestDepth.one))
    assert(NestDepth.one.decrement.isEmpty)
    assert(LineRange.parse(lineIdx(2), lineIdx(1)).isEmpty)
    assert(LineRange.parse(lineIdx(1), lineIdx(3)).map(_.size).contains(2))
    assert(TokenSpan.parse(offset(2), offset(2), SyntaxToken.Keyword).isEmpty)
    assert(TokenSpan.parse(offset(3), offset(1), SyntaxToken.Keyword).isEmpty)
    assert(NonEmptyToken.parse("").isEmpty && NonEmptyToken.parse("/*").isDefined)
    assert(CheckedRegex.parse("").isLeft && CheckedRegex.parse("[unclosed").isLeft)
    assert(CheckedRegex.parse("[0-9]+").isRight)

    val p0 = Utf8Point(lineIdx(0), byteOff(5))
    val p1 = Utf8Point(lineIdx(0), byteOff(2))
    assert(Utf8Range.parse(p0, p1).isEmpty)
    assert(Utf8Range.parse(p1, p0).isDefined)

    assert(!typeChecks("""val l: moonrockz.lander.tui.app.LanguageId = "scala" """))
    assert(!typeChecks("""val h: moonrockz.lander.tui.app.HighlighterId = "x" """))
    assert(!typeChecks("""val c: moonrockz.lander.tui.app.CaptureName = "keyword" """))
    assert(!typeChecks("""val b: moonrockz.lander.tui.app.Utf8ByteOffset = 0"""))
    assert(!typeChecks("""val d: moonrockz.lander.tui.app.NestDepth = 1"""))
    assert(
      !typeChecks(
        """new moonrockz.lander.tui.app.TokenSpan(moonrockz.lander.tui.app.ClusterOffset.zero, moonrockz.lander.tui.app.ClusterOffset.zero, moonrockz.lander.tui.app.SyntaxToken.Keyword)"""
      )
    )
    assert(!typeChecks("""new moonrockz.lander.tui.app.HighlightedLine(Vector.empty)"""))
    assert(
      !typeChecks(
        """new moonrockz.lander.tui.app.LineRange(moonrockz.lander.tui.app.LineIndex.zero, moonrockz.lander.tui.app.LineIndex.zero)"""
      )
    )
    assert(
      !typeChecks(
        """new moonrockz.lander.tui.app.Utf8Range(moonrockz.lander.tui.app.Utf8Point(moonrockz.lander.tui.app.LineIndex.zero, moonrockz.lander.tui.app.Utf8ByteOffset.zero), moonrockz.lander.tui.app.Utf8Point(moonrockz.lander.tui.app.LineIndex.zero, moonrockz.lander.tui.app.Utf8ByteOffset.zero))"""
      )
    )
  }

  "JScale.syntax R53 HighlightedLine.fromSpans splits outer spans for nested inner tokens cleanly" in {
    val outer = TokenSpan.parse(offset(0), offset(12), SyntaxToken.StringLit).get
    val inner = TokenSpan.parse(offset(4), offset(8), SyntaxToken.Variable).get
    val hl = HighlightedLine.fromSpans(Vector(outer, inner), offset(12))
    assert(hl.spans.size == 3)
    assert(hl.tokenAt(offset(0)).contains(SyntaxToken.StringLit))
    assert(hl.tokenAt(offset(3)).contains(SyntaxToken.StringLit))
    assert(hl.tokenAt(offset(4)).contains(SyntaxToken.Variable))
    assert(hl.tokenAt(offset(7)).contains(SyntaxToken.Variable))
    assert(hl.tokenAt(offset(8)).contains(SyntaxToken.StringLit))
    assert(hl.tokenAt(offset(11)).contains(SyntaxToken.StringLit))
  }

  "JScale.syntax R53 LexicalHighlighter highlights Scala nested block comments, triple strings, JSON, TOML, Markdown and Diff" in {
    val scalaLines = Vector(
      "/* outer /* inner \"not a string\" */ still comment",
      "end comment */ final case class Rocket(id: Int) // ok",
      "val raw = \"\"\"\"multi \"/* not comment */\"",
      "line two\"\"\"\"",
      "val ch = '\\'' ; val q = '{ 1 } ; val `type` = 0xFFL"
    ).map(PrintableCells.sanitize)

    // Viewport starting at line 1 MUST inherit BlockComment state from line 0!
    val vis = LineRange.between(lineIdx(1), lineIdx(5))
    val hlVis = LexicalHighlighter.scala.highlightRange(scalaLines, vis)
    assert(hlVis.size == 4)
    // Line 1: "end comment */" is Comment, "final" is Keyword, "Rocket" is TypeName, "// ok" is Comment
    assert(hlVis(0).tokenAt(offset(0)).contains(SyntaxToken.Comment))
    assert(hlVis(0).tokenAt(offset(15)).contains(SyntaxToken.Keyword))
    assert(hlVis(0).tokenAt(offset(32)).contains(SyntaxToken.TypeName))
    assert(hlVis(0).tokenAt(offset(48)).contains(SyntaxToken.Comment))
    // Line 2 & 3: """"..."""" triple string spans lines cleanly
    assert(hlVis(1).tokenAt(offset(10)).contains(SyntaxToken.StringLit))
    assert(hlVis(2).tokenAt(offset(0)).contains(SyntaxToken.StringLit))
    assert(hlVis(2).tokenAt(offset(11)).contains(SyntaxToken.StringLit))
    // Line 4: char literal '\'', Scala 3 quote '{, backticked `type` (NOT Keyword!), hex literal 0xFFL
    assert(hlVis(3).tokenAt(offset(9)).contains(SyntaxToken.StringLit))
    assert(hlVis(3).tokenAt(offset(24)).contains(SyntaxToken.Operator))
    assert(
      hlVis(3).tokenAt(offset(38)).contains(SyntaxToken.Variable)
    ) // `type` is Variable, not Keyword
    assert(hlVis(3).tokenAt(offset(47)).contains(SyntaxToken.NumberLit))

    // JSON: property vs string value, number, constant
    val jsonLines =
      Vector("""{"host": "東京", "port": 8080, "ok": true}""").map(PrintableCells.sanitize)
    val jhl = LexicalHighlighter.json.highlight(jsonLines).head
    assert(jhl.tokenAt(offset(1)).contains(SyntaxToken.Property))
    assert(jhl.tokenAt(offset(9)).contains(SyntaxToken.StringLit))
    assert(jhl.tokenAt(offset(23)).contains(SyntaxToken.NumberLit))
    assert(jhl.tokenAt(offset(35)).contains(SyntaxToken.Constant))

    // TOML, Markdown (``` and ~~~ fences), Diff
    val tomlLines = Vector("[tui.skin]", "bold = true # note").map(PrintableCells.sanitize)
    val thl = LexicalHighlighter.toml.highlight(tomlLines)
    assert(thl(0).tokenAt(offset(0)).contains(SyntaxToken.TypeName))
    assert(thl(1).tokenAt(offset(0)).contains(SyntaxToken.Property))
    assert(thl(1).tokenAt(offset(7)).contains(SyntaxToken.Constant))
    assert(thl(1).tokenAt(offset(12)).contains(SyntaxToken.Comment))

    val mdLines =
      Vector("# Title", "~~~", "code body", "~~~", "[docs](https://a)").map(PrintableCells.sanitize)
    val mhl = LexicalHighlighter.markdown.highlight(mdLines)
    assert(mhl(0).tokenAt(offset(0)).contains(SyntaxToken.Heading))
    assert(mhl(2).tokenAt(offset(0)).contains(SyntaxToken.StringLit))
    assert(mhl(4).tokenAt(offset(0)).contains(SyntaxToken.Link))

    val diffLines =
      Vector("--- a/x", "+++ b/x", "@@ -1 +1 @@", "-old", "+new").map(PrintableCells.sanitize)
    val dhl = LexicalHighlighter.diff.highlight(diffLines)
    assert(dhl(0).tokenAt(offset(0)).contains(SyntaxToken.Heading))
    assert(dhl(2).tokenAt(offset(0)).contains(SyntaxToken.TypeName))
    assert(dhl(3).tokenAt(offset(0)).contains(SyntaxToken.DiffRemove))
    assert(dhl(4).tokenAt(offset(0)).contains(SyntaxToken.DiffAdd))
  }

  "JScale.syntax R53 GrammarHighlighter Logfmt, Gherkin multiline docstrings, adversarial long lines, Semantic overlay and fallback" in {
    val logLines = Vector(
      """2027-01-02T00:00:00Z ERROR service="lander" latency=42ms"""
    ).map(PrintableCells.sanitize)
    val lhl = GrammarHighlighter.logfmt.highlight(logLines).head
    assert(lhl.tokenAt(offset(0)).contains(SyntaxToken.Comment))
    assert(lhl.tokenAt(offset(21)).contains(SyntaxToken.Error))
    assert(lhl.tokenAt(offset(27)).contains(SyntaxToken.Property))
    assert(lhl.tokenAt(offset(35)).contains(SyntaxToken.StringLit))
    assert(lhl.tokenAt(offset(52)).contains(SyntaxToken.NumberLit))

    val featLines = Vector(
      "@smoke",
      "Feature: Scale",
      "  Given payload:",
      "    \"\"\"",
      "    multiline body",
      "    \"\"\""
    ).map(PrintableCells.sanitize)
    val ghl = GrammarHighlighter.gherkin.highlightRange(
      featLines,
      LineRange.between(lineIdx(4), lineIdx(6))
    )
    assert(ghl(0).tokenAt(offset(4)).contains(SyntaxToken.StringLit))

    // 50,000-char adversarial line completes cleanly within bounded maxLineChars cap
    val huge = Vector(PrintableCells.sanitize("a=" * 25000))
    val hugeHl = GrammarHighlighter.logfmt.highlight(huge)
    assert(hugeHl.size == 1 && hugeHl.head.nonEmpty)

    // Semantic overlay layers cleanly over Lexical base without losing untouched tokens
    val code = Vector(PrintableCells.sanitize("val count = 42"))
    val sem = SemanticHighlighter(
      LanguageId.scala,
      Vector(
        SemanticSpan(lineIdx(0), TokenSpan.parse(offset(4), offset(9), SyntaxToken.Function).get)
      )
    )
    val composed = SyntaxHighlighter.compose(LexicalHighlighter.scala, sem).highlight(code).head
    assert(composed.tokenAt(offset(0)).contains(SyntaxToken.Keyword))
    assert(composed.tokenAt(offset(4)).contains(SyntaxToken.Function))
    assert(composed.tokenAt(offset(12)).contains(SyntaxToken.NumberLit))

    // withFallback delegates when primary returns None
    val closedPrimary = new SyntaxHighlighter:
      val id: HighlighterId = HighlighterId.parse("closed:scala").get
      val language: LanguageId = LanguageId.scala
      def highlightActive(lines: Vector[PrintableCells], visible: LineRange) = None
    val fb =
      SyntaxHighlighter.withFallback(closedPrimary, LexicalHighlighter.scala).highlight(code).head
    assert(fb.tokenAt(offset(0)).contains(SyntaxToken.Keyword))
  }

  "JScale.syntax R53 CaptureMapping hierarchical lookup and Utf8SpanMapper CJK/emoji visible clipping" in {
    val cm = CaptureMapping.default
    assert(cm.resolve(CaptureName.parse("keyword.function").get).contains(SyntaxToken.Keyword))
    assert(cm.resolve(CaptureName.parse("function.method.call").get).contains(SyntaxToken.Function))
    assert(cm.resolve(CaptureName.parse("string.escape").get).contains(SyntaxToken.Constant))
    assert(cm.resolve(CaptureName.parse("unknown.custom").get).isEmpty)

    // Multi-byte UTF-8 line: "val s = \"東京🚀\""
    // UTF-8 bytes: "val s = \"" = 9 bytes; '東' = 3 bytes (9..12); '京' = 3 bytes (12..15); '🚀' = 4 bytes (15..19); '"' = 1 byte (19..20)
    val lines = Vector(
      PrintableCells.sanitize("/* start"),
      PrintableCells.sanitize("val s = \"東京🚀\""),
      PrintableCells.sanitize("end */")
    )
    val rStr =
      Utf8Range.parse(Utf8Point(lineIdx(1), byteOff(8)), Utf8Point(lineIdx(1), byteOff(20))).get
    val mapped = Utf8SpanMapper.mapRange(
      lines,
      LineRange.between(lineIdx(0), lineIdx(3)),
      rStr,
      SyntaxToken.StringLit
    )
    assert(
      mapped.size == 1 && mapped.head._2.start == offset(8) && mapped.head._2.end == offset(13)
    )

    // Multiline range (0,0)..(2,0) with end byte 0 on line 2 does NOT highlight line 2, and clips to visible [1,2)
    val multi =
      Utf8Range.parse(Utf8Point(lineIdx(0), byteOff(0)), Utf8Point(lineIdx(2), byteOff(0))).get
    val clipped = Utf8SpanMapper.mapRange(
      lines,
      LineRange.between(lineIdx(1), lineIdx(3)),
      multi,
      SyntaxToken.Comment
    )
    assert(clipped.size == 1 && clipped.head._1 == lineIdx(1))
  }

  "JScale.syntax R53 Kit.textArea applies Caret > Selection > Syntax > Role.Input precedence across dark and midnight themes" in {
    val st = EditorState.fromText("val x = 1")
    val app = TestApp(
      App[EditorState, EditorEvent](
        st,
        (s, ev) =>
          ev match
            case EditorEvent.Change(next) => Action.Continue(next)
            case _ => Action.Continue(s)
        ,
        cur => Kit.textArea(Id("ed"), cur, highlighter = Some(LexicalHighlighter.scala))(identity),
        _ => true,
        _ => View.empty,
        theme = Theme.midnight
      ),
      Viewport(Columns(20), Rows(3))
    )
    // Midnight Role.Input has Cyan bg; coalesced "val" should have Blue fg + Cyan bg (NOT Blue bg bleed, NOT Cyan fg!)
    val row0 = app.snapshot.frame.lines.head.spans
    val valSpan = row0.find(_.text.value == "val").getOrElse(fail(s"val span missing in $row0"))
    assert(
      valSpan.style.foreground.contains(Ink.Blue) && valSpan.style.background.contains(Ink.Cyan)
    )
    // Move caret onto 'v' (Home): Caret (White on Black) MUST override SyntaxKeyword!
    val caretOnV = app.press(Key.Home).snapshot.frame.lines.head.spans.head
    assert(caretOnV.text.value == "v" && caretOnV.style.background.contains(Ink.Black))
    // Select "val" (Shift+Right x3): Selection (Role.Cursor) overrides SyntaxKeyword on all 3 chars
    val selApp = app
      .press(Key.Home)
      .press(Key.shift(ChordKey.Right))
      .press(Key.shift(ChordKey.Right))
      .press(Key.shift(ChordKey.Right))
    val selSpans = selApp.snapshot.frame.lines.head.spans
    assert(
      selSpans.head.text.value == "val" && selSpans.head.style == Theme.midnight.roles(Role.Cursor)
    )

    // GrammarHighlighter ceiling-snaps multi-code-unit grapheme clusters (Cafe\u0301) and highlights lowercase logfmt severities
    val alphaGrammar = SyntaxGrammar(
      LanguageId.plain,
      Vector(GrammarRule.Pattern(CheckedRegex.parse("[A-Za-z]+").toOption.get, SyntaxToken.Keyword))
    )
    val cafeHl = GrammarHighlighter
      .fromGrammar(alphaGrammar)
      .highlight(Vector(PrintableCells.sanitize("Cafe\u0301!")))
      .head
    assert(cafeHl.tokenAt(offset(3)).contains(SyntaxToken.Keyword))
    assert(cafeHl.tokenAt(offset(4)).isEmpty)

    val logfmtLower = GrammarHighlighter.logfmt
      .highlight(Vector(PrintableCells.sanitize("level=error msg=\"ok\"")))
      .head
    assert(logfmtLower.tokenAt(offset(6)).contains(SyntaxToken.Error))
    assert(LineCount.parse(-1).isEmpty && LineCount.parse(0).contains(LineCount.zero))
    assert(!typeChecks("""val lc: moonrockz.lander.tui.app.LineCount = 5"""))

    // Thompson NFA executes backtracking-prone and recursive-group patterns in linear time
    // without JVM stack overflow or catastrophic backtracking across all targets
    val repeatAlt = CheckedRegex.parse("(a|aa)+$").toOption.get
    val repeatAltGrammar =
      SyntaxGrammar(LanguageId.plain, Vector(GrammarRule.Pattern(repeatAlt, SyntaxToken.Keyword)))
    val repeatAltHl = GrammarHighlighter.fromGrammar(repeatAltGrammar)
    val failingInput = PrintableCells.sanitize("a" * 4095 + "!")
    val failingLine = repeatAltHl.highlight(Vector(failingInput)).head
    assert(failingLine.spans.isEmpty)
    val matchingInput = PrintableCells.sanitize("a" * 4095)
    val matchingLine = repeatAltHl.highlight(Vector(matchingInput)).head
    assert(
      matchingLine.spans.size == 1 && matchingLine.spans.head.end.index == 4095 &&
        matchingLine.tokenAt(offset(0)).contains(SyntaxToken.Keyword)
    )

    // Classic exponential ReDoS pattern (a?)^30 a^30 ! and epsilon loops terminate linearly
    val redosPattern = CheckedRegex.parse("a?" * 30 + "a" * 30 + "!").toOption.get
    val redosGrammar =
      SyntaxGrammar(LanguageId.plain, Vector(GrammarRule.Pattern(redosPattern, SyntaxToken.Error)))
    val redosRes = GrammarHighlighter
      .fromGrammar(redosGrammar)
      .highlight(Vector(PrintableCells.sanitize("a" * 30 + "?")))
      .head
    assert(redosRes.spans.isEmpty)

    val epsLoop = CheckedRegex.parse("(a*)*").toOption.get
    val epsRes = GrammarHighlighter
      .fromGrammar(
        SyntaxGrammar(LanguageId.plain, Vector(GrammarRule.Pattern(epsLoop, SyntaxToken.Comment)))
      )
      .highlight(Vector(PrintableCells.sanitize("bbb")))
      .head
    assert(epsRes.spans.isEmpty)

    // Line-start ^ and word-boundary \b anchors respect line position rather than slice start
    val anchoredGrammar = SyntaxGrammar(
      LanguageId.plain,
      Vector(
        GrammarRule.Pattern(CheckedRegex.parse("^HEAD").toOption.get, SyntaxToken.Heading),
        GrammarRule.Pattern(CheckedRegex.parse("\\bkey\\b").toOption.get, SyntaxToken.Keyword)
      )
    )
    val anchoredLine = GrammarHighlighter
      .fromGrammar(anchoredGrammar)
      .highlight(Vector(PrintableCells.sanitize("  HEAD monkey key")))
      .head
    assert(anchoredLine.tokenAt(offset(2)).isEmpty)
    assert(anchoredLine.tokenAt(offset(10)).isEmpty)
    assert(anchoredLine.tokenAt(offset(14)).contains(SyntaxToken.Keyword))

    // Brace bounds {m,n}, {m,}, negated classes [^...], and shorthands (\d, \w, \s)
    val nfaGrammar = SyntaxGrammar(
      LanguageId.plain,
      Vector(
        GrammarRule.Pattern(CheckedRegex.parse("\\d{2,4}").toOption.get, SyntaxToken.NumberLit),
        GrammarRule.Pattern(CheckedRegex.parse("[^\\s]+").toOption.get, SyntaxToken.StringLit)
      )
    )
    val nfaLine = GrammarHighlighter
      .fromGrammar(nfaGrammar)
      .highlight(Vector(PrintableCells.sanitize("12345 ok")))
      .head
    assert(nfaLine.tokenAt(offset(0)).contains(SyntaxToken.NumberLit))
    assert(nfaLine.tokenAt(offset(3)).contains(SyntaxToken.NumberLit))
    assert(nfaLine.tokenAt(offset(4)).contains(SyntaxToken.StringLit))
    assert(nfaLine.tokenAt(offset(6)).contains(SyntaxToken.StringLit))

    // CheckedRegex rejects unsupported non-regular constructs, inverted ranges, and state/depth limits
    assert(CheckedRegex.parse("([a-z])\\1").isLeft)
    assert(CheckedRegex.parse("(?=foo)bar").isLeft)
    assert(CheckedRegex.parse("a+?").isLeft)
    assert(CheckedRegex.parse("[z-a]").isLeft)
    assert(CheckedRegex.parse("a{3,2}").isLeft)
    assert(CheckedRegex.parse("a{65}").isLeft)
    assert(CheckedRegex.parse("(a{24}){24}").isLeft)
    assert(CheckedRegex.parse("(" * 40 + "a" + ")" * 40).isLeft)
    assert(CheckedRegex.parse("a\\").isLeft)

    // Checked CharLimit / CharOffset reject negatives at compile and runtime boundaries
    assert(CharLimit.parse(-1).isEmpty && CharLimit.parse(0).isDefined)
    assert(CharOffset.parse(-1).isEmpty && CharOffset.parse(0).contains(CharOffset.zero))
    assert(
      typeChecks(
        """val cl: moonrockz.lander.tui.app.CharLimit = moonrockz.lander.tui.app.CharLimit.default"""
      )
    )
    assert(!typeChecks("""val cl: moonrockz.lander.tui.app.CharLimit = -2"""))
    assert(
      typeChecks(
        """val co: moonrockz.lander.tui.app.CharOffset = moonrockz.lander.tui.app.CharOffset.zero"""
      )
    )
    assert(!typeChecks("""val co: moonrockz.lander.tui.app.CharOffset = -1"""))
  }
end SyntaxHighlightTest

class SyntaxHighlightLaws extends PropertyTest[Any]:
  override def numSamples = 140
  override def nonRandomSeed = 5301L

  "JScale.syntax R53 HighlightedLine.fromSpans always produces strictly sorted, non-overlapping, in-bounds spans" -
    forAll(Gen.int) { seed =>
      var s = seed
      val lineLen = 1 + Math.floorMod(s, 40)
      val tokens = SyntaxToken.values
      val count = Math.floorMod(s >>> 6, 16)
      val spans = Vector.newBuilder[TokenSpan]
      var i = 0
      while i < count do
        s = s * 1664525 + 1013904223
        val a = Math.floorMod(s, lineLen + 5)
        val b = a + 1 + Math.floorMod(s >>> 8, 12)
        val tok = tokens(Math.floorMod(s >>> 14, tokens.length))
        for
          so <- ClusterOffset.parse(a)
          eo <- ClusterOffset.parse(b)
          sp <- TokenSpan.parse(so, eo, tok)
        do spans += sp
        i += 1
      val hl = HighlightedLine.fromSpans(spans.result(), ClusterOffset.parse(lineLen).get)
      var prevEnd = 0
      hl.spans.foreach { sp =>
        assert(
          sp.start.index >= prevEnd && sp.start.index < sp.end.index && sp.end.index <= lineLen
        )
        prevEnd = sp.end.index
      }
      succeed
    }
end SyntaxHighlightLaws
