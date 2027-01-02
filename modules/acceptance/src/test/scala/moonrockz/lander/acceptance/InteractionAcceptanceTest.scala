package moonrockz.lander.acceptance

import kyo.test.*
import moonrockz.lander.tui.{Columns, Rows, Viewport}
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.demo.{Gallery, Panes}
import scala.compiletime.testing.typeChecks

class InteractionAcceptanceTest extends Test[Any]:
  private val wide = Viewport(Columns(86), Rows(16))

  "R37 R38 R39 R40 R42 JInteract.workspace dual-pane workspace supports F-keys, chords, paste, mouse and backdrop dismiss" in {
    val start = TestApp(Panes.app, wide)
    assert(start.conflicts.isEmpty)
    assert(start.focus.contains(Id("/project") / Id("list")))
    assert(start.text.contains("F1 Help") && start.text.contains("F10 Quit"))

    // 1. Ctrl+Right jumps directly to scoped /artifacts pane; Ctrl+Left returns to /project
    val right = start.press(Key.ctrl(ChordKey.Right))
    assert(right.focus.contains(Id("/artifacts") / Id("list")))
    val backLeft = right.press(Key.ctrl(ChordKey.Left))
    assert(backLeft.focus.contains(Id("/project") / Id("list")))

    // 2. F1 opens Help dialog; clicking outside its centered overlay dismisses via backdrop and restores focus
    val help = backLeft.press(Key.F1)
    assert(help.focus.contains(Id("help")) && help.text.contains("Shortcuts"))
    val helpClosed = help.click(Columns(1), Rows(1))
    assert(helpClosed.focus.contains(Id("/project") / Id("list")))

    // 3. F6 Rename modal accepts non-BMP emoji and hostile bracketed paste without quitting or injecting escapes
    val renamed = helpClosed
      .press(Key.Down)
      .press(Key.Down) // *build
      .press(Key.F6)
      .paste("q\u001b[31m 🚀\n")
      .press(Key.Enter)
    assert(!renamed.stopped)
    assert(renamed.text.contains("*buildq?[31m 🚀"))
    assert(!renamed.text.contains('\u001b'))

    // 4. F7 Filter modal filters pane entries via paste; Ctrl+R clears filter
    val filtered = renamed.press(Key.F7).paste("README\n").press(Key.Enter)
    assert(filtered.text.contains("/project [README]") && filtered.text.contains("README.md"))
    val cleared = filtered.press(Key.Ctrl(Control.R))
    assert(!cleared.text.contains("[README]") && cleared.text.contains("config.toml"))

    // 5. F5 Copy preview shows simulated transfer to opposite pane; backdrop click dismisses
    val markedCopy = cleared.press(Key.Text(' ')).press(Key.F5)
    assert(markedCopy.text.contains("Copy preview") && markedCopy.text.contains("/artifacts"))
    val afterCopy = markedCopy.click(Columns(1), Rows(1))
    assert(afterCopy.focus.contains(Id("/project") / Id("list")))

    // 6. Alt+P opens [Pane] menu directly; clicking "File" on row 0 switches groups; clicking outside dismisses
    val paneMenu = afterCopy.press(Key.alt(ChordKey.Alpha(Letter.P)))
    assert(paneMenu.text.contains("[Pane]") && paneMenu.text.contains("Clear filter"))
    val switchedFile = paneMenu.click(Columns(2), Rows(0))
    assert(switchedFile.text.contains("[File]") && switchedFile.text.contains("Copy preview"))
    val menuDismissed = switchedFile.click(Columns(70), Rows(10))
    assert(menuDismissed.focus.contains(Id("/project") / Id("list")))

    // 7. Clicking right pane focuses & selects row; mouse wheel moves selection; F10 quits
    val rightRect =
      menuDismissed.regionOf(Id("/artifacts") / Id("list")).getOrElse(fail("right rect"))
    val clickedRight = menuDismissed.click(Point(rightRect.x, Rows(rightRect.y.count + 1)))
    assert(clickedRight.focus.contains(Id("/artifacts") / Id("list")))
    val wheeled = clickedRight.wheel(WheelDirection.Down, rightRect.origin)
    assert(wheeled.state.right.rows.current.contains(Panes.Entry.Report))
    assert(wheeled.press(Key.F10).stopped)

    // 8. Resizing down to 1x1 stays bounded and conflict-free
    for size <- Seq(Viewport(Columns(24), Rows(6)), Viewport(Columns(1), Rows(1))) do
      val small = wheeled.resize(size)
      assert(small.conflicts.isEmpty)
      assert(small.snapshot.frame.lines.size <= size.rows.count)
      assert(small.snapshot.frame.lines.forall(_.width.count <= size.columns.count))
    succeed
  }

  "R39 R40 JInteract.workspace Tab to right pane routes top menu-bar File click to /artifacts without state drift" in {
    val start = TestApp(Panes.app, wide)
    val onRight = start.press(Key.Tab)
    assert(onRight.focus.contains(Id("/artifacts") / Id("list")))
    // Click "File" on top menu strip (row 0, col 2) and then "Inspect" (row 2, col 3)
    val openedFile = onRight.click(Columns(2), Rows(0))
    assert(openedFile.text.contains("[File]") && openedFile.text.contains("Inspect"))
    val inspected = openedFile.click(Columns(3), Rows(2))
    assert(inspected.text.contains("/output") && !inspected.text.contains("/src   directory"))

    // Plain Type Gate: demo models reject raw String menu names and negative HitCount
    assert(!typeChecks("""Panes.Msg.ShowMenu(Panes.Side.Left, Some("typo"))"""))
    assert(!typeChecks("""new Gallery.HitCount(-1)"""))
  }
end InteractionAcceptanceTest
