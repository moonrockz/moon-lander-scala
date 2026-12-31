package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}

private object MenuFixture:
  import Menu.Item.*
  private val child = Menu("More", Vector(Command("Build", "build"), Command("Test", "test")))
  val bar = MenuBar(
    Menu(
      "File",
      Vector(
        Disabled("Read only"),
        Command("Open", "open"),
        Separator,
        Check("Pin", Mark.Marked, "pin"),
        Branch(child)
      )
    ),
    Menu("Edit", Vector(Command("Undo", "undo"), Command("Redo", "redo"))),
    Menu(
      "Empty",
      Vector(
        Branch(Menu("Unavailable", Vector(Disabled("No jobs")))),
        Branch(Menu("None", Vector.empty))
      )
    )
  )
  enum State:
    case Browse
    case Choosing(session: MenuBar.Open[String])
    case Ran(action: String)
    case Quit
  import State.*
  val size = Viewport(Columns(55), Rows(10))
  val menu = Id("commands")
  private val body = Ui.row(uiButton("one"), uiButton("two"))
  private def uiButton(name: String) = Kit.button[State](Id(name), name, Quit).panel(name)
  val app = App[State, State](
    Browse,
    (s, msg) => if msg == Quit then Action.Exit(s) else Action.Continue(msg),
    {
      case Choosing(session) => Kit.menuBar(menu, session)(Choosing.apply, Ran.apply, Browse)(body)
      case _ => Kit.menuBar(bar)(body)
    },
    _ => true,
    _ => View.empty,
    (_, key) =>
      key match
        case Key.F9 => Some(Choosing(bar.open))
        case Key.Text('q') => Some(Quit)
        case _ => None,
    Theme.midnight
  )
  def start = TestApp(app, size).press(Key.Tab)
  def opened = start.press(Key.F9)
end MenuFixture

class MenuTest extends Test[Any]:
  import MenuFixture.*
  import State.*
  "JM.navigate R25 skip disabled rows, cross separators, wrap, and activate" in {
    val first = opened
    assert(first.focus.contains(menu) && first.text.contains("[File]"))
    assert(first.text.contains("Read only") && first.text.contains("[x] Pin"))
    assert(first.press(Key.Enter).state == Ran("open"))
    assert(first.press(Key.Down).press(Key.Enter).state == Ran("pin"))
    assert(first.press(Key.End).press(Key.Down).press(Key.Enter).state == Ran("open"))
    assert(first.press(Key.Up).press(Key.Home).press(Key.Enter).state == Ran("open"))
    assert(first.press(Key.Right).press(Key.Enter).state == Ran("undo"))
    assert(first.press(Key.Left).text.contains("[Empty]"))
  }
  "JM.navigate R25 branches win over group movement and retain their parent cursor" in {
    val root = opened.press(Key.End)
    val child = root.press(Key.Right)
    assert(child.text.contains("Build") && child.text.contains("Test"))
    assert(child.press(Key.Right).press(Key.Enter).state == Ran("build"))
    assert(child.press(Key.Down).press(Key.Enter).state == Ran("test"))
    assert(child.press(Key.Escape).snapshot == root.snapshot)
    assert(child.press(Key.Left).snapshot == root.snapshot)
    assert(root.press(Key.Enter).press(Key.Text(']')).press(Key.Enter).state == Ran("undo"))
  }
  "JM.open R26 keep covered controls inert and restore the original focus" in {
    val compact = opened
      .press(Key.Text('q'))
      .press(Key.Tab)
      .press(Key.Text(' '))
      .resize(Viewport(Columns(0), Rows(0)))
      .press(Key.Text('q'))
      .resize(Viewport(Columns(9), Rows(1)))
    assert(!compact.stopped && compact.text.startsWith(">") && compact.text.contains("Open"))
    val closed = compact.press(Key.Escape).resize(size)
    assert(closed.focus == start.focus && closed.snapshot == start.snapshot)
    assert(opened.press(Key.F9).state == Browse)
    assert(opened.press(Key.Interrupt).stopped)
  }
  "JM.open R26 sanitize labels and apply user roles to the popup" in {
    val other =
      MenuBar(Menu("F\u001b", Vector(Menu.Item.Disabled("x\ny"), Menu.Item.Command("Safe", "ok"))))
    val theme = Theme.midnight.updated(Role.MenuDisabled, Style.fg(Ink.Red))
    val frame = TestApp(app.copy(theme = theme), size).send(Choosing(other.open)).snapshot.frame
    assert(frame.text.contains("F?") && frame.text.contains("x?y"))
    assert(
      frame.lines
        .flatMap(_.spans)
        .exists(s => s.text.value.contains("x?y") && s.style.foreground.contains(Ink.Red))
    )
  }
  "JM.open R26 keep the active heading and its dropdown inside the viewport" in {
    val edit = opened.press(Key.Right)
    val wide = edit.snapshot.frame.lines
    assert(wide(1).text.indexOf("┌─ Edit ") == wide.head.text.indexOf("[Edit]"))
    val narrow = edit.resize(Viewport(Columns(7), Rows(3)))
    assert(narrow.text.contains("[Edit]") && narrow.text.contains("Undo"))
    assert(narrow.press(Key.Left).press(Key.Enter).state == Ran("open"))
  }
end MenuTest

class MenuLaws extends PropertyTest[Any]:
  import MenuFixture.*
  override def numSamples = 96
  override def nonRandomSeed = 856L

  "JM.choose R27 an unavailable level never executes and always returns" - forAll(Gen.int) { seed =>
    val empty = opened.press(Key.Left)
    val root = if seed % 2 == 0 then empty else empty.press(Key.End)
    val nested = root.press(Key.Enter)
    val keys = Vector(Key.Up, Key.Down, Key.Home, Key.End, Key.Enter, Key.Right)
    val after = (0 until 8).foldLeft(nested)((screen, i) =>
      screen.press(keys((seed >>> (3 * i) & 7) % keys.size))
    )
    assert(after.snapshot == nested.snapshot && after.press(Key.Escape).snapshot == root.snapshot)
  }
  "JM.open R26 bounded viewports keep commands reachable" - forAll(Gen.int) { seed =>
    val w = 1 + (seed & 63)
    val h = 1 + ((seed >>> 8) & 15)
    val next = opened.press(Key.Down).resize(Viewport(Columns(w), Rows(h)))
    val lines = next.snapshot.frame.lines
    assert(lines.size <= h && lines.forall(_.text.length <= w))
    assert(lines.exists(_.text.contains(">")) && next.press(Key.Enter).state == State.Ran("pin"))
  }
end MenuLaws
