package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class FrameAuditTest extends Test[Any]:
  private val idA = Id("ctrl-a")
  private val idB = Id("ctrl-b")
  private val idC = Id("ctrl-c")
  private val idScroll = Id("scroll-box")
  private val idOuterScroll = Id("outer-scroll")
  private val idTabs = Id("tabs-1")
  private val idPop = Id("pop-btn")
  private val idModal = Id("modal-btn")

  private def screen[S, M](
      initial: S,
      update: (S, M) => Action[S],
      view: S => Ui[M],
      size: Viewport
  ): TestApp[S, M] =
    TestApp(App(initial, update, view, _ => true, _ => View.empty), size)

  "JDev.audit R59 opaque counts, rule severities, and compile-time rejection of raw ints" in {
    assert(PositiveCount.parse(0).isEmpty)
    assert(PositiveCount.parse(1).contains(PositiveCount.one))
    assert(DuplicateCount.parse(1).isEmpty)
    assert(DuplicateCount.parse(2).contains(DuplicateCount.two))

    assert(!typeChecks("val c: moonrockz.lander.tui.app.PositiveCount = 1"))
    assert(!typeChecks("val d: moonrockz.lander.tui.app.DuplicateCount = 2"))
    assert(
      !typeChecks(
        "moonrockz.lander.tui.app.Occluder.MultipleControls(moonrockz.lander.tui.app.Id(\"a\"))"
      )
    )
    assert(!typeChecks("moonrockz.lander.tui.app.Occluder.MixedWithAnonymous(Vector.empty)"))

    assert(AuditRule.DuplicateId.defaultSeverity == AuditSeverity.Error)
    assert(AuditRule.OverlappingControls.defaultSeverity == AuditSeverity.Error)
    assert(AuditRule.OutOfBounds.defaultSeverity == AuditSeverity.Error)
    assert(AuditRule.OccludedControl.defaultSeverity == AuditSeverity.Error)
    assert(AuditRule.FocusMissing.defaultSeverity == AuditSeverity.Error)
    assert(AuditRule.FocusTargetAbsent.defaultSeverity == AuditSeverity.Error)
    assert(AuditRule.HoverMismatch.defaultSeverity == AuditSeverity.Error)
    assert(AuditRule.UnreachableByTab.defaultSeverity == AuditSeverity.Warning)
    assert(AuditRule.UnclickableTarget.defaultSeverity == AuditSeverity.Warning)
    assert(AuditRule.LayoutOverflow.defaultSeverity == AuditSeverity.Warning)
    assert(AuditRule.ZeroSizedControl.defaultSeverity == AuditSeverity.Warning)
    assert(AuditRule.TabTrapped.defaultSeverity == AuditSeverity.Info)
  }

  "JDev.audit R59 detects DuplicateId across both bindings and Kit.scroll scrollbar hit regions" in {
    val dupReport = screen[Unit, Unit](
      (),
      (s, _) => Action.Continue(s),
      _ => Ui.row(Kit.button(idA, "One", ()), Kit.button(idA, "Two", ())),
      Viewport(Columns(30), Rows(4))
    ).audit
    assert(!dupReport.isClean)
    assert(dupReport.errors.contains(AuditFinding.DuplicateId(idA, DuplicateCount.two)))

    // Duplicate Kit.scroll IDs collide on vtrack/vthumb hit regions even when children differ
    val tall = Ui.column(Vector.tabulate(8)(i => Ui.text(s"line $i"))*)
    val scrollDupReport = screen[ScrollState, ScrollState](
      ScrollState(),
      (_, m) => Action.Continue(m),
      s =>
        Ui.row(
          Kit.scroll(idScroll, s)(tall)(identity),
          Kit.scroll(idScroll, s)(tall)(identity)
        ),
      Viewport(Columns(30), Rows(4))
    ).audit
    assert(!scrollDupReport.isClean)
    assert(scrollDupReport.errors.exists {
      case AuditFinding.DuplicateId(id, count) =>
        id == idScroll.child("vtrack") && count.value == 2
      case _ => false
    })
  }

  "JDev.audit R59 detects OverlappingControls and exact OccludedControl (Control, Anonymous, Multiple) without false positives on partial overlap" in {
    val report = screen[Unit, Unit](
      (),
      (s, _) => Action.Continue(s),
      _ =>
        Ui.zstack(
          Kit.button(idA, "Wide Button", ()),
          ZLayer(Kit.button(idB, "Top", ()), LayerOrigin.Offset(Point(Columns(2), Rows(0))))
        ),
      Viewport(Columns(20), Rows(3))
    ).audit
    assert(!report.isClean)
    assert(report.errors.exists {
      case AuditFinding.OverlappingControls(first, second, overlap, layer) =>
        first == idA && second == idB && !overlap.isEmpty && layer == LayerDepth.base
      case _ => false
    })
    // Partial overlap does NOT fire OccludedControl
    assert(!report.findings.exists(_.rule == AuditRule.OccludedControl))

    // Direct auditModel checks for all three Occluder variants
    val vp = Viewport(Columns(20), Rows(4))
    val emptyTree = LayoutTree.empty(vp)
    val targetRect = Rect(Point(Columns(2), Rows(1)), Viewport(Columns(6), Rows(2)))

    def subjectWith(regs: Vector[AuditRegion]): AuditSubject =
      AuditSubject(
        viewport = vp,
        frame = View.empty,
        tree = emptyTree,
        allBindingIds = Vector(idA),
        activeTargets = Vector(AuditTarget(idA, targetRect, TargetVisibility.Visible)),
        rawRegions = regs,
        focus = Some(idA),
        hovered = None,
        pointerPosition = None
      )

    // 1. Single named Control occluder
    val occByControl = FrameAudit.auditModel(
      subjectWith(
        Vector(
          AuditRegion(Some(idA), RegionFocusability.Focusable, targetRect, LayerDepth.base),
          AuditRegion(Some(idB), RegionFocusability.Passive, targetRect, LayerDepth.base)
        )
      )
    )
    assert(
      occByControl.errors.contains(
        AuditFinding.OccludedControl(idA, Occluder.Control(idB), targetRect)
      )
    )

    // 2. Single Anonymous occluder
    val occByAnon = FrameAudit.auditModel(
      subjectWith(
        Vector(
          AuditRegion(Some(idA), RegionFocusability.Focusable, targetRect, LayerDepth.base),
          AuditRegion(None, RegionFocusability.Passive, targetRect, LayerDepth.base)
        )
      )
    )
    assert(
      occByAnon.errors.contains(
        AuditFinding.OccludedControl(idA, Occluder.Anonymous, targetRect)
      )
    )

    // 3. Multi-region exact coverage: left half by idB, right half by anonymous -> MixedWithAnonymous
    val leftHalf = Rect(Point(Columns(2), Rows(1)), Viewport(Columns(3), Rows(2)))
    val rightHalf = Rect(Point(Columns(5), Rows(1)), Viewport(Columns(3), Rows(2)))
    val occMultiMixed = FrameAudit.auditModel(
      subjectWith(
        Vector(
          AuditRegion(Some(idA), RegionFocusability.Focusable, targetRect, LayerDepth.base),
          AuditRegion(Some(idB), RegionFocusability.Passive, leftHalf, LayerDepth.base),
          AuditRegion(None, RegionFocusability.Passive, rightHalf, LayerDepth.base)
        )
      )
    )
    assert(
      occMultiMixed.errors.contains(
        AuditFinding.OccludedControl(
          idA,
          Occluder.MixedWithAnonymous(idB, Vector.empty),
          targetRect
        )
      )
    )

    // 4. Multi-region MultipleControls: left half by idB, right half by idC
    val occMultiControls = FrameAudit.auditModel(
      subjectWith(
        Vector(
          AuditRegion(Some(idA), RegionFocusability.Focusable, targetRect, LayerDepth.base),
          AuditRegion(Some(idB), RegionFocusability.Passive, leftHalf, LayerDepth.base),
          AuditRegion(Some(idC), RegionFocusability.Passive, rightHalf, LayerDepth.base)
        )
      )
    )
    assert(
      occMultiControls.errors.contains(
        AuditFinding.OccludedControl(
          idA,
          Occluder.MultipleControls(idB, idC, Vector.empty),
          targetRect
        )
      )
    )
    assert(Occluder.MultipleControls(idB, idC, Vector.empty).describe == "ctrl-b, ctrl-c")
    assert(Occluder.MixedWithAnonymous(idB, Vector.empty).describe == "ctrl-b, <anonymous>")
  }

  "JDev.audit R59 directly verifies OutOfBounds, FocusMissing, FocusTargetAbsent, HoverMismatch, UnclickableTarget, LayoutOverflow, and ZeroSizedControl" in {
    val vp = Viewport(Columns(10), Rows(2))
    val emptyTree = LayoutTree.empty(vp)
    val inRect = Rect(Point.zero, Viewport(Columns(4), Rows(1)))
    val oobRect = Rect(Point(Columns(8), Rows(0)), Viewport(Columns(5), Rows(1)))

    val badSubject = AuditSubject(
      viewport = vp,
      frame =
        View(Vector(Line.plain("0123456789EXTRA"), Line.plain("ok"), Line.plain("extra-row"))),
      tree = emptyTree,
      allBindingIds = Vector(idA, idB),
      activeTargets = Vector(
        AuditTarget(idA, inRect, TargetVisibility.Visible),
        AuditTarget(idB, inRect, TargetVisibility.Visible)
      ),
      rawRegions = Vector(
        AuditRegion(Some(idA), RegionFocusability.Focusable, oobRect, LayerDepth.base)
      ),
      focus = Some(idC),
      hovered = Some(idB),
      pointerPosition = Some(Point(Columns(9), Rows(0)))
    )
    val report = FrameAudit.auditModel(badSubject)
    assert(report.errors.exists(_.rule == AuditRule.OutOfBounds))
    assert(report.errors.contains(AuditFinding.FocusTargetAbsent(idC)))
    assert(
      report.errors.contains(
        AuditFinding.HoverMismatch(Some(idA), Some(idB), Point(Columns(9), Rows(0)))
      )
    )
    assert(report.warnings.contains(AuditFinding.UnclickableTarget(idB)))
    assert(report.render.contains("[ERR]"))

    // FocusMissing when active targets exist but focus is None + stale hover when pointer is None
    val missingFocusSubject = AuditSubject(
      viewport = vp,
      frame = View.empty,
      tree = emptyTree,
      allBindingIds = Vector(idA),
      activeTargets = Vector(AuditTarget(idA, inRect, TargetVisibility.Visible)),
      rawRegions =
        Vector(AuditRegion(Some(idA), RegionFocusability.Focusable, inRect, LayerDepth.base)),
      focus = None,
      hovered = Some(idA),
      pointerPosition = None
    )
    val mfReport = FrameAudit.auditModel(missingFocusSubject)
    assert(mfReport.errors.contains(AuditFinding.FocusMissing(PositiveCount.one)))
    assert(
      mfReport.errors.contains(AuditFinding.HoverMismatch(None, Some(idA), Point.zero))
    )

    // LayoutOverflow + ZeroSizedControl via TestApp.audit
    val crampedReport = screen[Unit, Unit](
      (),
      (s, _) => Action.Continue(s),
      _ =>
        Ui.column(
          Ui.text("This text is much wider than six cols"),
          Kit.button(idA, "Collapsed", ()).height(Rows(0))
        ),
      Viewport(Columns(6), Rows(3))
    ).audit
    assert(crampedReport.isClean) // Warnings only
    assert(!crampedReport.isStrictClean)
    assert(crampedReport.warnings.exists(_.rule == AuditRule.LayoutOverflow))
    assert(crampedReport.warnings.contains(AuditFinding.ZeroSizedControl(idA, NodeKind.Control)))
  }

  "JDev.audit R59 verifies TabTrapped (Info), UnreachableByTab (Warning), Action.Exit on Tab, and AuditConfig exclusions" in {
    // 1. Target with local Tab handler emits TabTrapped (Info) and NO spurious UnreachableByTab
    val trappedRun = screen[EditorState, EditorEvent](
      EditorState.fromText("hello"),
      (s, m) =>
        m match
          case EditorEvent.Change(next) => Action.Continue(next)
          case EditorEvent.Copy(c) => Action.Copy(s, c)
          case EditorEvent.Cut(next, c) => Action.Copy(next, c)
      ,
      s =>
        Ui.column(
          Kit.textArea(idA, s, tabPolicy = TabPolicy.InsertSpaces)(identity).height(Rows(3)),
          Kit.button(idB, "Submit", EditorEvent.Change(s))
        ),
      Viewport(Columns(30), Rows(6))
    )
    val trapReport = trappedRun.audit
    assert(trapReport.isClean)
    assert(trapReport.infos.contains(AuditFinding.TabTrapped(idA)))
    assert(!trapReport.warnings.exists(_.rule == AuditRule.UnreachableByTab))
    // Non-mutating check: original TestApp still has unchanged buffer & focus
    assert(trappedRun.state.buffer.text == "hello")
    assert(trappedRun.focus.contains(idA))

    // 2. Action.Exit on Tab stops cleanly without mutating caller and flags unvisited target
    val exitOnTabControl = Ui
      .control(idA) {
        case Key.Tab => Some(())
        case _ => None
      }((_, _) => View.line("A"))
      .height(Rows(1))
    val exitRun = screen[Unit, Unit](
      (),
      (s, _) => Action.Exit(s),
      _ => Ui.row(exitOnTabControl, Kit.button(idB, "B", ())),
      Viewport(Columns(24), Rows(3))
    )
    val exitReport = exitRun.audit
    assert(!exitRun.stopped) // Caller app is NOT stopped
    assert(exitReport.warnings.contains(AuditFinding.UnreachableByTab(idB)))

    // 2b. Partial Tab cycle skipping idB emits UnreachableByTab(idB)
    val skipControl = Ui
      .control(idA) {
        case Key.Tab => Some(idC)
        case _ => None
      }((_, _) => View.line("Jump"))
      .height(Rows(1))
    val partialRun = screen[Unit, Id](
      (),
      (s, target) => Action.Focus(s, target),
      _ => Ui.row(skipControl, Kit.button(idB, "B", idB), Kit.button(idC, "C", idC)),
      Viewport(Columns(30), Rows(3))
    )
    val partialReport = partialRun.audit
    assert(partialReport.warnings.contains(AuditFinding.UnreachableByTab(idB)))
    assert(!partialReport.warnings.contains(AuditFinding.UnreachableByTab(idC)))

    // 3. SkipCycle and excludedRules suppress Tab audit findings
    val skipped = exitRun.audit(AuditConfig(tabAudit = TabAuditPolicy.SkipCycle))
    assert(!skipped.findings.exists(_.rule == AuditRule.UnreachableByTab))
    val excluded =
      trappedRun.audit(AuditConfig(excludedRules = Set(AuditRule.TabTrapped)))
    assert(excluded.infos.isEmpty)
    assert(trapReport.withMinSeverity(AuditSeverity.Warning).infos.isEmpty)
  }

  "JDev.audit R59 produces zero false positives on 0x0 resize, Phase.Stopped, nested Kit.scroll, Workspace.deck, static Kit.tabs, and stacked overlays" in {
    // 1. Nested Kit.scroll with scrolled-off buttons + scrollbar tracks/thumbs
    final case class ScrollAppState(outer: ScrollState, inner: ScrollState)
    enum SMsg:
      case Outer(s: ScrollState)
      case Inner(s: ScrollState)
      case Click
      case Quit

    val scrollRun = screen[ScrollAppState, SMsg](
      ScrollAppState(ScrollState(), ScrollState()),
      (s, m) =>
        m match
          case SMsg.Outer(o) => Action.Continue(s.copy(outer = o))
          case SMsg.Inner(i) => Action.Continue(s.copy(inner = i))
          case SMsg.Click => Action.Continue(s)
          case SMsg.Quit => Action.Exit(s)
      ,
      s =>
        val innerContent = Ui.column(
          Kit.button(idA, "TopBtn", SMsg.Click),
          Ui.text("spacer 1"),
          Ui.text("spacer 2"),
          Ui.text("spacer 3"),
          Ui.text("spacer 4"),
          Kit.button(idB, "OffscreenInner", SMsg.Click)
        )
        val innerScroll = Kit.scroll(idScroll, s.inner)(innerContent)(SMsg.Inner.apply)
        val outerContent = Ui.column(
          innerScroll.height(Rows(4)),
          Ui.text("gap 1"),
          Ui.text("gap 2"),
          Ui.text("gap 3"),
          Kit.button(idC, "OffscreenOuter", SMsg.Click)
        )
        Kit
          .scroll(idOuterScroll, s.outer)(outerContent)(SMsg.Outer.apply)
          .shortcuts(Shortcut(Key.Text('q'), "Quit", SMsg.Quit))
      ,
      Viewport(Columns(30), Rows(4))
    )

    val scrollReport = scrollRun.audit
    assert(scrollReport.isClean, s"unexpected errors on nested scroll:\n${scrollReport.render}")
    assert(!scrollReport.warnings.exists(_.rule == AuditRule.UnclickableTarget))
    assert(!scrollReport.warnings.exists(_.rule == AuditRule.LayoutOverflow))

    // 0x0 resize preserves FocusPath memory without false FocusTargetAbsent
    val zeroRun = scrollRun.resize(Viewport(Columns(0), Rows(0)))
    assert(zeroRun.audit.isClean, s"unexpected errors at 0x0:\n${zeroRun.audit.render}")

    // Phase.Stopped is clean
    val stoppedRun = scrollRun.press(Key.Text('q'))
    assert(stoppedRun.stopped)
    assert(stoppedRun.audit.isClean)

    // 2. Workspace.deck compact mode (< 44 cols)
    val deckReports = screen[Unit, Unit](
      (),
      (s, _) => Action.Continue(s),
      _ =>
        Workspace(
          side = Vector(Kit.button(idA, "Side", ()).panel("Side")),
          main = Kit.button(idB, "Main", ()).panel("Main")
        ),
      Viewport(Columns(60), Rows(12))
    ).auditViewports(
      Vector(
        Viewport(Columns(60), Rows(12)),
        Viewport(Columns(30), Rows(10)),
        Viewport(Columns(1), Rows(1))
      )
    )
    deckReports.foreach { rep =>
      assert(rep.isClean, s"deck errors at ${rep.viewport}:\n${rep.render}")
      assert(!rep.warnings.exists(_.rule == AuditRule.UnclickableTarget))
    }

    // 3. Static-page Kit.tabs (KeyboardOnly synthetic binding)
    val tabsReport = screen[String, String](
      "Overview",
      (_, m) => Action.Continue(m),
      selected =>
        Kit.tabs(idTabs, Vector("Overview", "Details"), selected)(
          identity,
          identity,
          tab => Ui.text(s"Page: $tab")
        ),
      Viewport(Columns(30), Rows(6))
    ).audit
    assert(tabsReport.isClean, s"tabs errors:\n${tabsReport.render}")
    assert(!tabsReport.warnings.exists(_.rule == AuditRule.UnclickableTarget))

    // 4. Stacked modal + popover + dismissible toast over base controls
    val (toasts, _) = ToastStack.empty().push(Severity.Info, "Notice", "Done")
    val stackedApp = screen[Unit, Unit](
      (),
      (s, _) => Action.Continue(s),
      _ =>
        val modal = Kit
          .button(idModal, "Confirm", ())
          .popover(
            idModal,
            Kit.button(idPop, "Choice", ()).panel("Menu"),
            Viewport(Columns(16), Rows(4))
          )
          .panel("Confirm")
        Kit
          .button(idA, "Behind", ())
          .panel("Main")
          .overlay(modal, Viewport(Columns(24), Rows(8)))
          .withToasts(toasts, onDismiss = Some(_ => ()))
      ,
      Viewport(Columns(40), Rows(14))
    )
    val stackedReport = FrameAudit.run(stackedApp)
    assert(stackedReport.isClean, s"stacked overlay errors:\n${stackedReport.render}")
  }
end FrameAuditTest

class FrameAuditLaws extends PropertyTest[Any]:
  override def numSamples = 50
  override def nonRandomSeed = 5901L

  private val id1 = Id("law-1")
  private val id2 = Id("law-2")
  private val id3 = Id("law-3")

  "JDev.audit R59 well-formed composed apps audit cleanly across arbitrary viewports without mutating TestApp state" -
    forAll(Gen.int) { seed =>
      val cols = 1 + Math.floorMod(seed, 70)
      val rows = 1 + Math.floorMod(seed >>> 7, 24)
      val vp = Viewport(Columns(cols), Rows(rows))

      val run = TestApp(
        App[Int, Int](
          0,
          (s, m) => Action.Continue(s + m),
          s =>
            Ui.column(
              Ui.row(Kit.button(id1, "One", 1), Kit.button(id2, "Two", 2)),
              Kit.button(id3, s"Count=$s", 3)
            ).panel("LawApp"),
          _ => true,
          _ => View.empty
        ),
        vp
      )
      val beforeState = run.state
      val beforeFocus = run.focus
      val beforeSnap = run.snapshot
      val report = run.audit

      assert(report.isClean == report.errors.isEmpty)
      assert(report.isStrictClean == (report.errors.isEmpty && report.warnings.isEmpty))
      assert(report.isClean, s"unexpected audit errors at ${cols}x${rows}:\n${report.render}")
      assert(run.state == beforeState)
      assert(run.focus == beforeFocus)
      assert(run.snapshot == beforeSnap)
    }
end FrameAuditLaws
