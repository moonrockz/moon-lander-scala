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

  final case class Pane(rows: Picker[Entry, Entry], marks: Set[Entry] = Set.empty):
    def toggle: Pane = rows.current.fold(this) { e =>
      copy(marks = if marks(e) then marks - e else marks + e)
    }

  final case class State(left: Pane, right: Pane, layer: Layer = Layer.Browse):
    def pane(side: Side): Pane = if side == Side.Left then left else right
    def change(side: Side, next: Pane): State =
      if side == Side.Left then copy(left = next) else copy(right = next)

  enum Msg:
    case Move(side: Side, rows: Picker[Entry, Entry])
    case Toggle(side: Side)
    case Open(entry: Entry)
    case Close, Quit

  import Msg.*
  private val quit = Shortcut(Key.Text('q'), "Quit", Quit)
  private def pane(entries: Entry*) = Pane(Picker(entries.toVector)(identity, _.label))
  private val initial = State(
    pane(Entry.Source, Entry.Docs, Entry.Compile, Entry.Readme, Entry.Config),
    pane(Entry.Output, Entry.Log, Entry.Report, Entry.Package)
  )

  private def update(s: State, m: Msg): Action[State] = (s.layer, m) match
    case (Layer.Browse, Quit) => Action.Exit(s)
    case (Layer.Browse, Move(side, rows)) =>
      Action.Continue(s.change(side, s.pane(side).copy(rows = rows)))
    case (Layer.Browse, Toggle(side)) => Action.Continue(s.change(side, s.pane(side).toggle))
    case (Layer.Browse, Open(entry)) => Action.Continue(s.copy(layer = Layer.Inspect(entry)))
    case (Layer.Inspect(_), Close) => Action.Continue(s.copy(layer = Layer.Browse))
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
                .pad(Columns(area.columns.count - info.length - 3)) ++ Line.plain(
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
              Open.apply
            )
            .shortcuts(Shortcut(Key.Text(' '), "Mark", Toggle(side)))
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
      .text(s" $marked marked   /project: ${s.left.marks.size}   /artifacts: ${s.right.marks.size}")
      .surface(Role.Status)
    val base = if area.rows.count < 4 then body
    else
      View.column(
        View.text(" Moon Lander    File browser    [simulation]").surface(Role.Menu),
        body,
        status,
        Kit.hints(
          Shortcut(Key.Text(' '), "Mark", ()),
          Shortcut(Key.Tab, "Switch", ()),
          Shortcut(Key.Enter, "Inspect", ()),
          quit
        )
      )
    s.layer match
      case Layer.Browse => base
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
    (_, key) => Option.when(key == quit.key)(Quit),
    Theme.midnight
  )
end Panes
