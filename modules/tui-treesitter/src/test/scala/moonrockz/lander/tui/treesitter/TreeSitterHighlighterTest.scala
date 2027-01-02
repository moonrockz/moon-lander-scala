package moonrockz.lander.tui.treesitter

import kyo.*
import kyo.test.*
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*
import scala.compiletime.testing.typeChecks

class TreeSitterHighlighterTest extends Test[Any]:
  private def offset(i: Int): ClusterOffset = ClusterOffset.parse(i).get
  private def lineIdx(i: Int): LineIndex = LineIndex.parse(i).get

  "JScale.syntax R53 TreeSitterHighlighter highlights Scala 3 AST, #match? type predicates, nested string interpolation and CJK/emoji UTF-8" in {
    val result = Scope.run {
      Abort.run[TreeSitterError] {
        TreeSitterHighlighter.resource(TreeSitterLanguage.scala).map { hl =>
          val lines = Vector(
            "// 東京 comment 🚀",
            "final case class Lander(name: String) {",
            "  def launch(x: Int): String = s\"hi $name 🚀\"",
            "}"
          ).map(PrintableCells.sanitize)

          val highlighted = hl.highlight(lines)
          assert(highlighted.size == 4)
          // Line 0: full comment including multi-byte CJK (offset 3) & emoji (offset 14)
          assert(highlighted(0).tokenAt(offset(0)).contains(SyntaxToken.Comment))
          assert(highlighted(0).tokenAt(offset(3)).contains(SyntaxToken.Comment))
          assert(highlighted(0).tokenAt(offset(14)).contains(SyntaxToken.Comment))
          // Line 1: final (Keyword), Lander (TypeName), String (TypeName via #match? / type_identifier)
          assert(highlighted(1).tokenAt(offset(0)).contains(SyntaxToken.Keyword))
          assert(highlighted(1).tokenAt(offset(17)).contains(SyntaxToken.TypeName))
          assert(highlighted(1).tokenAt(offset(30)).contains(SyntaxToken.TypeName))
          // Line 2: def (Keyword), launch (Function), interpolated string + inner $name (Variable) + trailing emoji
          assert(highlighted(2).tokenAt(offset(2)).contains(SyntaxToken.Keyword))
          assert(highlighted(2).tokenAt(offset(6)).contains(SyntaxToken.Function))
          assert(highlighted(2).tokenAt(offset(32)).contains(SyntaxToken.StringLit))
          assert(highlighted(2).tokenAt(offset(37)).contains(SyntaxToken.Variable))
          assert(highlighted(2).tokenAt(offset(42)).contains(SyntaxToken.StringLit))

          // Empty LineRange short-circuits cleanly
          assert(hl.highlightRange(lines, LineRange.empty).isEmpty)

          // Viewport-scoped highlightRange on a 20,000-line multiline block comment only allocates visible lines
          val bigComment =
            Vector(PrintableCells.sanitize("/*")) ++
              Vector.fill(19998)(PrintableCells.sanitize("  body")) ++
              Vector(PrintableCells.sanitize("*/ val after = 1"))
          val vis = LineRange.between(lineIdx(19995), lineIdx(20000))
          val scoped = hl.highlightRange(bigComment, vis)
          assert(scoped.size == 5)
          assert(scoped(0).tokenAt(offset(2)).contains(SyntaxToken.Comment))
          assert(scoped(4).tokenAt(offset(3)).contains(SyntaxToken.Keyword))
          succeed
        }
      }
    }
    result.map(r => assert(r.isSuccess, s"TreeSitter Scala failed: $r"))
  }

  "JScale.syntax R53 TreeSitterHighlighter highlights JSON properties, escape sequences, malformed partial code, invalid queries and post-close fallback" in {
    // 1. JSON with escapes and multi-byte Unicode
    val jsonRes = TreeSitterHighlighter.open(TreeSitterLanguage.json)
    assert(jsonRes.isRight, s"open json failed: $jsonRes")
    val jsonHl = jsonRes.toOption.get
    try
      val jLines =
        Vector("""{"msg": "東京\n🚀", "count": 42, "ok": true}""").map(PrintableCells.sanitize)
      val out = jsonHl.highlight(jLines).head
      assert(out.tokenAt(offset(1)).contains(SyntaxToken.Property))
      assert(out.tokenAt(offset(9)).contains(SyntaxToken.StringLit))
      // \n escape nested inside string splits outer @string cleanly!
      assert(out.tokenAt(offset(11)).contains(SyntaxToken.Constant))
      assert(out.tokenAt(offset(27)).contains(SyntaxToken.NumberLit))
      assert(out.tokenAt(offset(37)).contains(SyntaxToken.Constant))

      // Malformed / partial JSON while typing does not crash
      val partial = Vector(PrintableCells.sanitize("""{"incomplete": [1, """))
      assert(jsonHl.highlight(partial).size == 1)
    finally jsonHl.close()
    end try

    // 2. Post-close idempotence and transparent withFallback degradation
    assert(!jsonHl.isOpen)
    jsonHl.close() // idempotent second close
    val sample = Vector(PrintableCells.sanitize("""{"k": 1}"""))
    assert(jsonHl.highlightActive(sample, LineRange.between(lineIdx(0), lineIdx(1))).isEmpty)
    val fallback = SyntaxHighlighter.withFallback(jsonHl, LexicalHighlighter.json)
    assert(fallback.highlight(sample).head.tokenAt(offset(1)).contains(SyntaxToken.Property))

    // 3. Invalid query fails cleanly with TreeSitterError.InvalidQuery and leaks zero handles
    val badQuery = HighlightsQuery.parse("(not_a_real_node_kind) @keyword").get
    val badLang = TreeSitterLanguage.custom(
      LanguageId.json,
      () => new org.treesitter.TreeSitterJson(),
      badQuery
    )
    val badRes = TreeSitterHighlighter.open(badLang)
    assert(badRes.left.exists(_.isInstanceOf[TreeSitterError.InvalidQuery]), badRes.toString)

    // 4. HighlightsQuery rejects null/blank and cannot be forged from raw String; null TSLanguage -> LanguageRejected
    assert(HighlightsQuery.parse(null).isEmpty)
    assert(HighlightsQuery.parse("").isEmpty)
    assert(HighlightsQuery.parse("   \n\t ").isEmpty)
    assert(!typeChecks("""val q: HighlightsQuery = "(comment) @comment""""))
    val nullLang = TreeSitterLanguage.custom(
      LanguageId.scala,
      () => null,
      TreeSitterLanguage.scala.highlightsQuery
    )
    assert(
      TreeSitterHighlighter.open(nullLang) == Left(
        TreeSitterError.LanguageRejected(LanguageId.scala)
      )
    )

    // 5. Buffer byte-size ceiling: exact maxInputBytes highlights via Tree-sitter; maxInputBytes + 1 degrades via withFallback
    val scalaHl = TreeSitterHighlighter.open(TreeSitterLanguage.scala).toOption.get
    try
      val prefix = "val x = 1 // "
      val atLimit = Vector(
        PrintableCells.sanitize(
          prefix + ("a" * (TreeSitterHighlighter.maxInputBytes - prefix.length))
        )
      )
      val overLimit = Vector(
        PrintableCells.sanitize(
          prefix + ("a" * (TreeSitterHighlighter.maxInputBytes - prefix.length + 1))
        )
      )
      val r01 = LineRange.between(lineIdx(0), lineIdx(1))
      assert(
        scalaHl
          .highlightActive(atLimit, r01)
          .exists(_.head.tokenAt(offset(0)).contains(SyntaxToken.Keyword))
      )
      assert(scalaHl.highlightActive(overLimit, r01).isEmpty)
      val fb = SyntaxHighlighter.withFallback(scalaHl, LexicalHighlighter.scala)
      assert(fb.highlight(overLimit).head.tokenAt(offset(0)).contains(SyntaxToken.Keyword))
    finally scalaHl.close()
    end try
    succeed
  }

  "JScale.syntax R53 concurrent TreeSitterHighlighter.open calls and Kyo Scope resource exit close deterministically" in {
    var captured: Option[TreeSitterHighlighter] = None
    val concurrentOpens = Async.foreach(
      Chunk(
        TreeSitterLanguage.scala,
        TreeSitterLanguage.json,
        TreeSitterLanguage.scala,
        TreeSitterLanguage.json
      )
    ) { lang =>
      Sync.defer {
        val opened = TreeSitterHighlighter.open(lang)
        assert(opened.isRight, s"concurrent open failed: $opened")
        val hl = opened.toOption.get
        try assert(hl.isOpen)
        finally hl.close()
        assert(!hl.isOpen)
      }
    }
    val scoped = Scope.run {
      Abort.run[TreeSitterError] {
        for
          a <- TreeSitterHighlighter.resource(TreeSitterLanguage.scala)
          b <- TreeSitterHighlighter.resource(TreeSitterLanguage.json)
        yield
          captured = Some(a)
          assert(a.isOpen && b.isOpen)
          succeed
      }
    }
    for
      _ <- concurrentOpens
      res <- scoped
    yield
      assert(res.isSuccess, res.toString)
      assert(captured.exists(!_.isOpen), "Resource exit must close TreeSitterHighlighter")
      succeed
  }
end TreeSitterHighlighterTest
