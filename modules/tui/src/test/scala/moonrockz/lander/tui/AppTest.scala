package moonrockz.lander.tui

import kyo.test.*
import moonrockz.lander.tui.app.{View as Ui, *}

class AppTest extends Test[Any]:
  private val size = Viewport(Columns(32), Rows(8))
  private val emptySize = Viewport(Columns(0), Rows(0))
  private def screen[M](view: Ui[M], shortcut: Option[M] = None): TestApp[Vector[M], M] =
    TestApp(
      App[Vector[M], M](
        Vector.empty,
        (s, m) => Action.Continue(s :+ m),
        _ => view,
        _ => true,
        _ => View.empty,
        (_, _) => shortcut
      ),
      size
    )

  "JA.focus R8 duplicate identifiers cannot dispatch to either handler" in {
    val id = Id("duplicate")
    val app = screen(Ui.column(Kit.button(id, "A", 1), Kit.button(id, "B", 2)))
    assert(app.conflicts == Set(id))
    assert(app.focus.isEmpty && app.press(Key.Enter).state.isEmpty)
    val narrow = app.resize(Viewport(Columns(8), Rows(1)))
    assert(narrow.conflicts.isEmpty && narrow.press(Key.Enter).state == Vector(1))
  }

  "JA.act R7 modals own unhandled input and trap focus even if clipped" in {
    val modal = Kit.dialog(Id("ask"), "Confirm", View.line("Proceed?"), 1, 2)
    val app = screen(Ui.column(Kit.button(Id("background"), "Start", 3), modal), Some(4))
    assert(app.press(Key.Tab).focus.contains(Id("ask")))
    assert(app.press(Key.Text('q')).state.isEmpty)
    assert(app.press(Key.Enter).state == Vector(1))
    assert(app.press(Key.Escape).state == Vector(2))
    val clipped = app.resize(emptySize)
    assert(clipped.focus.isEmpty && clipped.press(Key.Enter).state.isEmpty)
    assert(clipped.press(Key.Interrupt).stopped && clipped.press(Key.Eof).stopped)
  }

  "JA.act R7 centered overlays preserve the background outside the modal rectangle" in {
    val base = Ui.canvas(_ => View(Vector.fill(3)(Line.plain("abcdef", Tone.Success))))
    val app = screen(base.overlay(Kit.button(Id("ok"), "OK", 1), Viewport(Columns(2), Rows(1))))
      .resize(Viewport(Columns(6), Rows(3)))
    assert(app.text == "abcdef\nab> ef\nabcdef")
    assert(app.snapshot.frame.lines(1).spans.last.tone == Tone.Success)
    assert(app.press(Key.Enter).state == Vector(1))
  }

  "JA.act R7 filter a palette, edit a miss and choose exactly one command" in {
    val commands = Vector(Kit.Command("Start", Right(1)), Kit.Command("Quit", Right(2)))
    type Msg = Either[Kit.Search, Int]
    val app = App[Kit.Search, Msg](
      Kit.Search(),
      (_, msg) => msg.fold(Action.Continue.apply, n => Action.Exit(Kit.Search(s"ran $n"))),
      search => Kit.palette[Msg](Id("palette"), commands, search)(Left.apply, Right(0)),
      _ => true,
      _ => View.empty,
      (_, _) => Some(Right(9))
    )
    val initial = TestApp(app, size)
    assert(initial.press(Key.Down).press(Key.Enter).state.query == "ran 2")
    val miss = initial.press(Key.Text('q')).press(Key.Text('x'))
    assert(miss.text.contains("No matches") && !miss.press(Key.Enter).stopped)
    val end = miss.press(Key.Backspace).press(Key.Enter)
    assert(end.state.query == "ran 2" && end.stopped)
  }

  "JA.focus R7 table and tree scroll to the selected value and emit typed actions" in {
    val names = Vector("first", "second", "third")
    val table = Kit.table(Id("grid"), names, "third", Vector(Kit.Column[String]("Name", identity)))(
      identity,
      s => s"open $s"
    )
    val rows = screen(table).resize(Viewport(Columns(12), Rows(2)))
    assert(rows.text.contains("> third") && !rows.text.contains("second"))
    assert(rows.press(Key.Up).state == Vector("second"))
    assert(rows.press(Key.Enter).state == Vector("open third"))
    def tree(open: Set[String]) = screen(
      Kit.tree(Id("tree"), Vector(Kit.Node("build", Vector(Kit.Node("test")))), open, "build")(
        identity,
        identity,
        s => "toggle " + s
      )
    )
    assert(!tree(Set.empty).text.contains("test"))
    assert(tree(Set.empty).press(Key.Right).state == Vector("toggle build"))
    assert(tree(Set("build")).press(Key.Down).state == Vector("test"))
    assert(tree(Set("build")).press(Key.Left).state == Vector("toggle build"))
  }

  "JA.watch R6 bounded log follows tail and the progress bar counts both outcomes" in {
    val lines = Vector("a", "b", "c").map(Line.plain(_))
    val app =
      screen(Kit.log(Id("log"), lines, Rows(0))(identity)).resize(Viewport(Columns(5), Rows(2)))
    assert(app.text == "| b\n| c")
    assert(app.press(Key.Up).state == Vector(Rows(1)))
    val progress =
      screen[Unit](Kit.progress(Vector(Status.Done, Status.Failed("x"), Status.Queued)))
    assert(progress.text.startsWith("2/3 complete ["))
    assert(progress.snapshot.frame.lines.head.tone == Tone.Failure)
  }

  "JA.watch R6 retain unchanged rows, erase stale rows and invalidate on resize" in {
    val old = Snapshot(size, View.line("same") ++ View.line("status") ++ View.line("gone"))
    val current = Snapshot(size, View.line("same") ++ View.line("status", Tone.Success))
    assert(old.diff(Some(old)) == Damage.Changed(Vector.empty))
    assert(
      current.diff(Some(old)) == Damage.Changed(
        Vector(Edit(Rows(1), Some(Line.plain("status", Tone.Success))), Edit(Rows(2), None))
      )
    )
    assert(current.diff(Some(old.copy(size = emptySize))) == Damage.Repaint(current.frame))
  }

  "JA.focus R6 fixed and flexible tracks preserve spans and clip unsafe titles" in {
    val row = Ui.row(Ui.text("A", Tone.Success).width(Columns(3)), Ui.text("B"), Ui.text("C"))
    val frame = screen[Unit](row).resize(Viewport(Columns(10), Rows(1))).snapshot.frame
    assert(frame.text == "A  B   C  ")
    assert(frame.lines.head.spans.exists(_.tone == Tone.Success))
    val panel = screen[Unit](row.border("x\u001b\n"))
    assert(panel.text.startsWith("+- x??") && panel.text.linesIterator.size == size.rows.count)
  }

  "JA.watch R5 preserving the progress API includes explicit View callbacks" in {
    val details: String => View = View.line(_)
    val model = Board.start("a", "b").select("b").select("absent")
    val app = ProgressView.application(model, ProgressView[String]("test", identity, details))
    val live =
      TestApp(app, size).press(Key.Enter).send(ProgressEvent.Report(Update("a", Status.Done)))
    assert(live.state.selected.key == "b" && live.state.panel == Panel.Details)
    assert(live.press(Key.Text('q')).stopped)
  }
end AppTest
