package moonrockz.lander.tui.demo

import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}

/** Simulated 100,000-row virtualized log/task explorer paired with a live multi-strategy
  * syntax-highlighted editor. Optional Tree-sitter highlighters are injected by the interactive
  * launcher so headless tests and plain/machine runs never load native libraries.
  */
object Explorer:
  val initialRowCount: ItemCount = ItemCount.parse(100_000).get
  val streamId: Id = Id("explorer-stream")
  val editorId: Id = Id("explorer-editor")
  val strategyId: Id = Id("explorer-strategy")
  val toggleStreamId: Id = Id("explorer-toggle-stream")
  val toggleFollowId: Id = Id("explorer-toggle-follow")

  /** Optional native Tree-sitter highlighters supplied solely by interactive callers. */
  final case class Highlighters(
      scalaTreeSitter: Option[SyntaxHighlighter] = None,
      jsonTreeSitter: Option[SyntaxHighlighter] = None
  )

  object Highlighters:
    val pure: Highlighters = Highlighters()

  /** Single-owner stream simulation lifecycle (`Paused` is idle-initial so Plain/Machine exit). */
  enum StreamMode(val label: String):
    case Paused extends StreamMode("Paused")
    case Streaming extends StreamMode("Streaming")

    def toggle: StreamMode = this match
      case Paused => Streaming
      case Streaming => Paused

  /** Selectable syntax highlighting strategy showcased live in the editor pane. */
  enum HighlightStrategy(val label: String, val badge: String):
    case TreeSitterScala extends HighlightStrategy("Tree-sitter (Scala)", "AST")
    case LexicalScala extends HighlightStrategy("Lexical (Scala)", "LEX")
    case TreeSitterJson extends HighlightStrategy("Tree-sitter (JSON)", "JSON")
    case GrammarLogfmt extends HighlightStrategy("Grammar (Logfmt)", "RULE")
    case SemanticOverlay extends HighlightStrategy("Semantic Overlay", "SEM")
    case Plain extends HighlightStrategy("Plain Text", "OFF")

    def next: HighlightStrategy =
      HighlightStrategy.values((ordinal + 1) % HighlightStrategy.values.length)

  /** Checked non-negative incremental patch count computed via `Snapshot.diffCells`. */
  opaque type PatchCount = Int

  object PatchCount:
    val zero: PatchCount = 0

    def fromDamage(damage: CellDamage): PatchCount = damage match
      case CellDamage.Repaint(frame) => frame.lines.size
      case CellDamage.Patches(ps) => ps.size

    extension (c: PatchCount) def value: Int = c

  final case class State(
      list: VirtualListState,
      totalRows: ItemCount,
      stream: StreamMode,
      strategy: HighlightStrategy,
      scalaEditor: EditorState,
      jsonEditor: EditorState,
      logfmtEditor: EditorState,
      lastCopy: Option[ClipboardText],
      lastDiff: PatchCount = PatchCount.zero
  ):
    def heights: HeightIndex = HeightIndex.uniform(totalRows, PositiveRows.one)

    def activeEditor: EditorState = strategy match
      case HighlightStrategy.TreeSitterJson => jsonEditor
      case HighlightStrategy.GrammarLogfmt => logfmtEditor
      case _ => scalaEditor

    def withActiveEditor(next: EditorState): State = strategy match
      case HighlightStrategy.TreeSitterJson => copy(jsonEditor = next)
      case HighlightStrategy.GrammarLogfmt => copy(logfmtEditor = next)
      case _ => copy(scalaEditor = next)
  end State

  enum Msg:
    case UpdateList(next: VirtualListState)
    case InspectRow(index: ItemIndex)
    case AppendRows(count: PositiveRows)
    case ToggleStream
    case CycleStrategy
    case SelectStrategy(strategy: HighlightStrategy)
    case Edit(next: EditorState)
    case CopyText(next: EditorState, clip: ClipboardText)
    case Quit

  private val services = Vector(
    "coreJVM",
    "tuiNative",
    "tokyo-relay 東京",
    "estacion-madrid",
    "treesitter-jni",
    "lander-hub"
  )

  private val messages = Vector(
    "diffCells emitted 1 cell patch (42 B)",
    "virtualList rendered visible window cleanly",
    "highlights.scm matched 18 AST captures",
    "SIGWINCH coalesced to 1 layout pass",
    "Cafe\u0301 checksum verified across shards",
    "🚀 burst drained 64 events in 1 frame"
  )

  /** Pure O(1) procedural row generator for 100,000+ simulated telemetry/task entries. */
  def rowLine(index: ItemIndex, selected: ItemSelection, width: Columns): Line =
    val n = index.index
    val num = f"#${n + 1}%06d"
    val (sevLabel, sevTone) = (n % 17) match
      case 0 => ("ERR ", Tone.Failure)
      case 3 | 11 => ("WARN", Tone.Heading)
      case 1 | 5 | 9 | 13 => ("OK  ", Tone.Success)
      case _ => ("INFO", Tone.Active)
    val svc = services(n % services.size)
    val msg = messages((n / 3) % messages.size)
    val prefix = selected match
      case ItemSelection.Selected(Focus.Active) => "> "
      case ItemSelection.Selected(Focus.Inactive) => "* "
      case ItemSelection.Unselected => "  "
    val line =
      Line.plain(prefix) ++
        Line.plain(num + " ", Tone.Hint) ++
        Line.plain(sevLabel + " ", sevTone) ++
        Line.plain(svc + " ", Tone.Active) ++
        Line.plain(msg)
    val fitted = line.truncate(width, Overflow.Ellipsis())
    selected match
      case ItemSelection.Selected(Focus.Active) =>
        Line.styled(fitted.text, Style.bold.fg(Ink.Black).bg(Ink.Cyan))
      case ItemSelection.Selected(Focus.Inactive) =>
        Line.styled(fitted.text, Style.default.fg(Ink.Cyan).underline)
      case ItemSelection.Unselected => fitted
  end rowLine

  private val initialScalaSample: String =
    """// 東京 telemetry highlight sample 🚀
      |final case class FrameStats(rows: Int, patches: Int)
      |
      |object Pipeline:
      |  def summarize(stats: FrameStats): String =
      |    val ratio = stats.patches * 100 / stats.rows.max(1)
      |    s"rendered ${stats.rows} rows in ${stats.patches} patches ($ratio%)"
      |""".stripMargin

  private val initialJsonSample: String =
    """{
      |  "workspace": "moon-lander-explorer",
      |  "relay": "東京基地\n🚀",
      |  "rows": 100000,
      |  "virtualized": true,
      |  "diff": "cell-granularity"
      |}
      |""".stripMargin

  private val initialLogfmtSample: String =
    """# Simulated logfmt telemetry stream
      |ts=12:04:01 level=info service=tui-terminal patches=2 mode=2026
      |ts=12:04:02 level=warn service=tokyo-relay latency_ms=14 msg="handoff ready"
      |ts=12:04:03 level=error service=treesitter fallback=lexical ok=false
      |""".stripMargin

  private val semanticScalaOverlay: SyntaxHighlighter =
    val spans = Vector(
      for
        line <- LineIndex.parse(1)
        s <- ClusterOffset.parse(17)
        e <- ClusterOffset.parse(27)
        sp <- TokenSpan.parse(s, e, SyntaxToken.Attribute)
      yield SemanticSpan(line, sp),
      for
        line <- LineIndex.parse(4)
        s <- ClusterOffset.parse(6)
        e <- ClusterOffset.parse(15)
        sp <- TokenSpan.parse(s, e, SyntaxToken.Function)
      yield SemanticSpan(line, sp),
      for
        line <- LineIndex.parse(5)
        s <- ClusterOffset.parse(8)
        e <- ClusterOffset.parse(13)
        sp <- TokenSpan.parse(s, e, SyntaxToken.Property)
      yield SemanticSpan(line, sp)
    ).flatten
    SemanticHighlighter(LanguageId.scala, spans)
  end semanticScalaOverlay

  val initialState: State = State(
    list = VirtualListState(
      selected = ItemIndex.parse(initialRowCount.value - 1),
      anchor = ScrollAnchor.FollowTail
    ),
    totalRows = initialRowCount,
    stream = StreamMode.Paused,
    strategy = HighlightStrategy.TreeSitterScala,
    scalaEditor = EditorState.fromText(initialScalaSample),
    jsonEditor = EditorState.fromText(initialJsonSample),
    logfmtEditor = EditorState.fromText(initialLogfmtSample),
    lastCopy = None,
    lastDiff = PatchCount.zero
  )

  private def resolveHighlighter(
      strategy: HighlightStrategy,
      highlighters: Highlighters
  ): (Option[SyntaxHighlighter], String) = strategy match
    case HighlightStrategy.TreeSitterScala =>
      highlighters.scalaTreeSitter match
        case Some(ts) =>
          (Some(SyntaxHighlighter.withFallback(ts, LexicalHighlighter.scala)), "Tree-sitter AST")
        case None =>
          (Some(LexicalHighlighter.scala), "Tree-sitter -> Lexical")
    case HighlightStrategy.LexicalScala =>
      (Some(LexicalHighlighter.scala), "Lexical Scanner")
    case HighlightStrategy.TreeSitterJson =>
      highlighters.jsonTreeSitter match
        case Some(ts) =>
          (Some(SyntaxHighlighter.withFallback(ts, LexicalHighlighter.json)), "Tree-sitter JSON")
        case None =>
          (Some(LexicalHighlighter.json), "Tree-sitter -> Lexical")
    case HighlightStrategy.GrammarLogfmt =>
      (Some(GrammarHighlighter.logfmt), "Declarative Grammar")
    case HighlightStrategy.SemanticOverlay =>
      (
        Some(SyntaxHighlighter.compose(LexicalHighlighter.scala, semanticScalaOverlay)),
        "Lexical + Semantic"
      )
    case HighlightStrategy.Plain =>
      (None, "Plain")

  private val telemetryViewport = Viewport(Columns(52), Rows(12))

  private def telemetrySnapshot(s: State): Snapshot =
    val heights = s.heights
    val scroll = s.list.effectiveScroll(heights, Rows(6))
    val streamLines = Vector.tabulate(6) { r =>
      val rowOff = Rows(scroll.count + r)
      heights.itemAtRow(rowOff) match
        case Some(idx) =>
          val sel =
            if s.list.selected.contains(idx) then ItemSelection.Selected(Focus.Active)
            else ItemSelection.Unselected
          rowLine(idx, sel, telemetryViewport.columns)
        case None => Line.plain("").pad(telemetryViewport.columns)
    }
    val edLines = s.activeEditor.buffer.lines.take(6).map(pc => Line.plain(pc.value))
    Snapshot(telemetryViewport, Block(streamLines ++ edLines))
  end telemetrySnapshot

  private def withMeasuredDiff(prev: State, next: State): State =
    val damage = telemetrySnapshot(next).diffCells(Some(telemetrySnapshot(prev)))
    next.copy(lastDiff = PatchCount.fromDamage(damage))

  private def update(s: State, msg: Msg): Action[State] = msg match
    case Msg.UpdateList(next) => Action.Continue(withMeasuredDiff(s, s.copy(list = next)))
    case Msg.InspectRow(idx) =>
      val line = rowLine(idx, ItemSelection.Unselected, Columns(96)).text.trim
      val note = s"ts=inspect row=${idx.index + 1} summary=\"${line.replace('"', '\'')}\"\n"
      val next = s.copy(
        list = s.list.copy(selected = Some(idx)),
        logfmtEditor = EditorState.fromText(note + initialLogfmtSample)
      )
      Action.Continue(withMeasuredDiff(s, next))
    case Msg.AppendRows(count) =>
      val added = (s.totalRows.value.toLong + count.value.toLong).min(Int.MaxValue.toLong).toInt
      val nextTotal = ItemCount.parse(added).getOrElse(s.totalRows)
      Action.Continue(withMeasuredDiff(s, s.copy(totalRows = nextTotal)))
    case Msg.ToggleStream =>
      Action.Continue(withMeasuredDiff(s, s.copy(stream = s.stream.toggle)))
    case Msg.CycleStrategy =>
      Action.Continue(withMeasuredDiff(s, s.copy(strategy = s.strategy.next)))
    case Msg.SelectStrategy(st) =>
      Action.Continue(withMeasuredDiff(s, s.copy(strategy = st)))
    case Msg.Edit(next) =>
      Action.Continue(withMeasuredDiff(s, s.withActiveEditor(next)))
    case Msg.CopyText(next, clip) =>
      Action.Copy(withMeasuredDiff(s, s.withActiveEditor(next).copy(lastCopy = Some(clip))), clip)
    case Msg.Quit => Action.Exit(s)

  private def render(highlighters: Highlighters)(s: State): View[Msg] = View.responsive { area =>
    val (hlOpt, engineStatus) = resolveHighlighter(s.strategy, highlighters)
    val selectedLabel = s.list.selected.fold("-")(idx => s"#${idx.index + 1}")
    val followLabel = s.list.anchor match
      case ScrollAnchor.FollowTail => "FollowTail"
      case ScrollAnchor.Top(_) => "Pinned"
    val visibleEst = (area.rows.count - 6).max(1).min(s.totalRows.value)

    val header = View
      .canvas { sz =>
        val right = s" ${s.totalRows.value} rows · $engineStatus "
        val rightW = Line.plain(right).width.count
        val leftTitle =
          if sz.columns.count < 52 then " Explorer"
          else " MOON LANDER   /   100k Scale & Syntax Explorer"
        Block(
          Vector(
            Line.plain(leftTitle).pad(Columns((sz.columns.count - rightW).max(0))) ++
              Line.plain(right)
          )
        )
      }
      .height(Rows(1))
      .surface(Role.Status)

    val streamBadges = View
      .hstack(gap = Columns(1))(
        Kit.badge(s"${s.totalRows.value} rows", Severity.Info),
        Kit.badge(s"Vis $visibleEst", Severity.Success),
        Kit.badge(s"Diff ${PatchCount.value(s.lastDiff)}p", Severity.Info),
        Kit.badge(
          s.stream.label,
          if s.stream == StreamMode.Streaming then Severity.Success else Severity.Warning
        )
      )
      .fitHeight

    val leftPane = View
      .responsive { paneSize =>
        val listRows = Rows(if paneSize.rows.count < 4 then paneSize.rows.count.max(1)
        else (paneSize.rows.count - 2).max(1))
        val toggleFollowMsg = Msg.UpdateList(s.list.toggleAnchor(s.heights, listRows))
        val streamList = Kit
          .virtualList[Msg](
            streamId,
            s.list,
            s.heights
          )((idx, width, sel) => Block(Vector(rowLine(idx, sel, width))))(
            onState = Msg.UpdateList.apply,
            onActivate = Some(Msg.InspectRow.apply)
          )
          .shortcuts(
            Shortcut(Key.Text('f'), "Follow", toggleFollowMsg),
            Shortcut(Key.Text('s'), "Stream", Msg.ToggleStream),
            Shortcut(Key.Text('m'), "Strategy", Msg.CycleStrategy)
          )
        val streamControls = View
          .hstack(gap = Columns(1))(
            Kit.button(toggleStreamId, s"Stream: ${s.stream.label}", Msg.ToggleStream).fitWidth,
            Kit.button(toggleFollowId, s"Anchor: $followLabel", toggleFollowMsg).fitWidth
          )
          .fitHeight
        if paneSize.rows.count < 4 then streamList
        else View.vstack()(streamBadges, streamList, streamControls)
      }
      .panel(s"Stream ($selectedLabel)")

    val editorBar = View
      .hstack(gap = Columns(1))(
        Kit.badge(s.strategy.badge, Severity.Info),
        Kit.button(strategyId, s"Mode: ${s.strategy.label}", Msg.CycleStrategy).fitWidth
      )
      .fitHeight

    val codeArea = Kit.textArea[Msg](
      editorId,
      s.activeEditor,
      placeholder = "Type code to see live syntax highlighting...",
      lineNumbers = LineNumbers.Shown,
      tabPolicy = TabPolicy.FocusTraversal,
      highlighter = hlOpt
    ) {
      case EditorEvent.Change(next) => Msg.Edit(next)
      case EditorEvent.Copy(clip) => Msg.CopyText(s.activeEditor, clip)
      case EditorEvent.Cut(next, clip) => Msg.CopyText(next, clip)
    }

    val rightPane = View
      .responsive { paneSize =>
        if paneSize.rows.count < 4 then codeArea
        else View.vstack()(editorBar, codeArea)
      }
      .panel(s"Syntax · $engineStatus")

    val body =
      if area.columns.count >= 72 then
        View
          .hstack(gap = Columns(1))(leftPane.fillWidth(Weight.one), rightPane.fillWidth(Weight.one))
      else if area.rows.count >= 10 then
        View.vstack()(leftPane.fillHeight(Weight.one), rightPane.fillHeight(Weight.one))
      else leftPane

    val footer =
      if area.columns.count < 64 then
        View.text(" Tab pane  m mode  s stream  f follow  q/F10 quit", Tone.Hint)
      else
        View.text(
          " Tab Switch pane   m Cycle syntax   s Toggle stream   f FollowTail   Alt+C Copy   q/F10 Quit  |  simulated",
          Tone.Hint
        )

    if area.rows.count < 4 then body else View.column(header, body, footer)
  }

  private def summary(s: State): Block =
    val (hlOpt, _) = resolveHighlighter(s.strategy, Highlighters.pure)
    val hlName = hlOpt.map(_.id.value).getOrElse("plain")
    val anchorName = s.list.anchor match
      case ScrollAnchor.FollowTail => "FollowTail"
      case ScrollAnchor.Top(r) => s"Pinned(${r.count})"
    Block(
      Vector(
        Line.plain("Moon Lander scale explorer (simulated)"),
        Line.plain(s"Rows: ${s.totalRows.value} (virtualized O(visible))"),
        Line.plain(s"Stream: ${s.stream.label}   Anchor: $anchorName"),
        Line.plain(s"Strategy: ${s.strategy.label} ($hlName)"),
        Line.plain(s"Editor lines: ${s.activeEditor.buffer.lineCount}")
      )
    )
  end summary

  def application(
      theme: Theme,
      highlighters: Highlighters = Highlighters.pure
  ): App[State, Msg] =
    App(
      initialState,
      update,
      render(highlighters),
      _.stream == StreamMode.Paused,
      summary,
      (_, key) =>
        key match
          case Key.Text('q') | Key.F10 | Key.Ctrl(Control.Q) => Some(Msg.Quit)
          case Key.Ctrl(Control.L) => Some(Msg.CycleStrategy)
          case _ => None,
      theme
    )

  val app: App[State, Msg] = application(Theme.dark)
end Explorer
