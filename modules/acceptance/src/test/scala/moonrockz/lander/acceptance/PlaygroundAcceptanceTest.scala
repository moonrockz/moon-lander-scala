package moonrockz.lander.acceptance

import kyo.test.*
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.demo.Playground

class PlaygroundAcceptanceTest extends Test[kyo.Async]:
  private val wide = Viewport(Columns(110), Rows(28))
  private val medium = Viewport(Columns(80), Rows(24))
  private val narrow = Viewport(Columns(40), Rows(12))
  private val tiny = Viewport(Columns(1), Rows(1))

  "R58 R59 R60 R62 JDev.playground interactive playground inspects nodes, toggles wireframe overlay, injects defects, compares goldens, and audits cleanly down to 1x1" in {
    val start = TestApp(Playground.app, wide)
    assert(start.conflicts.isEmpty)
    assert(start.text.contains("Overlay ON"), start.text)
    assert(start.text.contains("OK ("), start.text)
    assert(start.audit.isClean, s"playground start audit failed:\n${start.audit.render}")

    // Capture clean golden baseline ('g') from Preview AND from Layout Tree ('Tab' -> 'g')
    val captured = start.press(Key.Text('g'))
    assert(captured.state.tab == Playground.InspectorTab.Golden)
    assert(captured.state.baseline.isDefined)
    assert(
      captured.text.contains("Golden:OK") || captured.text.contains("Golden match"),
      captured.text
    )

    val fromTree = start.press(Key.Tab).press(Key.Text('g'))
    assert(
      fromTree.state.baseline.isDefined,
      "g from Layout Tree must capture baseline instead of jumping to top"
    )
    assert(fromTree.state.tab == Playground.InspectorTab.Golden)

    // Preview evaluated viewport matches rendered previewControl inner dimensions across breakpoints (50x20, 64x20)
    for bp <- Vector(Viewport(Columns(50), Rows(20)), Viewport(Columns(64), Rows(20))) do
      val bpRun = start.resize(bp)
      // On narrow Zoom mode, tab until previewId is active so its region is mounted
      val previewFocused =
        if bpRun.focus.contains(Playground.previewId) then bpRun
        else bpRun.press(Key.Tab).press(Key.Tab)
      val reg = previewFocused.regionOf(Playground.previewId)
      assert(reg.isDefined, s"missing preview region at $bp (focus=${previewFocused.focus})")
      val r = reg.get
      val expectedTag = s"Preview (${r.width.count}x${r.height.count}"
      assert(
        previewFocused.text.contains(expectedTag),
        s"expected $expectedTag at $bp:\n${previewFocused.text}"
      )

    // Inject intentional defect ('b') -> Audit tab lights up with errors & Golden reports Diff
    val defected = captured.press(Key.Text('b'))
    assert(defected.state.defect == Playground.DefectMode.Injected)
    assert(
      defected.text.contains("Golden:DIFF") || defected.text.contains("Golden diff"),
      defected.text
    )
    val onAudit = defected.press(Key.Text('['))
    assert(onAudit.state.tab == Playground.InspectorTab.Audit)
    assert(onAudit.text.contains("ERR"), onAudit.text)
    // Crucially, the HOST playground shell itself stays 100% clean even when the target has defects!
    assert(onAudit.audit.isClean, s"host playground audit failed:\n${onAudit.audit.render}")

    // Toggle wireframe overlay ('o'), toggle golden mode ('m'), switch presets ('2','3','4'), viewport ('v'), theme ('t')
    val toggled = onAudit
      .press(Key.Text('o'))
      .press(Key.Text('m'))
      .press(Key.Text('2'))
      .press(Key.Text('3'))
      .press(Key.Text('4'))
      .press(Key.Text('v'))
      .press(Key.Text('t'))
    assert(toggled.state.overlay == Playground.OverlayMode.Disabled)
    assert(toggled.state.goldenMode == GoldenMode.PlainText)
    assert(toggled.state.preset == Playground.TargetPreset.VirtualStream)
    assert(toggled.state.previewSize == Playground.PreviewSize.Wide60x18)

    // Click inside preview pane selects a hit-tested LayoutNode and shows Props tab
    val previewRect = start.regionOf(Playground.previewId).get
    val clicked = start
      .click(Point(Columns(previewRect.x.count + 2), Rows(previewRect.y.count + 2)))
      .press(Key.Text(']'))
      .press(Key.Text(']'))
    assert(clicked.state.tab == Playground.InspectorTab.Props)
    assert(clicked.text.contains("Assigned:") && clicked.text.contains("Intrinsic:"), clicked.text)

    // Multi-viewport audit sweep on Playground host shell across all presets & viewports
    for
      preset <- Playground.TargetPreset.values
      vp <- Vector(wide, medium, narrow, tiny)
    do
      val run = start.send(Playground.Msg.SelectPreset(preset)).resize(vp)
      val report = run.audit
      assert(
        report.isClean,
        s"playground host audit error for $preset at ${vp.columns.count}x${vp.rows.count}:\n${report.render}"
      )
      assert(run.conflicts.isEmpty)
      assert(run.snapshot.frame.lines.size <= vp.rows.count)
      assert(run.snapshot.frame.lines.forall(_.width.count <= vp.columns.count))

    assert(start.press(Key.Text('q')).stopped)
    succeed
  }
end PlaygroundAcceptanceTest
