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
    case Layout
        extends Sample("Layout", "View.hstack + vstack", "a justify   w wrap   Up/Down scroll")
    case Scroll extends Sample("Scroll", "Kit.scroll", "Arrows scroll   a axes   b scrollbars")
    case Interact
        extends Sample(
          "Interact",
          "Mouse + chords + scroll",
          "Tab scroll focus   Click/Wheel   F5/Alt+R"
        )
    case Forms
        extends Sample(
          "Forms",
          "Kit form controls",
          "Tab fields   Space toggle   Enter select"
        )
    case Feedback
        extends Sample(
          "Feedback",
          "Cards + toasts + popover",
          "Enter step/toast/popover   Esc close"
        )
    case Editor
        extends Sample(
          "Editor",
          "Kit.textArea + History",
          "Type/Enter   Ctrl+Z/Y undo/redo   Alt+C copy"
        )
    case Fuzzy
        extends Sample(
          "Fuzzy",
          "Kit.fuzzyPalette",
          "Enter open palette   Type initials   Esc close"
        )
    case Virtual
        extends Sample(
          "Virtual",
          "Kit.virtualList",
          "Up/Down/PgDn scroll   f follow   h heights"
        )
    case Syntax
        extends Sample(
          "Syntax",
          "Kit.textArea + Syntax",
          "Type code   Tab mode   Alt+C copy"
        )
    case Debugger
        extends Sample(
          "Debugger",
          "LayoutDebugger + Audit",
          "o overlay   b defect   g golden   m mode"
        )

    def hotkey: Char = this match
      case Stations => '1'
      case Schedule => '2'
      case Systems => '3'
      case Transfer => '4'
      case Profile => '5'
      case Patch => '6'
      case Actions => '7'
      case Layout => '8'
      case Scroll => '9'
      case Interact => '0'
      case Forms => 'f'
      case Feedback => 'p'
      case Editor => 'e'
      case Fuzzy => 'z'
      case Virtual => 'v'
      case Syntax => 'h'
      case Debugger => 'd'

    def description: String = this match
      case Stations => "Ground stations   /   Select a row for link details"
      case Schedule => "Downlink plan   /   Edit a name or mark several rows"
      case Systems => "Lander systems   /   Expand a subsystem"
      case Transfer => "Terrain map   /   Step through failure and recovery"
      case Profile => "Flight crew   /   Change the pilot or craft name"
      case Patch => "Config.scala   /   Review the proposed changes"
      case Actions => "Open Gallery for themes or Jump for examples"
      case Layout => "Multilingual dashboard   /   Unicode cells, bounds and wrapping"
      case Scroll => "Telemetry feed   /   1D and 2D scrolling with scrollbars"
      case Interact => "Interactive scroll   /   Click buttons, wheel scroll, chords and paste"
      case Forms =>
        "Typed forms   /   Text, password, select dropdown, radio, toggle and validation"
      case Feedback =>
        "Chrome & feedback   /   Cards, badges, spinners, alerts, toasts and popovers"
      case Editor =>
        "Multiline editor   /   Word motion, selection, undo/redo and OSC 52 copy"
      case Fuzzy =>
        "Fuzzy palette   /   Unicode subsequence ranking with highlighted matches"
      case Virtual =>
        "100,000-row virtual list   /   O(visible) uniform and variable heights"
      case Syntax =>
        "Pluggable syntax highlighting   /   Tree-sitter, lexical, grammar and semantic"
      case Debugger =>
        "Layout debugger & audits   /   Wireframe overlay, defect injection and golden diff"

    def initial: Example = this match
      case Stations => Example.Report(Station.Goldstone)
      case Schedule => Example.Sheet(schedule)
      case Systems => Example.Nodes(SystemNode.Lander, Set(SystemNode.Lander, SystemNode.Power))
      case Transfer => Example.Download(Stage.Ready, Rows(0))
      case Profile => Example.Form(Field.Pilot, Map.empty)
      case Patch => Example.Diff(Review.File.Config.patch)
      case Actions => Example.Bar
      case Layout => Example.Showcase(Justify.SpaceBetween, Wrap.Word, ScrollState())
      case Scroll => Example.Scroller(ScrollState(), ScrollAxes.Vertical, ScrollbarPolicy.Auto)
      case Interact => Example.Interactive(ScrollState(), HitCount.zero, "Ready 🚀", Activity.Idle)
      case Forms =>
        Example.FormsKit(
          Input("lander-node"),
          Input("s3cr3t"),
          SelectState.Closed(RuntimeOption.Jvm),
          RadioOption.Info,
          ToggleState.On,
          CheckState.Checked,
          ScrollState()
        )
      case Feedback =>
        Example.FeedbackKit(
          SpinnerFrame.zero,
          SpinnerStyle.Dots,
          AlertState.Visible,
          PopoverViewState.Closed,
          ToastStack.empty(),
          ScrollState()
        )
      case Editor =>
        Example.EditorKit(
          EditorState.fromText(
            "feat(tui): add multiline editor\n\nSupports 東京 Unicode, word motion and undo."
          ),
          None,
          ScrollState()
        )
      case Fuzzy =>
        Example.FuzzyKit(
          None,
          "Ready — open the fuzzy command palette",
          ScrollState()
        )
      case Virtual =>
        Example.VirtualKit(
          VirtualListState(
            selected = ItemIndex.parse(99_999),
            anchor = ScrollAnchor.FollowTail
          ),
          VirtualHeightMode.Uniform
        )
      case Syntax =>
        Example.SyntaxKit(
          EditorState.fromText(
            "// 東京 highlight demo 🚀\nfinal case class Probe(id: Int)\ndef launch(p: Probe): String = s\"ok ${p.id}\""
          ),
          SyntaxMode.TreeSitterOrLexical
        )
      case Debugger =>
        Example.DebuggerKit(
          Playground.OverlayMode.Enabled,
          Playground.DefectMode.Clean,
          GoldenMode.Styled,
          None
        )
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

  final class HitCount private (val value: Int):
    def increment: HitCount = if value == Int.MaxValue then this else new HitCount(value + 1)
    def reset: HitCount = HitCount.zero

    override def equals(other: Any): Boolean = other match
      case that: HitCount => value == that.value
      case _ => false

    override def hashCode(): Int = value.hashCode()
    override def toString: String = value.toString

  object HitCount:
    val zero: HitCount = new HitCount(0)

  enum Activity(val label: String):
    case Idle extends Activity("idle")
    case F5Pulse extends Activity("F5 pulse")
    case AltRReset extends Activity("Alt+R reset")
    case ClickedPulse extends Activity("clicked pulse")
    case NoteSaved extends Activity("note saved")
    case RelayTokyo extends Activity("東京基地")
    case RelayMadrid extends Activity("Estación")
    case BottomReached extends Activity("bottom reached")
    case Scrolled(offset: Rows) extends Activity(s"scroll y=${offset.count}")

  enum RuntimeOption(val label: String):
    case Jvm extends RuntimeOption("JVM 25")
    case Js extends RuntimeOption("Scala.js")
    case Native extends RuntimeOption("Scala Native")

  enum RadioOption(val label: String):
    case Debug extends RadioOption("Debug")
    case Info extends RadioOption("Info")
    case Warn extends RadioOption("Warn")

  enum AlertState:
    case Visible, Dismissed

  enum PopoverViewState:
    case Closed, Open

  enum VirtualHeightMode(val label: String):
    case Uniform extends VirtualHeightMode("Uniform 100k")
    case Variable extends VirtualHeightMode("Variable 2k")

    def toggle: VirtualHeightMode = this match
      case Uniform => Variable
      case Variable => Uniform

  enum SyntaxMode(val label: String):
    case TreeSitterOrLexical extends SyntaxMode("Tree-sitter / Lexical")
    case GrammarLogfmt extends SyntaxMode("Grammar (Logfmt)")
    case SemanticOverlay extends SyntaxMode("Semantic Overlay")
    case Plain extends SyntaxMode("Plain")

    def next: SyntaxMode = SyntaxMode.values((ordinal + 1) % SyntaxMode.values.length)

  enum Example(val sample: Sample):
    case Report(row: Station) extends Example(Sample.Stations)
    case Sheet(grid: Grid[Pass, Station]) extends Example(Sample.Schedule)
    case Nodes(cursor: SystemNode, expanded: Set[SystemNode]) extends Example(Sample.Systems)
    case Download(stage: Stage, offset: Rows) extends Example(Sample.Transfer)
    case Form(field: Field, edits: Map[Field, String]) extends Example(Sample.Profile)
    case Diff(document: Document) extends Example(Sample.Patch)
    case Bar extends Example(Sample.Actions)
    case Showcase(justify: Justify, wrap: Wrap, scroll: ScrollState) extends Example(Sample.Layout)
    case Scroller(scroll: ScrollState, axes: ScrollAxes, bars: ScrollbarPolicy)
        extends Example(Sample.Scroll)
    case Interactive(scroll: ScrollState, hits: HitCount, note: String, lastEvent: Activity)
        extends Example(Sample.Interact)
    case FormsKit(
        name: Input,
        secret: Input,
        runtime: SelectState[RuntimeOption],
        level: RadioOption,
        jsonLogs: ToggleState,
        verifyTls: CheckState,
        scroll: ScrollState
    ) extends Example(Sample.Forms)
    case FeedbackKit(
        frame: SpinnerFrame,
        style: SpinnerStyle,
        alert: AlertState,
        popover: PopoverViewState,
        toasts: ToastStack,
        scroll: ScrollState
    ) extends Example(Sample.Feedback)
    case EditorKit(
        editor: EditorState,
        lastCopy: Option[ClipboardText],
        scroll: ScrollState
    ) extends Example(Sample.Editor)
    case FuzzyKit(
        palette: Option[Kit.Search],
        lastChosen: String,
        scroll: ScrollState
    ) extends Example(Sample.Fuzzy)
    case VirtualKit(
        list: VirtualListState,
        heightsMode: VirtualHeightMode
    ) extends Example(Sample.Virtual)
    case SyntaxKit(
        editor: EditorState,
        mode: SyntaxMode
    ) extends Example(Sample.Syntax)
    case DebuggerKit(
        overlay: Playground.OverlayMode,
        defect: Playground.DefectMode,
        goldenMode: GoldenMode,
        baseline: Option[GoldenFrame]
    ) extends Example(Sample.Debugger)
  end Example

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
    case EditNote(state: Example.Interactive, draft: Input) extends Screen(state)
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
    case CopyText(next: Example, text: ClipboardText)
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
      case (Live(_), CopyText(next, clip)) =>
        Action.Copy(s.copy(screen = Live(next)), clip)
      case (Search(back, _), Filter(query)) => show(Search(back, query))
      case (Search(_, _), Open(item)) => focus(choose(item), preview)
      case (Search(back, _), Close) => show(Live(back.example))
      case (Inspect(back, _), Close) => show(Live(back.example))
      case (Rename(form, _), Edit(draft)) => show(Rename(form, draft))
      case (Rename(form, draft), Save) =>
        show(Live(form.copy(edits = form.edits.updated(form.field, draft.text))))
      case (Rename(form, _), Close) => show(Live(form))
      case (EditNote(cur, _), Edit(draft)) => show(EditNote(cur, draft))
      case (EditNote(cur, draft), Save) =>
        show(Live(cur.copy(note = draft.text, lastEvent = Activity.NoteSaved)))
      case (EditNote(cur, _), Close) => show(Live(cur))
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
                case inter: Example.Interactive => show(EditNote(inter, draft))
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

  private val virtualUniformHeights: HeightIndex =
    HeightIndex.uniform(ItemCount.parse(100_000).get, PositiveRows.one)

  private val virtualVariableHeights: HeightIndex =
    val one = PositiveRows.one
    val two = PositiveRows.parse(2).get
    HeightIndex.variable(Vector.tabulate(2_000)(i => if i % 4 == 0 then two else one))

  private val gallerySemanticOverlay: SyntaxHighlighter =
    val spans = Vector(
      for
        line <- LineIndex.parse(1)
        s <- ClusterOffset.parse(17)
        e <- ClusterOffset.parse(22)
        sp <- TokenSpan.parse(s, e, SyntaxToken.Attribute)
      yield SemanticSpan(line, sp)
    ).flatten
    SemanticHighlighter(LanguageId.scala, spans)

  private def control(screen: Screen, treeSitter: Option[SyntaxHighlighter]): View[Msg] =
    screen.example match
      case Example.Report(row) =>
        Kit.table[Station, Msg](preview, stations, row, columns)(
          next => Change(Example.Report(next)),
          station =>
            Details(s"$station   ${station.band} band   ${station.signal}   ${station.link}")
        )
      case Example.Sheet(grid) =>
        Kit.grid[Pass, Station, Msg](preview, grid)(
          next => Change(Example.Sheet(next)),
          pass =>
            Details(s"${pass.name.value}   ${pass.station.band} band   ${pass.station.signal}")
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
          Stage.values.toVector
            .take(stage.ordinal + 1)
            .map(step => Line.plain(step.label, step.tone))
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
          case _ => Kit.menuBar(bar, Navigate.apply)(button)
      case Example.Showcase(justify, wrap, scroll) =>
        val nextJustify = Justify.values((justify.ordinal + 1) % Justify.values.length)
        val nextWrap = Wrap.values((wrap.ordinal + 1) % Wrap.values.length)
        val p38 = Percent.parse(38).fold(sys.error, identity)
        val badges = View
          .hstack(gap = Columns(1), justify = justify)(
            View.styled(" 東京基地 ", Style.bold.fg(Ink.Black).bg(Ink.Cyan)).fitWidth,
            View.styled(" Estación ", Style.bold.fg(Ink.Black).bg(Ink.Yellow)).fitWidth,
            View.styled(" 🚀 LIVE ", Style.bold.fg(Ink.Black).bg(Ink.Green)).fitWidth
          )
          .fitHeight
        val briefing = View
          .paragraph(
            "Uplink nominal across 東京基地, Estación Madrid and Cafe\u0301 relay.\nWide CJK glyphs, combining accents and 🚀 emoji wrap cleanly by display width.",
            wrap
          )
          .pad(Insets.symmetric(horizontal = Columns(1)))
          .border("東京 — Résumé")
        val metrics = View
          .vstack()(
            View
              .hstack()(
                View.text("Justify", Tone.Hint).fitWidth,
                View.spacer,
                View.text(justify.toString, Tone.Active).fitWidth
              )
              .fitHeight,
            View
              .hstack()(
                View.text("Wrap", Tone.Hint).fitWidth,
                View.spacer,
                View.text(wrap.toString, Tone.Success).fitWidth
              )
              .fitHeight,
            View
              .hstack()(
                View.text("Flags", Tone.Hint).fitWidth,
                View.spacer,
                View.text("\ud83c\uddef\ud83c\uddf5 \ud83c\uddea\ud83c\uddf8").fitWidth
              )
              .fitHeight,
            View
              .hstack()(
                View.text("Unicode", Tone.Hint).fitWidth,
                View.spacer,
                View.text("18.0.0", Tone.Heading).fitWidth
              )
              .fitHeight
          )
          .pad(Insets.symmetric(horizontal = Columns(1)))
          .border("Metrics")
          .fitHeight
        val cards = View.responsive { area =>
          if area.columns.count >= 44 then
            View
              .hstack(gap = Columns(1))(
                briefing.fillWidth(Weight.two).minWidth(Columns(18)),
                metrics.percentWidth(p38).minWidth(Columns(16))
              )
              .fitHeight
          else View.vstack(gap = Rows(1))(briefing.fitHeight, metrics.fitHeight).fitHeight
        }
        val dashboard = View.vstack(gap = Rows(1))(badges, cards)
        Kit
          .scroll(preview, scroll, ScrollAxes.Vertical, ScrollbarPolicy.Auto)(dashboard)(next =>
            Change(Example.Showcase(justify, wrap, next))
          )
          .shortcuts(
            Shortcut(Key.Text('a'), "Justify", Change(Example.Showcase(nextJustify, wrap, scroll))),
            Shortcut(Key.Text('w'), "Wrap", Change(Example.Showcase(justify, nextWrap, scroll)))
          )
      case Example.Scroller(scroll, axes, bars) =>
        val nextAxes = ScrollAxes.values((axes.ordinal + 1) % ScrollAxes.values.length)
        val nextBars = ScrollbarPolicy.values((bars.ordinal + 1) % ScrollbarPolicy.values.length)
        val statusRow = View
          .hstack(gap = Columns(2))(
            View.text(s"Axes: $axes", Tone.Active).fitWidth,
            View.text(s"Bars: $bars", Tone.Success).fitWidth,
            View
              .text(s"Offset: (${scroll.offset.x.count}, ${scroll.offset.y.count})", Tone.Hint)
              .fitWidth
          )
          .fitHeight
        val telemetryRows = Vector(
          ("東京基地", "Ka-26GHz", "-64 dBm", "🚀 Nominal — orbital relay synchronized"),
          ("Estación Madrid", "Ka-26GHz", "-71 dBm", "✓ Locked — downlink buffer 94%"),
          ("Canberra DSN", "X-8GHz", "-78 dBm", "✓ Locked — carrier tracking steady"),
          ("Svalbard SvalSat", "S-2GHz", "-85 dBm", "⚠ Polar pass — high elevation handoff"),
          ("Résumé Relay", "X-8GHz", "-69 dBm", "✓ Cafe\u0301 checksum verified"),
          ("宇宙センター", "Ka-26GHz", "-66 dBm", "🛰️ Telemetry frame 4096 archived")
        )
        val telemetryTable = Table(
          telemetryRows,
          Vector(
            Table.Column[(String, String, String, String)]("Station", _._1),
            Table.Column[(String, String, String, String)]("Band", _._2),
            Table.Column[(String, String, String, String)]("Signal", _._3).align(Alignment.Right),
            Table.Column[(String, String, String, String)]("Notes", _._4)
          )
        ).withTheme(TableTheme.rounded)
        val logLines = Vector(
          "00:01  東京基地 acquired Ka-band carrier (-64 dBm)",
          "00:02  Estación Madrid synchronized frame clock",
          "00:03  Verified Cafe\u0301 checksum across 3 shards",
          "00:04  🚀 Telemetry burst 4096 received cleanly",
          "00:05  宇宙センター confirmed archive replication",
          "00:06  Svalbard polar handoff scheduled in 120s",
          "00:07  All ground stations within thermal bounds",
          "00:08  Mission briefing ready for operator review"
        ).map(text => View.text(text))
        val content = View.vstack(gap = Rows(1))(
          View.paragraph(
            "Scroll composed multilingual views along vertical, horizontal or both axes. Press a to switch axes and b to cycle scrollbar policy.",
            Wrap.Word,
            Tone.Hint
          ),
          View.block(telemetryTable.render(Viewport(Columns(78), Rows(12)))),
          View.vstack()(logLines*).fitHeight
        )
        val scroller = Kit
          .scroll(preview, scroll, axes, bars)(content)(next =>
            Change(Example.Scroller(next, axes, bars))
          )
          .shortcuts(
            Shortcut(
              Key.Text('a'),
              "Axes",
              Change(Example.Scroller(scroll.forAxes(nextAxes), nextAxes, bars))
            ),
            Shortcut(Key.Text('b'), "Bars", Change(Example.Scroller(scroll, axes, nextBars)))
          )
        View.responsive(size =>
          if size.rows.count < 3 then scroller else View.vstack()(statusRow, scroller)
        )
      case inter @ Example.Interactive(scroll, hits, note, lastEvent) =>
        val altReset = Key.alt(ChordKey.Alpha(Letter.R))
        val statusRow = View
          .hstack(gap = Columns(2))(
            View.text(s"Hits: ${hits.value}", Tone.Active).fitWidth,
            View.text(s"Note: $note", Tone.Success).fitWidth,
            View.text(s"Last: ${lastEvent.label}", Tone.Hint).fitWidth
          )
          .fitHeight
        val chordShortcuts = Vector(
          Shortcut(
            Key.F5,
            "Pulse",
            Change(inter.copy(hits = hits.increment, lastEvent = Activity.F5Pulse))
          ),
          Shortcut(
            altReset,
            "Reset",
            Change(inter.copy(hits = hits.reset, lastEvent = Activity.AltRReset))
          )
        )
        def actionBtn(id: Id, label: String, msg: Msg): View[Msg] =
          Kit.button(id, label, msg).shortcuts(chordShortcuts*)
        val items = View.vstack(gap = Rows(1))(
          View.paragraph(
            "Tab through scrolled controls to trigger focus-driven scrolling, click buttons or drag the scrollbar, press F5 or Alt+R for chords, or edit the note with paste and emoji.",
            Wrap.Word,
            Tone.Hint
          ),
          actionBtn(
            Id("pulse"),
            s"Pulse action (${hits.value})",
            Change(inter.copy(hits = hits.increment, lastEvent = Activity.ClickedPulse))
          ),
          actionBtn(Id("note"), s"Edit note: $note", Edit(Input(note))),
          actionBtn(
            Id("modal"),
            "Open backdrop dialog",
            Details(s"Hits: ${hits.value}   Note: $note   (click outside or Esc)")
          ),
          actionBtn(
            Id("relay-a"),
            "東京基地 relay check",
            Change(inter.copy(hits = hits.increment, lastEvent = Activity.RelayTokyo))
          ),
          actionBtn(
            Id("relay-b"),
            "Estación Madrid sync",
            Change(inter.copy(hits = hits.increment, lastEvent = Activity.RelayMadrid))
          ),
          actionBtn(
            Id("bottom"),
            "Bottom command (auto-scroll)",
            Change(inter.copy(hits = hits.increment, lastEvent = Activity.BottomReached))
          )
        )
        val scroller = Kit
          .scroll(Id("scroll"), scroll, ScrollAxes.Vertical, ScrollbarPolicy.Always)(items)(next =>
            Change(inter.copy(scroll = next, lastEvent = Activity.Scrolled(next.offset.y)))
          )
          .scope(preview)
        View.responsive(size =>
          if size.rows.count < 3 then scroller else View.vstack()(statusRow, scroller)
        )
      case fk @ Example.FormsKit(name, secret, runtime, level, jsonLogs, verifyTls, scroll) =>
        val nameErr = Option.when(name.text.trim.isEmpty)("Service name required")
        val secretErr = Option.when(secret.size < 4)("Require 4+ characters")
        val issues =
          nameErr
            .flatMap(e => ValidationIssue.parse(Some(preview / Id("name")), "Service", e))
            .toVector ++
            secretErr
              .flatMap(e => ValidationIssue.parse(Some(preview / Id("secret")), "Token", e))
              .toVector
        val formBody = View.vstack(gap = Rows(1))(
          Kit.validationSummary(issues),
          Kit.field(
            "Service",
            Kit.textField(Id("name"), name, "lander-node")(n => Change(fk.copy(name = n))),
            nameErr.fold[FieldNote](FieldNote.None)(FieldNote.Error.apply)
          ),
          Kit.field(
            "Token",
            Kit.passwordField(Id("secret"), secret, "secret")(n => Change(fk.copy(secret = n))),
            secretErr.fold[FieldNote](FieldNote.None)(FieldNote.Error.apply)
          ),
          Kit.field(
            "Target",
            Kit.select(Id("target"), RuntimeOption.values.toVector, runtime)(
              _.label,
              next => Change(fk.copy(runtime = next))
            )
          ),
          Kit.field(
            "Level",
            Kit.radioGroup(Id("level"), RadioOption.values.toVector, level, Orientation.Horizontal)(
              _.label,
              next => Change(fk.copy(level = next))
            )
          ),
          Kit.toggle(Id("json"), "JSONL logs", jsonLogs)(next => Change(fk.copy(jsonLogs = next))),
          Kit.checkbox(Id("tls"), "Verify TLS", verifyTls)(next =>
            Change(fk.copy(verifyTls = next))
          )
        )
        Kit
          .scroll(Id("forms-scroll"), scroll)(formBody)(next => Change(fk.copy(scroll = next)))
          .scope(preview)
      case fb @ Example.FeedbackKit(frame, style, alert, popover, toasts, scroll) =>
        val nextStyle = SpinnerStyle.values((style.ordinal + 1) % SpinnerStyle.values.length)
        val badges = View
          .hstack(gap = Columns(1))(
            Kit.badge("INFO", Severity.Info),
            Kit.badge("OK", Severity.Success),
            Kit.badge("WARN", Severity.Warning),
            Kit.badge("ERR", Severity.Error)
          )
          .fitHeight
        val stepButton = Kit
          .button(Id("step"), "Step spinner", Change(fb.copy(frame = frame.next)))
          .fitWidth
        val spinnerLabel = Kit.spinner(frame, s"${style} frame ${frame.step}", style)
        val spinnerRow = View.responsive { area =>
          if area.columns.count >= 28 then
            View.hstack(gap = Columns(2))(spinnerLabel, stepButton).fitHeight
          else View.vstack()(spinnerLabel, stepButton).fitHeight
        }.fitHeight
        val styleButton = Kit
          .button(
            Id("style"),
            s"Style: $style",
            Change(fb.copy(style = nextStyle, frame = frame.next))
          )
          .fitWidth
        val toastButton = Kit
          .button(
            Id("toast"),
            "Push toast",
            Change(
              fb.copy(
                toasts = toasts.push(Severity.Success, "Notification", "Click toast to dismiss")._1
              )
            )
          )
          .fitWidth
        val popButton = Kit
          .button(Id("pop"), "Popover", Change(fb.copy(popover = PopoverViewState.Open)))
          .anchor(Id("pop"))
          .fitWidth
        val controls = View.responsive { area =>
          if area.columns.count >= 36 then
            View.hstack(gap = Columns(1))(styleButton, toastButton, popButton).fitHeight
          else View.vstack()(styleButton, toastButton, popButton).fitHeight
        }.fitHeight
        val alertBlock: Vector[View[Msg]] = alert match
          case AlertState.Visible =>
            Vector(
              Kit
                .alert(
                  Id("alert"),
                  Severity.Warning,
                  "Simulated feedback",
                  "Dismiss this banner or push a toast.",
                  Change(fb.copy(alert = AlertState.Dismissed))
                )
                .fitHeight
            )
          case AlertState.Dismissed => Vector.empty
        val card = Kit
          .card(Some("Component kit"), Some(Line.plain(s" ${toasts.size} toasts ", Tone.Heading)))(
            View.vstack(gap = Rows(1))(
              (Vector(badges, Kit.divider(Some("Indicators")), spinnerRow, controls) ++ alertBlock)*
            )
          )
          .fitHeight
        val scrolledCard =
          Kit.scroll(Id("fb-scroll"), scroll)(card)(next => Change(fb.copy(scroll = next)))
        val status = Kit.statusBar(
          left = Vector(Line.plain(" Feedback")),
          center = Vector(Line.plain(s"Style: $style")),
          right = Vector(Line.plain(s"Toasts: ${toasts.size} "))
        )
        val basePanel = View.responsive(size =>
          if size.rows.count < 4 then scrolledCard
          else View.vstack()(scrolledCard, status)
        )
        val withPop = popover match
          case PopoverViewState.Closed => basePanel
          case PopoverViewState.Open =>
            basePanel.popover(
              Id("pop"),
              Kit.dialog(
                Id("pop-dlg"),
                "Anchored popover",
                Block.line("Click outside or Esc to close"),
                Change(fb.copy(popover = PopoverViewState.Closed)),
                Change(fb.copy(popover = PopoverViewState.Closed))
              ),
              Viewport(Columns(34), Rows(4)),
              Placement.BelowStart,
              Some(Change(fb.copy(popover = PopoverViewState.Closed))),
              PopoverGap.one
            )
        withPop.scope(preview)
      case ek @ Example.EditorKit(editor, lastCopy, scroll) =>
        val edControl = Kit.textArea(
          Id("area"),
          editor,
          placeholder = "Write multiline notes...",
          lineNumbers = LineNumbers.Shown,
          tabPolicy = TabPolicy.FocusTraversal
        ) {
          case EditorEvent.Change(next) => Change(ek.copy(editor = next))
          case EditorEvent.Copy(clip) => CopyText(ek.copy(lastCopy = Some(clip)), clip)
          case EditorEvent.Cut(next, clip) =>
            CopyText(ek.copy(editor = next, lastCopy = Some(clip)), clip)
        }
        val meta = View
          .hstack(gap = Columns(1))(
            Kit.badge(s"Undo ${editor.undoCount}", Severity.Info),
            Kit.badge(s"Redo ${editor.redoCount}", Severity.Info),
            Kit.badge(
              lastCopy.fold("No copy")(c => s"Copied ${c.utf8Bytes}B"),
              lastCopy.fold(Severity.Warning)(_ => Severity.Success)
            )
          )
          .fitHeight
        val actions = View
          .hstack(gap = Columns(1))(
            Kit.button(Id("undo"), "Undo", Change(ek.copy(editor = editor.undo))).fitWidth,
            Kit.button(Id("redo"), "Redo", Change(ek.copy(editor = editor.redo))).fitWidth,
            Kit
              .button(
                Id("copy-all"),
                "Copy all", {
                  val clip = ClipboardText.fromRaw(editor.text)
                  CopyText(ek.copy(lastCopy = Some(clip)), clip)
                }
              )
              .fitWidth
          )
          .fitHeight
        val content = View.vstack(gap = Rows(1))(meta, edControl.minHeight(Rows(5)), actions)
        Kit
          .scroll(Id("ed-scroll"), scroll)(content)(sc => Change(ek.copy(scroll = sc)))
          .scope(preview)
      case fk @ Example.FuzzyKit(palette, lastChosen, scroll) =>
        val sampleItems = Vector(
          Kit.PaletteItem("Commit staged changes", "Commit staged changes", Some("Ctrl+Enter")),
          Kit.PaletteItem("Copy commit message", "Copy commit message", Some("Alt+C")),
          Kit.PaletteItem("Format Scala sources", "Format Scala sources", Some("mise format")),
          Kit.PaletteItem("Run Strict verification", "Run Strict verification", Some("mise check")),
          Kit.PaletteItem("Switch theme to Midnight", "Switch theme to Midnight", Some("Theme")),
          Kit
            .PaletteItem("Open Estación Madrid relay", "Open Estación Madrid relay", Some("Relay")),
          Kit.PaletteItem("Inspect 東京基地 telemetry", "Inspect 東京基地 telemetry", Some("CJK")),
          Kit.PaletteItem(
            "Inspect Cafe\u0301 checksum",
            "Inspect Cafe\u0301 checksum",
            Some("Unicode")
          )
        )
        val openBtn = Kit
          .button(
            Id("open-fuzzy"),
            "Open fuzzy palette",
            Change(fk.copy(palette = Some(Kit.Search())))
          )
          .fitWidth
        val card = Kit
          .card(Some("Fuzzy Command Search"), Some(Line.plain(" DP ", Tone.Success)))(
            View.vstack(gap = Rows(1))(
              View.paragraph(
                "Try typing initials like 'csc', 'fms', 'café' or '東京' to see ranked fuzzy matches with highlighted clusters.",
                Wrap.Word,
                Tone.Hint
              ),
              View.line(
                Line.plain("Last command: ", Tone.Hint) ++ Line.plain(lastChosen, Tone.Active)
              ),
              openBtn
            )
          )
          .fitHeight
        val base =
          Kit
            .scroll(Id("fz-scroll"), scroll)(card)(sc => Change(fk.copy(scroll = sc)))
            .scope(preview)
        palette match
          case None => base
          case Some(q) =>
            base.overlay(
              Kit.fuzzyPalette(
                Id("fuzzy-pal"),
                sampleItems.map(i =>
                  i.copy(message = Change(fk.copy(palette = None, lastChosen = i.message)))
                ),
                q
              )(
                next => Change(fk.copy(palette = Some(next))),
                Change(fk.copy(palette = None))
              ),
              Viewport(Columns(52), Rows(11)),
              Some(Change(fk.copy(palette = None)))
            )
        end match
      case vk @ Example.VirtualKit(list, heightsMode) =>
        val heights = heightsMode match
          case VirtualHeightMode.Uniform => virtualUniformHeights
          case VirtualHeightMode.Variable => virtualVariableHeights
        val anchorLabel = list.anchor match
          case ScrollAnchor.FollowTail => "FollowTail"
          case ScrollAnchor.Top(_) => "Pinned"
        def switchedHeightsMsg: Msg =
          val nextMode = heightsMode.toggle
          val nextHeights = nextMode match
            case VirtualHeightMode.Uniform => virtualUniformHeights
            case VirtualHeightMode.Variable => virtualVariableHeights
          val nextList = list.anchor match
            case ScrollAnchor.FollowTail => VirtualListState().followTail(nextHeights)
            case ScrollAnchor.Top(_) =>
              VirtualListState(selected = ItemIndex.parse(0), anchor = ScrollAnchor.Top(Rows(0)))
          Change(Example.VirtualKit(nextList, nextMode))
        View
          .responsive { size =>
            val listRows = Rows(if size.rows.count < 3 then size.rows.count.max(1)
            else (size.rows.count - 1).max(1))
            val toggleFollowMsg = Change(vk.copy(list = list.toggleAnchor(heights, listRows)))
            val vlist = Kit
              .virtualList[Msg](Id("vlist"), list, heights) { (idx, width, sel) =>
                heightsMode match
                  case VirtualHeightMode.Uniform =>
                    Block(Vector(Explorer.rowLine(idx, sel, width)))
                  case VirtualHeightMode.Variable =>
                    val first = Explorer.rowLine(idx, sel, width)
                    if heights.heightOf(idx).value == 2 then
                      val detail = Line
                        .plain(s"    detail: shard-${idx.index % 8} height=2 rows", Tone.Hint)
                        .truncate(width, Overflow.Ellipsis())
                      Block(Vector(first, detail))
                    else Block(Vector(first))
              }(
                onState = next => Change(vk.copy(list = next)),
                onActivate = Some(idx => Details(s"Row #${idx.index + 1} (${heightsMode.label})"))
              )
              .shortcuts(
                Shortcut(Key.Text('f'), "Follow", toggleFollowMsg),
                Shortcut(Key.Text('h'), "Heights", switchedHeightsMsg)
              )
            val bar = View
              .hstack(gap = Columns(1))(
                Kit.badge(s"${heights.count.value} rows", Severity.Info),
                Kit.badge(heightsMode.label, Severity.Success),
                Kit.button(Id("v-follow"), s"Anchor: $anchorLabel", toggleFollowMsg).fitWidth,
                Kit
                  .button(Id("v-heights"), s"Heights: ${heightsMode.label}", switchedHeightsMsg)
                  .fitWidth
              )
              .fitHeight
            if size.rows.count < 3 then vlist else View.vstack()(vlist, bar)
          }
          .scope(preview)
      case sk @ Example.SyntaxKit(editor, mode) =>
        val (hlOpt, tag) = mode match
          case SyntaxMode.TreeSitterOrLexical =>
            treeSitter match
              case Some(ts) =>
                (
                  Some(SyntaxHighlighter.withFallback(ts, LexicalHighlighter.scala)),
                  "Tree-sitter AST"
                )
              case None =>
                (Some(LexicalHighlighter.scala), "Lexical Scala")
          case SyntaxMode.GrammarLogfmt =>
            (Some(GrammarHighlighter.logfmt), "Grammar Logfmt")
          case SyntaxMode.SemanticOverlay =>
            (
              Some(SyntaxHighlighter.compose(LexicalHighlighter.scala, gallerySemanticOverlay)),
              "Lexical + Semantic"
            )
          case SyntaxMode.Plain =>
            (None, "Plain")
        val modeBtn = Kit
          .button(
            Id("syntax-mode"),
            s"Engine: $tag",
            Change(sk.copy(mode = mode.next))
          )
          .fitWidth
        val headerRow = View
          .hstack(gap = Columns(1))(
            Kit.badge(tag, Severity.Info),
            modeBtn
          )
          .fitHeight
        val area = Kit.textArea[Msg](
          Id("syntax-area"),
          editor,
          placeholder = "Edit highlighted code...",
          lineNumbers = LineNumbers.Shown,
          tabPolicy = TabPolicy.FocusTraversal,
          highlighter = hlOpt
        ) {
          case EditorEvent.Change(next) => Change(sk.copy(editor = next))
          case EditorEvent.Copy(clip) => CopyText(sk, clip)
          case EditorEvent.Cut(next, clip) => CopyText(sk.copy(editor = next), clip)
        }
        View
          .responsive(size => if size.rows.count < 3 then area else View.vstack()(area, headerRow))
          .scope(preview)
      case dbg @ Example.DebuggerKit(overlay, defect, goldenMode, baseline) =>
        View
          .responsive { size =>
            View.themed { theme =>
              val stageH = Rows((size.rows.count - 2).max(1))
              val stageVp = Viewport(Columns(size.columns.count.min(54)), stageH)
              val mounted =
                TestApp(
                  Playground.targetApp(Playground.TargetPreset.DashboardGrid, defect, theme),
                  stageVp
                )
              val tree = mounted.inspect
              val report = mounted.audit
              val currentGolden = GoldenFrame.capture(mounted.snapshot, goldenMode)
              val rendered = overlay match
                case Playground.OverlayMode.Disabled => mounted.snapshot
                case Playground.OverlayMode.Enabled =>
                  LayoutDebugger.annotate(
                    mounted.snapshot,
                    tree,
                    theme,
                    DebugOverlayOptions(highlightFindings = report.findings)
                  )
              val goldenLabel = baseline match
                case None => "Golden: none (g)"
                case Some(b) =>
                  if Golden.compare(b, currentGolden).isMatch then "Golden: Match"
                  else "Golden: Diff!"
              val nextMode = goldenMode match
                case GoldenMode.PlainText => GoldenMode.Styled
                case GoldenMode.Styled => GoldenMode.PlainText
              val stage = View
                .clickableControl(Id("dbg-stage"))(
                  handle = {
                    case Key.Text('o') | Key.Enter | Key.Text(' ') =>
                      Some(Change(dbg.copy(overlay = overlay.toggle)))
                    case Key.Text('b') =>
                      Some(Change(dbg.copy(defect = defect.toggle)))
                    case Key.Text('g') =>
                      Some(Change(dbg.copy(baseline = Some(currentGolden))))
                    case Key.Text('m') =>
                      Some(Change(dbg.copy(goldenMode = nextMode)))
                    case _ => None
                  },
                  onMouse = (ev, _) =>
                    ev.action match
                      case MouseAction.Press(MouseButton.Left) =>
                        Some(Change(dbg.copy(overlay = overlay.toggle)))
                      case _ => None
                )((sz, _) => rendered.frame.fit(sz))
                .shortcuts(
                  Shortcut(Key.Text('o'), "Overlay", Change(dbg.copy(overlay = overlay.toggle))),
                  Shortcut(Key.Text('b'), "Defect", Change(dbg.copy(defect = defect.toggle))),
                  Shortcut(
                    Key.Text('g'),
                    "Golden",
                    Change(dbg.copy(baseline = Some(currentGolden)))
                  ),
                  Shortcut(Key.Text('m'), "Mode", Change(dbg.copy(goldenMode = nextMode)))
                )
              if size.rows.count < 3 then stage
              else
                val auditStatus =
                  if report.isClean then s"Audit: Clean (${tree.flatten.size} nodes)"
                  else s"Audit: ${report.errors.size} err(s)"
                val statusRow = View
                  .hstack(gap = Columns(1))(
                    Kit.badge(overlay.label, Severity.Info),
                    Kit.badge(
                      auditStatus,
                      if report.isClean then Severity.Success else Severity.Error
                    ),
                    Kit.badge(goldenLabel, Severity.Warning)
                  )
                  .fitHeight
                View.column(stage, statusRow)
              end if
            }
          }
          .scope(preview)
  end control

  private def body(screen: Screen, treeSitter: Option[SyntaxHighlighter]): View[Msg] =
    val item = screen.example.sample
    val list = Kit.list[Sample, Sample, Msg](catalog, picker.select(item))(
      sample => Line.plain(s"${sample.hotkey}  ${sample.title}"),
      next => Highlight(next.current.getOrElse(item)),
      Open.apply
    )
    val demo = View.responsive { size =>
      val content = control(screen, treeSitter)
      val hint = View.text(" " + item.hint, Tone.Active)
      if size.rows.count < 5 then content
      else if size.rows.count >= 13 && size.columns.count > Line.plain(item.description).width.count
      then
        View.column(View.text(" " + item.description, Tone.Heading), View.text(""), content, hint)
      else View.column(content, hint)
    }
    Workspace(Vector(list.panel("Components")), demo.panel(item.api), Columns(21))
  end body

  private def view(s: State, treeSitter: Option[SyntaxHighlighter]): View[Msg] = View.responsive {
    area =>
      val screen = s.screen
      val compact = area.columns.count < 48
      val title = if compact then "Gallery" else "MOON LANDER   /   Component gallery"
      val header = View
        .canvas { size =>
          val badge = s" ${s.palette.label} "
          val badgeW = Line.plain(badge).width.count
          Block(
            Vector(
              Line.plain(" " + title).pad(Columns(size.columns.count - badgeW)) ++ Line.plain(badge)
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
        case Rename(_, _) | EditNote(_, _) => View.text(" Esc cancel   Enter save", Tone.Hint)
        case OpenMenu(_) => View.text(" Esc back   Enter choose   Arrows navigate", Tone.Hint)
        case Live(_) =>
          if area.columns.count < 60 then View.text(" q Quit  Tab Swap  / Find  t Theme", Tone.Hint)
          else
            Kit.hints(
              (Vector(
                Shortcut(Key.Tab, "Switch", ()),
                Shortcut(Key.Enter, "Try", ())
              ) ++ shortcuts)*
            )
      val panes = body(screen, treeSitter)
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
        case EditNote(_, draft) =>
          val field = Kit.input[Msg](Id("note-draft"), draft)(Edit.apply, _ => Save, Close)
          base.overlay(field.border("Edit note (paste / emoji)"), Viewport(Columns(40), Rows(3)))
        case Live(fb: Example.FeedbackKit) if fb.toasts.nonEmpty =>
          base.withToasts(
            fb.toasts,
            ToastCorner.TopRight,
            Some(id => Change(fb.copy(toasts = fb.toasts.dismiss(id))))
          )
        case _ => base
      end match
  }

  def application(
      launch: Theme,
      treeSitter: Option[SyntaxHighlighter] = None
  ): App[State, Msg] =
    val palettes = themes(launch)
    App(
      State(Live(samples.head.initial), palettes.head),
      update(palettes),
      s => view(s, treeSitter).withTheme(s.palette.theme),
      _ => true,
      _ =>
        Block(
          Line.plain("Moon Lander component gallery") +: samples.map(item =>
            Line.plain(s"${item.title} (${item.api})   ${item.hint}")
          )
        ),
      (_, key) =>
        key match
          case Key.Text(c) =>
            samples
              .find(_.hotkey == c)
              .map(Open.apply)
              .orElse(shortcuts.find(_.key == key).map(_.message))
          case _ => shortcuts.find(_.key == key).map(_.message),
      launch
    )
  end application

  val app: App[State, Msg] = application(orbit)
end Gallery
