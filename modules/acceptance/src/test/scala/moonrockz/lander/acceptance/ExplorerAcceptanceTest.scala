package moonrockz.lander.acceptance

import kyo.*
import kyo.test.*
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.demo.Explorer
import moonrockz.lander.tui.treesitter.{TreeSitterError, TreeSitterHighlighter, TreeSitterLanguage}

class ExplorerAcceptanceTest extends Test[Async]:
  private val wide = Viewport(Columns(110), Rows(22))
  private val narrow = Viewport(Columns(54), Rows(16))

  "R54 R57 JScale.explorer 100,000-row virtualized explorer navigates, toggles FollowTail/stream, switches strategies and stays bounded down to 1x1" in {
    val start = TestApp(Explorer.app, wide)
    assert(start.conflicts.isEmpty)
    assert(start.focus.contains(Explorer.streamId))
    assert(start.text.contains("100000 rows") && start.text.contains("#100000"), start.text)

    // Pressing 'f' from initial FollowTail pins right at #100000 (NEVER teleports to #000001)
    val unpinnedF = start.press(Key.Text('f'))
    assert(unpinnedF.state.list.anchor.isInstanceOf[ScrollAnchor.Top])
    assert(
      unpinnedF.text.contains("#100000") && !unpinnedF.text.contains("#000001"),
      unpinnedF.text
    )

    // Stepping Up from FollowTail leaves FollowTail anchored near the bottom (never jumps to #000001)
    val steppedUp = start.press(Key.Up)
    assert(steppedUp.state.list.anchor.isInstanceOf[ScrollAnchor.Top])
    assert(!steppedUp.text.contains("#000001"), steppedUp.text)
    assert(
      steppedUp.state.lastDiff.value > 0 && steppedUp.text.contains(
        s"Diff ${steppedUp.state.lastDiff.value}p"
      )
    )

    // Home jumps to row #000001; Enter inspects it
    val atTop = steppedUp.press(Key.Home)
    assert(atTop.text.contains("#000001"), atTop.text)
    val inspected = atTop.press(Key.Enter)
    assert(inspected.state.logfmtEditor.text.contains("row=1"))

    // Toggle FollowTail & Streaming, append simulated burst of 25 rows -> FollowTail shows #100025
    val streaming = inspected
      .press(Key.Text('f'))
      .press(Key.Text('s'))
      .sendBatch(Vector.fill(5)(Explorer.Msg.AppendRows(PositiveRows.parse(5).get)))
    assert(streaming.state.stream == Explorer.StreamMode.Streaming)
    assert(streaming.state.totalRows.value == 100_025)
    assert(streaming.text.contains("#100025"), streaming.text)

    // Cycle syntax strategies (Tree-sitter -> Lexical -> JSON -> Grammar -> Semantic -> Plain -> wrap)
    val cycled = (1 to Explorer.HighlightStrategy.values.length).foldLeft(streaming) { (acc, _) =>
      acc.press(Key.Text('m'))
    }
    assert(cycled.state.strategy == streaming.state.strategy)

    // Edit code in syntax-highlighted textArea (typing 'q' stays in editor and does not quit)
    val onEditor = streaming
      .send(Explorer.Msg.SelectStrategy(Explorer.HighlightStrategy.LexicalScala))
      .press(Key.Tab)
      .press(Key.Tab)
      .press(Key.Tab)
      .press(Key.Tab)
    assert(onEditor.focus.contains(Explorer.editorId), s"focus=${onEditor.focus}")
    val edited = onEditor.press(Key.Text('q')).press(Key.Text('x'))
    assert(!edited.stopped && edited.state.scalaEditor.text.endsWith("qx"))

    // Alt+C emits OSC 52 clipboard write
    val copied = edited.press(Key.Ctrl(Control.A)).press(Key.alt(ChordKey.Alpha(Letter.C)))
    assert(copied.clipboard.exists(_.text.text.endsWith("qx")))

    // Viewport resilience down to 1x1 with zero conflicts and display-column bounds
    for size <- Seq(wide, narrow, Viewport(Columns(24), Rows(8)), Viewport(Columns(1), Rows(1))) do
      val r = streaming.resize(size)
      assert(r.conflicts.isEmpty, s"conflicts at $size: ${r.conflicts}")
      assert(r.snapshot.frame.lines.size <= size.rows.count)
      assert(r.snapshot.frame.lines.forall(_.width.count <= size.columns.count))

    // F10 quits cleanly from anywhere
    assert(edited.press(Key.F10).stopped)
    succeed
  }

  "R53 R57 JScale.syntax Tree-sitter highlighters injected via Kyo Scope style Scala & JSON in Explorer and clean up deterministically" in {
    var scalaRef: Option[TreeSitterHighlighter] = None
    var jsonRef: Option[TreeSitterHighlighter] = None
    val run = Scope.run {
      Abort.run[TreeSitterError] {
        for
          scalaTs <- TreeSitterHighlighter.resource(TreeSitterLanguage.scala)
          jsonTs <- TreeSitterHighlighter.resource(TreeSitterLanguage.json)
        yield
          scalaRef = Some(scalaTs)
          jsonRef = Some(jsonTs)
          val themed = Explorer.application(
            Theme.midnight,
            Explorer.Highlighters(Some(scalaTs), Some(jsonTs))
          )
          val screen = TestApp(themed, wide)
          assert(screen.text.contains("Tree-sitter AST"), screen.text)
          // Verify Scala keyword 'final' carries Theme.midnight Role.SyntaxKeyword style over Input bg
          val scalaStyled = screen.snapshot.frame.lines.exists(
            _.spans.exists(sp =>
              sp.text.value.contains("final") &&
                sp.style.foreground.contains(Ink.Blue) &&
                sp.style.background.contains(Ink.Cyan)
            )
          )
          assert(
            scalaStyled,
            "Expected Tree-sitter Scala keyword styling preserving Midnight Input bg"
          )

          // Switch to Tree-sitter JSON and verify JSON property highlighting
          val jsonScreen =
            screen.send(Explorer.Msg.SelectStrategy(Explorer.HighlightStrategy.TreeSitterJson))
          assert(jsonScreen.text.contains("Tree-sitter JSON"), jsonScreen.text)
          val jsonStyled = jsonScreen.snapshot.frame.lines.exists(
            _.spans.exists(sp =>
              sp.text.value.contains("workspace") && sp.style.foreground.contains(Ink.Black)
            )
          )
          assert(jsonStyled, "Expected Tree-sitter JSON property styling in Midnight theme")

          // Cell-level diff on single character edit preserves exact screen equivalence
          val onEd = jsonScreen.press(Key.Tab).press(Key.Tab).press(Key.Tab).press(Key.Tab)
          val edited = onEd.press(Key.Text(' '))
          val damage = edited.snapshot.diffCells(Some(onEd.snapshot))
          val patched = CellDiff.Grid.fromSnapshot(onEd.snapshot).applyDamage(damage)
          assert(patched.equivalentTo(CellDiff.Grid.fromSnapshot(edited.snapshot)))
          succeed
      }
    }
    run.map { res =>
      assert(res.isSuccess, res.toString)
      assert(
        scalaRef.exists(!_.isOpen) && jsonRef.exists(!_.isOpen),
        "Tree-sitter handles must close on Scope exit"
      )
    }
  }
end ExplorerAcceptanceTest
