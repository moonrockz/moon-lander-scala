package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class LayoutTest extends Test[Any]:
  private def render(view: Ui[Unit], size: Viewport): View =
    TestApp(
      App[Unit, Unit]((), (_, _) => Action.Continue(()), _ => view, _ => true, _ => View.empty),
      size
    ).snapshot.frame

  "JLayout.compose R33 Weight, Percent and FlexSolver enforce bounds and prevent argument swaps" in {
    assert(Weight.parse(1).exists(_.value == 1))
    assert(Weight.parse(Int.MaxValue).exists(_.value == Int.MaxValue))
    assert(Weight.parse(0).isLeft && Weight.parse(-1).isLeft && Weight.parse(Int.MinValue).isLeft)

    assert(Percent.parse(0).exists(_.value == 0))
    assert(Percent.parse(100).exists(_.value == 100))
    assert(Percent.parse(-1).isLeft && Percent.parse(101).isLeft)
    assert(Percent.parse(50).exists(_.ofColumns(Columns(21)) == Columns(10)))
    assert(Percent.parse(100).exists(_.ofColumns(Columns(Int.MaxValue)) == Columns(Int.MaxValue)))

    assert(typeChecks("""Ui.hstack(gap = Columns(2))(Ui.text("a"))"""))
    assert(!typeChecks("""Ui.hstack(gap = Rows(2))(Ui.text("a"))"""))
    assert(!typeChecks("""Ui.hstack(gap = 2)(Ui.text("a"))"""))
    assert(typeChecks("""Ui.vstack(gap = Rows(1))(Ui.text("a"))"""))
    assert(!typeChecks("""Ui.vstack(gap = Columns(1))(Ui.text("a"))"""))
    assert(!typeChecks("""Ui.text("a").fillWidth(2)"""))
    assert(!typeChecks("""Ui.text("a").percentWidth(50)"""))
    assert(!typeChecks("""FlexSolver.Placement(FlexSolver.Extent(1), FlexSolver.Offset(2))"""))
    assert(
      !typeChecks(
        """FlexSolver.effectiveGap(FlexSolver.Gap(1), FlexSolver.Extent(10), FlexSolver.ItemCount(3))"""
      )
    )
    assert(
      !typeChecks(
        """FlexSolver.distribute(FlexSolver.Gap(1), FlexSolver.Extent(10), Justify.Start, Vector.empty)"""
      )
    )
  }

  "JLayout.compose R33 water-filling resolves simultaneous min/max, overconstrained mins and Int.MaxValue weights" in {
    import FlexSolver.*
    // Simultaneous min & max violation (CSS Flexbox §9.7): A max=1, B min=5, C unconstrained on 14
    val mixed = distribute(
      Extent(14),
      Gap.zero,
      Justify.Start,
      Vector(
        Spec.Flexible(Weight.one, Bounds(max = Some(Extent(1)))),
        Spec.Flexible(Weight.one, Bounds(min = Extent(5))),
        Spec.Flexible(Weight.one, Bounds())
      )
    )
    assert(mixed.map(_.extent.toInt) == Vector(1, 7, 6))

    // Overconstrained mins (sum 16 > 10): stays strictly within budget without overflow
    val over = distribute(
      Extent(10),
      Gap.zero,
      Justify.Start,
      Vector(
        Spec.Flexible(Weight.one, Bounds(min = Extent(8))),
        Spec.Flexible(Weight.one, Bounds(min = Extent(8))),
        Spec.Flexible(Weight.one, Bounds())
      )
    )
    assert(over.map(_.extent.toInt).sum == 10 && over.map(_.extent.toInt) == Vector(5, 5, 0))

    // Max-int weights never overflow Int arithmetic
    val huge = Weight.parse(Int.MaxValue).toOption.get
    val balanced = distribute(
      Extent(10),
      Gap.zero,
      Justify.Start,
      Vector(Spec.Flexible(huge, Bounds()), Spec.Flexible(huge, Bounds()))
    )
    assert(balanced.map(_.extent.toInt) == Vector(5, 5))

    // Non-starving effectiveGap: n=3, gap=1, total=3 gives every child 1 cell
    val tight = distribute(
      Extent(3),
      Gap(1),
      Justify.Start,
      Vector.fill(3)(Spec.Flexible(Weight.one, Bounds()))
    )
    assert(tight.map(_.extent.toInt) == Vector(1, 1, 1))
    assert(
      effectiveGap(Extent(5), ItemCount(3), Gap(1)).cells == 1 &&
        effectiveGap(Extent(3), ItemCount(3), Gap(1)).cells == 0 &&
        effectiveGap(Extent(2), ItemCount(2), Gap(1)).cells == 0
    )
  }

  "JLayout.compose R33 weighted, percentage, fit and bounded views lay out cleanly" in {
    val p25 = Percent.parse(25).toOption.get
    val view = Ui.hstack(gap = Columns(1))(
      Ui.text("東京").fitWidth,
      Ui.text("Mid").percentWidth(p25),
      Ui.text("Right").fillWidth(Weight.two)
    )
    val frame = render(view, Viewport(Columns(20), Rows(1)))
    // 20 cols - 2 gaps = 18 avail; Fit("東京")=4, 25% of 20=5, Right gets 9
    assert(frame.lines.head.text == "東京 Mid   Right    ")
    assert(frame.lines.head.width == Columns(20))

    // Min/max clamping on Fill siblings redistributes freed columns
    val bounded = Ui.hstack()(
      Ui.text("A").fillWidth(Weight.one).maxWidth(Columns(3)),
      Ui.text("B").fillWidth(Weight.one)
    )
    assert(render(bounded, Viewport(Columns(10), Rows(1))).text == "A  B      ")
  }

  "JLayout.compose R33 Justify modes distribute leftover space accurately" in {
    def row(j: Justify): String =
      render(
        Ui.hstack(justify = j)(Ui.text("A").fitWidth, Ui.text("B").fitWidth),
        Viewport(Columns(8), Rows(1))
      ).text

    assert(row(Justify.Start) == "AB")
    assert(row(Justify.End) == "      AB")
    assert(row(Justify.Center) == "   AB")
    assert(row(Justify.SpaceBetween) == "A      B")
    assert(row(Justify.SpaceEvenly) == "  A  B")
    assert(row(Justify.SpaceAround) == " A   B")
  }

  "JLayout.compose R33 CrossAlign, align and border preserve measured sizing constraints" in {
    val v = Ui.vstack(align = CrossAlign.Center)(Ui.text("東京"), Ui.text("OK"))
    val frame = render(v, Viewport(Columns(10), Rows(2)))
    assert(frame.lines.map(_.text) == Vector("   東京", "    OK"))

    val centered = Ui.text("Hi").align(Alignment.Center, VerticalAlignment.Middle)
    val box = render(centered, Viewport(Columns(6), Rows(3)))
    assert(box.lines.map(_.text) == Vector("", "  Hi"))

    // align preserves prior Fixed and min bounds in measure
    val sizedCanvas = Ui
      .canvas(_ => View.line("x"))
      .width(Columns(10))
      .height(Rows(4))
      .align(Alignment.Center, VerticalAlignment.Middle)
    assert(sizedCanvas.measure(Viewport(Columns(40), Rows(20))) == Viewport(Columns(10), Rows(4)))
    assert(
      Ui.text("Hi")
        .minWidth(Columns(10))
        .align(Alignment.Center)
        .measure(Viewport(Columns(40), Rows(5))) == Viewport(Columns(10), Rows(1))
    )

    // border shifts fixed height (+2) so fixed-height children keep top/bottom borders in vstack
    val bordered = Ui.text("Hello").border("Box")
    assert(bordered.measure(Viewport(Columns(40), Rows(10))).rows == Rows(3))
    val stacked = render(Ui.vstack()(bordered, Ui.text("Below")), Viewport(Columns(16), Rows(6)))
    assert(stacked.lines.head.text.startsWith("+- Box ") && stacked.lines(1).text.contains("Hello"))
    assert(stacked.lines(2).text.startsWith("+---") && stacked.lines(3).text == "Below")

    val spaced = Ui.hstack()(Ui.text("L").fitWidth, Ui.spacer, Ui.text("R").fitWidth)
    assert(render(spaced, Viewport(Columns(6), Rows(1))).text == "L    R")
  }

  "JLayout.compose R33 Insets pad content and collapse cleanly on narrow or extreme viewports" in {
    val padded = Ui.text("X").pad(Insets.symmetric(horizontal = Columns(2), vertical = Rows(1)))
    val normal = render(padded, Viewport(Columns(7), Rows(3)))
    assert(normal.lines.map(_.text) == Vector("", "  X", ""))

    // On tiny 1x1 viewport, padding yields so focusable button remains visible and reachable
    val btn = Kit
      .button(Id("go"), "Go", 1)
      .pad(Insets(Rows(2), Columns(Int.MaxValue), Rows(2), Columns(1)))
    val app = App[Int, Int](0, (_, m) => Action.Continue(m), _ => btn, _ => true, _ => View.empty)
    val tiny = TestApp(app, Viewport(Columns(1), Rows(1)))
    assert(tiny.focus.contains(Id("go")) && tiny.press(Key.Enter).state == 1)
  }

  "JLayout.compose R33 2-phase View.gridWith aligns Track.Fit, Weighted and Percent tracks" in {
    import Ui.Track.*
    val grid = Ui.gridWith(
      columns = Vector(Fit, Weighted(Weight.two)),
      rows = Vector(Fit, Fit),
      columnGap = Columns(1),
      rowGap = Rows(1)
    )(
      Ui.text("Hi").width(Columns(20)),
      Ui.paragraph("alpha beta gamma"),
      Ui.text("東京基地"),
      Ui.text("OK")
    )
    val frame = render(grid, Viewport(Columns(20), Rows(6)))
    assert(
      frame.lines.map(_.text) == Vector(
        "Hi       alpha beta ",
        "         gamma      ",
        "",
        "東京基地 OK         "
      )
    )
    assert(frame.lines.forall(_.width.count <= 20))

    val p40 = moonrockz.lander.tui.Percent.parse(40).toOption.get
    val pctGrid = Ui.grid(
      Vector(Percent(p40), Flex),
      Vector(Percent(p40), Flex)
    )(Ui.text("A"), Ui.text("B"), Ui.text("C"), Ui.text("D"))
    val pctFrame = render(pctGrid, Viewport(Columns(10), Rows(5)))
    // 40% of 10 = 4 cols, 40% of 5 = 2 rows
    assert(pctFrame.lines.head.text == "A   B     ")
    assert(pctFrame.lines(2).text == "C   D     ")
  }

  "JLayout.compose R33 View.paragraph, View.richText and View.block measure and wrap Unicode cleanly" in {
    val p = Ui.paragraph("東京 ready\nLine two here", Wrap.Word, Tone.Normal, Alignment.Right)
    val frame = render(p, Viewport(Columns(8), Rows(5)))
    assert(frame.lines.map(_.text) == Vector("    東京", "   ready", "Line two", "    here"))
    assert(p.measure(Viewport(Columns(8), Rows(10))) == Viewport(Columns(8), Rows(4)))

    val rich = Ui.richText(
      Vector(Line.plain("東京 ", Tone.Heading) ++ Line.plain("ready", Tone.Success)),
      Wrap.Word,
      Alignment.Center
    )
    val richFrame = render(rich, Viewport(Columns(6), Rows(3)))
    assert(richFrame.lines.map(_.text) == Vector(" 東京 ", "ready "))
    assert(richFrame.lines.head.spans.exists(_.tone == Tone.Heading))
    assert(richFrame.lines(1).spans.exists(_.tone == Tone.Success))

    val blk = Ui.block(View.line("東京", Tone.Active) ++ View.line("OK", Tone.Success))
    assert(blk.measure(Viewport(Columns(20), Rows(20))) == Viewport(Columns(4), Rows(2)))
    val stackedBlock = render(Ui.vstack()(blk, Ui.text("tail")), Viewport(Columns(10), Rows(5)))
    assert(stackedBlock.lines.map(_.text) == Vector("東京", "OK", "tail"))
  }
end LayoutTest

class AdvancedLayoutLaws extends PropertyTest[Any]:
  override def numSamples = 160
  override def nonRandomSeed = 9041L

  "JLayout.compose R33 FlexSolver placements stay non-overlapping and strictly inside total" - forAll(
    Gen.int
  ) { seed =>
    import FlexSolver.*
    val total = seed & 127
    val gap = (seed >>> 7) & 7
    val n = 1 + ((seed >>> 10) & 7)
    val justify = Justify.values(Math.floorMod(seed >>> 13, Justify.values.length))
    val specs = Vector.tabulate(n) { i =>
      val s = seed ^ (i * 0x9e3779b9)
      val min = Extent(s & 15)
      val max = if (s & 16) == 0 then None else Some(Extent((s >>> 5) & 31))
      val b = Bounds(min, max)
      if (s & 32) == 0 then Spec.Exact(Extent((s >>> 10) & 31), b)
      else Spec.Flexible(Weight.parse(1 + ((s >>> 10) & 7)).toOption.get, b)
    }
    val places = distribute(Extent(total), Gap(gap), justify, specs)
    assert(places.size == n)
    assert(
      places.forall(p =>
        p.offset.cells >= 0 && p.extent.cells >= 0L && p.offset.cells + p.extent.toInt <= total
      )
    )
    assert(
      places.zip(places.drop(1)).forall { (a, b) =>
        a.offset.cells + a.extent.toInt <= b.offset.cells
      }
    )
  }

  "JLayout.compose R33 multilingual constrained stacks and grids never overflow display columns" - forAll(
    Gen.int
  ) { seed =>
    val size = Viewport(Columns(seed & 63), Rows((seed >>> 6) & 23))
    val justify = Justify.values(Math.floorMod(seed >>> 11, Justify.values.length))
    val align = CrossAlign.values(Math.floorMod(seed >>> 14, CrossAlign.values.length))
    val p30 = Percent.parse(30).toOption.get
    val view = Ui
      .vstack(gap = Rows(1), justify = justify, align = align)(
        Ui.hstack(gap = Columns(1), justify = justify)(
          Ui.text("東京🚀").fitWidth,
          Ui.text("Estación").percentWidth(p30).minWidth(Columns(4)),
          Ui.text("Résumé").fillWidth(Weight.two).maxWidth(Columns(18))
        ),
        Ui.paragraph("Multilingual 東京基地 telemetry 🚀 ready\nSecond line", Wrap.Word)
          .pad(Insets.symmetric(Columns(1), Rows(1)))
          .border("東京 Panel")
      )
    val app =
      App[Unit, Unit]((), (_, _) => Action.Continue(()), _ => view, _ => true, _ => View.empty)
    val frame = TestApp(app, size).snapshot.frame
    assert(frame.lines.size <= size.rows.count)
    assert(frame.lines.forall(_.width.count <= size.columns.count))
  }
end AdvancedLayoutLaws
