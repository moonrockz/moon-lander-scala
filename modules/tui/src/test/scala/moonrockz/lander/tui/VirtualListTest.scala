package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class VirtualListTest extends Test[Any]:
  private def idx(i: Int): ItemIndex = ItemIndex.parse(i).get
  private def cnt(n: Int): ItemCount = ItemCount.parse(n).get
  private def posRows(r: Int): PositiveRows = PositiveRows.parse(r).get

  "JScale.vlist R54 virtual list opaque types reject invalid values and HeightIndex handles empty, uniform and variable overflow safely" in {
    assert(ItemIndex.parse(-1).isEmpty && ItemIndex.parse(0).contains(ItemIndex.zero))
    assert(ItemCount.parse(-1).isEmpty && ItemCount.parse(0).contains(ItemCount.zero))
    assert(Overscan.parse(-1).isEmpty && Overscan.parse(65).isEmpty)
    assert(Overscan.parse(0).contains(Overscan.zero) && Overscan.parse(64).isDefined)
    assert(PositiveRows.parse(0).isEmpty && PositiveRows.parse(1).contains(PositiveRows.one))

    assert(!typeChecks("""val i: moonrockz.lander.tui.app.ItemIndex = 0"""))
    assert(!typeChecks("""val n: moonrockz.lander.tui.app.ItemCount = 10"""))
    assert(!typeChecks("""val o: moonrockz.lander.tui.app.Overscan = 4"""))
    assert(!typeChecks("""val p: moonrockz.lander.tui.app.PositiveRows = 1"""))

    // Empty HeightIndex never crashes
    assert(HeightIndex.empty.itemAtRow(Rows(0)).isEmpty)
    assert(HeightIndex.variable(Vector.empty).itemAtRow(Rows(0)).isEmpty)

    // Large uniform height avoids 32-bit overflow
    val huge = HeightIndex.uniform(cnt(1_000_000_000), posRows(5))
    assert(huge.totalRowsLong == 5_000_000_000L && huge.totalRows == Rows(Int.MaxValue))
    assert(huge.offsetOfLong(idx(500_000_000)) == 2_500_000_000L)

    // Variable height lookup matches offsetOf across every row
    val heights = HeightIndex.variable(Vector(posRows(1), posRows(3), posRows(2), posRows(1)))
    assert(heights.totalRows == Rows(7))
    assert(heights.itemAtRow(Rows(0)).contains(idx(0)))
    assert(heights.itemAtRow(Rows(1)).contains(idx(1)))
    assert(heights.itemAtRow(Rows(3)).contains(idx(1)))
    assert(heights.itemAtRow(Rows(4)).contains(idx(2)))
    assert(heights.itemAtRow(Rows(6)).contains(idx(3)))
  }

  "JScale.vlist R54 100,000-row Kit.virtualList renders strictly O(visible + 2*overscan), anchors FollowTail cleanly and survives 1x1 resize" in {
    val total = cnt(100_000)
    val heights = HeightIndex.uniform(total, PositiveRows.one)
    var renderCalls = 0
    var activated: Option[ItemIndex] = None

    final case class VModel(state: VirtualListState)
    enum VMsg:
      case Update(next: VirtualListState)
      case Activate(item: ItemIndex)

    val app = TestApp(
      App[VModel, VMsg](
        VModel(
          VirtualListState(anchor = ScrollAnchor.FollowTail, overscan = Overscan.parse(2).get)
        ),
        (s, m) =>
          m match
            case VMsg.Update(next) => Action.Continue(s.copy(state = next))
            case VMsg.Activate(i) =>
              activated = Some(i)
              Action.Continue(s)
        ,
        m =>
          Kit.virtualList(Id("vl"), m.state, heights)((itemIdx, cols, sel) =>
            renderCalls += 1
            val prefix = sel match
              case ItemSelection.Selected(Focus.Active) => "> "
              case ItemSelection.Selected(Focus.Inactive) => "* "
              case ItemSelection.Unselected => "  "
            View.line(s"$prefix row-${itemIdx.index}").fit(Viewport(cols, Rows(1)))
          )(VMsg.Update.apply, Some(VMsg.Activate.apply)),
        _ => true,
        _ => View.empty
      ),
      Viewport(Columns(30), Rows(10))
    )

    // Strictly O(visible + 2 * overscan): at most 10 + 4 = 14 calls on 100,000 rows!
    assert(renderCalls <= 14, s"expected <= 14 renderCalls for 100k rows, got $renderCalls")
    assert(app.text.contains("row-99999"), app.text)

    // Leaving FollowTail via Wheel Up anchors from bottom (~99987), NEVER jumps to row 0!
    val wheeled = app.wheel(WheelDirection.Up, Columns(5), Rows(5))
    assert(
      wheeled.state.state.anchor == ScrollAnchor.Top(Rows(99987)),
      s"got ${wheeled.state.state.anchor}"
    )

    // toggleAnchor unpins FollowTail cleanly at effectiveScroll (never row 0)
    val unpinned = app.state.state.toggleAnchor(heights, Rows(10))
    assert(unpinned.anchor == ScrollAnchor.Top(Rows(99990)), s"got ${unpinned.anchor}")

    // Home jumps to row-0, End re-attaches FollowTail, Enter activates selected item
    val atHome = wheeled.press(Key.Home)
    assert(atHome.text.contains("row-0") && atHome.state.state.selected.contains(idx(0)))
    val atEnd = atHome.press(Key.End)
    assert(
      atEnd.state.state.anchor == ScrollAnchor.FollowTail && atEnd.state.state.selected
        .contains(idx(99999))
    )
    val _ = atEnd.press(Key.Enter)
    assert(activated.contains(idx(99999)))

    // Prepend stability preserves top visible item and clamps selected
    val pinned = VirtualListState(selected = Some(idx(5)), anchor = ScrollAnchor.Top(Rows(10)))
    val prepended = pinned.adjustForPrepend(cnt(25), HeightIndex.uniform(cnt(100), posRows(2)))
    assert(prepended.selected.contains(idx(30)) && prepended.anchor == ScrollAnchor.Top(Rows(60)))

    // Empty-list followTail clears stale selected; out-of-bounds ensureItemVisible clamps; 0-row resize keeps selection
    val emptyTail = VirtualListState(selected = Some(idx(5))).followTail(HeightIndex.empty)
    assert(emptyTail.selected.isEmpty)
    val smallHeights = HeightIndex.uniform(cnt(3), PositiveRows.one)
    val clampedSel = VirtualListState().ensureItemVisible(idx(99), smallHeights, Rows(5))
    assert(clampedSel.selected.contains(idx(2)))
    val zeroVp = clampedSel.ensureItemVisible(idx(1), smallHeights, Rows(0))
    assert(zeroVp.selected.contains(idx(1)))

    // 1x1 viewport hides scrollbar and never overflows
    val tiny = atEnd.resize(Viewport(Columns(1), Rows(1)))
    assert(tiny.conflicts.isEmpty && tiny.snapshot.frame.lines.size <= 1)
  }

  "JScale.vlist R54 variable-height partial top/bottom clipping maps mouse clicks accurately and ignores blank tail clicks" in {
    val heights = HeightIndex.variable(Vector(posRows(3), posRows(3), posRows(3)))
    val startState = VirtualListState(anchor = ScrollAnchor.Top(Rows(1)))
    val app = TestApp(
      App[VirtualListState, VirtualListState](
        startState,
        (_, next) => Action.Continue(next),
        st =>
          Kit.virtualList(Id("vv"), st, heights)((itemIdx, cols, _) =>
            View(
              Vector(
                Line.plain(s"item-${itemIdx.index}-line0").clip(cols),
                Line.plain(s"item-${itemIdx.index}-line1").clip(cols),
                Line.plain(s"item-${itemIdx.index}-line2").clip(cols)
              )
            )
          )(identity),
        _ => true,
        _ => View.empty
      ),
      Viewport(Columns(20), Rows(4))
    )
    // scrollRow = 1 -> screen row 0 is item-0-line1, row 1 is item-0-line2, row 2 is item-1-line0, row 3 is item-1-line1
    assert(app.snapshot.frame.lines(0).text.startsWith("item-0-line1"))
    assert(app.snapshot.frame.lines(2).text.startsWith("item-1-line0"))
    val clickedItem1 = app.click(Columns(2), Rows(2))
    assert(clickedItem1.state.selected.contains(idx(1)))

    // Clicking blank space below a short 2-item list in a 10-row viewport must NOT select item 1
    val shortHeights = HeightIndex.uniform(cnt(2), PositiveRows.one)
    val shortApp = TestApp(
      App[VirtualListState, VirtualListState](
        VirtualListState(),
        (_, next) => Action.Continue(next),
        st =>
          Kit.virtualList(Id("short"), st, shortHeights)((i, cols, _) =>
            View.line(s"row-${i.index}").fit(Viewport(cols, Rows(1)))
          )(identity),
        _ => true,
        _ => View.empty
      ),
      Viewport(Columns(20), Rows(10))
    )
    val clickedBlank = shortApp.click(Columns(2), Rows(7))
    assert(clickedBlank.state.selected.isEmpty)

    // Tall variable-height items (PositiveRows = Int.MaxValue), including invisible overscan
    // neighbors, iterate strictly visible viewport rows rather than the full declared height.
    val giantHeight = PositiveRows.parse(Int.MaxValue).get
    val giantHeights = HeightIndex.variable(Vector(giantHeight, giantHeight))
    val giantApp = TestApp(
      App[VirtualListState, VirtualListState](
        VirtualListState(
          anchor = ScrollAnchor.Top(Rows(1)),
          overscan = Overscan.parse(1).get
        ),
        (_, next) => Action.Continue(next),
        st =>
          Kit.virtualList(Id("giant"), st, giantHeights)((itemIdx, cols, _) =>
            if itemIdx == idx(0) then
              View(
                Vector(
                  Line.plain("giant-row-0").clip(cols),
                  Line.plain("giant-row-1").clip(cols),
                  Line.plain("giant-row-2").clip(cols)
                )
              )
            else View.empty
          )(identity),
        _ => true,
        _ => View.empty
      ),
      Viewport(Columns(20), Rows(3))
    )
    assert(giantApp.snapshot.frame.lines.size == 3)
    assert(giantApp.snapshot.frame.lines(0).text.startsWith("giant-row-1"))
    assert(giantApp.snapshot.frame.lines(1).text.startsWith("giant-row-2"))
    assert(giantApp.snapshot.frame.lines(2).text.dropRight(1).trim.isEmpty)

    // Scrolled deep into a giant item returning empty lines also completes in O(visible) steps
    val deepGiantApp = TestApp(
      App[VirtualListState, VirtualListState](
        VirtualListState(anchor = ScrollAnchor.Top(Rows(1_000_000))),
        (_, next) => Action.Continue(next),
        st =>
          Kit.virtualList(Id("giant-deep"), st, giantHeights)((_, _, _) => View.empty)(identity),
        _ => true,
        _ => View.empty
      ),
      Viewport(Columns(20), Rows(3))
    )
    assert(deepGiantApp.snapshot.frame.lines.size == 3)
  }

  "JScale.events R56 TestApp.sendBatch triggers Action.Focus onFocus scroll identically to TestApp.send" in {
    final case class ScrollModel(scroll: ScrollState)
    enum ScrollMsg:
      case Scrolled(next: ScrollState)
      case JumpBottom
    val items = Ui.vstack()(
      (0 until 15).map(i => Kit.button(Id(s"b-$i"), s"Btn $i", ScrollMsg.JumpBottom))*
    )
    val program = App[ScrollModel, ScrollMsg](
      ScrollModel(ScrollState()),
      (s, m) =>
        m match
          case ScrollMsg.Scrolled(next) => Action.Continue(s.copy(scroll = next))
          case ScrollMsg.JumpBottom => Action.Focus(s, Id("b-14"))
      ,
      s => Kit.scroll(Id("sc"), s.scroll)(items)(ScrollMsg.Scrolled.apply),
      _ => true,
      _ => View.empty
    )
    val start = TestApp(program, Viewport(Columns(24), Rows(5)))
    val viaSend = start.send(ScrollMsg.JumpBottom)
    val viaBatch = start.sendBatch(Vector(ScrollMsg.JumpBottom))
    assert(viaBatch.focus.contains(Id("b-14")))
    assert(viaBatch.state.scroll.offset.y.count > 0 && viaBatch.snapshot == viaSend.snapshot)
  }
end VirtualListTest

class VirtualListLaws extends PropertyTest[Any]:
  override def numSamples = 140
  override def nonRandomSeed = 5401L

  "JScale.vlist R54 Variable HeightIndex itemAtRow inverts offsetOf for every row" -
    forAll(Gen.int) { seed =>
      var s = seed
      val n = 1 + Math.floorMod(s, 30)
      val hs = Vector.fill(n) {
        s = s * 1664525 + 1013904223
        PositiveRows.parse(1 + Math.floorMod(s, 4)).get
      }
      val hi = HeightIndex.variable(hs)
      var item = 0
      while item < n do
        val it = ItemIndex.parse(item).get
        val startRow = hi.offsetOf(it).count
        val h = hi.heightOf(it).value
        var dr = 0
        while dr < h do
          assert(hi.itemAtRow(Rows(startRow + dr)).contains(it))
          dr += 1
        item += 1
      succeed
    }
end VirtualListLaws
