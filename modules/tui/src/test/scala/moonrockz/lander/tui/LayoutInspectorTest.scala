package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class LayoutInspectorTest extends Test[Any]:
  private val idA = Id("btn-a")
  private val idB = Id("btn-b")
  private val idScope = Id("panel-s")
  private val idScroll = Id("scroll-1")
  private val idVList = Id("vlist-1")
  private val idHud = Id("hud-btn")
  private val idModal = Id("modal-ok")
  private val idPop = Id("pop-ok")
  private val idLeft = Id("left-btn")
  private val idMain = Id("main-btn")

  private def screen[S, M](
      initial: S,
      update: (S, M) => Action[S],
      view: S => Ui[M],
      size: Viewport
  ): TestApp[S, M] =
    TestApp(App(initial, update, view, _ => true, _ => View.empty), size)

  "JDev.inspect R58 opaque types and ClipStatus/NodeIdentity enforce invariants at compile time and parse time" in {
    assert(LayerDepth.parse(-1).isEmpty)
    assert(LayerDepth.parse(0).contains(LayerDepth.base))
    assert(LayerDepth.base.next.depth == 1)
    assert(LayerDepth.parse(Int.MaxValue).map(_.next.depth).contains(Int.MaxValue))

    assert(NodeIndex.parse(-1).isEmpty)
    assert(NodeIndex.parse(0).contains(NodeIndex.zero))

    assert(PositiveColumns.parse(0).isEmpty)
    assert(PositiveColumns.parse(-3).isEmpty)
    assert(PositiveColumns.parse(4).map(_.toColumns).contains(Columns(4)))

    assert(
      ClipStatus.fromSizes(Viewport(Columns(10), Rows(5)), Viewport(Columns(10), Rows(5))) ==
        ClipStatus.WithinBounds
    )
    assert(
      ClipStatus.fromSizes(Viewport(Columns(10), Rows(5)), Viewport(Columns(14), Rows(5))) ==
        ClipStatus.ClippedHorizontal(PositiveColumns.parse(4).get)
    )
    assert(
      ClipStatus.fromSizes(Viewport(Columns(10), Rows(5)), Viewport(Columns(10), Rows(8))) ==
        ClipStatus.ClippedVertical(PositiveRows.parse(3).get)
    )
    assert(
      ClipStatus.fromSizes(Viewport(Columns(10), Rows(5)), Viewport(Columns(12), Rows(7))) ==
        ClipStatus.ClippedBoth(PositiveColumns.parse(2).get, PositiveRows.parse(2).get)
    )

    assert(!typeChecks("val x: moonrockz.lander.tui.app.LayerDepth = 0"))
    assert(!typeChecks("val x: moonrockz.lander.tui.app.NodeIndex = 0"))
    assert(!typeChecks("val x: moonrockz.lander.tui.app.PositiveColumns = 1"))
    assert(
      !typeChecks(
        "moonrockz.lander.tui.app.NodeIdentity.Focusable(None: Option[moonrockz.lander.tui.app.Id])"
      )
    )
  }

  "JDev.inspect R58 TestApp.inspect captures containers, Workspace.deck, Kit.scroll, VirtualList, scoped IDs, and Phase.Stopped" in {
    final case class S(scroll: ScrollState, vlist: VirtualListState)
    enum Msg:
      case Scrolled(s: ScrollState)
      case VScrolled(v: VirtualListState)
      case Click
      case Quit

    val heights = HeightIndex.uniform(ItemCount.parse(6).get, PositiveRows.one)
    val running = screen[S, Msg](
      S(ScrollState(), VirtualListState()),
      (state, message) =>
        message match
          case Msg.Scrolled(sc) => Action.Continue(state.copy(scroll = sc))
          case Msg.VScrolled(vl) => Action.Continue(state.copy(vlist = vl))
          case Msg.Click => Action.Continue(state)
          case Msg.Quit => Action.Exit(state)
      ,
      state =>
        val topGrid = Ui.grid(
          Vector(Ui.Track.Flex, Ui.Track.Flex),
          Vector(Ui.Track.Fixed(Rows(1)))
        )(
          Kit.button(idA, "Alpha", Msg.Click).pad(Insets(Rows(0), Columns(1), Rows(0), Columns(1))),
          Kit.button(idB, "Beta", Msg.Click).align(Alignment.Right, VerticalAlignment.Top)
        )
        val scoped = topGrid.scope(idScope).panel("Top")
        val scrolled = Kit.scroll(idScroll, state.scroll)(
          Ui.column(Ui.text("Row 1"), Ui.text("Row 2"), Ui.text("Row 3"), Ui.text("Row 4"))
        )(Msg.Scrolled.apply)
        val vlist = Kit.virtualList(idVList, state.vlist, heights)((itemIdx, cols, _) =>
          View.line(s"item-${itemIdx.index}").fit(Viewport(cols, Rows(1)))
        )(Msg.VScrolled.apply)
        Ui.column(scoped.height(Rows(5)), scrolled.height(Rows(3)), vlist)
          .shortcuts(Shortcut(Key.Text('q'), "Quit", Msg.Quit))
      ,
      Viewport(Columns(60), Rows(14))
    )

    val tree = running.inspect
    val scopedA = idScope / idA
    val scopedB = idScope / idB

    assert(tree.root.kind == NodeKind.Root)
    assert(tree.root.assigned == Rect.atOrigin(Viewport(Columns(60), Rows(14))))
    assert(tree.flatten.zipWithIndex.forall { case (n, idx) => n.index.index == idx })
    assert(tree.flatten.exists(_.kind == NodeKind.VStack))
    assert(tree.flatten.exists(_.kind == NodeKind.Panel))
    assert(tree.flatten.exists(_.kind == NodeKind.Scope))
    assert(tree.flatten.exists(_.kind == NodeKind.Grid))
    assert(tree.flatten.exists(_.kind == NodeKind.Padding))
    assert(tree.flatten.exists(_.kind == NodeKind.Align))
    assert(tree.flatten.exists(_.kind == NodeKind.Scroll))
    assert(tree.flatten.exists(_.kind == NodeKind.VirtualList))

    val nodeA = tree.findById(scopedA)
    val nodeB = tree.findById(scopedB)
    assert(nodeA.isDefined && nodeA.get.isFocusable)
    assert(nodeB.isDefined && nodeB.get.isFocusable)
    assert(nodeA.map(_.assigned) == running.regionOf(scopedA))
    assert(nodeB.map(_.assigned) == running.regionOf(scopedB))

    val ptA = nodeA.get.assigned.origin
    val chain = tree.hitTest(ptA)
    assert(chain.nonEmpty)
    assert(chain.head.kind == NodeKind.Root)
    assert(chain.last.id.contains(scopedA))
    assert(tree.renderTree.contains(scopedA.name))

    // Phase.Stopped returns a valid root-only LayoutTree
    val stopped = running.press(Key.Text('q'))
    assert(stopped.stopped)
    val stoppedTree = stopped.inspect
    assert(stoppedTree.root.kind == NodeKind.Root)
    assert(stoppedTree.root.children.isEmpty)
    assert(stoppedTree.focus.isEmpty)
    assert(stoppedTree.hovered.isEmpty)

    // Workspace.deck compact mode (< 44 cols) inspects only the active pane
    val compact = screen[Unit, Msg](
      (),
      (s, _) => Action.Continue(s),
      _ =>
        Workspace(
          side = Vector(Kit.button(idLeft, "Left", Msg.Click).panel("Side")),
          main = Kit.button(idMain, "Main", Msg.Click).panel("Main")
        ),
      Viewport(Columns(30), Rows(10))
    )
    val compactTree1 = compact.inspect
    assert(compactTree1.findById(idLeft).isDefined)
    assert(compactTree1.findById(idMain).isEmpty)
    val switched = compact.press(Key.Tab)
    val compactTree2 = switched.inspect
    assert(compactTree2.findById(idMain).isDefined)
    assert(compactTree2.findById(idLeft).isEmpty)
  }

  "JDev.inspect R58 View.zstack sizes non-Fill layers intrinsically, clamps offsets, repairs wide Unicode, and preserves monotonic LayerDepth across overlay/popover/toasts" in {
    enum Msg:
      case Click
      case Dismiss(id: ToastId)

    val running = screen[Unit, Msg](
      (),
      (s, _) => Action.Continue(s),
      _ =>
        val base = Ui.column(
          Ui.text("東京🚀 base line 0123456789"),
          Kit.button(idA, "Base", Msg.Click)
        )
        Ui.zstack(
          base,
          ZLayer(Ui.text("HUD"), LayerOrigin.Aligned(Alignment.Right, VerticalAlignment.Top)),
          ZLayer(
            Kit.button(idHud, "Badge", Msg.Click),
            LayerOrigin.Offset(Point(Columns(22), Rows(1)))
          )
        )
      ,
      Viewport(Columns(26), Rows(4))
    )

    val topLine = running.snapshot.frame.lines.head.text
    // Intrinsic non-Fill HUD placed at Right/Top does NOT blank the left side of the base row
    assert(topLine.startsWith("東京🚀"), s"expected base text preserved, got: '$topLine'")
    assert(topLine.trim.endsWith("HUD"), s"expected HUD on right, got: '$topLine'")
    val tree = running.inspect
    assert(tree.flatten.exists(_.kind == NodeKind.ZStack))
    // Offset layer near right edge is clamped inside the 26x4 viewport
    val hudNode = tree.findById(idHud)
    assert(hudNode.isDefined)
    val hr = hudNode.get.assigned
    assert(hr.x.count + hr.width.count <= 26)
    assert(hr.y.count + hr.height.count <= 4)

    // Wide CJK boundary split check: overlay starting at col 1 cuts '東' (cols 0..1) cleanly
    val splitRun = screen[Unit, Msg](
      (),
      (s, _) => Action.Continue(s),
      _ =>
        Ui.zstack(
          Ui.text("東京ABC"),
          ZLayer(Ui.text("X"), LayerOrigin.Offset(Point(Columns(1), Rows(0))))
        ),
      Viewport(Columns(10), Rows(2))
    )
    val cellRow = CellRow.fromLine(splitRun.snapshot.frame.lines.head, Columns(10))
    assert(cellRow.width == Columns(10))
    // Col 0 must have been repaired to space (width 1), col 1 is 'X', col 2..3 is '京'
    assert(cellRow.cells(0).asInstanceOf[CellEntry.Glyph].cluster.value == " ")
    assert(cellRow.cells(1).asInstanceOf[CellEntry.Glyph].cluster.value == "X")
    assert(cellRow.cells(2).asInstanceOf[CellEntry.Glyph].cluster.value == "京")

    // Monotonic LayerDepth: base(0) < modal overlay(1) < popover(2) < toast(3)
    val (toastStack, _) = ToastStack.empty().push(Severity.Success, "Saved", "OK")
    val layered = screen[Unit, Msg](
      (),
      (s, _) => Action.Continue(s),
      _ =>
        val modalBody = Kit
          .button(idModal, "Modal", Msg.Click)
          .popover(
            idModal,
            Kit.button(idPop, "Pop", Msg.Click).panel("Pop"),
            Viewport(Columns(14), Rows(4))
          )
          .panel("Dialog")
        Kit
          .button(idA, "Base", Msg.Click)
          .panel("Base")
          .overlay(modalBody, Viewport(Columns(24), Rows(8)))
          .withToasts(toastStack, onDismiss = Some(Msg.Dismiss.apply))
      ,
      Viewport(Columns(40), Rows(16))
    )
    val lTree = layered.inspect
    val baseNode = lTree.findById(idA).get
    val modalNode = lTree.findById(idModal).get
    val popNode = lTree.findById(idPop).get
    val toastNode = lTree.flatten.find(_.kind == NodeKind.Toast).get
    assert(baseNode.layer.depth == 0)
    assert(modalNode.layer.depth > baseNode.layer.depth)
    assert(popNode.layer.depth > modalNode.layer.depth)
    assert(toastNode.layer.depth > popNode.layer.depth)

    // hitTest at popover returns topmost layer
    val popHit = lTree.hitTest(popNode.assigned.origin)
    assert(popHit.last.layer == popNode.layer)
  }

  "JDev.inspect R58 LayoutDebugger.annotate draws wireframe bounds, labels, selection, findings, and degrades safely down to 1x1" in {
    enum Msg:
      case Click

    val viewFn: Unit => Ui[Msg] = _ =>
      Ui.column(
        Ui.text("東京🚀 header"),
        Kit.button(idA, "Action", Msg.Click)
      ).panel("Demo")

    for vp <- Vector(
        Viewport(Columns(40), Rows(10)),
        Viewport(Columns(12), Rows(4)),
        Viewport(Columns(1), Rows(1)),
        Viewport(Columns(0), Rows(0))
      )
    do
      val run = screen[Unit, Msg]((), (s, _) => Action.Continue(s), viewFn, vp)
      val tree = run.inspect
      val report = run.audit
      val annotated = LayoutDebugger.annotate(
        run.snapshot,
        tree,
        Theme.dark,
        DebugOverlayOptions(
          selectedNode = tree.findById(idA).map(_.index),
          highlightFindings = report.findings
        )
      )
      assert(annotated.size == vp)
      assert(annotated.frame.lines.size <= vp.rows.count)
      assert(annotated.frame.lines.forall(_.width.count <= vp.columns.count))
    end for

    val wideRun =
      screen[Unit, Msg]((), (s, _) => Action.Continue(s), viewFn, Viewport(Columns(40), Rows(10)))
    val wideTree = wideRun.inspect
    val withLabels = LayoutDebugger.annotate(wideRun.snapshot, wideTree)
    assert(withLabels.frame.text.contains("ctrl#btn-a"))
    val noLabels = LayoutDebugger.annotate(
      wideRun.snapshot,
      wideTree,
      options = DebugOverlayOptions(layers = Set(DebugLayerToggle.Bounds))
    )
    assert(!noLabels.frame.text.contains("ctrl#btn-a"))

    // Theme.midnight preservation on View.zstack and LayoutDebugger.annotate (never falls back to Theme.dark)
    val midnightRun = TestApp(
      App[Unit, Unit](
        (),
        (s, _) => Action.Continue(s),
        _ =>
          Ui.zstack(
            Ui.text("Hi", Tone.Active),
            ZLayer(
              Ui.text("HUD").fillWidth().maxWidth(Columns(6)),
              LayerOrigin.Aligned(Alignment.Right, VerticalAlignment.Top)
            )
          ),
        _ => true,
        _ => View.empty,
        theme = Theme.midnight
      ),
      Viewport(Columns(20), Rows(2))
    )
    val midFirstRow = CellRow.fromLine(midnightRun.snapshot.frame.lines.head, Columns(20))
    // Active text under Theme.midnight uses Theme.midnight(Tone.Active), NOT Theme.dark(Tone.Active)
    assert(CellStyle.of(midFirstRow.cells(0).style) == CellStyle.of(Theme.midnight(Tone.Active)))
    // Padded background cell preserves Theme.midnight.normal (Blue background!)
    assert(CellStyle.of(midFirstRow.cells(5).style) == CellStyle.of(Theme.midnight.normal))
    // Unresolved Snapshot passed to LayoutDebugger.annotate resolves against Theme.midnight
    val rawSnap =
      Snapshot(Viewport(Columns(10), Rows(2)), View(Vector(Line.plain("Hi", Tone.Active))))
    val midAnnotated =
      LayoutDebugger.annotate(rawSnap, LayoutTree.empty(rawSnap.size), Theme.midnight)
    val midAnnRow = CellRow.fromLine(midAnnotated.frame.lines.head, Columns(10))
    assert(CellStyle.of(midAnnRow.cells(0).style) == CellStyle.of(Theme.midnight(Tone.Active)))
    assert(CellStyle.of(midAnnRow.cells(5).style) == CellStyle.of(Theme.midnight.normal))

    // ZLayer Sizing.Fill respects maxWidth, clips Binding.rect to viewport, and stack/grid/Chrome/Feedback report intrinsic/leaf nodes
    val zMaxRun = screen[Unit, Unit](
      (),
      (s, _) => Action.Continue(s),
      _ =>
        val stack = Ui.column(
          Kit.badge("LIVE 60Hz", Severity.Info),
          Kit.divider(Some("Sec")),
          Kit.spinner(SpinnerFrame.zero, "Sync"),
          Ui.text("Overflowing container text exceeding 10 cols")
        )
        Ui.zstack(
          stack,
          ZLayer(
            Ui.text("Max6").fillWidth().maxWidth(Columns(6)),
            LayerOrigin.Aligned(Alignment.Right, VerticalAlignment.Top)
          ),
          ZLayer(
            Kit.button(idHud, "EdgeButton", ()),
            LayerOrigin.Offset(Point(Columns(7), Rows(2)))
          )
        )
      ,
      Viewport(Columns(10), Rows(4))
    )
    val zMaxTree = zMaxRun.inspect
    // VStack reports non-empty overflowNodes (intrinsic width > assigned 10)
    assert(zMaxTree.overflowNodes.exists(_.kind == NodeKind.VStack))
    // Chrome badge, divider, and Feedback spinner appear as Leaf nodes
    assert(
      zMaxTree.flatten.exists(n =>
        n.kind == NodeKind.Leaf && n.label.exists(_.value == "LIVE 60Hz")
      )
    )
    assert(
      zMaxTree.flatten.exists(n => n.kind == NodeKind.Leaf && n.label.exists(_.value == "Sec"))
    )
    assert(
      zMaxTree.flatten.exists(n => n.kind == NodeKind.Leaf && n.label.exists(_.value == "Sync"))
    )
    // Fill layer with maxWidth(6) occupies 6 cols (not all 10)
    val max6Node = zMaxTree.flatten.find(_.label.exists(_.value == "Max6"))
    assert(max6Node.exists(_.assigned.width == Columns(6)), s"max6Node=$max6Node")
    // Offset layer button extending past right edge is clamped inside 10x4
    val hudClamped = zMaxTree.findById(idHud).get.assigned
    assert(hudClamped.x.count + hudClamped.width.count <= 10)

    // View.zstack preserves base.spec constraints inside surrounding stacks (e.g. 1-row header above filling body)
    val headerZ = Ui.zstack(
      Ui.text("Header").height(Rows(1)),
      ZLayer(Ui.text("HUD"), LayerOrigin.Aligned(Alignment.Right, VerticalAlignment.Top))
    )
    val stackWithZHeader = screen[Unit, Unit](
      (),
      (s, _) => Action.Continue(s),
      _ => Ui.column(headerZ, Kit.button(idA, "Body", ()).panel("Body")),
      Viewport(Columns(30), Rows(10))
    )
    val stackTree = stackWithZHeader.inspect
    val zNode = stackTree.flatten.find(_.kind == NodeKind.ZStack).get
    val bodyPanel = stackTree.flatten.find(_.kind == NodeKind.Panel).get
    assert(zNode.assigned.height == Rows(1), s"expected 1-row zstack header, got ${zNode.assigned}")
    assert(bodyPanel.assigned.y == Rows(1) && bodyPanel.assigned.height == Rows(9))
  }
end LayoutInspectorTest

class LayoutInspectorLaws extends PropertyTest[Any]:
  override def numSamples = 60
  override def nonRandomSeed = 5801L

  private val idLeft = Id("left")
  private val idRight = Id("right")
  private val idSc = Id("sc")

  "JDev.inspect R58 all LayoutTree nodes stay inside viewport, match regionOf for visible focusables, and annotate/zstack preserve wide Unicode invariants" -
    forAll(Gen.int) { seed =>
      val cols = 1 + Math.floorMod(seed, 50)
      val rows = 1 + Math.floorMod(seed >>> 6, 18)
      val ox = Math.floorMod(seed >>> 12, cols)
      val oy = Math.floorMod(seed >>> 18, rows)
      val vp = Viewport(Columns(cols), Rows(rows))

      val run = TestApp(
        App[Unit, Unit](
          (),
          (s, _) => Action.Continue(s),
          _ =>
            val body = Ui
              .row(
                Kit.button(idLeft, "東京", ()).pad(Insets(Rows(0), Columns(1), Rows(0), Columns(1))),
                Kit.button(idRight, "🚀Go", ()).align(Alignment.Right, VerticalAlignment.Middle)
              )
              .scope(idSc)
              .panel("Law")
            Ui.zstack(
              body,
              ZLayer(Ui.text("HUD"), LayerOrigin.Offset(Point(Columns(ox), Rows(oy))))
            )
          ,
          _ => true,
          _ => View.empty
        ),
        vp
      )
      val tree = run.inspect
      val flat = tree.flatten

      assert(flat.zipWithIndex.forall { case (n, i) => n.index.index == i })
      flat.foreach { n =>
        val r = n.assigned
        assert(r.x.count + r.width.count <= cols, s"node $n exceeds cols=$cols")
        assert(r.y.count + r.height.count <= rows, s"node $n exceeds rows=$rows")
      }

      for id <- Vector(idSc / idLeft, idSc / idRight) do
        val regOpt = run.regionOf(id)
        val nodeOpt = tree.findById(id)
        if regOpt.isDefined then assert(nodeOpt.map(_.assigned) == regOpt)

      val annotated = LayoutDebugger.annotate(
        run.snapshot,
        tree,
        Theme.dark,
        DebugOverlayOptions(selectedNode = flat.lastOption.map(_.index))
      )
      assert(annotated.size == vp)
      assert(annotated.frame.lines.size <= rows)
      annotated.frame.lines.foreach { line =>
        assert(line.width.count <= cols)
        val cellRow = CellRow.fromLine(line, Columns(cols))
        assert(cellRow.width == Columns(cols))
        cellRow.cells.zipWithIndex.foreach {
          case (CellEntry.Continuation(_), idx) =>
            assert(idx > 0)
            cellRow.cells(idx - 1) match
              case CellEntry.Glyph(g, _) => assert(g.width.count == 2)
              case _ => fail("orphaned continuation cell")
          case _ => ()
        }
      }
      assert(true)
    }
end LayoutInspectorLaws
