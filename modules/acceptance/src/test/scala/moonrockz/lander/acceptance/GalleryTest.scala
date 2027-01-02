package moonrockz.lander.acceptance

import kyo.test.*
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.demo.Gallery

class GalleryTest extends Test[kyo.Async]:
  private val wide = Viewport(Columns(86), Rows(20))
  private val narrow = Viewport(Columns(31), Rows(12))
  private val start = TestApp(Gallery.app, wide)
  private def open(number: Char) = start.press(Key.Text(number))

  "R28 JGallery.browse search jumps to a live preview and Escape returns to the compact list" in {
    val lookup = start.press(Key.Text('/'))
    val grid =
      "grid".foldLeft(lookup)((app, c) => app.press(Key.Text(c))).press(Key.Enter).resize(narrow)
    assert(grid.focus.contains(Id("preview")) && grid.text.contains("Goldstone"), grid.text)
    assert(!grid.text.contains("Components"))
    val list = grid.press(Key.Escape)
    assert(list.text.contains("Components") && list.press(Key.Tab).text == grid.text)
    assert(list.press(Key.Text('q')).stopped)
  }

  "R29 JGallery.theme palettes change styled frames without resetting the table or detail dialog" in {
    val table = open('1').press(Key.Down)
    val changed = table.press(Key.Text('t'))
    assert(changed.snapshot.frame.lines.tail != table.snapshot.frame.lines.tail)
    val detail = changed.press(Key.Enter).press(Key.Text('q'))
    assert(
      detail.focus.contains(Id("detail")) && detail.text.contains("Canberra   X band"),
      detail.text
    )
    val closed = detail.press(Key.Escape)
    assert(closed.focus == table.focus)
    assert(closed.press(Key.Text('t')).press(Key.Text('t')).snapshot == table.snapshot)
    val custom = TestApp(Gallery.application(Theme.dark.copy(heading = Style.bold)), wide)
    assert(
      (1 to 4).foldLeft(custom)((app, _) => app.press(Key.Text('t'))).snapshot == custom.snapshot
    )
  }

  "R29 JGallery.try grid editing owns all shortcuts through resize, save and cancellation" in {
    val grid = open('2')
    val draft =
      grid.press(Key.Text('e')).press(Key.Text('q')).press(Key.Text('/')).press(Key.Text('t'))
    val restored = draft.resize(Viewport(Columns(0), Rows(0))).press(Key.Text('q')).resize(wide)
    assert(restored.press(Key.Escape).snapshot == grid.snapshot)
    val saved = restored.press(Key.Enter)
    assert(saved.text.contains("Goldstoneq/t"), saved.text)
    assert(saved.press(Key.Text('/')).press(Key.Escape).snapshot == saved.snapshot)
    assert(saved.press(Key.Text('q')).stopped)
  }

  "R29 JGallery.try a blank name keeps the editor open until corrected or cancelled" in {
    val grid = open('2')
    val empty =
      "Goldstone".foldLeft(grid.press(Key.Text('e')))((app, _) => app.press(Key.Backspace))
    val rejected = empty.press(Key.Text(' ')).press(Key.Enter)
    assert(rejected.text.contains("Name required"), rejected.text)
    assert(rejected.press(Key.Escape).snapshot == grid.snapshot)
    val saved = rejected.press(Key.Backspace).press(Key.Text('Q')).press(Key.Enter)
    assert(saved.press(Key.Enter).text.contains("Q   Ka band"))
  }

  "R29 JGallery.try collapse a branch and replay a failed transfer" in {
    val tree = open('3')
    assert(tree.text.contains("Solar") && !tree.press(Key.Left).text.contains("Solar"))
    val ready = open('4')
    val failed = ready.press(Key.Enter).press(Key.Enter)
    assert(failed.text.contains("Signal lost"), failed.text)
    val done = failed.press(Key.Enter).press(Key.Enter)
    assert(done.text.contains("Map verified") && done.text.contains("3/3 complete"))
    assert(done.press(Key.Enter).snapshot == ready.snapshot)
  }

  "R29 JGallery.try edit one tab, cancel another and keep quit local to the input" in {
    val form = open('5')
    val craft = form.press(Key.Text(']')).press(Key.Enter).press(Key.Text('q')).press(Key.Enter)
    assert(craft.text.contains("Lunaq"), craft.text)
    val pilot = craft.press(Key.Text('['))
    assert(
      pilot.text
        .contains("Nova") && pilot.press(Key.Enter).press(Key.Escape).snapshot == pilot.snapshot
    )
  }

  "R29 JGallery.try jump between diff sections and choose a menu command" in {
    val diff = open('6')
    assert(diff.press(Key.Text(']')).snapshot != diff.snapshot)
    val menu = open('7').press(Key.Enter)
    assert(menu.text.contains("Next theme") && !menu.press(Key.Text('q')).stopped, menu.text)
    assert(menu.press(Key.Enter).text.contains("Midnight"))
    assert(menu.press(Key.Escape).snapshot == open('7').snapshot)
  }

  "R36 JLayout.explore layout and scroll examples cycle modes and stay display-column bounded" in {
    val layout = open('8')
    assert(layout.text.contains("東京基地") && layout.text.contains("Estación"))
    val wrapped = layout.press(Key.Text('a')).press(Key.Text('w'))
    assert(wrapped.text.contains("SpaceAround") && wrapped.text.contains("Character"), wrapped.text)

    val scroll = open('9')
    assert(scroll.text.contains("Axes: Vertical") && scroll.text.contains("東京基地"))
    val bottom = scroll.press(Key.End)
    assert(bottom.text.contains("Mission briefing ready"), bottom.text)
    val horiz = bottom.press(Key.Text('a'))
    assert(horiz.text.contains("Axes: Horizontal") && horiz.text.contains("Offset: (0, 0)"))
    val both = horiz.press(Key.Text('a')).press(Key.Right).press(Key.Right)
    assert(both.text.contains("Axes: Both") && both.text.contains("Offset: (2, 0)"))
    assert(both.snapshot.frame.lines.forall(_.width.count <= wide.columns.count))
    val barsOff = both.press(Key.Text('b')).press(Key.Text('b'))
    assert(!barsOff.text.contains("┃") && !barsOff.text.contains("━"))
  }

  "R28 R36 R42 JGallery.browse each example stays reachable and bounded on resize" in {
    Gallery.Sample.values.foreach { sample =>
      val app = open(sample.hotkey)
      for size <- Seq(wide, narrow, Viewport(Columns(6), Rows(2)), Viewport(Columns(1), Rows(1))) do
        val small = app.resize(size)
        val inPreview =
          small.focus.exists(id => id == Id("preview") || id.stripPrefix(Id("preview")).isDefined)
        assert(
          inPreview && small.conflicts.isEmpty,
          s"$sample size=$size focus=${small.focus} conflicts=${small.conflicts}"
        )
        assert(small.snapshot.frame.lines.size <= size.rows.count)
        assert(small.snapshot.frame.lines.forall(_.width.count <= size.columns.count))
        var cur = small
        var reachedCatalog = false
        var steps = 0
        while !reachedCatalog && steps < 12 do
          cur = cur.press(Key.Tab)
          steps += 1
          if cur.focus.contains(Id("catalog")) then reachedCatalog = true
        assert(reachedCatalog, s"Tab did not return to catalog for $sample")
      end for
    }
    succeed
  }

  "R42 JInteract.workspace gallery Interact example supports chords, paste, interactive scroll and backdrop dismiss" in {
    val inter = open('0')
    assert(inter.focus.contains(Id("preview") / Id("pulse")))
    val pulsed = inter.press(Key.F5)
    assert(pulsed.text.contains("Hits: 1") && pulsed.text.contains("F5 pulse"))
    val reset = pulsed.press(Key.alt(ChordKey.Alpha(Letter.R)))
    assert(reset.text.contains("Hits: 0") && reset.text.contains("Alt+R reset"))

    // Tab to Edit note, open modal input, paste hostile text + emoji, save
    val noteBtn = reset.press(Key.Tab)
    assert(noteBtn.focus.contains(Id("preview") / Id("note")))
    val saved = noteBtn.press(Key.Enter).paste("q\u001b[31m 東京\n").press(Key.Enter)
    assert(!saved.stopped && saved.text.contains("Ready 🚀q?[31m 東京"))

    // Open backdrop dialog and dismiss by clicking outside its centered rectangle
    val modal = saved.press(Key.Tab).press(Key.Enter)
    assert(modal.focus.contains(Id("detail")) && modal.text.contains("Downlink"))
    val dismissed = modal.click(Columns(0), Rows(0))
    assert(dismissed.focus.contains(Id("preview") / Id("modal")))

    // Tab down to off-screen bottom button triggers focus-driven scroll so Bottom command becomes visible
    val atBottom = dismissed.press(Key.Tab).press(Key.Tab).press(Key.Tab)
    assert(atBottom.focus.contains(Id("preview") / Id("bottom")))
    assert(atBottom.text.contains("Bottom command"))
  }

  "R43 R44 R45 R46 R47 JKit.settings gallery Forms and Feedback examples exercise forms, select, badges, spinner, popover and toasts" in {
    // Forms ('f'): inline textField absorbs 'q', passwordField masks secret, select commits Scala.js
    val forms = open('f')
    assert(forms.focus.contains(Id("preview") / Id("name")))
    assert(!forms.text.contains("s3cr3t") && forms.text.contains("••••••"))
    val typedQ = forms.press(Key.Text('q'))
    assert(!typedQ.stopped && typedQ.text.contains("lander-nodeq"))
    val onSelect = typedQ.press(Key.Tab).press(Key.Tab)
    assert(onSelect.focus.contains(Id("preview") / Id("target")))
    val chosenJs = onSelect.press(Key.Enter).press(Key.Down).press(Key.Enter)
    assert(
      chosenJs.text.contains("Scala.js") && chosenJs.focus.contains(Id("preview") / Id("target"))
    )

    // Feedback ('p'): badges, deterministic spinner step, toast click-to-dismiss and anchored popover
    val feedback = open('p')
    assert(feedback.text.contains("INFO") && feedback.text.contains("WARN"))
    val stepped = feedback.press(Key.Enter)
    assert(stepped.text.contains("frame 1"))
    val pushedToast = stepped.press(Key.Tab).press(Key.Tab).press(Key.Enter)
    assert(pushedToast.text.contains("Notification") && pushedToast.text.contains("Toasts: 1"))
    val dismissedToast = pushedToast.click(Columns(70), Rows(1))
    assert(dismissedToast.text.contains("Toasts: 0"))
    val popOpen = dismissedToast.press(Key.Tab).press(Key.Enter)
    assert(popOpen.text.contains("Anchored popover"))
    val popClosed = popOpen.click(Columns(0), Rows(0))
    assert(!popClosed.text.contains("Anchored popover"))
  }

  "R48 R49 R50 R51 R52 JEdit.commit gallery Editor and Fuzzy examples exercise textArea, undo/redo, copy and fuzzyPalette" in {
    // Editor ('e'): multiline edit, undo/redo, select all + Alt+C copy emits Action.Copy
    val ed = open('e')
    assert(ed.focus.contains(Id("preview") / Id("area")))
    val typed = ed.press(Key.Enter).press(Key.Text('q')).press(Key.Text('k'))
    assert(!typed.stopped && typed.text.contains("qk"))
    val undone = typed.press(Key.Ctrl(Control.Z))
    assert(!undone.text.contains("qk"))
    val redone = undone.press(Key.Ctrl(Control.Y))
    assert(redone.text.contains("qk"))
    val copied = redone.press(Key.Ctrl(Control.A)).press(Key.alt(ChordKey.Alpha(Letter.C)))
    assert(copied.clipboard.exists(_.text.text.contains("qk")))
    assert(copied.text.contains("Copied"))

    // Fuzzy ('z'): open fuzzyPalette, search 'café' against NFD 'Cafe\u0301' and pick match
    val fz = open('z')
    assert(fz.focus.contains(Id("preview") / Id("open-fuzzy")))
    val pal = fz.press(Key.Enter)
    assert(pal.focus.contains(Id("fuzzy-pal")))
    val picked = pal.paste("café").press(Key.Enter)
    assert(picked.text.contains("Inspect Cafe\u0301 checksum"), picked.text)
  }

  "R53 R54 R57 JScale.explorer gallery Virtual (v) and Syntax (h) examples exercise virtualList and pluggable syntax highlighting" in {
    import kyo.*
    import moonrockz.lander.tui.treesitter.{
      TreeSitterError,
      TreeSitterHighlighter,
      TreeSitterLanguage
    }

    // Virtual ('v'): 100,000-row FollowTail virtual list, 'f' pins at #100000 (never jumps to #000001), 'h' toggles Variable 2k
    val virt = open('v')
    assert(virt.focus.contains(Id("preview") / Id("vlist")), s"focus=${virt.focus}")
    assert(virt.text.contains("100000 rows") && virt.text.contains("#100000"), virt.text)
    val unpinned = virt.press(Key.Text('f'))
    assert(
      unpinned.text.contains("Pinned") && unpinned.text.contains("#100000") && !unpinned.text
        .contains("#000001"),
      unpinned.text
    )
    val variable = unpinned.press(Key.Text('h')).press(Key.Home)
    assert(variable.text.contains("2000 rows") && variable.text.contains("#000001"), variable.text)
    assert(variable.text.contains("height=2 rows"), variable.text)

    // Syntax ('h') headless: uses Lexical Scala without loading native Tree-sitter, cycles strategies
    val syn = open('h')
    assert(syn.focus.contains(Id("preview") / Id("syntax-area")), s"focus=${syn.focus}")
    assert(syn.text.contains("Lexical Scala"), syn.text)
    val typedQ = syn.press(Key.Text('q'))
    assert(!typedQ.stopped && typedQ.text.contains("\"q"), typedQ.text)
    val modeBtn = typedQ.press(Key.Tab)
    assert(modeBtn.focus.contains(Id("preview") / Id("syntax-mode")), s"focus=${modeBtn.focus}")
    val logfmt = modeBtn.press(Key.Enter)
    assert(logfmt.text.contains("Grammar Logfmt"), logfmt.text)

    // Syntax ('h') with injected Scope-managed TreeSitterHighlighter
    var captured: Option[TreeSitterHighlighter] = None
    Scope
      .run {
        Abort.run[TreeSitterError] {
          TreeSitterHighlighter.resource(TreeSitterLanguage.scala).map { ts =>
            captured = Some(ts)
            val tsGallery = TestApp(Gallery.application(Theme.dark, Some(ts)), wide)
            val tsSyn = tsGallery.press(Key.Text('h'))
            assert(tsSyn.text.contains("Tree-sitter AST"), tsSyn.text)
            succeed
          }
        }
      }
      .map { res =>
        assert(res.isSuccess, s"Tree-sitter gallery check failed: $res")
        assert(
          captured.exists(!_.isOpen),
          "Tree-sitter resource injected into Gallery must close on Scope exit"
        )
      }
  }

  "R58 R59 R60 R62 JDev.playground gallery Debugger (d) example toggles overlay/defect/golden and all 17 gallery examples audit cleanly across viewports" in {
    val dbg = open('d')
    assert(dbg.focus.contains(Id("preview") / Id("dbg-stage")), s"focus=${dbg.focus}")
    assert(dbg.text.contains("Overlay ON") && dbg.text.contains("Audit: Clean"), dbg.text)

    val captured = dbg.press(Key.Text('g'))
    assert(captured.text.contains("Golden: Match"), captured.text)
    val defected = captured.press(Key.Text('b'))
    assert(
      defected.text.contains("err(s)") && defected.text.contains("Golden: Diff!"),
      defected.text
    )
    val overlayOff = defected.press(Key.Text('o'))
    assert(overlayOff.text.contains("Overlay OFF"), overlayOff.text)

    // Multi-viewport FrameAudit sweep proving zero Error findings across all 17 gallery examples!
    val viewports = Vector(
      Viewport(Columns(120), Rows(36)),
      Viewport(Columns(80), Rows(24)),
      Viewport(Columns(40), Rows(12)),
      Viewport(Columns(1), Rows(1))
    )
    assert(Gallery.Sample.values.length == 17)
    Gallery.Sample.values.foreach { sample =>
      val base = open(sample.hotkey)
      val reports = base.auditViewports(viewports)
      reports.foreach { report =>
        assert(
          report.isClean,
          s"Gallery sample $sample failed FrameAudit at ${report.viewport.columns.count}x${report.viewport.rows.count}:\n${report.render}"
        )
      }
    }
    succeed
  }
end GalleryTest
