package moonrockz.lander.tui

import kyo.test.*
import moonrockz.lander.tui.app.{View as Ui, *}
import moonrockz.lander.tui.app.View.Track.*

class GridTest extends Test[Any]:
  import GridFixture.*

  "JA.grid R9 tracks align across rows, override child extents and skip clipped controls" in {
    val layout = Ui.grid(Vector(Fixed(Columns(4)), Flex, Flex), Vector(Fixed(Rows(1)), Flex))(
      Ui.text("AB").width(Columns(8)),
      Ui.text("C").width(Columns(7)),
      Ui.text("D"),
      Kit.button(Id("first"), "1", 1),
      Kit.button(Id("next"), "2", 2)
    )
    val app = App[Int, Int](0, (_, n) => Action.Exit(n), _ => layout, _ => true, _ => View.empty)
    val screen = TestApp(app, Viewport(Columns(13), Rows(3)))
    assert(screen.text.linesIterator.next() == "AB  C    D   ")
    assert(screen.press(Key.Tab).press(Key.Enter).state == 2)
    val narrow = screen.press(Key.Tab).resize(Viewport(Columns(4), Rows(2)))
    assert(narrow.focus.contains(Id("first")) && narrow.press(Key.Tab).focus == narrow.focus)
    assert(narrow.resize(Viewport(Columns(4), Rows(1))).focus.isEmpty)
  }

  "JA.grid R10 frozen prefix survives scrolling and gives way to a single cell" in {
    val last = mount().press(Key.Right).press(Key.Right)
    val narrow = last.resize(Viewport(Columns(15), Rows(3)))
    assert(
      narrow.text.contains("build") && narrow.text.contains("[ok") && !narrow.text.contains("Rank")
    )
    assert(last.resize(Viewport(Columns(1), Rows(2))).text.linesIterator.next() == "o")
    val resized = last.press(Key.Text('+'))
    assert(resized.state.fields.last.width == Columns(7))
    assert(resized.press(Key.Text('-')).state.fields.last.width == Columns(6))
    assert(last.press(Key.Enter).stopped)
  }

  "JA.grid R10 widths saturate and empty grids can receive rows" in {
    val field = Grid.Field[Job]("Task", _.name, Columns(-1))
    val empty = Grid(Vector.empty[Job], (j: Job) => j.name)(field)
    assert(empty.fields.head.width == Columns(4))
    assert(mount(empty).press(Key.Enter).state.current.isEmpty)
    val filled = mount(empty.replace(jobs ++ jobs)).press(Key.Text('-'))
    assert(filled.state.rows == jobs && filled.state.fields.head.width == Columns(4))
    val huge =
      Grid(jobs, (j: Job) => j.name)(Grid.Field[Job]("Task", _.name, Columns(Int.MaxValue)))
    assert(mount(huge).press(Key.Text('+')).state.fields.head.width == Columns(Int.MaxValue))
  }

  "JA.grid R10 refresh intersects marks and drops edits to removed rows" in {
    val marked = mount().press(Key.Text(' ')).press(Key.Down).press(Key.Text(' '))
    val editing = marked.press(Key.Right).press(Key.Text('e')).state
    assert(editing.marked == Set("build", "test"))
    val refreshed = editing.replace(Vector(jobs.head, jobs.last))
    assert(refreshed.draft.isEmpty && refreshed.marked == Set("build"))
    assert(refreshed.current.contains(jobs.head))
    val empty = refreshed.replace(Vector.empty)
    assert(empty.marked.isEmpty && empty.current.isEmpty)
  }

  "JA.grid R11 invalid input stays editable, a valid edit reorders the latest data" in {
    val edit = mount().press(Key.Right).press(Key.Text('s')).press(Key.Text('e'))
    val bad = edit.press(Key.Backspace).press(Key.Backspace).press(Key.Enter)
    assert(bad.text.contains("Expected number") && bad.state.current == Some(jobs.head))
    val updated = bad.state.replace(jobs.map(_.copy(note = "new")))
    val result = bad.send(Some(updated)).press(Key.Text('1')).press(Key.Enter)
    assert(result.state.current.contains(Job("build", 1, "new")))
    assert(result.state.rows.head == Job("build", 1, "new") && result.state.draft.isEmpty)
  }

  "JA.grid R11 an editor captures shortcuts and Tab through resize" in {
    val edit = mount().press(Key.Right).press(Key.Text('e')).press(Key.Text('q')).press(Key.Tab)
    assert(edit.state.draft.map(_.text).contains("10q") && edit.focus.contains(Id("jobs")))
    val hidden = edit.resize(Viewport(Columns(0), Rows(0))).press(Key.Text('q'))
    assert(!hidden.stopped && hidden.focus.isEmpty && hidden.state.draft == edit.state.draft)
    val back = hidden.resize(edit.snapshot.size).press(Key.Escape)
    assert(back.state.draft.isEmpty && back.press(Key.Text('q')).stopped)
  }

  "JA.grid R11 a writer cannot change the key" in {
    val field =
      Grid.Field[Job]("Name", _.name, Columns(10)).editable((job, s) => Right(job.copy(name = s)))
    val start = mount(Grid(jobs, (j: Job) => j.name)(field))
    val bad = start.press(Key.Text('e')).press(Key.Text('x')).press(Key.Enter)
    assert(bad.state.rows == jobs && bad.text.contains("Cannot change the row key"))
  }
end GridTest
