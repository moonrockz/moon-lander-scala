package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as _, *}

class RenderDiffTest extends Test[Any]:
  "JScale.diff R55 cell-granularity diffing preserves wide CJK/emoji boundaries, BCE default tails, midnight backgrounds and vertical shrink" in {
    val size = Viewport(Columns(12), Rows(3))
    // 1. Overwriting right half of a 2-column glyph '東' (cols 2..3) expands left to col 2
    val s1 =
      Snapshot(size, View(Vector(Line.plain("ab東京ef"), Line.plain("row2"), Line.plain("row3"))))
    val s2 = Snapshot(size, View(Vector(Line.plain("abx京ef"), Line.plain("row2"))))
    val damage = s2.diffCells(Some(s1))
    damage match
      case CellDamage.Patches(ps) =>
        // Row 1 ("row2") is unchanged -> zero patches for row 1!
        assert(!ps.exists(_.row == Rows(1)))
        // Row 2 ("row3" -> removed) MUST emit a clearing patch!
        assert(ps.exists(_.row == Rows(2)))
      case CellDamage.Repaint(_) => fail("expected incremental patches")
    val applied = CellDiff.Grid.fromSnapshot(s1).applyDamage(damage)
    assert(applied.equivalentTo(CellDiff.Grid.fromSnapshot(s2)))

    // 2. Non-default trailing background (Theme.midnight Blue) MUST NOT emit TailErase.ClearToEol
    val blueBg = Style.fg(Ink.White).bg(Ink.Blue)
    val m1 = Snapshot(
      Viewport(Columns(12), Rows(1)),
      View(Vector(Line.styled("hello       ", blueBg)))
    )
    val m2 = Snapshot(
      Viewport(Columns(12), Rows(1)),
      View(Vector(Line.styled("hi          ", blueBg)))
    )
    val mDamage = m2.diffCells(Some(m1))
    mDamage match
      case CellDamage.Patches(ps) =>
        assert(ps.forall(_.tail == TailErase.KeepTail), s"non-default bg must not ClearToEol: $ps")
      case _ => fail("expected patches")
    assert(
      CellDiff.Grid
        .fromSnapshot(m1)
        .applyDamage(mDamage)
        .equivalentTo(CellDiff.Grid.fromSnapshot(m2))
    )

    // 3. Emphasis.Off equivalent to Style.default produces zero patches
    val offStyle = Style.default.set(Attribute.Bold, Emphasis.Off)
    val e1 =
      Snapshot(Viewport(Columns(8), Rows(1)), View(Vector(Line.styled("same", Style.default))))
    val e2 = Snapshot(Viewport(Columns(8), Rows(1)), View(Vector(Line.styled("same", offStyle))))
    assert(e2.diffCells(Some(e1)) == CellDamage.Patches(Vector.empty))

    // 4. Unclipped width-2 glyph landing at width - 1 is clipped cleanly without panicking
    val unclipped = Snapshot(Viewport(Columns(3), Rows(1)), View(Vector(Line.plain("ab東"))))
    val row = CellRow.fromLine(unclipped.frame.lines.head, Columns(3))
    assert(row.width == Columns(3))
  }
end RenderDiffTest

class RenderDiffLaws extends PropertyTest[Any]:
  override def numSamples = 160
  override def nonRandomSeed = 5501L

  "JScale.diff R55 applying Snapshot.diffCells patches always equals full repaint across arbitrary Unicode and styles" -
    forAll(Gen.int) { seed =>
      var s = seed
      val glyphs = Vector("a", "b", " ", "東", "🚀", "e\u0301", "x")
      val styles = Vector(
        Style.default,
        Style.fg(Ink.Cyan),
        Style.fg(Ink.Yellow).bold,
        Style.fg(Ink.White).bg(Ink.Blue),
        Style.default.set(Attribute.Bold, Emphasis.Off)
      )
      val cols = 1 + Math.floorMod(s, 20)
      val rows = 1 + Math.floorMod(s >>> 5, 6)
      val vp = Viewport(Columns(cols), Rows(rows))

      def genFrame(): View =
        s = s * 1664525 + 1013904223
        val lineCount = Math.floorMod(s, rows + 1)
        val lines = Vector.fill(lineCount) {
          s = s * 1664525 + 1013904223
          val chunks = Math.floorMod(s, 6)
          val parts = Vector.fill(chunks) {
            s = s * 1664525 + 1013904223
            val g = glyphs(Math.floorMod(s, glyphs.size))
            val st = styles(Math.floorMod(s >>> 6, styles.size))
            Line.styled(g, st)
          }
          if parts.isEmpty then Line.plain("") else parts.reduce(_ ++ _).clip(Columns(cols))
        }
        View(lines)
      end genFrame

      val s1 = Snapshot(vp, genFrame())
      val s2 = Snapshot(vp, genFrame())
      val damage = s2.diffCells(Some(s1))
      val applied = CellDiff.Grid.fromSnapshot(s1).applyDamage(damage)
      val expected = CellDiff.Grid.fromSnapshot(s2)
      assert(applied.equivalentTo(expected))
    }
end RenderDiffLaws
