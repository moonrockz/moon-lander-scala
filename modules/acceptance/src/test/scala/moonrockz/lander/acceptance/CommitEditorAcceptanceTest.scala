package moonrockz.lander.acceptance

import kyo.test.*
import moonrockz.lander.tui.{Columns, Rows, Viewport}
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.demo.CommitEditor

class CommitEditorAcceptanceTest extends Test[Any]:
  private val wide = Viewport(Columns(104), Rows(26))

  "R48 R49 R50 R51 R52 JEdit.commit simulated commit composer exercises multiline editing, undo/redo, fuzzy palette, validation jump and clipboard copy" in {
    val start = TestApp(CommitEditor.app, wide)
    assert(start.conflicts.isEmpty)
    assert(CommitEditor.app.finished(start.state))
    assert(start.text.contains("Conventional Commit") && start.text.contains("Editor.scala"))

    // 1. Blank subject surfaces Validation (1) and JumpToField focuses subject
    val blanked = start.send(CommitEditor.Msg.EditSubject(Input("")))
    assert(blanked.state.headerHealth == CommitEditor.HeaderHealth.Invalid)
    assert(
      blanked.text.contains("Validation (1)") && blanked.text.contains("Subject must not be blank")
    )
    val jumped = blanked.send(CommitEditor.Msg.JumpToField(CommitEditor.subjectFieldId))
    assert(jumped.focus.contains(CommitEditor.subjectFieldId))

    // 2. Typing subject including 'q' edits subject instead of quitting; word delete Ctrl+W works
    val typedSub =
      jumped.paste("add quick fuzzy search").press(Key.Ctrl(Control.W)).paste("palette")
    assert(!typedSub.stopped && typedSub.state.subject.text == "add quick fuzzy palette")
    assert(typedSub.state.headerHealth == CommitEditor.HeaderHealth.Good)

    // 3. Tab into multiline body, append a line, undo & redo, select & copy via Alt+C -> Action.Copy + toast
    val onBody = typedSub.press(Key.Tab)
    assert(onBody.focus.contains(CommitEditor.bodyFieldId))
    val editedBody = onBody
      .press(Key.ctrl(ChordKey.End))
      .press(Key.Enter)
      .paste("- Verified 東京 Unicode")
    assert(editedBody.state.body.text.contains("Verified 東京 Unicode"))
    assert(editedBody.state.body.undoCount >= 2)
    val undoneBody = editedBody.press(Key.Ctrl(Control.Z))
    assert(!undoneBody.state.body.text.contains("Verified 東京 Unicode"))
    val redoneBody = undoneBody.press(Key.Ctrl(Control.Y))
    assert(redoneBody.state.body.text.contains("Verified 東京 Unicode"))

    val copiedBody = redoneBody.press(Key.Ctrl(Control.A)).press(Key.alt(ChordKey.Alpha(Letter.C)))
    assert(copiedBody.clipboard.exists(_.text.text.contains("Verified 東京 Unicode")))
    assert(copiedBody.state.yank.isDefined && !CommitEditor.app.finished(copiedBody.state))
    assert(copiedBody.text.contains("Copied selection"))

    // 4. Open fuzzy palette with Ctrl+P, search "bc" -> "Insert BREAKING CHANGE trailer" ranks first!
    val palOpen = copiedBody.press(Key.Ctrl(Control.P))
    assert(palOpen.focus.contains(CommitEditor.paletteId))
    val insertedTrailer = palOpen.press(Key.Text('b')).press(Key.Text('c')).press(Key.Enter)
    assert(insertedTrailer.state.palette == CommitEditor.PaletteMode.Closed)
    assert(insertedTrailer.focus.contains(CommitEditor.bodyFieldId))
    assert(insertedTrailer.state.body.text.contains("BREAKING CHANGE:"))

    // 5. Open fuzzy palette, type "tfix" -> switch commit type to fix, then copy full commit via palette "cfcm"
    val asFix = insertedTrailer
      .press(Key.Ctrl(Control.P))
      .paste("tfix")
      .press(Key.Enter)
    assert(asFix.state.commitType == CommitEditor.CommitType.Fix)
    assert(asFix.state.formattedHeader == "fix(tui): add quick fuzzy palette")

    val copiedAll = asFix
      .press(Key.Ctrl(Control.P))
      .paste("cfcm")
      .press(Key.Enter)
    assert(copiedAll.clipboard.exists(_.text.text.startsWith("fix(tui): add quick fuzzy palette")))
    assert(copiedAll.text.contains("Commit copied"))

    // 6. Ctrl+V per-control shortcut pastes yank register into Subject when focused on Subject
    val pastedIntoSubject = copiedAll
      .send(CommitEditor.Msg.JumpToField(CommitEditor.subjectFieldId))
      .send(CommitEditor.Msg.EditSubject(Input("")))
      .press(Key.Ctrl(Control.V))
    assert(pastedIntoSubject.state.subject.text.contains("fix(tui):"))

    // 7. Plain summary contains formatted Conventional Commit with zero ANSI escapes
    val summary = CommitEditor.app.summary(asFix.state).text
    assert(
      summary.contains("Moon Lander commit draft (simulated)") &&
        summary.contains("fix(tui): add quick fuzzy palette") &&
        summary.contains("BREAKING CHANGE:") &&
        !summary.contains("\u001b")
    )

    // 8. Exact CommitSubject & HeaderHealth boundary edges at 50 / 51 / 72 / 73 display columns (including wide CJK)
    // Prefix "feat(tui): " is 11 display columns.
    val s50 = CommitEditor.State(subject = Input("a" * 39)) // 11 + 39 = 50
    val s51 = CommitEditor.State(subject = Input("a" * 40)) // 11 + 40 = 51
    val s72 = CommitEditor.State(subject = Input("a" * 61)) // 11 + 61 = 72
    val s73 = CommitEditor.State(subject = Input("a" * 62)) // 11 + 62 = 73
    val sCjk72 = CommitEditor.State(subject = Input("東" * 30 + "a")) // 11 + 60 + 1 = 72
    val sCjk73 = CommitEditor.State(subject = Input("東" * 31)) // 11 + 62 = 73
    assert(s50.subjectParsed.isRight && s50.headerHealth == CommitEditor.HeaderHealth.Good)
    assert(s51.subjectParsed.isRight && s51.headerHealth == CommitEditor.HeaderHealth.Warning)
    assert(s72.subjectParsed.isRight && s72.headerHealth == CommitEditor.HeaderHealth.Warning)
    assert(s73.subjectParsed.isLeft && s73.headerHealth == CommitEditor.HeaderHealth.Invalid)
    assert(sCjk72.subjectParsed.isRight && sCjk72.headerHealth == CommitEditor.HeaderHealth.Warning)
    assert(sCjk73.subjectParsed.isLeft && sCjk73.headerHealth == CommitEditor.HeaderHealth.Invalid)

    // 9. Tick expires toasts cleanly back to idle; tiny resizes down to 1x1 stay bounded & conflict-free
    val settled = (1 to 12).foldLeft(copiedAll)((cur, _) => cur.send(CommitEditor.Msg.Tick))
    assert(CommitEditor.app.finished(settled.state))
    for size <- Seq(Viewport(Columns(32), Rows(8)), Viewport(Columns(1), Rows(1))) do
      val small = settled.resize(size)
      assert(small.conflicts.isEmpty)
      assert(small.snapshot.frame.lines.size <= size.rows.count)
      assert(small.snapshot.frame.lines.forall(_.width.count <= size.columns.count))
    succeed
  }
end CommitEditorAcceptanceTest
