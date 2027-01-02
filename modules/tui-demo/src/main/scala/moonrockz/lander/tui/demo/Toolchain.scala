package moonrockz.lander.tui.demo

import kyo.*
import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{
  Action,
  App,
  Grid,
  Id,
  Key,
  Kit,
  PositiveRows,
  SyntaxHighlighter,
  View
}
import moonrockz.lander.tui.treesitter.{TreeSitterError, TreeSitterHighlighter, TreeSitterLanguage}

object Toolchain:
  private enum Provider:
    case Temurin, Coursier, Mise
    def label: String = toString.toLowerCase(java.util.Locale.ROOT)

  private enum Tool(val version: String, val provider: Provider):
    case Java extends Tool("25", Provider.Temurin)
    case Scala extends Tool("3.9.0", Provider.Coursier)
    case Sbt extends Tool("2.1.2", Provider.Mise)

    def label: String = toString.toLowerCase(java.util.Locale.ROOT)

  private val view = ProgressView[Tool](
    "Toolchain resolution",
    t => s"${t.label} ${t.version} (${t.provider.label})",
    t =>
      Block.line(s"Version   ${t.version}") ++ Block.line(s"Provider  ${t.provider.label}") ++
        Block.line("Simulated resolution. No changes.", Tone.Hint)
  )

  private val script = Vector(
    Update(Tool.Java, Status.Running("checking cache")),
    Update(Tool.Java, Status.Done),
    Update(Tool.Scala, Status.Running("resolving")),
    Update(Tool.Sbt, Status.Running("checking manifest")),
    Update(Tool.Scala, Status.Done),
    Update(Tool.Sbt, Status.Failed("checksum mismatch"))
  )

  private enum Task(val tool: Tool):
    case Compile extends Task(Tool.Scala)
    case Test extends Task(Tool.Sbt)
    case Format extends Task(Tool.Scala)
    case Assemble extends Task(Tool.Sbt)
    case Package extends Task(Tool.Java)
    case Benchmark extends Task(Tool.Java)

  private enum Priority:
    case P1, P2, P3, P4, P5, P6, P7, P8, P9
    def label: String = (ordinal + 1).toString

  final private case class Job(task: Task, priority: Priority, note: String)
  private type Plan = Grid[Job, Task]

  private val initialPlan = Grid(
    Vector(
      Job(Task.Compile, Priority.P2, "Check main sources"),
      Job(Task.Test, Priority.P3, "Run unit tests"),
      Job(Task.Format, Priority.P1, "Check formatting"),
      Job(Task.Assemble, Priority.P5, "Collect artifacts"),
      Job(Task.Package, Priority.P6, "Build archive"),
      Job(Task.Benchmark, Priority.P7, "Measure startup")
    ),
    (job: Job) => job.task
  )(
    Grid.Field[Job]("Task", _.task.toString, Columns(12)),
    Grid
      .Field[Job]("Priority", _.priority.label, Columns(10))
      .sortBy(_.priority.ordinal)
      .editable((job, text) =>
        Priority.values
          .find(_.label == text)
          .map(p => job.copy(priority = p))
          .toRight("Use 1 to 9")
      ),
    Grid.Field[Job]("Tool", _.task.tool.label, Columns(8)),
    Grid
      .Field[Job]("Note", _.note, Columns(23))
      .editable((job, text) => Right(job.copy(note = text)))
  ).freeze(Columns(1))

  private enum Overlay:
    case Dashboard, Confirm, Tasks
    case Commands(search: Kit.Search)

  final private case class State(
      board: Board[Tool],
      history: Vector[Line],
      offset: Rows,
      overlay: Overlay,
      plan: Plan = initialPlan
  )

  private enum Msg:
    case Report(event: Update[Tool])
    case Select(tool: Tool)
    case Navigate(action: Navigation)
    case Scroll(offset: Rows)
    case Change(plan: Plan)
    case Inspect(tool: Tool)
    case Show(overlay: Overlay)
    case Quit

  private def status(event: Update[Tool]): String = describe(event.status)

  private def describe(value: Status): String = value match
    case Status.Done => "done"
    case Status.Queued => "queued"
    case Status.Running(activity) => s"running - $activity"
    case Status.Failed(reason) => s"failed - $reason"

  private def update(s: State, msg: Msg): Action[State] = msg match
    case Msg.Quit => Action.Exit(s)
    case Msg.Change(plan) => Action.Continue(s.copy(plan = plan))
    case Msg.Inspect(tool) =>
      val board = s.board.select(tool)
      val open = board.panel match
        case Panel.Details => board
        case Panel.List => board.navigate(Navigation.ToggleDetails)
      Action.Continue(s.copy(board = open, overlay = Overlay.Dashboard))
    case Msg.Show(overlay) => Action.Continue(s.copy(overlay = overlay))
    case Msg.Select(tool) => Action.Continue(s.copy(board = s.board.select(tool)))
    case Msg.Navigate(action) =>
      Action.Continue(s.copy(board = s.board.navigate(action), overlay = Overlay.Dashboard))
    case Msg.Scroll(offset) => Action.Continue(s.copy(offset = offset))
    case Msg.Report(event) =>
      val line = Line.plain(
        s"${event.key.label}   ${status(event)}",
        event.status match
          case Status.Failed(_) => Tone.Failure
          case Status.Done => Tone.Success
          case _ => Tone.Normal
      )
      Action.Continue(s.copy(board = s.board.update(event), history = s.history :+ line))

  private val inspect = Msg.Navigate(Navigation.ToggleDetails)
  private val dismiss = Msg.Show(Overlay.Dashboard)
  private val commands = Vector(
    Kit.Command("Toggle inspection", inspect),
    Kit.Command("Task grid", Msg.Show(Overlay.Tasks)),
    Kit.Command("Quit demo", Msg.Show(Overlay.Confirm))
  )

  private val fields = Vector(
    Table.Column[Update[Tool]]("Tool", _.key.label),
    Table.Column[Update[Tool]]("Version", _.key.version),
    Table.Column[Update[Tool]]("Provider", _.key.provider.label),
    Table.column[Update[Tool], Status]("Status", _.status)(describe).style {
      case Status.Done => Style.fg(Ink.Green)
      case Status.Failed(_) => Style.bold.fg(Ink.Red)
      case Status.Running(_) => Style.fg(Ink.Cyan)
      case Status.Queued => Style.dim
    }
  )

  private def tools(board: Board[Tool]): View[Msg] = View.themed { theme =>
    View.responsive { size =>
      val padding = 2 * theme.table.padding.count
      val decoration = 4 * padding + (if theme.table.borders.isDefined then 5 else 0) +
        (if theme.table.showIndex == RowIndex.Visible then padding + 2 else 0)
      val full = size.columns.count >= 40 + decoration
      val widths = if full then Vector(7, 9, 10) else Vector(7)
      val visible = (if full then fields.take(3) else fields.take(1))
        .zip(widths)
        .map((f, w) => f.copy(width = Some(Columns(w)))) :+ fields.last
      Kit.table(Id("tools"), Table(board.entries, visible), board.selected)(
        item => Msg.Select(item.key),
        _ => inspect
      )
    }
  }

  private def details(board: Board[Tool]): View[Msg] =
    View.control(Id("inspect")) {
      case Key.Up | Key.Text('k') => Some(Msg.Navigate(Navigation.Previous))
      case Key.Down | Key.Text('j') => Some(Msg.Navigate(Navigation.Next))
      case Key.Enter | Key.Escape => Some(inspect)
      case _ => None
    }((_, _) => inspection(board))

  private def inspection(board: Board[Tool]): Block =
    val selected = board.selected
    val message = selected.status match
      case Status.Failed(reason) => Block.line(reason, Tone.Failure)
      case _ => Block.line(status(selected), Tone.Active)
    Block.line(selected.key.label, Tone.Heading) ++ message ++ view.details(selected.key)

  private def dashboard(s: State): View[Msg] = View.responsive { size =>
    val wide = size.columns.count >= 92 && size.rows.count >= 11
    val tall = size.rows.count >= 14
    val title = if size.columns.count >= 55 then "Toolchain resolution   /   simulated"
    else "Toolchain resolution"
    def panel(content: View[Msg]) = if size.rows.count >= 8 then content.border(title) else content
    val main = s.board.panel match
      case Panel.List => panel(tools(s.board))
      case Panel.Details if wide =>
        View.row(
          panel(tools(s.board)),
          View.canvas(_ => inspection(s.board)).border("Inspect").width(Columns(36))
        )
      case Panel.Details => panel(details(s.board))
    val log = if tall then
      Vector(
        Kit
          .log(Id("log"), s.history, s.offset)(Msg.Scroll.apply)
          .border("Activity")
          .height(Rows(5))
      )
    else Vector.empty
    val hints = if size.columns.count < 63 then "q quit  j/k  g grid  /"
    else if tall then "j/k move  Enter inspect  Tab focus  g grid  / commands  q quit"
    else "j/k move  Enter inspect  g grid  / commands  q quit"
    if size.rows.count < 4 then main
    else
      View.column(
        (Vector(main) ++ log ++ Vector(
          Kit.progress(s.board.entries.map(_.status)),
          View.text(hints, Tone.Hint)
        ))*
      )
  }

  private def tasks(s: State): View[Msg] = View.responsive { size =>
    import View.Track.*
    val wide = size.columns.count >= 88
    val tall = size.rows.count >= 7
    val grid = Kit.grid(Id("plan"), s.plan)(Msg.Change.apply, job => Msg.Inspect(job.task.tool))
    val body = if tall && size.columns.count >= 15 then grid.border("Task plan") else grid
    val summary = View
      .canvas { _ =>
        s.plan.current.fold(Block.empty) { job =>
          val tool = job.task.tool
          val report = s.board.select(tool).selected
          Block.line(job.task.toString, Tone.Heading) ++
            Block.line(s"${tool.label} ${tool.version}") ++ Block.line(status(report)) ++
            Block.line(job.note, Tone.Hint)
        }
      }
      .border("Selected")
    val hints = if size.columns.count < 55 then "Esc back  e edit  s sort"
    else "Arrows move   Space mark   s sort   +/- width   e edit"
    val help = s.plan.draft match
      case Some(_) => View.text("Enter save   Esc cancel   Backspace delete", Tone.Hint)
      case None => View.text(if tall then hints else "Esc back  e edit", Tone.Hint)
    val layout = View.grid(
      Vector(Flex, Fixed(Columns(if wide then 30 else 0))),
      Vector(Flex, Fixed(Rows(if size.rows.count > 2 then 1 else 0)))
    )(body, summary, help, View.text(s"${s.plan.marked.size} marked  |  in memory", Tone.Active))
    if tall && size.columns.count >= 55 then
      View.column(
        layout,
        View.text(
          if s.plan.draft.isDefined then "Changes last until you quit the demo."
          else "Enter inspect tool   g/Esc back   q quit   |   simulated",
          Tone.Hint
        )
      )
    else layout
  }

  private def draw(s: State): View[Msg] = s.overlay match
    case Overlay.Dashboard => dashboard(s)
    case Overlay.Tasks => tasks(s)
    case Overlay.Confirm =>
      dashboard(s).overlay(
        Kit.dialog(Id("quit"), "Quit", Block.line("Exit the demo?"), Msg.Quit, dismiss),
        Viewport(Columns(38), Rows(4))
      )
    case Overlay.Commands(search) =>
      val palette = Kit.palette(Id("commands"), commands, search)(
        next => Msg.Show(Overlay.Commands(next)),
        dismiss
      )
      dashboard(s).overlay(palette, Viewport(Columns(42), Rows(6)))

  private val app = App[State, Msg](
    State(Board.start(Tool.Java, Tool.Scala, Tool.Sbt), Vector.empty, Rows(0), Overlay.Dashboard),
    update,
    draw,
    _.board.finished,
    s => view.summary(s.board),
    (s, key) =>
      key match
        case Key.Text('q') => Some(Msg.Quit)
        case Key.Text('g') | Key.Escape if s.overlay == Overlay.Tasks => Some(dismiss)
        case Key.Text('g') => Some(Msg.Show(Overlay.Tasks))
        case Key.Text('/') if s.overlay == Overlay.Dashboard =>
          Some(Msg.Show(Overlay.Commands(Kit.Search())))
        case Key.Escape if s.board.panel == Panel.Details => Some(inspect)
        case _ => None
  )

  private def demo(program: App[State, Msg], output: Output, color: Color): Unit < Async =
    Scope.run {
      for
        inbox <- Channel.init[Msg](script.size)
        _ <- Fiber.init(
          Kyo.foreachDiscard(script)(event =>
            Async.sleep(350.millis).andThen(inbox.offerDiscard(Msg.Report(event)))
          )
        )
        _ <- Tui.runApp(program, output, color) {
          Abort.run[Closed](inbox.poll).map(_.getOrElse(Absent).toOption)
        }
      yield ()
    }

  def main(args: Array[String]): Unit =
    import kyo.AllowUnsafe.embrace.danger
    val output = if args.contains("--machine") then Output.Machine
    else if args.contains("--plain") then Output.Plain
    else Output.Auto
    val color = if args.contains("--no-color") then Color.Never else Color.Auto
    def load(options: Vector[String], base: Theme): Theme =
      DemoThemes.load(options, base) match
        case Left(error) =>
          if output != Output.Machine then System.err.println(Line.plain("Theme: " + error).text)
          sys.exit(2)
        case Right(theme) => theme

    def runFixture[S, M](flag: "--workspace" | "--panes" | "--gallery", base: Theme)(
        fixture: Theme => App[S, M]
    ): Unit =
      val options = args.toVector.filterNot(_ == flag)
      if options.contains("--table") then
        if output != Output.Machine then System.err.println("Choose one terminal example.")
        sys.exit(2)
      val themed = fixture(load(options, base))
      val _ = Sync.Unsafe
        .evalOrThrow(
          Fiber
            .initUnscoped(Tui.runApp(themed, output, color)(None))
            .map(_.block(Duration.Infinity))
        )
        .getOrElse(sys.error("terminal demo failed"))
    end runFixture

    def runTickedFixture[S, M](flag: "--settings" | "--commit", base: Theme, tickMsg: M)(
        fixture: Theme => App[S, M]
    ): Unit =
      val options = args.toVector.filterNot(_ == flag)
      if options.contains("--table") then
        if output != Output.Machine then System.err.println("Choose one terminal example.")
        sys.exit(2)
      val themed = fixture(load(options, base))
      enum TickSchedule:
        case Idle
        case Active(nextTickNanos: Long)
      val intervalNanos = 250_000_000L
      val idleGapNanos = 500_000_000L
      val schedule =
        new java.util.concurrent.atomic.AtomicReference[TickSchedule](TickSchedule.Idle)
      val pollTick: Option[M] < Sync =
        if output != Output.Auto then None
        else
          Sync.defer {
            val now = System.nanoTime()
            schedule.get() match
              case TickSchedule.Idle =>
                schedule.set(TickSchedule.Active(now + intervalNanos))
                None
              case TickSchedule.Active(due) if now - due > idleGapNanos =>
                schedule.set(TickSchedule.Active(now + intervalNanos))
                None
              case TickSchedule.Active(due) if now >= due =>
                schedule.set(TickSchedule.Active(now + intervalNanos))
                Some(tickMsg)
              case TickSchedule.Active(_) =>
                None
          }
      val _ = Sync.Unsafe
        .evalOrThrow(
          Fiber
            .initUnscoped(Tui.runApp(themed, output, color)(pollTick))
            .map(_.block(Duration.Infinity))
        )
        .getOrElse(sys.error("terminal demo failed"))
    end runTickedFixture

    def optionalTreeSitter(
        lang: TreeSitterLanguage
    ): Option[SyntaxHighlighter] < (Scope & Sync) =
      if !Tui.canRunInteractive(
          output,
          color,
          sys.env
        ) || !TreeSitterHighlighter.isNativeAccessAvailable
      then None
      else
        Abort.run[TreeSitterError](TreeSitterHighlighter.resource(lang)).map {
          case Result.Success(hl) => Some(hl)
          case _ => None
        }

    def runExplorer(): Unit =
      val options = args.toVector.filterNot(_ == "--explorer")
      if options.contains("--table") then
        if output != Output.Machine then System.err.println("Choose one terminal example.")
        sys.exit(2)
      val theme = load(options, Explorer.app.theme)
      val programEffect: Unit < Async = Scope.run {
        for
          scalaTs <- optionalTreeSitter(TreeSitterLanguage.scala)
          jsonTs <- optionalTreeSitter(TreeSitterLanguage.json)
          ch <- Channel.init[Explorer.Msg](64)
          streamInterval = TickInterval.parse(150.millis).getOrElse(TickInterval.default)
          batchCount = PositiveRows.parse(5).getOrElse(PositiveRows.one)
          themed = Explorer.application(theme, Explorer.Highlighters(scalaTs, jsonTs))
          _ <- Tui.runEventDriven(
            themed,
            ch,
            output,
            color,
            MouseTracking.All,
            RedrawSchedule.Periodic(streamInterval, Explorer.Msg.AppendRows(batchCount))
          )
        yield ()
      }
      val _ = Sync.Unsafe
        .evalOrThrow(
          Fiber
            .initUnscoped(programEffect)
            .map(_.block(Duration.Infinity))
        )
        .getOrElse(sys.error("terminal demo failed"))
    end runExplorer

    def runPlayground(): Unit =
      val options = args.toVector.filterNot(_ == "--playground")
      if options.contains("--table") then
        if output != Output.Machine then System.err.println("Choose one terminal example.")
        sys.exit(2)
      val theme = load(options, Playground.app.theme)
      val programEffect: Unit < Async = Scope.run {
        for
          ch <- Channel.init[Playground.Msg](32)
          themed = Playground.application(theme)
          _ <- Tui.runEventDriven(
            themed,
            ch,
            output,
            color,
            MouseTracking.All,
            RedrawSchedule.OnDemand
          )
        yield ()
      }
      val _ = Sync.Unsafe
        .evalOrThrow(
          Fiber
            .initUnscoped(programEffect)
            .map(_.block(Duration.Infinity))
        )
        .getOrElse(sys.error("terminal demo failed"))
    end runPlayground

    def runGallery(): Unit =
      val options = args.toVector.filterNot(_ == "--gallery")
      if options.contains("--table") then
        if output != Output.Machine then System.err.println("Choose one terminal example.")
        sys.exit(2)
      val theme = load(options, Gallery.app.theme)
      val programEffect: Unit < Async = Scope.run {
        for
          scalaTs <- optionalTreeSitter(TreeSitterLanguage.scala)
          themed = Gallery.application(theme, scalaTs)
          _ <- Tui.runApp(themed, output, color)(None)
        yield ()
      }
      val _ = Sync.Unsafe
        .evalOrThrow(
          Fiber
            .initUnscoped(programEffect)
            .map(_.block(Duration.Infinity))
        )
        .getOrElse(sys.error("terminal demo failed"))
    end runGallery

    if args.contains("--playground") then return runPlayground()
    if args.contains("--explorer") then return runExplorer()
    if args.contains("--commit") then
      return runTickedFixture("--commit", CommitEditor.app.theme, CommitEditor.Msg.Tick)(
        CommitEditor.application
      )
    if args.contains("--settings") then
      return runTickedFixture("--settings", Settings.app.theme, Settings.Msg.Tick)(
        Settings.application
      )
    if args.contains("--gallery") then return runGallery()
    if args.contains("--panes") then
      return runFixture("--panes", Panes.app.theme)(t => Panes.app.copy(theme = t))
    if args.contains("--workspace") then
      return runFixture("--workspace", Review.app.theme)(t => Review.app.copy(theme = t))
    if args.contains("--tree") then
      val allowed = Set("--tree", "--ascii", "--plain", "--machine", "--no-color")
      if !args.forall(allowed) then
        if output != Output.Machine then
          System.err.println("Use --tree with --ascii, --no-color, --plain or --machine.")
        sys.exit(2)
      val connectors = if args.contains("--ascii") then TreeTheme.ascii else TreeTheme.unicode
      Sync.Unsafe.evalOrThrow(Tui.printReport(output, color)(FactoryPlan.render(_, connectors)))
      return
    val theme = load(args.toVector, Theme.dark)
    if args.contains("--table") then
      val finalBoard = script.foldLeft(app.initial.board)(_.update(_))
      val report = Table(finalBoard.entries, fields)
      Sync.Unsafe.evalOrThrow(Tui.printReport(output, color) { width =>
        report.render(Viewport(width, Rows(20)), theme)
      })
    else
      Sync.Unsafe
        .evalOrThrow(
          Fiber
            .initUnscoped(demo(app.copy(theme = theme), output, color))
            .map(_.block(Duration.Infinity))
        )
        .getOrElse(sys.error("terminal demo failed"))
  end main
end Toolchain
