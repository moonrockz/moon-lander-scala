package moonrockz.lander.tui.demo

import kyo.Result
import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}

/** A keyboard tour of real controls. All changes live in the current example. */
object Gallery:
  enum Sample(val title: String, val api: String, val hint: String):
    case Stations extends Sample("Table", "Kit.table", "Up/Down select   Enter inspect")
    case Schedule
        extends Sample("Grid", "Kit.grid", "e edit name   s sort   Space mark   +/- resize")
    case Systems extends Sample("Tree", "Kit.tree", "Left collapse   Right expand   Enter toggle")
    case Transfer
        extends Sample("Progress + log", "Kit.progress + log", "Enter step   Up/Down scroll")
    case Profile extends Sample("Tabs + input", "Kit.tabs + input", "[ ] switch tab   Enter edit")
    case Patch
        extends Sample("Diff viewer", "Kit.viewer", "[ ] jump to hunk   Arrows scroll or pan")
    case Actions extends Sample("Menu", "Kit.menuBar", "Enter open   Arrows browse   Esc back")

    def description: String = this match
      case Stations => "Ground stations   /   Select a row for link details"
      case Schedule => "Downlink plan   /   Edit a name or mark several rows"
      case Systems => "Lander systems   /   Expand a subsystem"
      case Transfer => "Terrain map   /   Step through failure and recovery"
      case Profile => "Flight crew   /   Change the pilot or craft name"
      case Patch => "Config.scala   /   Review the proposed changes"
      case Actions => "Open Gallery for themes or Jump for examples"

    def initial: Example = this match
      case Stations => Example.Report(Station.Goldstone)
      case Schedule => Example.Sheet(schedule)
      case Systems => Example.Nodes(SystemNode.Lander, Set(SystemNode.Lander, SystemNode.Power))
      case Transfer => Example.Download(Stage.Ready, Rows(0))
      case Profile => Example.Form(Field.Pilot, Map.empty)
      case Patch => Example.Diff(Review.File.Config.patch)
      case Actions => Example.Bar
  end Sample

  enum Band:
    case Ka, X, S

  /** The signal is a display label, including units or a missing reading. */
  enum Station(val band: Band, val signal: String, val link: Link):
    case Goldstone extends Station(Band.Ka, "-67 dBm", Link.Online)
    case Canberra extends Station(Band.X, "-81 dBm", Link.Online)
    case Madrid extends Station(Band.Ka, "-90 dBm", Link.Weak)
    case Svalbard extends Station(Band.S, "--", Link.Offline)
    case Malargue extends Station(Band.X, "-72 dBm", Link.Online)
    case NewNorcia extends Station(Band.S, "-87 dBm", Link.Weak)

  enum Link(val ink: Ink):
    case Online extends Link(Ink.Green)
    case Weak extends Link(Ink.Yellow)
    case Offline extends Link(Ink.Red)

  final case class Pass(station: Station, name: PassName)

  object Pass:
    def initial(station: Station): Pass = Pass(station, PassName.fromStation(station))

  enum SystemNode:
    case Lander, Power, Solar, Battery, Navigation, Camera, Radar, Radio

  enum Stage(val label: String, val tone: Tone, val tasks: Vector[Status]):
    case Ready extends Stage("Ready for downlink", Tone.Hint, Vector.fill(3)(Status.Queued))
    case Sending
        extends Stage(
          "Receiving terrain map",
          Tone.Active,
          Vector(Status.Done, Status.Running("map"), Status.Queued)
        )
    case Lost
        extends Stage(
          "Signal lost",
          Tone.Failure,
          Vector(Status.Done, Status.Failed("link"), Status.Queued)
        )
    case Retry
        extends Stage(
          "Link restored, verifying",
          Tone.Active,
          Vector(Status.Done, Status.Done, Status.Running("verify"))
        )
    case Done extends Stage("Map verified", Tone.Success, Vector.fill(3)(Status.Done))

    def next: Stage = Stage.values((ordinal + 1) % Stage.values.length)
  end Stage

  enum Field(val initial: String):
    case Pilot extends Field("Nova")
    case Craft extends Field("Luna")

  enum Example(val sample: Sample):
    case Report(row: Station) extends Example(Sample.Stations)
    case Sheet(grid: Grid[Pass, Station]) extends Example(Sample.Schedule)
    case Nodes(cursor: SystemNode, expanded: Set[SystemNode]) extends Example(Sample.Systems)
    case Download(stage: Stage, offset: Rows) extends Example(Sample.Transfer)
    case Form(field: Field, edits: Map[Field, String]) extends Example(Sample.Profile)
    case Diff(document: Document) extends Example(Sample.Patch)
    case Bar extends Example(Sample.Actions)

  final class Idle private (val example: Example)
  object Idle:
    def from(example: Example): Option[Idle] = example match
      case Example.Sheet(grid) if grid.draft.nonEmpty => None
      case _ => Some(new Idle(example))

  enum Operation:
    case Cycle, Catalogue
    case Visit(sample: Sample)

  enum Screen(val example: Example):
    case Live(current: Example) extends Screen(current)
    case Search(back: Idle, query: Kit.Search) extends Screen(back.example)
    case Inspect(back: Idle, detail: String) extends Screen(back.example)
    case Rename(form: Example.Form, draft: Input) extends Screen(form)
    case Menu(session: MenuBar.Open[Operation]) extends Screen(Example.Bar)

  final case class Palette(label: String, theme: Theme)

  final case class State(screen: Screen, palette: Palette)

  enum Msg:
    case Highlight(sample: Sample)
    case Open(sample: Sample)
    case Change(next: Example)
    case Details(text: String)
    case Filter(query: Kit.Search)
    case Edit(draft: Input)
    case Navigate(session: MenuBar.Open[Operation])
    case Apply(op: Operation)
    case Save, Close, Find, Back, Cycle, Quit

  import Msg.*
  import Screen.{Menu as OpenMenu, *}
  private val catalog = Id("catalog")
  private val preview = Id("preview")
  private val samples = Sample.values.toVector
  private val picker = Picker(samples)(identity, _.title)
  private val commands = samples.map(item => Kit.Command(item.title, Open(item)))
  private val shortcuts = Vector(
    Shortcut(Key.Text('/'), "Find", Find),
    Shortcut(Key.Text('t'), "Theme", Cycle),
    Shortcut(Key.Escape, "List", Back),
    Shortcut(Key.Text('q'), "Quit", Quit)
  )

  private val orbit = Theme.dark.copy(
    borders = TableBorders.rounded,
    table = TableTheme.rounded,
    roles = Map(
      Role.Status -> Style.bold.fg(Ink.Black).bg(Ink.Cyan),
      Role.FocusFrame -> Style.fg(Ink.Cyan),
      Role.FocusTitle -> Style.bold.fg(Ink.Cyan),
      Role.Hotkey -> Style.bold.fg(Ink.Yellow),
      Role.Cursor -> Style.fg(Ink.Black).bg(Ink.Cyan),
      Role.InactiveCursor -> Style.fg(Ink.Cyan).underline
    )
  )

  private def themes(launch: Theme): Vector[Palette] =
    val presets = Vector(
      Palette("Orbit", orbit),
      Palette("Midnight", Theme.midnight),
      Palette("Dark", Theme.dark)
    )
    val first = presets.find(_.theme == launch).getOrElse(Palette("Custom", launch))
    first +: presets.filterNot(_ == first)

  private def update(palettes: Vector[Palette])(s: State, msg: Msg): Action[State] =
    def show(next: Screen) = Action.Continue(s.copy(screen = next))
    def focus(next: Example, id: Id) = Action.Focus(s.copy(screen = Live(next)), id)
    def choose(item: Sample) =
      val current = s.screen.example
      if item == current.sample then current else item.initial
    def cycle =
      val next = palettes((palettes.indexOf(s.palette) + 1) % palettes.size)
      Action.Continue(State(Live(s.screen.example), next))
    (s.screen, msg) match
      case (Live(_), Change(next)) => show(Live(next))
      case (Search(back, _), Filter(query)) => show(Search(back, query))
      case (Search(_, _), Open(item)) => focus(choose(item), preview)
      case (Search(back, _), Close) => show(Live(back.example))
      case (Inspect(back, _), Close) => show(Live(back.example))
      case (Rename(form, _), Edit(draft)) => show(Rename(form, draft))
      case (Rename(form, draft), Save) =>
        show(Live(form.copy(edits = form.edits.updated(form.field, draft.text))))
      case (Rename(form, _), Close) => show(Live(form))
      case (OpenMenu(_), Navigate(session)) => show(OpenMenu(session))
      case (OpenMenu(_), Close) => show(Live(Example.Bar))
      case (OpenMenu(_), Apply(Operation.Visit(item))) => focus(choose(item), preview)
      case (OpenMenu(_), Apply(Operation.Catalogue)) => focus(Example.Bar, catalog)
      case (OpenMenu(_), Apply(Operation.Cycle)) => cycle
      case (Live(example), key) =>
        Idle.from(example).fold[Action[State]](Action.Continue(s)) { back =>
          key match
            case Highlight(item) => show(Live(choose(item)))
            case Open(item) => focus(choose(item), preview)
            case Find => show(Search(back, Kit.Search()))
            case Details(text) => show(Inspect(back, text))
            case Edit(draft) =>
              example match
                case form: Example.Form => show(Rename(form, draft))
                case _ => Action.Continue(s)
            case Navigate(session) if example == Example.Bar => show(OpenMenu(session))
            case Back => focus(example, catalog)
            case Cycle => cycle
            case Quit => Action.Exit(s)
            case _ => Action.Continue(s)
        }
      case _ => Action.Continue(s)
    end match
  end update

  private val stations = Station.values.toVector
  private val columns = Vector(
    Table.Column[Station]("Station", _.toString),
    Table.Column[Station]("Band", _.band.toString, Some(Columns(4))),
    Table.Column[Station]("Signal", _.signal, Some(Columns(7))).align(Alignment.Right),
    Table
      .Column[Station]("Link", _.link.toString, Some(Columns(7)))
      .style(row => Style.fg(row.link.ink))
  )
  private val schedule =
    Grid(stations.map(Pass.initial), (pass: Pass) => pass.station)(
      Grid.Field[Pass]("Name", _.name.value, Columns(14)).editable { (pass, text) =>
        PassName.parse(text) match
          case Result.Success(name) => Right(pass.copy(name = name))
          case Result.Failure(PassName.Blank) => Left("Name required")
          case Result.Panic(error) => throw error
      },
      Grid.Field[Pass]("Band", _.station.band.toString, Columns(6)),
      Grid.Field[Pass]("Signal", _.station.signal, Columns(9)),
      Grid.Field[Pass]("Link", _.station.link.toString, Columns(9))
    ).freeze(Columns(1))
  private val systems =
    import SystemNode.*
    import Tree.*
    Vector(
      branch(Lander)(
        branch(Power)(leaf(Solar), leaf(Battery)),
        branch(Navigation)(leaf(Camera), leaf(Radar)),
        leaf(Radio)
      )
    )
  private val bar =
    import Menu.Item.*
    MenuBar(
      Menu(
        "Gallery",
        Vector(
          Command("Next theme", Operation.Cycle),
          Separator,
          Command("Show catalogue", Operation.Catalogue)
        )
      ),
      Menu("Jump", samples.map(item => Command(item.title, Operation.Visit(item))))
    )

  private def control(screen: Screen): View[Msg] = screen.example match
    case Example.Report(row) =>
      Kit.table[Station, Msg](preview, stations, row, columns)(
        next => Change(Example.Report(next)),
        station => Details(s"$station   ${station.band} band   ${station.signal}   ${station.link}")
      )
    case Example.Sheet(grid) =>
      Kit.grid[Pass, Station, Msg](preview, grid)(
        next => Change(Example.Sheet(next)),
        pass => Details(s"${pass.name.value}   ${pass.station.band} band   ${pass.station.signal}")
      )
    case Example.Nodes(cursor, expanded) =>
      Kit.tree[SystemNode, Msg](preview, systems, expanded, cursor)(
        _.toString,
        node => Change(Example.Nodes(node, expanded)),
        node =>
          Change(Example.Nodes(node, if expanded(node) then expanded - node else expanded + node))
      )
    case Example.Download(stage, offset) =>
      val entries =
        Stage.values.toVector.take(stage.ordinal + 1).map(step => Line.plain(step.label, step.tone))
      val log = Kit
        .log[Msg](preview, entries, offset)(back => Change(Example.Download(stage, back)))
        .shortcuts(Shortcut(Key.Enter, "Step", Change(Example.Download(stage.next, Rows(0)))))
      View.responsive(size =>
        if size.rows.count < 2 then log else View.column(Kit.progress(stage.tasks), log)
      )
    case form: Example.Form =>
      Kit.tabs[Field, Msg](preview, Field.values.toVector, form.field)(
        _.toString,
        tab => Change(form.copy(field = tab)),
        field =>
          val text = form.edits.getOrElse(field, field.initial)
          Kit.button(preview, s"Edit $field   $text", Edit(Input(text)))
      )
    case Example.Diff(doc) => Kit.viewer[Msg](preview, doc)(next => Change(Example.Diff(next)))
    case Example.Bar =>
      val button = Kit.button[Msg](preview, "Open menu", Navigate(bar.open))
      screen match
        case OpenMenu(session) =>
          Kit.menuBar[Operation, Msg](Id("menu"), session)(Navigate.apply, Apply.apply, Close)(
            button
          )
        case _ => Kit.menuBar(bar)(button)
  end control

  private def body(screen: Screen): View[Msg] =
    val item = screen.example.sample
    val list = Kit.list[Sample, Sample, Msg](catalog, picker.select(item))(
      sample => Line.plain(s"${sample.ordinal + 1}  ${sample.title}"),
      next => Highlight(next.current.getOrElse(item)),
      Open.apply
    )
    val demo = View.responsive { size =>
      val content = control(screen)
      val hint = View.text(" " + item.hint, Tone.Active)
      if size.rows.count < 5 then content
      else if size.rows.count >= 13 && size.columns.count > item.description.length then
        View.column(View.text(" " + item.description, Tone.Heading), View.text(""), content, hint)
      else View.column(content, hint)
    }
    Workspace(Vector(list.panel("Components")), demo.panel(item.api), Columns(21))
  end body

  private def view(s: State): View[Msg] = View.responsive { area =>
    val screen = s.screen
    val compact = area.columns.count < 48
    val title = if compact then "Gallery" else "MOON LANDER   /   Component gallery"
    val header = View
      .canvas { size =>
        val badge = s" ${s.palette.label} "
        Block(
          Vector(
            Line.plain(" " + title).pad(Columns(size.columns.count - badge.length)) ++ Line.plain(
              badge
            )
          )
        )
      }
      .height(Rows(1))
      .surface(Role.Status)
    val footer = screen match
      case Search(_, _) => View.text(" Esc cancel   Enter open   Up/Down select", Tone.Hint)
      case Inspect(_, _) => View.text(" Esc close   Enter confirm", Tone.Hint)
      case Live(Example.Sheet(grid)) if grid.draft.nonEmpty =>
        View.text(" Esc cancel   Enter save", Tone.Hint)
      case Rename(_, _) => View.text(" Esc cancel   Enter save", Tone.Hint)
      case OpenMenu(_) => View.text(" Esc back   Enter choose   Arrows navigate", Tone.Hint)
      case Live(_) =>
        if area.columns.count < 60 then View.text(" q Quit  Tab Swap  / Find  t Theme", Tone.Hint)
        else
          Kit.hints(
            (Vector(Shortcut(Key.Tab, "Switch", ()), Shortcut(Key.Enter, "Try", ())) ++ shortcuts)*
          )
    val panes = body(screen)
    val base = if area.rows.count < 5 then panes else View.column(header, panes, footer)
    screen match
      case Search(_, query) =>
        base.overlay(
          Kit.palette[Msg](Id("find"), commands, query)(Filter.apply, Close),
          Viewport(Columns(36), Rows(samples.size + 3))
        )
      case Inspect(_, detail) =>
        base.overlay(
          Kit.dialog(Id("detail"), "Downlink", Block.line(detail), Close, Close),
          Viewport(Columns(48), Rows(4))
        )
      case Rename(form, draft) =>
        val field = Kit.input[Msg](Id("draft"), draft)(Edit.apply, _ => Save, Close)
        base.overlay(field.border(s"Edit ${form.field}"), Viewport(Columns(36), Rows(3)))
      case _ => base
    end match
  }

  def application(launch: Theme): App[State, Msg] =
    val palettes = themes(launch)
    App(
      State(Live(samples.head.initial), palettes.head),
      update(palettes),
      s => view(s).withTheme(s.palette.theme),
      _ => true,
      _ =>
        Block(
          Line.plain("Moon Lander component gallery") +: samples.map(item =>
            Line.plain(s"${item.title} (${item.api})   ${item.hint}")
          )
        ),
      (_, key) =>
        key match
          case Key.Text(n) if n >= '1' && n <= '9' => samples.lift(n - '1').map(Open.apply)
          case _ => shortcuts.find(_.key == key).map(_.message),
      launch
    )
  end application

  val app: App[State, Msg] = application(orbit)
end Gallery
