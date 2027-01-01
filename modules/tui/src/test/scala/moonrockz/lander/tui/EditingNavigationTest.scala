package moonrockz.lander.tui

import java.nio.charset.StandardCharsets
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class EditingNavigationTest extends Test[Any]:
  private def screen[S, M](
      initial: S,
      update: (S, M) => Action[S],
      view: S => Ui[M],
      size: Viewport = Viewport(Columns(60), Rows(16)),
      shortcut: (S, Key) => Option[M] = (_: S, _: Key) => None,
      theme: Theme = Theme.dark
  ): TestApp[S, M] =
    TestApp(App(initial, update, view, _ => true, _ => View.empty, shortcut, theme), size)

  "JEdit.textarea JEdit.history JEdit.fuzzy JEdit.clipboard R48 R49 R50 R51 opaque types and encapsulated ADTs reject invalid construction and argument swaps" in {
    assert(LineIndex.parse(-1).isEmpty && LineIndex.parse(0).contains(LineIndex.zero))
    assert(ClusterOffset.parse(-1).isEmpty && ClusterOffset.parse(0).contains(ClusterOffset.zero))
    assert(HistoryLimit.parse(0).isEmpty && HistoryLimit.parse(513).isEmpty)
    assert(HistoryLimit.parse(1).map(_.value).contains(1))
    assert(HistoryLimit.parse(512).map(_.value).contains(512))
    assert(HistoryLimit.parse(100).contains(HistoryLimit.default))

    val p0 = TextPos.origin
    assert(TextSelection.between(p0, p0).isEmpty)
    val p1 = TextPos(LineIndex.zero, ClusterOffset.parse(1).get)
    assert(TextSelection.between(p0, p1).isDefined)
    assert(TextRange.between(p1, p0) == TextRange.between(p0, p1))

    assert(!typeChecks("""val l: moonrockz.lander.tui.app.LineIndex = 0"""))
    assert(!typeChecks("""val c: moonrockz.lander.tui.app.ClusterOffset = 0"""))
    assert(!typeChecks("""val h: moonrockz.lander.tui.app.HistoryLimit = 10"""))
    assert(!typeChecks("""val f: moonrockz.lander.tui.app.Osc52Frame = "\u001b]52;c;\u001b\\" """))
    assert(!typeChecks("""
      val p = moonrockz.lander.tui.app.TextPos.origin
      new moonrockz.lander.tui.app.TextSelection(p, p)
    """))
    assert(!typeChecks("""
      val p = moonrockz.lander.tui.app.TextPos.origin
      moonrockz.lander.tui.app.TextCursor.Selecting(p, p, moonrockz.lander.tui.Columns(0))
    """))
    assert(!typeChecks("""moonrockz.lander.tui.app.Fuzzy.matchText("candidate", "query")"""))
    assert(!typeChecks("""
      new moonrockz.lander.tui.app.FuzzyMatch("x", moonrockz.lander.tui.app.FuzzyScore.zero, Vector.empty)
    """))
    assert(!typeChecks("""new moonrockz.lander.tui.app.ClipboardLedger(None, Vector.empty)"""))
    assert(!typeChecks("""
      new moonrockz.lander.tui.app.History(Vector.empty, "a", Vector.empty, moonrockz.lander.tui.app.HistoryLimit.default, moonrockz.lander.tui.app.EditGroup.Standalone)
    """))

    // Input.ClusterRange rejects negative, reversed, and out-of-bounds bounds
    val sampleClusters = PrintableCells.sanitize("abc").clusters
    val c0 = ClusterOffset.zero
    val c1 = ClusterOffset.parse(1).get
    val c2 = ClusterOffset.parse(2).get
    val c3 = ClusterOffset.parse(3).get
    val c4 = ClusterOffset.parse(4).get
    assert(Input.ClusterRange.parse(c0, c3, sampleClusters).map(_.length).contains(3))
    assert(Input.ClusterRange.parse(c2, c1, sampleClusters).isEmpty) // reversed
    assert(Input.ClusterRange.parse(c0, c4, sampleClusters).isEmpty) // out of bounds
    assert(ClusterOffset.parse(-1).isEmpty) // negative rejected at offset boundary
    assert(!typeChecks("""
      val cs = moonrockz.lander.tui.PrintableCells.sanitize("abc").clusters
      moonrockz.lander.tui.app.Input.ClusterRange.parse(-1, 1, cs)
    """))
    assert(!typeChecks("""
      new moonrockz.lander.tui.app.Input.ClusterRange(
        moonrockz.lander.tui.app.ClusterOffset.zero,
        moonrockz.lander.tui.app.ClusterOffset.zero
      )
    """))
  }

  "JEdit.textarea R48 single-line Input word navigation and deletion parity across Unicode and masked fields" in {
    val start = Input("hello  東京_world 🚀!")
    val ctrlLeft = Key.ctrl(ChordKey.Left)
    val ctrlRight = Key.ctrl(ChordKey.Right)
    val altLeft = Key.alt(ChordKey.Left)
    val altRight = Key.alt(ChordKey.Right)
    val altB = Key.alt(ChordKey.Alpha(Letter.B))
    val altF = Key.alt(ChordKey.Alpha(Letter.F))
    val altBs = Key.alt(ChordKey.Backspace)
    val altD = Key.alt(ChordKey.Alpha(Letter.D))
    val ctrlDel = Key.ctrl(ChordKey.Delete)

    val w1 = start.edit(ctrlLeft)
    assert(w1.edit(Key.Text('|')).text == "hello  東京_world |🚀!")
    val w2 = w1.edit(altB)
    assert(w2.edit(Key.Text('|')).text == "hello  |東京_world 🚀!")
    val w3 = w2.edit(altLeft)
    assert(w3.edit(Key.Text('|')).text == "|hello  東京_world 🚀!")
    val r1 = w3.edit(ctrlRight)
    assert(r1.edit(Key.Text('|')).text == "hello|  東京_world 🚀!")
    val r2 = r1.edit(altF).edit(altRight)
    assert(r2.caret == start.caret)

    // Word delete backward & forward
    assert(start.edit(Key.Ctrl(Control.W)).text == "hello  東京_world ")
    assert(start.edit(altBs).edit(altBs).text == "hello  ")
    assert(w3.edit(altD).text == "  東京_world 🚀!")
    assert(w3.edit(ctrlDel).edit(ctrlDel).text == " 🚀!")

    // Inline textField & passwordField absorb word chords without leaking to outer shortcuts or showing cleartext
    var leaked = 0
    val fieldApp = screen[Input, Option[Input]](
      Input("secret_token one"),
      (s, m) =>
        m match
          case Some(next) => Action.Continue(next)
          case None =>
            leaked += 1
            Action.Continue(s)
      ,
      draft => Kit.passwordField(Id("pw"), draft)(Some(_)),
      Viewport(Columns(24), Rows(2)),
      shortcut = (_, _) => Some(None)
    )
    val afterWordDel = fieldApp.press(Key.Ctrl(Control.W)).press(ctrlLeft).press(altD)
    assert(leaked == 0)
    assert(afterWordDel.state.text == " ")
    assert(!afterWordDel.text.contains("secret") && afterWordDel.text.contains("•"))
  }

  "JEdit.textarea JEdit.history JEdit.clipboard R48 R49 R51 Kit.textArea editing, TabPolicy, selection, caret scroll, Kit.field composition and clipboard" in {
    final case class Model(
        editor: EditorState,
        tabPolicy: TabPolicy = TabPolicy.InsertSpaces,
        leaked: Vector[String] = Vector.empty,
        btnHits: Int = 0
    )
    enum Msg:
      case Edit(ev: EditorEvent)
      case AppendExternal(line: String)
      case ToggleTab(policy: TabPolicy)
      case BtnHit
      case Leaked(name: String)

    val initText = "alpha beta gamma\nhi\n東京 🚀 delta"
    val app = screen[Model, Msg](
      Model(EditorState.fromText(initText)),
      (s, m) =>
        m match
          case Msg.Edit(EditorEvent.Change(next)) => Action.Continue(s.copy(editor = next))
          case Msg.Edit(EditorEvent.Copy(clip)) => Action.Copy(s, clip)
          case Msg.Edit(EditorEvent.Cut(next, clip)) =>
            Action.Copy(s.copy(editor = next), clip)
          case Msg.AppendExternal(text) =>
            val nextBuf = s.editor.buffer.moveDocEnd().insert(PasteText.fromRaw("\n" + text))
            Action.Continue(s.copy(editor = s.editor.updateBuffer(nextBuf, EditGroup.Standalone)))
          case Msg.ToggleTab(p) => Action.Continue(s.copy(tabPolicy = p))
          case Msg.BtnHit => Action.Continue(s.copy(btnHits = s.btnHits + 1))
          case Msg.Leaked(tag) => Action.Continue(s.copy(leaked = s.leaked :+ tag))
      ,
      m =>
        Ui.vstack()(
          Kit.field(
            "Body",
            Kit.textArea(
              Id("ed"),
              m.editor,
              placeholder = "Write message...",
              lineNumbers = LineNumbers.Shown,
              tabPolicy = m.tabPolicy
            )(Msg.Edit.apply)
          ),
          Kit.button(Id("btn"), "Submit", Msg.BtnHit)
        ),
      Viewport(Columns(30), Rows(7)),
      shortcut = (_, k) =>
        k match
          case Key.Text('q') => Some(Msg.Leaked("quit"))
          case Key.PageUp => Some(Msg.Leaked("pgup"))
          case Key.Backspace => Some(Msg.Leaked("bs"))
          case _ => None
    )

    // 1. Kit.field("Body", Kit.textArea(...)) preserves sibling Kit.button visibility!
    assert(app.text.contains("Submit") && app.regionOf(Id("btn")).isDefined)
    assert(app.focus.contains(Id("ed")))

    // 2. TabPolicy.InsertSpaces intercepts Key.Tab locally while Key.BackTab moves focus out
    val tabbed = app.press(Key.Tab)
    assert(tabbed.focus.contains(Id("ed")) && tabbed.state.editor.text.endsWith("delta  "))
    val backTabbed = tabbed.press(Key.BackTab)
    assert(backTabbed.focus.contains(Id("btn")))
    val switchedFocusPolicy =
      backTabbed.press(Key.BackTab).send(Msg.ToggleTab(TabPolicy.FocusTraversal))
    assert(switchedFocusPolicy.focus.contains(Id("ed")))
    assert(switchedFocusPolicy.press(Key.Tab).focus.contains(Id("btn")))

    // 3. Preferred column preserved moving Up across short line "hi" -> lands on col 11 ("gamma") of line 0
    val onLine0 = app.press(Key.Up).press(Key.Up)
    assert(onLine0.state.editor.buffer.caretPos.line == LineIndex.zero)
    assert(onLine0.state.editor.buffer.caretPos.column.index >= 10)

    // 4. Typing coalescing, Deleting coalescing, cursor-move redo preservation, undo & redo
    val typed = onLine0
      .press(Key.End)
      .press(Key.Text(' '))
      .press(Key.Text('o'))
      .press(Key.Text('n'))
      .press(Key.Text('e'))
    // "one" coalesced into one Typing step after standalone ' '
    val undoneWord = typed.press(Key.Ctrl(Control.Z))
    assert(undoneWord.state.editor.text.startsWith("alpha beta gamma "))
    // Cursor move does NOT destroy redo stack!
    val movedAfterUndo = undoneWord.press(Key.Left).press(Key.Left)
    assert(movedAfterUndo.state.editor.canRedo)
    val redoneWord = movedAfterUndo.press(Key.Ctrl(Control.Y))
    assert(redoneWord.state.editor.text.startsWith("alpha beta gamma one"))
    // Consecutive Backspaces coalesce under Deleting and undo back to "one"
    val deletedTwo = redoneWord.press(Key.Backspace).press(Key.Backspace)
    assert(deletedTwo.state.editor.text.startsWith("alpha beta gamma o\n"))
    val undoneDel = deletedTwo.press(Key.Ctrl(Control.Z))
    assert(undoneDel.state.editor.text.startsWith("alpha beta gamma one\n"))
    // Ctrl+Shift+Z also redoes
    val redoneShiftZ =
      undoneDel.press(Key.chord(ChordKey.Alpha(Letter.Z), ChordModifiers.ShiftCtrl))
    assert(redoneShiftZ.state.editor.text.startsWith("alpha beta gamma o\n"))

    // 5. Empty-selection Alt+C and Ctrl+X are no-ops (never emit empty clipboard write or leak)
    val noSelCopy = redoneShiftZ.press(Key.alt(ChordKey.Alpha(Letter.C))).press(Key.Ctrl(Control.X))
    assert(noSelCopy.clipboard.isEmpty && noSelCopy.pendingCopies.isEmpty)
    assert(noSelCopy.state.leaked.isEmpty)

    // 6. Shift selection + Alt+C Copy + Ctrl+X Cut + multiline & newline-only Paste
    val selected =
      app.press(Key.Home).press(Key.shift(ChordKey.Right)).press(Key.shift(ChordKey.Right))
    assert(selected.state.editor.buffer.selectedText.map(_.text).contains("東京"))
    val copied = selected.press(Key.alt(ChordKey.Alpha(Letter.C)))
    assert(copied.clipboard.map(_.text.text).contains("東京"))
    val cut = copied.press(Key.Ctrl(Control.X))
    assert(cut.clipboard.map(_.text.text).contains("東京"))
    assert(cut.state.editor.buffer.lines(2).value == " 🚀 delta")
    val pastedClip = cut.pasteClipboard
    assert(pastedClip.state.editor.buffer.lines(2).value == "東京 🚀 delta")
    val pastedNewline = pastedClip.paste("\n")
    assert(pastedNewline.state.editor.buffer.lineCount == 4)

    // 7. Boundary keys never leak to outer shortcuts; 'q' inserts text instead of quitting
    val atTop =
      app.press(Key.ctrl(ChordKey.Home)).press(Key.Backspace).press(Key.PageUp).press(Key.Text('q'))
    assert(atTop.state.leaked.isEmpty && atTop.state.editor.text.startsWith("qalpha"))

    // 8. Cell-overlay click mapping (1-to-1 even right of caret) and Left-only mouse drag selection
    val edRect = app.regionOf(Id("ed")).getOrElse(fail("editor rect"))
    // Gutter is "01 │" = 4 cols; line 0 is "alpha beta gamma"
    val clicked = app.click(Point(Columns(edRect.x.count + 4 + 6), edRect.y))
    assert(
      clicked.state.editor.buffer.caretPos == TextPos(LineIndex.zero, ClusterOffset.parse(6).get)
    )
    // Right-button drag does NOT select; Left-button drag DOES select "beta" (cols 6..10)
    val rightDragged = clicked.drag(
      Point(Columns(edRect.x.count + 4 + 6), edRect.y),
      Point(Columns(edRect.x.count + 4 + 10), edRect.y),
      MouseButton.Right
    )
    assert(rightDragged.state.editor.buffer.selectedText.isEmpty)
    val leftDragged = clicked.drag(
      Point(Columns(edRect.x.count + 4 + 6), edRect.y),
      Point(Columns(edRect.x.count + 4 + 10), edRect.y),
      MouseButton.Left
    )
    assert(leftDragged.state.editor.buffer.selectedText.map(_.text).contains("beta"))

    // 9. External buffer append & resize immediately keep caret visible via ViewportFollow.FollowCaret,
    //    while wheel scroll enters ManualScroll and stays away from caret until next edit
    val longApp = (1 to 10).foldLeft(app)((cur, i) => cur.send(Msg.AppendExternal(s"line-$i")))
    assert(longApp.text.contains("line-10"), longApp.text)
    val shrunk = longApp.resize(Viewport(Columns(24), Rows(5)))
    assert(shrunk.text.contains("line-10"), shrunk.text)
    val wheeledUp =
      shrunk.wheel(WheelDirection.Up, edRect.origin).wheel(WheelDirection.Up, edRect.origin)
    assert(wheeledUp.state.editor.follow == ViewportFollow.ManualScroll)
    assert(!wheeledUp.text.contains("line-10"))
    val typedBack = wheeledUp.press(Key.Text('!'))
    assert(typedBack.state.editor.follow == ViewportFollow.FollowCaret)
    assert(typedBack.text.contains("line-10!"))

    // 10. Empty paste and insertClusters(empty) preserve active selection; newline paste still replaces selection
    val selKeep = TextBuffer.fromText("keep me").selectAll
    assert(selKeep.insert(PasteText.empty) == selKeep)
    assert(selKeep.insertClusters(Vector.empty) == selKeep)
    assert(selKeep.insert(PasteText.fromRaw("\n")).text == "\n")

    // 11. Stale EditorState.scroll regression: 20-line fromText starts at effectiveScroll.y == 15 while state.scroll.y == 0;
    //     clicking & dragging horizontally on visible line 17 selects ONLY line 17 without jumping scroll.y,
    //     Key.Up from line 20 to line 19 keeps scroll.y == 15, and no-op Ctrl+Z in ManualScroll keeps scroll unchanged.
    val twentyLines = (1 to 20).map(i => f"line-$i%02d-abcdef").mkString("\n")
    val scrollApp = screen[EditorState, EditorEvent](
      EditorState.fromText(twentyLines),
      (s, ev) =>
        ev match
          case EditorEvent.Change(next) => Action.Continue(next)
          case EditorEvent.Copy(c) => Action.Copy(s, c)
          case EditorEvent.Cut(next, c) => Action.Copy(next, c)
      ,
      st => Kit.textArea(Id("ed20"), st, lineNumbers = LineNumbers.Hidden)(identity),
      Viewport(Columns(20), Rows(5))
    )
    val r20 = scrollApp.regionOf(Id("ed20")).getOrElse(fail("ed20 rect"))
    // Visible rows are lines 16..20 (indices 15..19); row 1 is line-17-abcdef
    val upOnce = scrollApp.press(Key.Up)
    assert(
      upOnce.state.buffer.caretPos.line.index == 18 && upOnce.state.scroll.offset.y == Rows(15)
    )
    val dragLine17 = scrollApp.drag(
      Point(Columns(r20.x.count + 8), Rows(r20.y.count + 1)),
      Point(Columns(r20.x.count + 14), Rows(r20.y.count + 1)),
      MouseButton.Left
    )
    assert(dragLine17.state.scroll.offset.y == Rows(15))
    assert(dragLine17.state.buffer.selectedText.map(_.text).contains("abcdef"))
    val manualScrolled = scrollApp.wheel(WheelDirection.Up, r20.origin)
    assert(manualScrolled.state.follow == ViewportFollow.ManualScroll)
    val afterNoOpUndo = manualScrolled.press(Key.Ctrl(Control.Z))
    assert(
      afterNoOpUndo.state.follow == ViewportFollow.ManualScroll &&
        afterNoOpUndo.state.scroll == manualScrolled.state.scroll
    )

    // 12. Line-number gutter respects theme.borders.vertical ('|' for basic, '│' for rounded)
    assert(app.text.contains(" 1 |") && !app.text.contains(" 1 │"))
    val roundedApp = screen[EditorState, EditorEvent](
      EditorState.fromText("one\ntwo"),
      (_, ev) =>
        ev match
          case EditorEvent.Change(next) => Action.Continue(next)
          case _ => Action.Continue(EditorState.empty())
      ,
      st => Kit.textArea(Id("edr"), st, lineNumbers = LineNumbers.Shown)(identity),
      Viewport(Columns(20), Rows(4)),
      theme = Theme.dark.copy(borders = TableBorders.rounded)
    )
    assert(roundedApp.text.contains(" 1 │"))

    // 13. Oversized cuts (> 65,536 UTF-8 bytes) delete only the copied prefix so cut + paste is 100% lossless
    val oversizedAscii = "a" * ClipboardText.maxBytes + "Z"
    val cutAsciiApp = screen[EditorState, EditorEvent](
      EditorState.fromText(oversizedAscii),
      (s, ev) =>
        ev match
          case EditorEvent.Change(next) => Action.Continue(next)
          case EditorEvent.Copy(c) => Action.Copy(s, c)
          case EditorEvent.Cut(next, c) => Action.Copy(next, c)
      ,
      st => Kit.textArea(Id("ed-big"), st)(identity),
      Viewport(Columns(20), Rows(4))
    )
    val afterCutAscii = cutAsciiApp.press(Key.Ctrl(Control.A)).press(Key.Ctrl(Control.X))
    assert(afterCutAscii.state.text == "Z")
    assert(afterCutAscii.clipboard.map(_.text.utf8Bytes).contains(ClipboardText.maxBytes))
    assert(afterCutAscii.pasteClipboard.state.text == oversizedAscii)

    // Oversized cuts straddling a newline and a 4-byte emoji cluster also round-trip losslessly
    val oversizedNewlineBefore = "a" * ClipboardText.maxBytes + "\ntail"
    val (remBefore, clipBefore) =
      TextBuffer
        .fromText(oversizedNewlineBefore)
        .selectAll
        .cutSelection
        .getOrElse(fail("cut nl before"))
    assert(clipBefore.utf8Bytes == ClipboardText.maxBytes && remBefore.text == "\ntail")
    assert(remBefore.insert(clipBefore.toPaste).text == oversizedNewlineBefore)

    val oversizedNewlineFit = "a" * (ClipboardText.maxBytes - 1) + "\ntail"
    val (remFit, clipFit) =
      TextBuffer.fromText(oversizedNewlineFit).selectAll.cutSelection.getOrElse(fail("cut nl fit"))
    assert(clipFit.utf8Bytes == ClipboardText.maxBytes && remFit.text == "tail")
    assert(remFit.insert(clipFit.toPaste).text == oversizedNewlineFit)

    val oversizedEmoji = "a" + ("🚀" * (ClipboardText.maxBytes / 4))
    val (remEmoji, clipEmoji) =
      TextBuffer.fromText(oversizedEmoji).selectAll.cutSelection.getOrElse(fail("cut emoji"))
    assert(clipEmoji.utf8Bytes == ClipboardText.maxBytes - 3 && remEmoji.text == "🚀")
    assert(remEmoji.insert(clipEmoji.toPaste).text == oversizedEmoji)

    // 14. Tiny 1x1 viewport stays bounded and conflict-free
    val tiny = typedBack.resize(Viewport(Columns(1), Rows(1)))
    assert(tiny.conflicts.isEmpty && tiny.snapshot.frame.lines.size <= 1)
  }

  "JEdit.fuzzy R50 ranked Unicode fuzzy search, Greek sigma, NFC/NFD accents, DP fallback and Kit.fuzzyPalette" in {
    // 1. Exact > prefix > word-boundary > scattered; camelCase never beats literal prefix
    val fixQ = FuzzyQuery.fromRaw("fix")
    val sExact = Fuzzy.matchText(fixQ, "fix").getOrElse(fail("exact"))._1.value
    val sPrefix = Fuzzy.matchText(fixQ, "fix bug").getOrElse(fail("prefix"))._1.value
    val sHyphen = Fuzzy.matchText(fixQ, "f-i-x").getOrElse(fail("hyphen"))._1.value
    val sCamel = Fuzzy.matchText(fixQ, "fI-x").getOrElse(fail("camel"))._1.value
    assert(sExact > sPrefix, s"exact=$sExact <= prefix=$sPrefix")
    assert(sPrefix > sHyphen, s"prefix=$sPrefix <= hyphen=$sHyphen")
    assert(sPrefix > sCamel, s"prefix=$sPrefix <= camel=$sCamel")

    // 1b. DP skips an early scattered match to pick a higher-scoring consecutive cluster later
    val dpBeatsGreedy = Fuzzy.matchText(FuzzyQuery.fromRaw("ab"), "xa" + "xxxxxx" + "ab")
    assert(dpBeatsGreedy.map(_._2.map(_.index)).contains(Vector(8, 9)), dpBeatsGreedy.toString)

    // 2. Shorter-candidate tie-breaking
    val coRanked = Fuzzy.search(
      FuzzyQuery.fromRaw("co"),
      Vector("Copy commit message to clipboard", "Copy")
    )(identity)
    assert(coRanked.map(_.item) == Vector("Copy", "Copy commit message to clipboard"))

    // 3. Greek final sigma and NFC "café" vs NFD "Cafe\u0301" match cleanly
    val greek = Fuzzy.matchText(FuzzyQuery.fromRaw("σ"), "ΑΣ")
    assert(greek.map(_._2.map(_.index)).contains(Vector(1)))
    val nfcVsNfd = Fuzzy.matchText(FuzzyQuery.fromRaw("café"), "Cafe\u0301 relay")
    assert(nfcVsNfd.map(_._2.map(_.index)).contains(Vector(0, 1, 2, 3)))
    val nfdVsNfc = Fuzzy.matchText(FuzzyQuery.fromRaw("Cafe\u0301"), "café")
    assert(nfdVsNfc.map(_._2.map(_.index)).contains(Vector(0, 1, 2, 3)))

    // 4. Fallback for candidates > 256 clusters succeeds cleanly with comparable score
    val bigCandidate = "x" * 300 + "commit"
    val bigHit = Fuzzy.matchText(FuzzyQuery.fromRaw("commit"), bigCandidate)
    assert(bigHit.isDefined && bigHit.get._2.map(_.index) == Vector(300, 301, 302, 303, 304, 305))

    // 5. Kit.fuzzyPalette supports ranking, Ctrl+N/P, PageDown, Ctrl+W, Ctrl+U, paste, click and backdrop dismiss
    val items = Vector(
      Kit.PaletteItem("Copy commit message to clipboard", "copy-long", Some("Alt+C")),
      Kit.PaletteItem("Format commit body", "format", Some("Ctrl+F")),
      Kit.PaletteItem("Copy", "copy-short", Some("Alt+C")),
      Kit.PaletteItem("Insert BREAKING CHANGE trailer", "breaking", Some("Trailer")),
      Kit.PaletteItem("Reset draft", "reset", None)
    )
    final case class PState(
        search: Kit.Search = Kit.Search(),
        chosen: Option[String] = None,
        open: Boolean = true
    )
    enum PMsg:
      case Filter(s: Kit.Search)
      case Pick(cmd: String)
      case Close

    val palApp = screen[PState, PMsg](
      PState(),
      (s, m) =>
        m match
          case PMsg.Filter(next) => Action.Continue(s.copy(search = next))
          case PMsg.Pick(cmd) => Action.Continue(s.copy(chosen = Some(cmd), open = false))
          case PMsg.Close => Action.Continue(s.copy(open = false))
      ,
      s =>
        val base = Ui.text("workspace")
        if !s.open then base
        else
          base.overlay(
            Kit.fuzzyPalette(
              Id("pal"),
              items.map(i => i.copy(message = PMsg.Pick(i.message))),
              s.search
            )(
              PMsg.Filter.apply,
              PMsg.Close
            ),
            Viewport(Columns(44), Rows(8)),
            Some(PMsg.Close)
          )
      ,
      Viewport(Columns(60), Rows(14))
    )

    val filtered = palApp.press(Key.Text('c')).press(Key.Text('o'))
    // "Copy" ranks first above "Copy commit message to clipboard"
    assert(filtered.press(Key.Enter).state.chosen.contains("copy-short"))
    // Ctrl+N selects second match ("Copy commit message to clipboard")
    val second = filtered.press(Key.Ctrl(Control.N))
    assert(second.press(Key.Enter).state.chosen.contains("copy-long"))
    // Ctrl+P moves back up; Ctrl+W deletes word; Paste filters; backdrop dismisses
    assert(second.press(Key.Ctrl(Control.P)).press(Key.Enter).state.chosen.contains("copy-short"))
    val clearedW = filtered.press(Key.Ctrl(Control.W))
    assert(clearedW.state.search.query.isEmpty)
    val pasted = clearedW.paste("bc\n")
    assert(pasted.press(Key.Enter).state.chosen.contains("breaking"))
    val clearedU = pasted.press(Key.Ctrl(Control.U))
    assert(clearedU.state.search.query.isEmpty)
    val dismissedBackdrop = clearedU.click(Columns(0), Rows(0))
    assert(!dismissedBackdrop.state.open)
  }

  "JEdit.clipboard R51 ClipboardText byte bounds, strict Osc52 wire validation and TestApp exit preservation" in {
    // 1. Newline-only and multi-line UTF-8 ceiling enforcement
    val nl = ClipboardText.fromRaw("\n")
    assert(nl.nonEmpty && nl.utf8Bytes == 1 && nl.text == "\n")
    val hugeNl = ClipboardText.fromRaw("\n" * 70000)
    assert(hugeNl.utf8Bytes == ClipboardText.maxBytes)
    assert(hugeNl.text.getBytes(StandardCharsets.UTF_8).length == ClipboardText.maxBytes)
    val hugeEmoji = ClipboardText.fromRaw("🚀" * 20000)
    assert(hugeEmoji.utf8Bytes <= ClipboardText.maxBytes)
    assert(hugeEmoji.text.getBytes(StandardCharsets.UTF_8).length == hugeEmoji.utf8Bytes)

    // 2. Round-trip valid wire frames and reject hostile wire frames
    val write = ClipboardWrite(ClipboardText.fromRaw("hello\n東京 🚀"), ClipboardTarget.Primary)
    val frame = Osc52.encodeCopy(write)
    assert(frame.raw.startsWith("\u001b]52;p;") && frame.raw.endsWith("\u001b\\"))
    assert(Osc52.decodeCopy(frame).contains(write))
    assert(Osc52.parseFrame(frame.raw).contains(frame))
    assert(
      Osc52.parseFrame(frame.raw).flatMap(Osc52.decodeCopy).map(Osc52.encodeCopy).contains(frame)
    )

    // Reject OSC 52 query "?", BEL terminator, invalid selector, bad Base64, non-zero pad bits,
    // invalid UTF-8, unsanitized escape/CR payloads, and oversized frames
    assert(Osc52.decodeWire("\u001b]52;c;?\u001b\\").isEmpty)
    assert(Osc52.decodeWire("\u001b]52;c;aGVsbG8=\u0007").isEmpty) // BEL rejected
    assert(Osc52.decodeWire("\u001b]52;x;aGVsbG8=\u001b\\").isEmpty)
    assert(Osc52.decodeWire("\u001b]52;c;not-valid!!\u001b\\").isEmpty)
    assert(Osc52.decodeWire("\u001b]52;c;AB==\u001b\\").isEmpty) // non-zero trailing pad bits
    assert(Osc52.decodeWire("\u001b]52;c;/w==\u001b\\").isEmpty) // 0xFF invalid UTF-8
    assert(Osc52.decodeWire("\u001b]52;c;wIA=\u001b\\").isEmpty) // 0xC0 0x80 overlong UTF-8
    assert(Osc52.decodeWire("\u001b]52;c;7aCA\u001b\\").isEmpty) // U+D800 surrogate UTF-8
    assert(Osc52.parseFrame("\u001b]52;c;G1szMW0=\u001b\\").isEmpty) // raw ESC "[31m" rejected
    assert(Osc52.parseFrame("\u001b]52;c;YQ0=\u001b\\").isEmpty) // raw CR "a\r" rejected
    val tooLong = "\u001b]52;c;" + ("A" * (Osc52.maxBase64Chars + 4)) + "\u001b\\"
    assert(Osc52.decodeWire(tooLong).isEmpty)

    // 3. ClipboardLedger preserves pending copies across Action.Exit and Key.Interrupt
    enum CMsg:
      case CopyNow, QuitNow
    val clipApp = screen[Int, CMsg](
      0,
      (s, m) =>
        m match
          case CMsg.CopyNow => Action.Copy(s + 1, ClipboardText.fromRaw("copied!"))
          case CMsg.QuitNow => Action.Exit(s)
      ,
      _ => Ui.text("ready"),
      shortcut = (_, k) =>
        k match
          case Key.Text('c') => Some(CMsg.CopyNow)
          case Key.Text('q') => Some(CMsg.QuitNow)
          case _ => None
    )
    val afterExit = clipApp.press(Key.Text('c')).press(Key.Text('q'))
    assert(afterExit.stopped)
    assert(afterExit.clipboard.map(_.text.text).contains("copied!"))
    assert(afterExit.pendingCopies.size == 1)

    val afterInterrupt = clipApp.press(Key.Text('c')).press(Key.Interrupt)
    assert(afterInterrupt.stopped)
    assert(afterInterrupt.pendingCopies.size == 1)
  }
end EditingNavigationTest

class EditingNavigationLaws extends PropertyTest[Any]:
  override def numSamples = 160
  override def nonRandomSeed = 9711L

  "JEdit.textarea R48 arbitrary edit, motion and paste streams preserve TextBuffer invariants" -
    forAll(Gen.int) { seed =>
      var s = seed
      var buf = TextBuffer.empty
      val chunks = Vector("abc", "東京", "🚀", " ", "\n", "a\nb\nc", "\u001b[31mhi\r\nend")
      var step = 0
      while step < 25 do
        s = s * 1664525 + 1013904223
        val mode = if (s & 16) == 0 then SelectionMode.Clear else SelectionMode.Extend
        Math.floorMod(s, 14) match
          case 0 =>
            buf = buf.insertClusters(
              PrintableCells.sanitize(chunks(Math.floorMod(s >>> 5, 4))).clusters
            )
          case 1 => buf = buf.insert(PasteText.fromRaw(chunks(Math.floorMod(s >>> 5, chunks.size))))
          case 2 => buf = buf.insertNewline
          case 3 => buf = buf.backspace
          case 4 => buf = buf.delete
          case 5 => buf = buf.deleteWordBack
          case 6 => buf = buf.deleteWordForward
          case 7 => buf = buf.moveLeft(mode)
          case 8 => buf = buf.moveRight(mode)
          case 9 => buf = buf.moveUp(mode)
          case 10 => buf = buf.moveDown(mode)
          case 11 => buf = buf.moveWordLeft(mode)
          case 12 => buf = buf.moveWordRight(mode)
          case _ => buf = buf.selectAll
        end match
        assert(buf.lineCount >= 1)
        val p = buf.caretPos
        assert(p.line.index >= 0 && p.line.index < buf.lineCount)
        assert(p.column.index >= 0 && p.column.index <= buf.lines(p.line.index).clusters.size)
        buf.cursor.selectionOption.foreach(sel => assert(sel.anchor != sel.focus))
        step += 1
      end while
      succeed
    }

  "JEdit.history R49 History obeys limit bounds and undo/redo round-trip laws" -
    forAll(Gen.int) { seed =>
      var s = seed
      val lim = HistoryLimit.parse(1 + Math.floorMod(s, 12)).getOrElse(HistoryLimit.default)
      var h = History.initial(0, lim)
      var step = 0
      while step < 30 do
        s = s * 1664525 + 1013904223
        Math.floorMod(s, 5) match
          case 0 | 1 =>
            val grp = EditGroup.fromOrdinal(Math.floorMod(s >>> 4, EditGroup.values.length))
            val nextVal = Math.floorMod(s >>> 8, 50)
            h = h.record(nextVal, grp)
          case 2 =>
            val before = h.current
            val undone = h.undo
            if h.canUndo then assert(undone.redo.current == before)
            h = undone
          case 3 =>
            val before = h.current
            val redone = h.redo
            if h.canRedo then assert(redone.undo.current == before)
            h = redone
          case _ =>
            h = h.breakGroup
        end match
        assert(h.undoCount <= lim.value && h.redoCount <= lim.value)
        step += 1
      end while
      succeed
    }

  "JEdit.fuzzy R50 Fuzzy.matchText returns strictly increasing valid ClusterOffsets and stable search order" -
    forAll(Gen.int) { seed =>
      val alphabet = Vector("a", "b", "C", "é", "e\u0301", "Σ", "σ", "-", "_", " ", "東", "🚀")
      var s = seed
      def nextStr(len: Int): String =
        val sb = new java.lang.StringBuilder()
        var i = 0
        while i < len do
          s = s * 1664525 + 1013904223
          sb.append(alphabet(Math.floorMod(s, alphabet.size)))
          i += 1
        sb.toString
      val cands = Vector.tabulate(6)(i => (i, nextStr(1 + Math.floorMod(seed + i * 7, 20))))
      val queryRaw = nextStr(Math.floorMod(seed >>> 6, 5))
      val query = FuzzyQuery.fromRaw(queryRaw)
      val qClusters = PrintableCells.sanitize(queryRaw).clusters
      cands.foreach { (_, cand) =>
        val cClusters = PrintableCells.sanitize(cand).clusters
        Fuzzy.matchText(query, cand).foreach { (_, pos) =>
          assert(pos.size == query.size)
          var prev = -1
          pos.zipWithIndex.foreach { (off, qi) =>
            assert(off.index > prev && off.index < cClusters.size)
            assert(
              Fuzzy
                .matchText(FuzzyQuery.fromRaw(qClusters(qi).value), cClusters(off.index).value)
                .isDefined
            )
            prev = off.index
          }
        }
      }
      // Verify Fuzzy.search strict ordering: original index when empty; (score DESC, clusterCount ASC, originalIndex ASC) otherwise
      val ranked = Fuzzy.search(query, cands)(_._2)
      assert(ranked.size == cands.count(c => Fuzzy.matchText(query, c._2).isDefined))
      ranked.sliding(2).foreach {
        case Vector(a, b) =>
          val ordered =
            if query.isEmpty then a.item._1 < b.item._1
            else
              val aLen = PrintableCells.sanitize(a.item._2).clusters.size
              val bLen = PrintableCells.sanitize(b.item._2).clusters.size
              if a.score.value != b.score.value then a.score.value > b.score.value
              else if aLen != bLen then aLen < bLen
              else a.item._1 < b.item._1
          assert(ordered, s"unstable Fuzzy.search order: $a vs $b")
        case _ => ()
      }
      succeed
    }

  "JEdit.clipboard R51 ClipboardText stays byte-bounded and Osc52 round-trips losslessly" -
    forAll(Gen.int) { seed =>
      val parts = Vector("hello", "\n", "東京", "🚀", "Cafe\u0301", "\u001b[31m", "a\r\nb", "")
      var s = seed
      val sb = new java.lang.StringBuilder()
      val count = Math.floorMod(s, 14)
      var i = 0
      while i < count do
        s = s * 1664525 + 1013904223
        sb.append(parts(Math.floorMod(s, parts.size)))
        i += 1
      val clip = ClipboardText.fromRaw(sb.toString)
      val utf8 = clip.text.getBytes(StandardCharsets.UTF_8)
      assert(utf8.length == clip.utf8Bytes && clip.utf8Bytes <= ClipboardText.maxBytes)
      val target = if (seed & 1) == 0 then ClipboardTarget.System else ClipboardTarget.Primary
      val write = ClipboardWrite(clip, target)
      val frame = Osc52.encodeCopy(write)
      assert(Osc52.decodeWire(frame.raw).contains(write))
      assert(Osc52.parseFrame(frame.raw).contains(frame))
    }
end EditingNavigationLaws
