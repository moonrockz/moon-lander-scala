package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class ScrollTest extends Test[Any]:
  "JLayout.scroll R34 scroll deltas and ScrollbarMetrics reject raw Ints and argument swaps" in {
    assert(typeChecks("""ScrollDelta(x = ColumnDelta(1), y = RowDelta(-2))"""))
    assert(!typeChecks("""ScrollDelta(x = RowDelta(1), y = ColumnDelta(-2))"""))
    assert(!typeChecks("""ScrollDelta(1, -2)"""))
    assert(!typeChecks("""new ScrollbarMetrics(10, 0, 5)"""))
    assert(
      !typeChecks(
        """ScrollState().scrollVertical(ColumnDelta(1), ScrollAxes.Vertical, Viewport(Columns(10), Rows(10)), Viewport(Columns(5), Rows(5)))"""
      )
    )

    val content = Viewport(Columns(40), Rows(100))
    val view = Viewport(Columns(20), Rows(10))
    assert(ScrollbarMetrics.vertical(Rows(0), content, view, ScrollOffset()).isEmpty)
    assert(ScrollbarMetrics.horizontal(Columns(0), content, view, ScrollOffset()).isEmpty)
    val top = ScrollbarMetrics.vertical(Rows(10), content, view, ScrollOffset()).get
    assert(top.track.value == 10 && top.start.value == 0 && top.size.value == 1)
    val bottom =
      ScrollbarMetrics.vertical(Rows(10), content, view, ScrollOffset(y = Rows(90))).get
    assert(bottom.start.value == 9 && bottom.size.value == 1)

    // Horizontal scrollbar metrics and horizontal ScrollState operations
    val hLeft = ScrollbarMetrics.horizontal(Columns(8), content, view, ScrollOffset()).get
    assert(hLeft.track.value == 8 && hLeft.start.value == 0 && hLeft.size.value == 4)
    val hRight =
      ScrollbarMetrics.horizontal(Columns(8), content, view, ScrollOffset(x = Columns(20))).get
    assert(hRight.start.value == 4 && hRight.size.value == 4)

    val s0 = ScrollState()
    val sRight = s0.pageRight(ScrollAxes.Horizontal, content, view)
    assert(sRight.offset.x == Columns(19) && sRight.offset.y == Rows(0))
    assert(sRight.pageLeft(ScrollAxes.Horizontal, content, view).offset.x == Columns(0))
    val sEnd = s0.toEnd(ScrollAxes.Horizontal, content, view)
    assert(sEnd.offset.x == Columns(20))
    assert(sEnd.toStart(ScrollAxes.Horizontal, content, view).offset.x == Columns(0))
    assert(
      s0.scrollHorizontal(ColumnDelta(5), ScrollAxes.Both, content, view).offset.x == Columns(5)
    )
    assert(
      s0.ensureVisibleColumn(Columns(25), Columns(3), ScrollAxes.Both, content, view).offset.x ==
        Columns(8)
    )
    assert(
      ScrollState(ScrollOffset(Columns(12), Rows(9))).forAxes(ScrollAxes.Horizontal) ==
        ScrollState(ScrollOffset(Columns(12), Rows(0)))
    )
    assert(
      ScrollState(ScrollOffset(Columns(12), Rows(9))).forAxes(ScrollAxes.Vertical) ==
        ScrollState(ScrollOffset(Columns(0), Rows(9)))
    )
  }

  "JLayout.scroll R34 vertical scrolling clamps offsets, draws scrollbar and supports keyboard navigation" in {
    val content = Ui.vstack()(
      (1 to 10).map(i => Ui.text(s"Row $i 東京"))*
    )
    val app = App[ScrollState, ScrollState](
      ScrollState(),
      (_, next) => Action.Continue(next),
      s => Kit.scroll(Id("feed"), s, ScrollAxes.Vertical, ScrollbarPolicy.Auto)(content)(identity),
      _ => true,
      _ => View.empty
    )
    val start = TestApp(app, Viewport(Columns(14), Rows(4)))
    assert(start.text.contains("Row 1 東京") && start.text.contains("┃") && start.text.contains("┆"))
    assert(start.snapshot.frame.lines.forall(_.width == Columns(14)))

    val bottom = start.press(Key.End)
    assert(bottom.state.offset.y == Rows(6))
    assert(bottom.text.contains("Row 10 東京"))
    assert(bottom.snapshot.frame.lines.last.text.endsWith("┃"))

    val backUp = bottom.press(Key.PageUp)
    assert(backUp.state.offset.y == Rows(3))
    assert(backUp.press(Key.Home).state.offset.y == Rows(0))

    // Shrinking to 1x1 drops scrollbar so content keeps 1 cell and focus stays active
    val tiny = bottom.resize(Viewport(Columns(1), Rows(1)))
    assert(tiny.focus.contains(Id("feed")) && tiny.snapshot.frame.lines.size == 1)
    assert(tiny.snapshot.frame.lines.head.width == Columns(1))
  }

  "JLayout.scroll R34 auto-scrollbar reflow converges across V-reflow and H->V->wrap cascades" in {
    // Line lengths: "aaaa bbbb cccc ddddd" = 20 cols; wraps to 3 rows at w=20 and 4 rows at w=19.
    val para = Ui.paragraph("aaaa bbbb cccc ddddd eeee ffff gggg hhhhh iiii jjjj", Wrap.Word)
    val w20 = para.measure(Viewport(Columns(20), Rows(10))).rows.count
    val w19 = para.measure(Viewport(Columns(19), Rows(10))).rows.count
    assert(w20 == 3 && w19 == 4)

    // 1. Vertical auto-scrollbar reflow: 20x2 viewport -> triggers V bar -> inner width 19 -> 4 rows total
    val vApp = App[ScrollState, ScrollState](
      ScrollState(),
      (_, next) => Action.Continue(next),
      s => Kit.scroll(Id("vreflow"), s, ScrollAxes.Vertical, ScrollbarPolicy.Auto)(para)(identity),
      _ => true,
      _ => View.empty
    )
    val vEnd = TestApp(vApp, Viewport(Columns(20), Rows(2))).press(Key.End)
    assert(vEnd.state.offset.y == Rows(2))
    assert(vEnd.text.contains("jjjj") && vEnd.snapshot.frame.lines.forall(_.width == Columns(20)))

    // 2. Two-axis H->V->wrap 3-pass cascade:
    // Pass 1 (20x4): 4 rows <= 4, 21 cols > 20 -> enables H bar (inner 20x3)
    // Pass 2 (20x3): 4 rows > 3 -> enables V bar (inner 19x3)
    // Pass 3 (19x3): responsive paragraph pinned to viewport width reflows to 4 rows + 1 wide row = 5 rows
    val cascade = Ui.vstack()(
      Ui.paragraph("aaaa bbbb cccc ddddd eeee ffff gggg hhhhh iiii jjjj", Wrap.Word)
        .maxWidth(Columns(19)),
      Ui.text("123456789012345678901")
    )
    val bApp = App[ScrollState, ScrollState](
      ScrollState(),
      (_, next) => Action.Continue(next),
      s => Kit.scroll(Id("cascade"), s, ScrollAxes.Both, ScrollbarPolicy.Auto)(cascade)(identity),
      _ => true,
      _ => View.empty
    )
    val atEnd = TestApp(bApp, Viewport(Columns(20), Rows(4))).press(Key.End)
    assert(atEnd.snapshot.frame.lines.size == 4)
    assert(atEnd.snapshot.frame.lines.forall(_.width == Columns(20)))
    assert(atEnd.text.contains("1234567890123456789"))
    assert(atEnd.snapshot.frame.lines.last.text.contains("━"))
    assert(atEnd.snapshot.frame.lines.head.text.endsWith("┆"))
  }

  "JLayout.scroll R34 Both mode with wrapped paragraphs and wide lines has zero phantom scroll rows" in {
    val content = Ui.vstack()(
      Ui.paragraph(
        "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi",
        Wrap.Word
      ),
      Ui.text("W" * 60)
    )
    val app = App[ScrollState, ScrollState](
      ScrollState(),
      (_, next) => Action.Continue(next),
      s => Kit.scroll(Id("both"), s, ScrollAxes.Both, ScrollbarPolicy.Auto)(content)(identity),
      _ => true,
      _ => View.empty
    )
    // At width 60, paragraph fits in 2 rows + 1 wide line = 3 rows; inside 40x5 viewport (inner height 4 with H bar)
    // there must be NO spurious vertical scrollbar and max vertical offset == 0
    val screen = TestApp(app, Viewport(Columns(40), Rows(5)))
    assert(screen.press(Key.End).state.offset.y == Rows(0))
    assert(!screen.text.contains("┃") && !screen.text.contains("┆"))
    assert(screen.text.contains("━"))
  }

  "JLayout.scroll R34 cycling ScrollAxes resets inactive axis offset to zero" in {
    val content = Ui.vstack()(
      (1 to 8).map(i => Ui.text(s"Line $i " + ("東京" * 10)))*
    )
    final case class Model(scroll: ScrollState, axes: ScrollAxes)
    val app = App[Model, Model](
      Model(ScrollState(), ScrollAxes.Both),
      (_, next) => Action.Continue(next),
      m => Kit.scroll(Id("box"), m.scroll, m.axes)(content)(s => m.copy(scroll = s)),
      _ => true,
      _ => View.empty
    )
    val panned =
      (1 to 12).foldLeft(TestApp(app, Viewport(Columns(16), Rows(4))))((a, _) => a.press(Key.Right))
    assert(panned.state.scroll.offset.x == Columns(12))
    assert(!panned.text.contains("Line 1"))
    // Switch to Vertical-only: horizontal pan must immediately reset to column 0 in display and next scroll
    val vertical = panned.send(panned.state.copy(axes = ScrollAxes.Vertical))
    assert(vertical.text.contains("Line 1"))
    assert(vertical.press(Key.Down).state.scroll.offset.x == Columns(0))
  }

  "JLayout.scroll R34 ScrollbarTrack and ScrollbarThumb roles honor custom skin settings" in {
    val theme = Theme
      .fromSettings(
        Map(
          "scrollbar_track.foreground" -> "yellow",
          "scrollbar_thumb.foreground" -> "#00ff00"
        ),
        Theme.dark
      )
      .toOption
      .get
    val content = Ui.vstack()((1 to 6).map(i => Ui.text(s"Item $i"))*)
    val app = App[ScrollState, ScrollState](
      ScrollState(),
      (_, s) => Action.Continue(s),
      s => Kit.scroll(Id("s"), s, ScrollAxes.Vertical, ScrollbarPolicy.Always)(content)(identity),
      _ => true,
      _ => View.empty,
      theme = theme
    )
    val lines = TestApp(app, Viewport(Columns(12), Rows(3))).snapshot.frame.lines
    val thumbSpan = lines.head.spans.last
    val trackSpan = lines.last.spans.last
    assert(thumbSpan.text.value == "┃" && thumbSpan.style.foreground == Ink.hex("#00ff00").toOption)
    assert(trackSpan.text.value == "┆" && trackSpan.style.foreground.contains(Ink.Yellow))
  }
end ScrollTest

class ScrollLaws extends PropertyTest[Any]:
  override def numSamples = 160
  override def nonRandomSeed = 6173L

  "JLayout.scroll R34 ScrollbarMetrics stays in bounds, reaches both ends and is monotonic" - forAll(
    Gen.int
  ) { seed =>
    val track = 1 + (seed & 31)
    val viewport = 1 + ((seed >>> 5) & 31)
    val content = viewport + ((seed >>> 10) & 63)
    val maxOff = content - viewport
    val o1 = Math.floorMod(seed >>> 16, maxOff + 1)
    val o2 = Math.floorMod(seed >>> 22, maxOff + 1)
    val lo = o1.min(o2)
    val hi = o1.max(o2)

    val c = Viewport(Columns(content), Rows(content))
    val v = Viewport(Columns(viewport), Rows(viewport))
    val m0 = ScrollbarMetrics.vertical(Rows(track), c, v, ScrollOffset(y = Rows(0))).get
    val mLo = ScrollbarMetrics.vertical(Rows(track), c, v, ScrollOffset(y = Rows(lo))).get
    val mHi = ScrollbarMetrics.vertical(Rows(track), c, v, ScrollOffset(y = Rows(hi))).get
    val mEnd = ScrollbarMetrics.vertical(Rows(track), c, v, ScrollOffset(y = Rows(maxOff))).get

    assert(m0.start.value == 0)
    assert(mEnd.start.value + mEnd.size.value == track)
    assert(mLo.size.value >= 1 && mLo.size.value <= track)
    assert(mLo.start.value >= 0 && mLo.start.value + mLo.size.value <= track)
    assert(mLo.start.value <= mHi.start.value)

    val h0 = ScrollbarMetrics.horizontal(Columns(track), c, v, ScrollOffset(x = Columns(0))).get
    val hLo = ScrollbarMetrics.horizontal(Columns(track), c, v, ScrollOffset(x = Columns(lo))).get
    val hHi = ScrollbarMetrics.horizontal(Columns(track), c, v, ScrollOffset(x = Columns(hi))).get
    val hEnd =
      ScrollbarMetrics.horizontal(Columns(track), c, v, ScrollOffset(x = Columns(maxOff))).get
    assert(h0.start.value == 0 && hEnd.start.value + hEnd.size.value == track)
    assert(hLo.start.value <= hHi.start.value && hHi.start.value + hHi.size.value <= track)
  }

  "JLayout.scroll R34 ScrollState clamp, scrollBy and ensureVisible stay bounded across axes" - forAll(
    Gen.int
  ) { seed =>
    val axes = ScrollAxes.values(Math.floorMod(seed, ScrollAxes.values.length))
    val content = Viewport(Columns((seed >>> 2) & 63), Rows((seed >>> 8) & 63))
    val viewport = Viewport(Columns((seed >>> 14) & 31), Rows((seed >>> 19) & 31))
    val init = ScrollState(ScrollOffset(Columns((seed >>> 24) & 31), Rows((seed >>> 27) & 31)))
    val clamped = init.clamp(axes, content, viewport)
    val max = init.maxOffset(axes, content, viewport)

    assert(clamped.offset.x.count <= max.x.count && clamped.offset.y.count <= max.y.count)
    if !axes.allowsHorizontal then assert(clamped.offset.x == Columns(0))
    if !axes.allowsVertical then assert(clamped.offset.y == Rows(0))

    val stepped =
      clamped.scrollBy(
        ScrollDelta(ColumnDelta((seed & 15) - 7), RowDelta(((seed >>> 4) & 15) - 7)),
        axes,
        content,
        viewport
      )
    assert(stepped.offset.x.count <= max.x.count && stepped.offset.y.count <= max.y.count)

    val row = Rows((seed >>> 6) & 63)
    val visible = clamped.ensureVisible(row, Rows(1), axes, content, viewport)
    if axes.allowsVertical && viewport.rows.count > 0 && row.count < content.rows.count then
      val y = visible.offset.y.count
      assert(row.count >= y && row.count < y + viewport.rows.count)

    val col = Columns((seed >>> 12) & 63)
    val visCol = clamped.ensureVisibleColumn(col, Columns(1), axes, content, viewport)
    if axes.allowsHorizontal && viewport.columns.count > 0 && col.count < content.columns.count then
      val x = visCol.offset.x.count
      assert(col.count >= x && col.count < x + viewport.columns.count)
  }

  "JLayout.scroll R34 Kit.scroll stays within display bounds on arbitrary viewports and policies" - forAll(
    Gen.int
  ) { seed =>
    val size = Viewport(Columns(seed & 63), Rows((seed >>> 6) & 15))
    val axes = ScrollAxes.values(Math.floorMod(seed >>> 10, ScrollAxes.values.length))
    val policy = ScrollbarPolicy.values(Math.floorMod(seed >>> 12, ScrollbarPolicy.values.length))
    val content = Ui.vstack()(
      Ui.paragraph("東京基地 telemetry 🚀 status\nEstación Madrid — Résumé", Wrap.Word),
      Ui.text("Wide: " + ("東京" * 8))
    )
    val app = App[ScrollState, ScrollState](
      ScrollState(),
      (_, s) => Action.Continue(s),
      s => Kit.scroll(Id("scroll"), s, axes, policy)(content)(identity),
      _ => true,
      _ => View.empty
    )
    val end = TestApp(app, size).press(Key.Down).press(Key.Right).press(Key.End)
    val frame = end.snapshot.frame
    assert(frame.lines.size <= size.rows.count)
    assert(frame.lines.forall(_.width.count <= size.columns.count))
  }
end ScrollLaws
