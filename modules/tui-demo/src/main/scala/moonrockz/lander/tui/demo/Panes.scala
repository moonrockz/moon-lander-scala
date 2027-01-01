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
    def opposite: Side = if this == Left then Right else Left

  enum MenuGroup(val title: String):
    case File extends MenuGroup("File")
    case Pane extends MenuGroup("Pane")

  enum Layer:
    case Browse
    case Inspect(entry: Entry)
    case Help
    case CopyPreview(side: Side, summary: String)
    case Rename(side: Side, entry: Entry, draft: Input)
    case Filter(side: Side, draft: Input)
    case Commands(session: MenuBar.Open[Operation])

  final case class Pane(
      allEntries: Vector[Entry],
      rows: Picker[Entry, Entry],
      marks: Set[Entry] = Set.empty,
      filter: String = ""
  ):
    def toggle: Pane = rows.current.fold(this) { e =>
      copy(marks = if marks(e) then marks - e else marks + e)
    }

    def withFilter(query: String, labelOf: Entry => String): Pane =
      val lower = query.toLowerCase(java.util.Locale.ROOT)
      val filtered =
        if lower.isEmpty then allEntries
        else allEntries.filter(e => labelOf(e).toLowerCase(java.util.Locale.ROOT).contains(lower))
      val nextRows = rows.replace(filtered)
      copy(rows = nextRows, filter = query)
  end Pane

  final case class State(
      left: Pane,
      right: Pane,
      layer: Layer = Layer.Browse,
      aliases: Map[Entry, String] = Map.empty
  ):
    def pane(side: Side): Pane = if side == Side.Left then left else right
    def labelOf(entry: Entry): String = aliases.getOrElse(entry, entry.label)

    def change(side: Side, next: Pane): State =
      if side == Side.Left then copy(left = next)
      else copy(right = next)

  enum Operation:
    case Inspect(entry: Entry)
    case Toggle(side: Side)
    case SetMarks(side: Side, mark: Mark)
    case OpenRename(side: Side)
    case OpenFilter(side: Side)
    case ClearFilter(side: Side)
    case ShowCopy(side: Side)
    case ShowHelp
    case Jump(side: Side)
    case Quit

  enum Msg:
    case Move(side: Side, rows: Picker[Entry, Entry])
    case ShowMenu(side: Side, group: MenuGroup = MenuGroup.File)
    case Navigate(session: MenuBar.Open[Operation])
    case Run(operation: Operation)
    case EditDraft(draft: Input)
    case CommitDraft(text: String)
    case Close

  import Msg.*
  private val quit = Shortcut(Key.Text('q'), "Quit", Run(Operation.Quit))
  private val menuId = Id("menu")
  private val listId = Id("list")
  private val altFile = Key.alt(ChordKey.Alpha(Letter.F))
  private val altPane = Key.alt(ChordKey.Alpha(Letter.P))
  private val ctrlLeft = Key.ctrl(ChordKey.Left)
  private val ctrlRight = Key.ctrl(ChordKey.Right)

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
      Menu(
        MenuGroup.File.title,
        selected ++ Vector(
          Branch(marks),
          Command("Copy preview (F5)", ShowCopy(side)),
          Command("Rename alias (F6)", OpenRename(side)),
          Command("Filter pane (F7)", OpenFilter(side)),
          Separator,
          Command("Quit", Quit)
        )
      ),
      Menu(
        MenuGroup.Pane.title,
        Vector(
          Command("Project", Jump(Side.Left)),
          Command("Artifacts", Jump(Side.Right)),
          Separator,
          Command("Clear filter (Ctrl+R)", ClearFilter(side)),
          Command("Help (F1)", ShowHelp)
        )
      )
    )
  end commands

  private def pane(entries: Entry*) =
    val items = entries.toVector
    Pane(items, Picker(items)(identity, _.label))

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
      case OpenRename(side) =>
        s.pane(side).rows.current match
          case Some(entry) =>
            Action.Continue(s.copy(layer = Layer.Rename(side, entry, Input(s.labelOf(entry)))))
          case None => Action.Continue(s)
      case OpenFilter(side) =>
        Action.Continue(s.copy(layer = Layer.Filter(side, Input(s.pane(side).filter))))
      case ClearFilter(side) =>
        Action.Continue(s.change(side, s.pane(side).withFilter("", s.labelOf)))
      case ShowCopy(side) =>
        val data = s.pane(side)
        val targets =
          if data.marks.nonEmpty then data.rows.items.filter(data.marks)
          else data.rows.current.toVector
        val summary =
          if targets.isEmpty then "Nothing selected to copy."
          else
            val names = targets.map(s.labelOf).mkString(", ")
            s"Simulated copy (${targets.size}) to ${side.opposite.title}: $names"
        Action.Continue(s.copy(layer = Layer.CopyPreview(side, summary)))
      case ShowHelp => Action.Continue(s.copy(layer = Layer.Help))
      case Jump(side) => Action.Focus(s, Id(side.title))
      case Quit => Action.Exit(s)
    end match
  end execute

  private def update(s: State, m: Msg): Action[State] = (s.layer, m) match
    case (Layer.Browse, Move(side, rows)) =>
      Action.Continue(s.change(side, s.pane(side).copy(rows = rows)))
    case (Layer.Browse, ShowMenu(side, group)) =>
      val bar = commands(s, side)
      val opened = bar.open(group.title).getOrElse(bar.open)
      Action.Continue(s.copy(layer = Layer.Commands(opened)))
    case (Layer.Browse | Layer.Commands(_), Navigate(next)) =>
      Action.Continue(s.copy(layer = Layer.Commands(next)))
    case (Layer.Browse | Layer.Commands(_), Run(op)) =>
      execute(s.copy(layer = Layer.Browse), op)
    case (Layer.Rename(side, entry, _), EditDraft(draft)) =>
      Action.Continue(s.copy(layer = Layer.Rename(side, entry, draft)))
    case (Layer.Rename(side, entry, _), CommitDraft(text)) =>
      val trimmed = text.trim
      val nextAliases =
        if trimmed.isEmpty then s.aliases - entry else s.aliases.updated(entry, trimmed)
      val updated = s.copy(aliases = nextAliases, layer = Layer.Browse)
      val refiltered = updated.pane(side).withFilter(updated.pane(side).filter, updated.labelOf)
      Action.Continue(updated.change(side, refiltered))
    case (Layer.Filter(side, _), EditDraft(draft)) =>
      Action.Continue(s.copy(layer = Layer.Filter(side, draft)))
    case (Layer.Filter(side, _), CommitDraft(text)) =>
      val nextPane = s.pane(side).withFilter(text, s.labelOf)
      Action.Continue(s.change(side, nextPane).copy(layer = Layer.Browse))
    case (_, Close) =>
      Action.Continue(s.copy(layer = Layer.Browse))
    case _ => Action.Continue(s)
  end update

  private def view(s: State): View[Msg] = View.responsive { area =>
    def panel(side: Side): View[Msg] =
      val data = s.pane(side)
      val title = if data.filter.isEmpty then side.title else s"${side.title} [${data.filter}]"
      View
        .responsive { inner =>
          val details = inner.columns.count >= 28 && inner.rows.count >= 3
          def columns(text: Line, info: String) =
            if !details then text
            else
              text
                .pad(Columns(inner.columns.count - Line.plain(info).width.count - 3)) ++
                Line.plain(info + " ", text.tone)
          val items = Kit
            .list[Entry, Entry, Msg](
              listId,
              data.rows,
              e => if data.marks(e) then Mark.Marked else Mark.Clear
            )(
              e => columns(Line.plain(s.labelOf(e), e.tone), e.detail),
              Move(side, _),
              e => Run(Operation.Inspect(e))
            )
            .shortcuts(
              Shortcut(Key.Text(' '), "Mark", Run(Operation.Toggle(side))),
              Shortcut(Key.Text('m'), "Menu", ShowMenu(side)),
              Shortcut(Key.F1, "Help", Run(Operation.ShowHelp)),
              Shortcut(
                Key.F3,
                "View",
                data.rows.current.fold(Close)(e => Run(Operation.Inspect(e)))
              ),
              Shortcut(Key.F5, "Copy", Run(Operation.ShowCopy(side))),
              Shortcut(Key.F6, "Ren", Run(Operation.OpenRename(side))),
              Shortcut(Key.F7, "Filter", Run(Operation.OpenFilter(side))),
              Shortcut(Key.F9, "Menu", ShowMenu(side)),
              Shortcut(Key.F10, "Quit", Run(Operation.Quit)),
              Shortcut(altFile, "File", ShowMenu(side, MenuGroup.File)),
              Shortcut(altPane, "Pane", ShowMenu(side, MenuGroup.Pane)),
              Shortcut(Key.Ctrl(Control.R), "Reset", Run(Operation.ClearFilter(side))),
              Shortcut(ctrlLeft, "Left", Run(Operation.Jump(Side.Left))),
              Shortcut(ctrlRight, "Right", Run(Operation.Jump(Side.Right)))
            )
          if !details then items
          else
            val heading = View
              .canvas(_ =>
                Block(Vector(Line.plain("  ") ++ columns(Line.plain("Name", Tone.Heading), "Info")))
              )
            View.column(heading.height(Rows(1)), items)
        }
        .panel(title)
        .scope(Id(side.title))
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
      case Layer.Inspect(_) | Layer.Help | Layer.CopyPreview(_, _) =>
        Kit.hints(Shortcut(Key.Escape, "Close", ()))
      case Layer.Rename(_, _, _) | Layer.Filter(_, _) =>
        Kit.hints(Shortcut(Key.Enter, "Apply", ()), Shortcut(Key.Escape, "Cancel", ()))
      case Layer.Browse =>
        Kit.hints(
          Shortcut(Key.F1, "Help", ()),
          Shortcut(Key.F3, "View", ()),
          Shortcut(Key.F5, "Copy", ()),
          Shortcut(Key.F6, "Ren", ()),
          Shortcut(Key.F7, "Filter", ()),
          Shortcut(Key.F9, "Menu", ()),
          Shortcut(Key.F10, "Quit", ())
        )
    val content = if area.rows.count < 4 then body else View.column(body, status, hints)
    def sideOf(focused: Option[Id]): Side =
      if focused.exists(_.stripPrefix(Id(Side.Right.title)).isDefined) then Side.Right
      else Side.Left
    def base = Kit.menuBar(focused => commands(s, sideOf(focused)), Navigate.apply)(content)
    s.layer match
      case Layer.Browse => base
      case Layer.Commands(open) =>
        Kit.menuBar(menuId, open)(Navigate.apply, Run.apply, Close)(content)
      case Layer.Inspect(e) =>
        val detail =
          Kit.dialog(
            Id("inspect"),
            "Inspect",
            Block.line(s.labelOf(e) + "   " + e.detail),
            Close,
            Close
          )
        base.overlay(detail, Viewport(Columns(44), Rows(4)))
      case Layer.Help =>
        val helpText = Block(
          Vector(
            Line.plain("F1 Help  F3 View  F5 Copy  F6 Rename  F7 Filter"),
            Line.plain("F9/Alt+F File  Alt+P Pane  Ctrl+Left/Right Switch"),
            Line.plain("Mouse: click rows, menus, backdrop; wheel scrolls")
          )
        )
        base.overlay(
          Kit.dialog(Id("help"), "Shortcuts", helpText, Close, Close),
          Viewport(Columns(54), Rows(6))
        )
      case Layer.CopyPreview(_, summary) =>
        base.overlay(
          Kit.dialog(Id("copy"), "Copy preview", Block.wrap(summary, Columns(46)), Close, Close),
          Viewport(Columns(50), Rows(6))
        )
      case Layer.Rename(_, entry, draft) =>
        val field = Kit.input[Msg](Id("rename"), draft)(EditDraft.apply, CommitDraft.apply, Close)
        base.overlay(
          field.border(s"Rename ${entry.label}"),
          Viewport(Columns(42), Rows(3)),
          Some(Close)
        )
      case Layer.Filter(side, draft) =>
        val field = Kit.input[Msg](Id("filter"), draft)(EditDraft.apply, CommitDraft.apply, Close)
        base.overlay(
          field.border(s"Filter ${side.title}"),
          Viewport(Columns(42), Rows(3)),
          Some(Close)
        )
    end match
  }

  val app: App[State, Msg] = App(
    initial,
    update,
    view,
    _ => true,
    s =>
      Block(Side.values.toVector.flatMap { side =>
        Line.plain(side.title) +: s.pane(side).rows.items.map(e => Line.plain("  " + s.labelOf(e)))
      }),
    (_, key) =>
      key match
        case k if k == quit.key || k == Key.F10 => Some(quit.message)
        case _ => None
    ,
    Theme.midnight
  )
end Panes
