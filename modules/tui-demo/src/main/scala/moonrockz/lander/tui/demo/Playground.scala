package moonrockz.lander.tui.demo

import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}

/** Interactive component playground and developer debugger workbench (`--playground`).
  *
  * Mounts a simulated target application inside a live preview pane, computes its hierarchical
  * `LayoutTree`, `AuditReport`, and `GoldenFrame` comparison on demand, supports click-to-inspect
  * node selection, toggleable wireframe overlays (`o`), intentional defect injection (`b`), golden
  * baseline capture (`g`) / mode switch (`m`), preview viewport sizing (`v`), and live theme
  * cycling (`t`) while keeping the host workbench completely free of audit errors down to `1x1`.
  */
object Playground:
  val previewId: Id = Id("pg-preview")
  val treeId: Id = Id("pg-tree")
  val inspectorId: Id = Id("pg-inspector")

  /** Selectable simulated target screens hosted inside the playground preview pane. */
  enum TargetPreset(val hotkey: Char, val label: String, val tag: String):
    case FormAndPopover extends TargetPreset('1', "Form & Popover", "form")
    case DashboardGrid extends TargetPreset('2', "Dashboard Grid", "grid")
    case MultilingualScroll extends TargetPreset('3', "Multilingual Scroll", "scroll")
    case VirtualStream extends TargetPreset('4', "Virtual Stream", "vlist")

    def next: TargetPreset =
      TargetPreset.values((ordinal + 1) % TargetPreset.values.length)

  /** Controls whether the mounted target preview is clean or injects intentional audit defects. */
  enum DefectMode(val label: String):
    case Clean extends DefectMode("Clean")
    case Injected extends DefectMode("Defect!")

    def toggle: DefectMode = this match
      case Clean => Injected
      case Injected => Clean

  /** Preview viewport constraint (`Auto` uses the full preview panel inner area). */
  enum PreviewSize(val label: String, val fixed: Option[Viewport]):
    case Auto extends PreviewSize("Auto", None)
    case Wide60x18 extends PreviewSize("60x18", Some(Viewport(Columns(60), Rows(18))))
    case Compact36x12 extends PreviewSize("36x12", Some(Viewport(Columns(36), Rows(12))))
    case Tiny24x8 extends PreviewSize("24x8", Some(Viewport(Columns(24), Rows(8))))

    def next: PreviewSize =
      PreviewSize.values((ordinal + 1) % PreviewSize.values.length)

    def resolve(available: Viewport): Viewport = fixed match
      case None => available
      case Some(cap) =>
        Viewport(
          Columns(cap.columns.count.min(available.columns.count)),
          Rows(cap.rows.count.min(available.rows.count))
        )
  end PreviewSize

  /** Whether `LayoutDebugger.annotate` wireframe bounds and finding markers are overlaid. */
  enum OverlayMode(val label: String):
    case Enabled extends OverlayMode("Overlay ON")
    case Disabled extends OverlayMode("Overlay OFF")

    def toggle: OverlayMode = this match
      case Enabled => Disabled
      case Disabled => Enabled

  /** Active diagnostic tab in the right-hand Inspector panel. */
  enum InspectorTab(val label: String):
    case Audit extends InspectorTab("Audit")
    case Golden extends InspectorTab("Golden")
    case Props extends InspectorTab("Props")

    def next: InspectorTab =
      InspectorTab.values((ordinal + 1) % InspectorTab.values.length)

    def prev: InspectorTab =
      InspectorTab.values(Math.floorMod(ordinal - 1, InspectorTab.values.length))

  final case class Palette(label: String, theme: Theme, tag: ThemeTag)

  private val orbit: Theme = Theme.dark.copy(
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

  private val highContrast: Theme = Theme.dark.copy(
    heading = Style.bold.fg(Ink.Yellow),
    active = Style.bold.fg(Ink.White).bg(Ink.Blue),
    hint = Style.fg(Ink.White),
    roles = Map(
      Role.Status -> Style.bold.fg(Ink.Black).bg(Ink.Yellow),
      Role.FocusFrame -> Style.bold.fg(Ink.Yellow),
      Role.FocusTitle -> Style.bold.fg(Ink.Yellow),
      Role.Cursor -> Style.bold.fg(Ink.Black).bg(Ink.Yellow),
      Role.InactiveCursor -> Style.bold.fg(Ink.Yellow).underline
    )
  )

  private def palettes(launch: Theme): Vector[Palette] =
    val builtIns = Vector(
      Palette("Orbit", orbit, ThemeTag.parse("orbit").get),
      Palette("Midnight", Theme.midnight, ThemeTag.parse("midnight").get),
      Palette("Contrast", highContrast, ThemeTag.parse("contrast").get)
    )
    if builtIns.exists(_.theme == launch) then
      val idx = builtIns.indexWhere(_.theme == launch)
      builtIns.drop(idx) ++ builtIns.take(idx)
    else Palette("Custom", launch, ThemeTag.parse("custom").get) +: builtIns

  /** Evaluated inspection bundle for the currently mounted target preview. */
  final case class Evaluation(
      viewport: Viewport,
      snapshot: Snapshot,
      tree: LayoutTree,
      report: AuditReport,
      currentGolden: GoldenFrame
  )

  final case class State(
      preset: TargetPreset,
      defect: DefectMode,
      previewSize: PreviewSize,
      overlay: OverlayMode,
      tab: InspectorTab,
      selectedNode: NodeIndex,
      goldenMode: GoldenMode,
      baseline: Option[GoldenFrame],
      inspectorScroll: ScrollState,
      palette: Palette
  )

  enum Msg:
    case SelectPreset(preset: TargetPreset)
    case CyclePreset
    case ToggleOverlay
    case ToggleDefect
    case CyclePreviewSize
    case SelectTab(tab: InspectorTab)
    case NextTab
    case PrevTab
    case SelectNode(index: NodeIndex)
    case CaptureBaseline(frame: GoldenFrame)
    case ToggleGoldenMode
    case ScrollInspector(next: ScrollState)
    case CycleTheme
    case Quit
  end Msg

  private val defaultPreviewArea = Viewport(Columns(52), Rows(14))

  /** Build the simulated target application evaluated inside the playground preview pane. */
  def targetApp(preset: TargetPreset, defect: DefectMode, theme: Theme): App[Unit, Unit] =
    def cleanView: View[Unit] = preset match
      case TargetPreset.FormAndPopover =>
        val form = View.column(
          Kit.field("Station", Kit.textField(Id("station"), Input("東京-relay"))(_ => ())),
          Kit.toggle(Id("tls"), "Verify TLS", ToggleState.On)(_ => ()),
          View
            .hstack(gap = Columns(1))(
              Kit.button(Id("deploy"), "Deploy", ()).fitWidth,
              Kit.badge("READY 🚀", Severity.Success)
            )
            .fitHeight
        )
        form
          .panel("Station Config")
          .popover(
            Id("deploy"),
            View.text("Preflight OK").panel("Checks"),
            Viewport(Columns(18), Rows(3)),
            Placement.AboveStart
          )
      case TargetPreset.DashboardGrid =>
        val grid = View.gridWith(
          Vector(View.Track.Flex, View.Track.Flex),
          Vector(View.Track.Flex, View.Track.Flex),
          columnGap = Columns(1),
          rowGap = Rows(0)
        )(
          View
            .column(
              View.text("Ka-band · -67 dBm", Tone.Success),
              Kit.button(Id("tokyo"), "東京 Relay 🚀", ())
            )
            .pad(Insets(Rows(1), Columns(1), Rows(0), Columns(1)))
            .panel("Relay A"),
          View
            .column(
              View.text("X-band · -81 dBm", Tone.Heading),
              Kit.button(Id("madrid"), "Estación Café", ())
            )
            .pad(Insets(Rows(1), Columns(1), Rows(0), Columns(1)))
            .panel("Relay B"),
          View
            .column(
              View.text("S-band · -87 dBm", Tone.Active),
              Kit.button(Id("sval"), "Svalbard", ())
            )
            .pad(Insets(Rows(1), Columns(1), Rows(0), Columns(1)))
            .panel("Relay C"),
          View
            .column(
              View.text("Ka-band · -72 dBm", Tone.Success),
              Kit.button(Id("canb"), "Canberra", ())
            )
            .pad(Insets(Rows(1), Columns(1), Rows(0), Columns(1)))
            .panel("Relay D")
        )
        View.zstack(
          grid,
          ZLayer(
            Kit.badge("LIVE 60Hz", Severity.Info),
            LayerOrigin.Aligned(Alignment.Right, VerticalAlignment.Top)
          )
        )
      case TargetPreset.MultilingualScroll =>
        val content = View.column(
          Kit.button(Id("sync"), "Sync 東京基地 🚀", ()),
          View.text("Estación Madrid — Café\u0301 checksum OK"),
          View.text("Cell diff: 2 patches (38 B wire)"),
          View.text("Unicode width-2 clipping verified"),
          View.text("Scroll-aware overflow check: clean"),
          Kit.button(Id("bottom"), "Off-screen action", ())
        )
        Kit.scroll(Id("feed"), ScrollState())(content)(_ => ()).panel("Telemetry Scroll")
      case TargetPreset.VirtualStream =>
        val heights = HeightIndex.uniform(ItemCount.parse(10_000).get, PositiveRows.one)
        val vl = Kit.virtualList(
          Id("stream"),
          VirtualListState(selected = ItemIndex.parse(9_999), anchor = ScrollAnchor.FollowTail),
          heights
        )((idx, cols, sel) =>
          val mark = if sel == ItemSelection.Unselected then "  " else "> "
          Block.line(s"$mark#${idx.index + 1} 東京 stream OK").fit(Viewport(cols, Rows(1)))
        )(_ => ())
        vl.panel("Virtual 10k Stream")

    val body: View[Unit] = defect match
      case DefectMode.Clean => cleanView
      case DefectMode.Injected =>
        val dup = View.row(
          Kit.button(Id("dup-action"), "Apply", ()),
          Kit.button(Id("dup-action"), "Apply Clone", ())
        )
        val broken = View.column(
          dup.height(Rows(1)),
          View.text("Overflow diagnostic banner exceeding narrow viewport width cleanly"),
          cleanView
        )
        View.zstack(
          broken,
          ZLayer(
            Kit.button(Id("overlap-btn"), "Overlap A", ()),
            LayerOrigin.Offset(Point(Columns(4), Rows(5)))
          ),
          ZLayer(
            Kit.button(Id("overlap-btn-2"), "Overlap B", ()),
            LayerOrigin.Offset(Point(Columns(10), Rows(5)))
          )
        )

    App[Unit, Unit](
      (),
      (s, _) => Action.Continue(s),
      _ => body,
      _ => true,
      _ => Block.empty,
      theme = theme
    )
  end targetApp

  /** Evaluate the embedded target preview at `available`, returning snapshot, tree, audit, and
    * golden.
    */
  def evaluate(s: State, available: Viewport): Evaluation =
    val targetVp = s.previewSize.resolve(available)
    val mounted = TestApp(targetApp(s.preset, s.defect, s.palette.theme), targetVp)
    val tree = mounted.inspect
    val report = mounted.audit
    val golden = GoldenFrame.capture(mounted.snapshot, s.goldenMode, Some(s.palette.tag))
    Evaluation(targetVp, mounted.snapshot, tree, report, golden)

  private def selectedOf(tree: LayoutTree, index: NodeIndex): LayoutNode =
    tree.nodeAt(index).getOrElse(tree.root)

  private def update(choices: Vector[Palette])(s: State, msg: Msg): Action[State] = msg match
    case Msg.SelectPreset(preset) =>
      val next = s.copy(
        preset = preset,
        selectedNode = NodeIndex.zero,
        baseline = None,
        inspectorScroll = ScrollState()
      )
      Action.Continue(next)
    case Msg.CyclePreset =>
      update(choices)(s, Msg.SelectPreset(s.preset.next))
    case Msg.ToggleOverlay =>
      Action.Continue(s.copy(overlay = s.overlay.toggle))
    case Msg.ToggleDefect =>
      Action.Continue(s.copy(defect = s.defect.toggle, inspectorScroll = ScrollState()))
    case Msg.CyclePreviewSize =>
      Action.Continue(
        s.copy(
          previewSize = s.previewSize.next,
          selectedNode = NodeIndex.zero,
          inspectorScroll = ScrollState()
        )
      )
    case Msg.SelectTab(tab) =>
      Action.Continue(s.copy(tab = tab, inspectorScroll = ScrollState()))
    case Msg.NextTab =>
      Action.Continue(s.copy(tab = s.tab.next, inspectorScroll = ScrollState()))
    case Msg.PrevTab =>
      Action.Continue(s.copy(tab = s.tab.prev, inspectorScroll = ScrollState()))
    case Msg.SelectNode(idx) =>
      Action.Continue(s.copy(selectedNode = idx))
    case Msg.CaptureBaseline(frame) =>
      Action.Continue(s.copy(baseline = Some(frame), tab = InspectorTab.Golden))
    case Msg.ToggleGoldenMode =>
      val nextMode = s.goldenMode match
        case GoldenMode.PlainText => GoldenMode.Styled
        case GoldenMode.Styled => GoldenMode.PlainText
      Action.Continue(s.copy(goldenMode = nextMode))
    case Msg.ScrollInspector(next) =>
      Action.Continue(s.copy(inspectorScroll = next))
    case Msg.CycleTheme =>
      val cur = choices.indexOf(s.palette)
      val nextPalette = choices((cur + 1) % choices.size)
      Action.Continue(s.copy(palette = nextPalette))
    case Msg.Quit =>
      Action.Exit(s)

  private def buildInspectorLines(s: State, eval: Evaluation): Vector[Line] = s.tab match
    case InspectorTab.Audit =>
      val r = eval.report
      val summary = Line.plain(
        s"Viewport ${r.viewport.columns.count}x${r.viewport.rows.count}   " +
          s"ERR:${r.errors.size}  WARN:${r.warnings.size}  INFO:${r.infos.size}",
        if r.isClean then Tone.Success else Tone.Failure
      )
      if r.findings.isEmpty then
        Vector(
          summary,
          Line.plain("All frame, layout, focus and hover audits passed.", Tone.Success)
        )
      else
        summary +: r.findings.map { f =>
          val tone = f.severity match
            case AuditSeverity.Error => Tone.Failure
            case AuditSeverity.Warning => Tone.Active
            case AuditSeverity.Info => Tone.Hint
          Line.plain(s"[${f.severity.tag}] (${f.rule.tag}) ${f.summary}", tone)
        }
    case InspectorTab.Golden =>
      val modeLine = Line.plain(
        s"Baseline: playground-${s.preset.tag}   Mode: ${s.goldenMode.wireTag}   Viewport: ${eval.viewport.columns.count}x${eval.viewport.rows.count}",
        Tone.Heading
      )
      s.baseline match
        case None =>
          val previewLines = GoldenCodec.encode(eval.currentGolden) match
            case Right(doc) => doc.raw.split("\n", -1).take(10).toVector.map(Line.plain(_))
            case Left(err) => Vector(Line.plain(s"Encode error: $err", Tone.Failure))
          Vector(
            modeLine,
            Line.plain("No baseline yet — press 'g' to capture current frame.", Tone.Active)
          ) ++ previewLines
        case Some(base) =>
          val verdict = Golden.compare(base, eval.currentGolden)
          val tone = if verdict.isMatch then Tone.Success else Tone.Failure
          val vLines = verdict.render.split("\n", -1).toVector.map(Line.plain(_, tone))
          modeLine +: vLines
    case InspectorTab.Props =>
      val node = selectedOf(eval.tree, s.selectedNode)
      val r = node.assigned
      Vector(
        Line.plain(s"Node #${node.index.index}   kind=${node.kind.tag}", Tone.Heading),
        Line.plain(s"ID:        ${node.id.fold("<none>")(_.name)}"),
        Line.plain(s"Focusable: ${if node.isFocusable then "yes" else "no"}"),
        Line.plain(s"Layer:     L${node.layer.depth}"),
        Line.plain(s"Assigned:  (${r.x.count},${r.y.count}) ${r.width.count}x${r.height.count}"),
        Line.plain(s"Intrinsic: ${node.intrinsic.columns.count}x${node.intrinsic.rows.count}"),
        Line.plain(
          s"Clipped:   ${node.clipped}",
          if node.clipped.isClipped then Tone.Active else Tone.Success
        ),
        Line.plain(s"Children:  ${node.children.size}"),
        Line.plain(s"Label:     ${node.label.fold("-")(_.value)}", Tone.Hint)
      )

  private def splitWidths(total: Columns): (Columns, Columns) =
    val leftOuter = ((total.count * 55) / 100).max(20).min((total.count - 20).max(1))
    val rightOuter = (total.count - leftOuter).max(1)
    (Columns(leftOuter), Columns(rightOuter))

  private def previewAreaFor(total: Viewport): Viewport =
    val bodyRows = if total.rows.count < 5 then total.rows.count else (total.rows.count - 2).max(1)
    val outerW =
      if total.columns.count < 64 then total.columns.count
      else splitWidths(total.columns)._1.count
    if outerW < 3 || bodyRows < 3 then Viewport(Columns(outerW.max(0)), Rows(bodyRows.max(0)))
    else Viewport(Columns(outerW - 2), Rows(bodyRows - 2))

  private def render(s: State): View[Msg] = View.responsive { area =>
    val previewSpace = previewAreaFor(area)
    val eval = evaluate(s, previewSpace)
    val clampedNode =
      NodeIndex
        .parse(s.selectedNode.index.min((eval.tree.flatten.size - 1).max(0)))
        .getOrElse(NodeIndex.zero)
    val annotated = s.overlay match
      case OverlayMode.Disabled => eval.snapshot
      case OverlayMode.Enabled =>
        LayoutDebugger.annotate(
          eval.snapshot,
          eval.tree,
          s.palette.theme,
          DebugOverlayOptions(
            selectedNode = Some(clampedNode),
            highlightFindings = eval.report.findings
          )
        )

    val auditTag =
      if eval.report.isClean then s"OK (${eval.report.warnings.size}w)"
      else s"ERR ${eval.report.errors.size}"
    val header = View
      .canvas { sz =>
        val right =
          s" ${s.preset.label} · ${s.overlay.label} · $auditTag · ${s.palette.label} "
        val rightW = Line.plain(right).width.count
        val left =
          if sz.columns.count < 56 then " Playground"
          else " MOON LANDER   /   Developer Tooling Playground"
        Block(
          Vector(
            Line.plain(left).pad(Columns((sz.columns.count - rightW).max(0))) ++ Line.plain(right)
          )
        )
      }
      .height(Rows(1))
      .surface(Role.Status)

    val nodeCount = eval.tree.flatten.size.max(1)
    val prevNodeIdx = NodeIndex.parse((clampedNode.index - 1).max(0)).getOrElse(NodeIndex.zero)
    val nextNodeIdx =
      NodeIndex.parse((clampedNode.index + 1).min(nodeCount - 1)).getOrElse(NodeIndex.zero)

    val previewControl = View
      .clickableControl(previewId)(
        handle = {
          case Key.Up => Some(Msg.SelectNode(prevNodeIdx))
          case Key.Down => Some(Msg.SelectNode(nextNodeIdx))
          case Key.Enter | Key.Text(' ') => Some(Msg.ToggleOverlay)
          case _ => None
        },
        onMouse = (ev, local) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) =>
              eval.tree.hitTest(local).lastOption.map(n => Msg.SelectNode(n.index))
            case _ => None
      ) { (sz, _) =>
        annotated.frame.fit(sz)
      }
      .panel(
        s"Preview (${eval.viewport.columns.count}x${eval.viewport.rows.count} ${s.defect.label})"
      )

    val flatNodes = eval.tree.flatten
    val treePanel = View
      .responsive { paneSize =>
        val visibleRows = paneSize.rows.count.max(1)
        val totalNodes = flatNodes.size.max(1)
        val maxScroll = (totalNodes - visibleRows).max(0)
        val scrollOffset = (clampedNode.index - visibleRows / 2).max(0).min(maxScroll)
        def clampIdx(i: Int): NodeIndex =
          NodeIndex.parse(i.max(0).min(totalNodes - 1)).getOrElse(NodeIndex.zero)
        View.themed { theme =>
          View.clickableControl(treeId)(
            handle = {
              case Key.Up | Key.Text('k') => Some(Msg.SelectNode(clampIdx(clampedNode.index - 1)))
              case Key.Down | Key.Text('j') => Some(Msg.SelectNode(clampIdx(clampedNode.index + 1)))
              case Key.Home => Some(Msg.SelectNode(NodeIndex.zero))
              case Key.End | Key.Text('G') => Some(Msg.SelectNode(clampIdx(totalNodes - 1)))
              case Key.PageUp => Some(Msg.SelectNode(clampIdx(clampedNode.index - visibleRows)))
              case Key.PageDown => Some(Msg.SelectNode(clampIdx(clampedNode.index + visibleRows)))
              case Key.Enter => Some(Msg.SelectTab(InspectorTab.Props))
              case _ => None
            },
            onMouse = (ev, local) =>
              ev.action match
                case MouseAction.Press(MouseButton.Left) =>
                  val target = scrollOffset + local.row.count
                  Option.when(target < flatNodes.size)(Msg.SelectNode(clampIdx(target)))
                case MouseAction.Wheel(WheelDirection.Up) =>
                  Some(Msg.SelectNode(clampIdx(clampedNode.index - 1)))
                case MouseAction.Wheel(WheelDirection.Down) =>
                  Some(Msg.SelectNode(clampIdx(clampedNode.index + 1)))
                case _ => None
          ) { (sz, focus) =>
            val rows = Vector.tabulate(sz.rows.count) { r =>
              flatNodes.lift(scrollOffset + r) match
                case None => Line.plain("").pad(sz.columns)
                case Some(node) =>
                  val rect = node.assigned
                  val focusMark =
                    if eval.tree.focus.exists(f => node.id.contains(f)) then "*" else " "
                  val clipMark = if node.clipped.isClipped then "!" else " "
                  val isSel = node.index == clampedNode
                  val cursorMark = if isSel then "*" else " "
                  val tone =
                    if node.clipped.isClipped then Tone.Active
                    else if node.layer.depth > 0 then Tone.Heading
                    else Tone.Normal
                  val baseLine = Line.plain(
                    s"$cursorMark$focusMark#${node.index.index} ${node.badgeText.value} (${rect.width.count}x${rect.height.count})$clipMark",
                    tone
                  )
                  val fitted = baseLine.clip(sz.columns).pad(sz.columns)
                  if isSel then
                    val hl =
                      if focus == Focus.Active then
                        theme.roles.getOrElse(Role.Cursor, theme.active.reverse)
                      else theme.roles.getOrElse(Role.InactiveCursor, theme.active.underline)
                    fitted.resolve(theme).mapStyle(_ => hl)
                  else fitted
            }
            Block(rows)
          }
        }
      }
      .panel(s"Layout Tree (${flatNodes.size})")

    val inspectorLines = buildInspectorLines(s, eval)
    val inspectorBody = Kit.scroll(inspectorId, s.inspectorScroll)(
      View.column(
        inspectorLines.map { line =>
          val tone = line.spans.headOption.map(_.tone).getOrElse(Tone.Normal)
          View.paragraph(line.text, Wrap.Word, tone)
        }*
      )
    )(Msg.ScrollInspector.apply)

    val inspectorTabs = Kit
      .tabs[InspectorTab, Msg](
        Id("pg-tabs"),
        InspectorTab.values.toVector,
        s.tab
      )(
        t =>
          t match
            case InspectorTab.Audit => s"Audit(${eval.report.errors.size})"
            case InspectorTab.Golden =>
              s.baseline match
                case None => "Golden"
                case Some(b) =>
                  if Golden.compare(b, eval.currentGolden).isMatch then "Golden:OK"
                  else "Golden:DIFF"
            case InspectorTab.Props => s"Props#${clampedNode.index}"
        ,
        Msg.SelectTab.apply,
        _ => inspectorBody
      )
      .panel("Inspector")

    val panes =
      if area.columns.count < 64 then
        Workspace(
          Vector(treePanel, inspectorTabs),
          previewControl,
          Columns(24),
          Workspace.Mode.Zoom
        )
      else
        val (leftOuter, rightOuter) = splitWidths(area.columns)
        val rightColumn = View.column(treePanel, inspectorTabs)
        View.hstack()(
          previewControl.width(leftOuter),
          rightColumn.width(rightOuter)
        )

    val footer =
      if area.columns.count < 72 then
        View.text(" o Overlay  b Defect  g Golden  v Size  t Theme  q Quit", Tone.Hint)
      else
        Kit.hints(
          Shortcut(Key.Text('1'), "1-4 Preset", ()),
          Shortcut(Key.Text('o'), "Overlay", ()),
          Shortcut(Key.Text('b'), "Defect", ()),
          Shortcut(Key.Text('g'), "Golden", ()),
          Shortcut(Key.Text('m'), s"Mode:${s.goldenMode.wireTag}", ()),
          Shortcut(Key.Text('v'), s"Size:${s.previewSize.label}", ()),
          Shortcut(Key.Text('t'), "Theme", ()),
          Shortcut(Key.Text('q'), "Quit", ())
        )

    val root =
      if area.rows.count < 5 then panes
      else View.column(header, panes, footer)

    root
      .shortcuts(Shortcut(Key.Text('g'), "Golden", Msg.CaptureBaseline(eval.currentGolden)))
      .withTheme(s.palette.theme)
  }

  private def plainSummary(s: State): Block =
    val eval = evaluate(s, defaultPreviewArea)
    val goldenLines = GoldenCodec.encode(eval.currentGolden).map(_.lineCount).getOrElse(0)
    Block(
      Vector(
        Line.plain("Moon Lander developer tooling playground (simulated)"),
        Line.plain(
          s"Preset: ${s.preset.label} | Viewport: ${eval.viewport.columns.count}x${eval.viewport.rows.count} | Overlay: ${s.overlay.label} | Defect: ${s.defect.label}"
        ),
        Line.plain(
          s"Layout nodes: ${eval.tree.flatten.size} | Max layer: L${eval.tree.maxLayer.depth}"
        ),
        Line.plain(eval.report.render),
        Line.plain(
          s"Golden (${s.goldenMode.wireTag}): $goldenLines lines encoded via # moon-lander-tui-golden v1"
        ),
        Line.plain(
          "Interactive shortcuts: 1-4 preset, o overlay, b defect, g golden, m mode, v viewport, t theme, [ ] inspector tab, q quit"
        )
      )
    )
  end plainSummary

  def application(launch: Theme): App[State, Msg] =
    val choices = palettes(launch)
    val initialState = State(
      preset = TargetPreset.FormAndPopover,
      defect = DefectMode.Clean,
      previewSize = PreviewSize.Auto,
      overlay = OverlayMode.Enabled,
      tab = InspectorTab.Audit,
      selectedNode = NodeIndex.zero,
      goldenMode = GoldenMode.Styled,
      baseline = None,
      inspectorScroll = ScrollState(),
      palette = choices.head
    )
    App(
      initial = initialState,
      update = update(choices),
      view = render,
      finished = _ => true,
      summary = plainSummary,
      shortcut = (_, key) =>
        key match
          case Key.Text('1') => Some(Msg.SelectPreset(TargetPreset.FormAndPopover))
          case Key.Text('2') => Some(Msg.SelectPreset(TargetPreset.DashboardGrid))
          case Key.Text('3') => Some(Msg.SelectPreset(TargetPreset.MultilingualScroll))
          case Key.Text('4') => Some(Msg.SelectPreset(TargetPreset.VirtualStream))
          case Key.Text('p') => Some(Msg.CyclePreset)
          case Key.Text('o') => Some(Msg.ToggleOverlay)
          case Key.Text('b') => Some(Msg.ToggleDefect)
          case Key.Text('m') => Some(Msg.ToggleGoldenMode)
          case Key.Text('v') => Some(Msg.CyclePreviewSize)
          case Key.Text('t') => Some(Msg.CycleTheme)
          case Key.Text('[') => Some(Msg.PrevTab)
          case Key.Text(']') => Some(Msg.NextTab)
          case Key.Text('q') | Key.F10 => Some(Msg.Quit)
          case _ => None
      ,
      theme = launch
    )
  end application

  val app: App[State, Msg] = application(orbit)
end Playground
