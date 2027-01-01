package moonrockz.lander.tui.demo

import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}

/** All entries are fixtures. Nothing on the file system is read or changed. */
object Panes:
  enum Entry(val label: String, val detail: String, val tone: Tone):
    case Source extends Entry("/src", "directory", Tone.Heading)
    case Docs extends Entry("/docs", "directory", Tone.Heading)
    case Readme extends Entry("README.md", "2 KiB", Tone.Normal)
    case Compile extends Entry("*build", "executable", Tone.Success)
    case Config extends Entry("config.toml", "540 B", Tone.Normal)
    case Output extends Entry("/output", "directory", Tone.Heading)
    case Log extends Entry("test.log", "18 KiB", Tone.Normal)
    case Report extends Entry("report.html", "9 KiB", Tone.Normal)
    case Package extends Entry("release.zip", "412 KiB", Tone.Active)

  enum Side(val title: String):
    case Left extends Side("/project")
    case Right extends Side("/artifacts")

  enum Layer:
    case Browse
    case Inspect(entry: Entry)
    case Commands(session: MenuBar.Open[Operation])

  final case class Pane(rows: Picker[Entry, Entry], marks: Set[Entry] = Set.empty):
    def toggle: Pane = rows.current.fold(this) { e =>
      copy(marks = if marks(e) then marks - e else marks + e)
    }

  final case class State(left: Pane, right: Pane, layer: Layer = Layer.Browse):
    def pane(side: Side): Pane = if side == Side.Left then left else right
    def change(side: Side, next: Pane): State =
      if side == Side.Left then copy(left = next) else copy(right = next)

  enum Operation:
    case Inspect(entry: Entry)
    case Toggle(side: Side)
    case SetMarks(side: Side, mark: Mark)
    case Jump(side: Side)
    case Quit

  enum Msg:
    case Move(side: Side, rows: Picker[Entry, Entry])
    case Show(side: Side)
    case Navigate(session: MenuBar.Open[Operation])
    case Run(operation: Operation)
    case Close

  import Msg.*
  private val quit = Shortcut(Key.Text('q'), "Quit", Run(Operation.Quit))
  private val menuId = Id("menu")

  private def commands(s: State, side: Side): MenuBar[Operation] =
    import Menu.Item.*
    import Operation.*
    val data = s.pane(side)
    val marks = Menu(
      "Selection",
      Vector(
        Command("Mark all", SetMarks(side, Mark.Marked)),
        if data.marks.isEmpty then Disabled("Clear marks")
        else Command("Clear marks", SetMarks(side, Mark.Clear))
      )
    )
    val selected = data.rows.current.toVector.flatMap { entry =>
      val mark = if data.marks(entry) then Mark.Marked else Mark.Clear
      Vector(Command("Inspect", Inspect(entry)), Check("Mark", mark, Toggle(side)))
    }
    MenuBar(
      Menu("File", selected ++ Vector(Branch(marks), Separator, Command("Quit", Quit))),
      Menu(
        "Pane",
        Vector(Command("Project", Jump(Side.Left)), Command("Artifacts", Jump(Side.Right)))
      )
    )
  end commands

  private def pane(entries: Entry*) = Pane(Picker(entries.toVector)(identity, _.label))
  private val initial = State(
    pane(Entry.Source, Entry.Docs, Entry.Compile, Entry.Readme, Entry.Config),
    pane(Entry.Output, Entry.Log, Entry.Report, Entry.Package)
  )

  private def execute(s: State, operation: Operation): Action[State] =
    import Operation.*
    operation match
      case Inspect(entry) => Action.Continue(s.copy(layer = Layer.Inspect(entry)))
      case Toggle(side) => Action.Continue(s.change(side, s.pane(side).toggle))
      case SetMarks(side, mark) =>
        val data = s.pane(side)
        val marks = if mark == Mark.Marked then data.rows.items.toSet else Set.empty[Entry]
        Action.Continue(s.change(side, data.copy(marks = marks)))
      case Jump(side) => Action.Focus(s, Id(side.title))
      case Quit => Action.Exit(s)

  private def update(s: State, m: Msg): Action[State] = (s.layer, m) match
    case (Layer.Browse, Move(side, rows)) =>
      Action.Continue(s.change(side, s.pane(side).copy(rows = rows)))
    case (Layer.Browse, Show(side)) =>
      Action.Continue(s.copy(layer = Layer.Commands(commands(s, side).open)))
    case (Layer.Commands(_), Navigate(next)) =>
      Action.Continue(s.copy(layer = Layer.Commands(next)))
    case (Layer.Browse | Layer.Commands(_), Run(op)) =>
      execute(s.copy(layer = Layer.Browse), op)
    case (Layer.Inspect(_) | Layer.Commands(_), Close) =>
      Action.Continue(s.copy(layer = Layer.Browse))
    case _ => Action.Continue(s)

  private def view(s: State): View[Msg] = View.responsive { area =>
    def panel(side: Side): View[Msg] =
      val data = s.pane(side)
      View
        .responsive { area =>
          val details = area.columns.count >= 28 && area.rows.count >= 3
          def columns(text: Line, info: String) =
            if !details then text
            else
              text
                .pad(Columns(area.columns.count - Line.plain(info).width.count - 3)) ++ Line.plain(
                info + " ",
                text.tone
              )
          val items = Kit
            .list[Entry, Entry, Msg](
              Id(side.title),
              data.rows,
              e => if data.marks(e) then Mark.Marked else Mark.Clear
            )(
              e => columns(Line.plain(e.label, e.tone), e.detail),
              Move(side, _),
              e => Run(Operation.Inspect(e))
            )
            .shortcuts(
              Shortcut(Key.Text(' '), "Mark", Run(Operation.Toggle(side))),
              Shortcut(Key.Text('m'), "Menu", Show(side)),
              Shortcut(Key.F9, "Menu", Show(side))
            )
          if !details then items
          else
            val heading = View
              .canvas(_ =>
                Block(Vector(Line.plain("  ") ++ columns(Line.plain("Name", Tone.Heading), "Info")))
              )
            View.column(heading.height(Rows(1)), items)
        }
        .panel(side.title)
    end panel
    val body =
      Workspace(Vector(panel(Side.Left)), panel(Side.Right), Columns(area.columns.count / 2))
    val marked = s.left.marks.size + s.right.marks.size
    val status = View
      .text(
        s" $marked marked   /project: ${s.left.marks.size}   /artifacts: ${s.right.marks.size}   [simulation]"
      )
      .surface(Role.Status)
    val hints = s.layer match
      case Layer.Commands(_) =>
        Kit.hints(
          Shortcut(Key.Escape, "Back", ()),
          Shortcut(Key.Enter, "Choose", ()),
          Shortcut(Key.Up, "Previous", ()),
          Shortcut(Key.Down, "Next", ()),
          Shortcut(Key.F9, "Close", ())
        )
      case Layer.Inspect(_) => Kit.hints(Shortcut(Key.Escape, "Close", ()))
      case Layer.Browse =>
        Kit.hints(
          Shortcut(Key.Text('m'), "Menu", ()),
          Shortcut(Key.Text(' '), "Mark", ()),
          Shortcut(Key.Tab, "Switch", ()),
          Shortcut(Key.Enter, "Inspect", ()),
          quit
        )
    val content = if area.rows.count < 4 then body else View.column(body, status, hints)
    def base = Kit.menuBar(commands(s, Side.Left))(content)
    s.layer match
      case Layer.Browse => base
      case Layer.Commands(open) =>
        Kit.menuBar(menuId, open)(Navigate.apply, Run.apply, Close)(content)
      case Layer.Inspect(e) =>
        val detail =
          Kit.dialog(Id("inspect"), "Inspect", Block.line(e.label + "   " + e.detail), Close, Close)
        base.overlay(detail, Viewport(Columns(40), Rows(4)))
  }

  val app: App[State, Msg] = App(
    initial,
    update,
    view,
    _ => true,
    s =>
      Block(Side.values.toVector.flatMap { side =>
        Line.plain(side.title) +: s.pane(side).rows.items.map(e => Line.plain("  " + e.label))
      }),
    (_, key) => Option.when(key == quit.key)(quit.message),
    Theme.midnight
  )
end Panes
