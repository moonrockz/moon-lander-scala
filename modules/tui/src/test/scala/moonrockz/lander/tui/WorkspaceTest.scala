package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}

class WorkspaceTest extends Test[Any]:
  private val wide = Viewport(Columns(90), Rows(14))
  private val narrow = Viewport(Columns(18), Rows(1))
  private val zero = Viewport(Columns(0), Rows(0))
  private val files = Id("files")
  private val preview = Id("preview")
  private val ask = Id("ask")
  private enum Mode:
    case Browse, Confirm, Nested, Removed, Duplicate, Quit
  import Mode.*

  private def button(id: Id) = Kit.button(id, id.name, Confirm)
  private val program = App[Mode, Mode](
    Browse,
    (_, msg) =>
      msg match
        case Quit => Action.Exit(msg)
        case _ => Action.Continue(msg),
    mode =>
      val panes = Workspace(
        Vector(button(files).panel("Files")),
        (mode match
          case Removed => Ui.text("gone")
          case Duplicate => Ui.column(button(preview), button(preview))
          case _ => button(preview)
        ).panel("Preview")
      )
      val modal = panes.overlay(Kit.dialog(ask, "Confirm", View.line("OK?"), Nested, Browse), wide)
      mode match
        case Confirm => modal
        case Nested =>
          modal.overlay(Kit.dialog(Id("nested"), "Next", View.empty, Quit, Confirm), wide)
        case _ => panes,
    _ => true,
    _ => View.empty,
    (_, key) => Option.when(key == Key.Text('q'))(Quit)
  )

  "JW.focus R18 nested dialogs restore the focused pane even after a hidden frame" in {
    val initial = TestApp(program, wide).press(Key.Tab)
    assert(initial.focus.contains(preview))
    val hidden = initial.press(Key.Enter).press(Key.Enter).resize(zero).press(Key.Text('q'))
    assert(!hidden.stopped && hidden.focus.isEmpty)
    val back = hidden.resize(narrow).press(Key.Escape)
    assert(back.focus.contains(ask))
    val active = back.press(Key.Escape)
    assert(active.focus.contains(preview) && active.text.contains("preview"))
    assert(!active.text.contains("files"))
    assert(active.press(Key.BackTab).focus.contains(files))
    assert(active.resize(zero).resize(wide).focus.contains(preview))
    assert(initial.send(Confirm).send(Removed).focus.contains(files))
    assert(initial.send(Confirm).send(Duplicate).focus.contains(files))
  }

  "JW.focus R18 an overlay keeps the compact preview visible but inactive" in {
    val app = program.copy[Mode, Mode](view = state =>
      val base = program.view(Browse)
      if state == Confirm then base.overlay(button(ask), Viewport(Columns(14), Rows(1)))
      else base)
    val dialog = TestApp(app, Viewport(Columns(24), Rows(9))).press(Key.Tab).press(Key.Enter)
    assert(dialog.focus.contains(ask))
    assert(dialog.text.contains("Preview") && !dialog.text.contains("Files"))
    assert(!dialog.text.contains("> [ preview ]"))
  }

  "JW.focus R18 direct focus, compact traversal and scoped shortcuts respect modal priority" in {
    val app = program.copy[Mode, Mode](
      update = (_, m) => Action.Focus(m, preview),
      view = m =>
        Workspace(
          Vector(button(files)),
          if m == Confirm then Kit.dialog(ask, "confirm", View.empty, Quit, Browse)
          else button(preview)
        ).shortcuts(Shortcut(Key.Text('x'), "open", Confirm))
    )
    val start = TestApp(app, narrow).send(Browse)
    assert(start.focus.contains(preview))
    val modal = start.press(Key.Text('x'))
    assert(modal.focus.contains(ask))
    assert(modal.press(Key.Tab).press(Key.Text('x')).press(Key.Text('q')).state == Confirm)
  }

  "JW.find R19 insertion, delete and clipping preserve a visible caret and isolate typing" in {
    val app = App[Input, Input](
      Input("ac"),
      (_, m) => Action.Continue(m),
      input => Kit.input(Id("query"), input)(identity, _ => Input("done"), Input("cancel")),
      _ => true,
      _ => View.empty,
      (_, _) => Some(Input("leak"))
    )
    val edit = TestApp(app, narrow).press(Key.Left).press(Key.Text('b'))
    assert(edit.state.text == "abc")
    assert(edit.press(Key.Delete).state.text == "ab")
    assert(
      edit.press(Key.Home).press(Key.Delete).press(Key.End).press(Key.Backspace).state.text == "b"
    )
    assert(
      edit.press(Key.Escape).state.text == "cancel" && edit.press(Key.Enter).state.text == "done"
    )
    assert(edit.resize(Viewport(Columns(1), Rows(1))).text == "|")
    assert(edit.press(Key.Up).state.text == "abc")
    assert(edit.press(Key.Ctrl(Control.U)).state.text == "c")
    assert(edit.press(Key.Ctrl(Control.K)).state.text == "ab")
  }

  "JW.find R19 filtered selection follows keys and never activates absent or ambiguous items" in {
    val items = Picker(Vector("a1", "b2", "c3"))(_.head, identity).select('b')
    assert(items.replace(Vector("b4", "a1")).current.contains("b4"))
    assert(items.replace(Vector("b2", "b3", "a1")).current.contains("a1"))
    val miss = items.filter("xyz")
    assert(miss.current.isEmpty && miss.filter("B").current.contains("b2"))
    val app = App[Picker[String, Char], Picker[String, Char]](
      miss,
      (_, m) => Action.Continue(m),
      p => Kit.list(files, p)(s => Line.plain(s), identity, _ => items),
      _ => true,
      _ => View.empty
    )
    val empty = TestApp(app, wide).press(Key.Enter)
    assert(empty.state.current.isEmpty)
    assert(empty.send(items).press(Key.End).state.current.contains("c3"))
  }

  "JW.read R20 page, jump, pan and find preserve styled patch cells" in {
    val doc = Document.patch(Vector("@@ one", "-old", "+new", "@@ two", "+abcdefghi\u001b", " end"))
    val app = App[Document, Document](
      doc,
      (_, m) => Action.Continue(m),
      d => Kit.viewer(preview, d)(identity),
      _ => true,
      _ => View.empty
    )
    val start = TestApp(app, Viewport(Columns(7), Rows(2)))
    val second = start.press(Key.Text(']'))
    assert(second.state.cursor == Rows(3))
    assert(second.press(Key.Text('[')).state.cursor == Rows(0))
    assert(start.press(Key.PageDown).press(Key.PageUp).state.cursor == Rows(0))
    val last = start.press(Key.End)
    assert(last.state.cursor == Rows(5) && last.press(Key.Home).state.cursor == Rows(0))
    val matchRow = start.send(doc.find("GHI"))
    assert(matchRow.state.cursor == Rows(4) && matchRow.text.contains("ghi"))
    assert(
      matchRow.snapshot.frame.lines.exists(
        _.spans.exists(run => run.text.value == "ghi" && run.style.attributes(Attribute.Underline))
      )
    )
    val panned = (1 to 15).foldLeft(matchRow)((r, _) => r.press(Key.Right))
    assert(panned.text.contains("ghi?") && !panned.text.contains('\u001b'))
    assert(panned.snapshot.frame.lines.exists(_.spans.exists(_.tone == Tone.Success)))
    assert(panned.resize(wide).text.contains("+abcdefghi?"))
  }
  "JW.focus R18 static tabs, contextual hints, zoom and wrap-around retain routing" in {
    val pages = Vector("Files", "Branches", "History")
    val fallback = Shortcut(Key.Text('/'), "filter", "fallback")
    val app = App[String, String](
      pages.head,
      (_, m) => Action.Continue(m),
      page =>
        val tab = Kit.tabs(files, pages, page)(identity, identity, Ui.text(_))
        val main =
          Kit.button(preview, "Open", "open").shortcuts(Shortcut(Key.Text('/'), "find", "match"))
        Workspace(Vector(tab.panel("Tabs")), main.panel("Main"), mode = Workspace.Mode.Zoom)
          .withHints(fallback)
      ,
      _ => true,
      _ => View.empty,
      (_, k) => Option.when(k == fallback.key)(fallback.message)
    )
    val first = TestApp(app, wide)
    assert(first.text.contains("[Files]") && !first.text.contains("Open"))
    assert(first.press(Key.Text('[')).state == "History")
    assert(first.press(Key.Text(']')).state == "Branches")
    val next = first.press(Key.Tab)
    assert(
      next.focus.contains(preview) && next.text.contains("/ find") && !next.text.contains("filter")
    )
    assert(next.press(Key.Text('/')).state == "match")
    assert(next.press(Key.BackTab).press(Key.Text('/')).state == "fallback")
  }

  "JW.read R20 search wraps in either direction, including empty documents" in {
    val app = App[Document, Document](
      Document(Vector.empty).find("x"),
      (_, d) => Action.Continue(d),
      doc => Kit.viewer(preview, doc)(identity),
      _ => true,
      _ => View.empty
    )
    val empty = TestApp(app, narrow)
    assert(empty.press(Key.Text('n')).state.current.isEmpty)
    val hits = empty.send(Document.patch(Vector("X", "y", "x")).find("x"))
    assert(hits.press(Key.Text('N')).state.cursor == Rows(2))
    assert(hits.press(Key.Text('n')).press(Key.Text('n')).state.cursor == Rows(0))
  }
end WorkspaceTest

class WorkspaceLaws extends PropertyTest[Any]:
  override def numSamples = 120
  override def nonRandomSeed = 831L

  "JW.read R20 arbitrary moves and resizes stay in the viewport" - forAll(Gen.int) { seed =>
    val doc = Document.patch(Vector("@@ x", "+ok", "-gone", " same"))
    val app = App[Document, Document](
      doc,
      (_, m) => Action.Continue(m),
      d => Kit.viewer(Id("preview"), d)(identity),
      _ => true,
      _ => View.empty
    )
    val keys =
      Vector(Key.Left, Key.Right, Key.PageDown, Key.PageUp, Key.Home, Key.End, Key.Up, Key.Down)
    val size = Viewport(Columns(seed & 31), Rows((seed >>> 5) & 7))
    val end =
      (0 until 8).foldLeft(TestApp(app, size))((r, i) => r.press(keys((seed >>> (3 * i)) & 7)))
    assert(end.state.cursor.count < 4)
    assert(end.snapshot.frame.lines.size <= size.rows.count)
    assert(end.snapshot.frame.lines.forall(_.text.length <= size.columns.count))
  }
  "JW.find R19 insertion and backspace restore a sanitized draft at every position" - forAll(
    Gen.int
  ) { seed =>
    val initial = Input("job\n\u001b[1;2m")
    val draft = (0 until (seed & 15)).foldLeft(initial)((s, _) => s.edit(Key.Left))
    val next = draft.edit(Key.Text(((seed & 31) + 65).toChar))
    assert(next.edit(Key.Backspace) == draft)
    assert(next.text.forall(c => c >= ' ' && c <= '~'))
  }

  "JW.focus R18 compact traversal is reversible and bounded through resizing" - forAll(Gen.int) {
    seed =>
      val app = App[Unit, Unit](
        (),
        (_, _) => Action.Continue(()),
        _ =>
          Workspace(
            Vector(Kit.button(Id("a"), "A", ()).panel("A")),
            Kit.button(Id("b"), "B", ()).panel("B")
          ),
        _ => true,
        _ => View.empty
      )
      val small = Viewport(Columns(1 + (seed & 31)), Rows(1 + ((seed >>> 5) & 15)))
      val start = TestApp(app, small).press(Key.Tab)
      val large = start.press(Key.BackTab).resize(Viewport(Columns(80), Rows(20))).press(Key.Tab)
      assert(start.focus.contains(Id("b")) && large.focus == start.focus)
      assert(start.snapshot.frame.lines.size <= small.rows.count)
      assert(start.snapshot.frame.lines.forall(_.text.length <= small.columns.count))
  }
end WorkspaceLaws
