# Design

## Context

`moon-lander-tui` (`modules/tui`, cross-compiled on JVM, Scala.js, and Scala Native with zero third-party dependencies) already provides `View[M]`, `Layout[M]`, `TestApp[S, M]`, `Snapshot`, `CellRow` / `CellDiff`, `HitRegion[M]`, `Binding[M]`, `Routing`, `Workspace.deck`, and `Kit` controls. `moon-lander-tui-terminal` (`modules/tui-terminal`, JVM-only) provides `TerminalInput.Decoder`, `CharSource`, `Tui.drive`, and `Tui.runEventDriven`. `modules/tui-demo` provides `--gallery`, `--explorer`, `--commit`, `--settings`, and `--panes`.

This design introduces Milestone 6 developer tooling (`R58`–`R62`) while preserving zero overhead on production rendering paths, strict adherence to Domain Modeling Made Functional (opaque types, sealed enums, smart constructors, typed errors, no primitive obsession, no boolean lifecycle flags, immutable public collections), and 100% cross-platform purity in `modules/tui`.

## Goals / Non-Goals

**Goals:**
- Capture a complete, translated, viewport-clamped, monotonically layered `LayoutTree` lazily on demand (`TestApp.inspect`) across all containers (including `Workspace.deck` and `View.hitRegions`) with zero per-frame overhead when not inspecting.
- Provide non-modal `View.zstack` compositing and wide-Unicode-safe visual wireframe debugging (`LayoutDebugger.annotate`).
- Deliver a zero-false-positive, typed `FrameAudit` engine verifying overlaps, occlusion, bounds, overflow, focus, hover, and `Tab` reachability across all viewports (including all 17 gallery examples at `120x36`, `80x24`, `40x12`, and `1x1`).
- Define a deterministic, versioned, UTF-8 LF `GoldenCodec` supporting both `PlainText` and `Styled` (all 6 `Attribute`s + `Ink.Rgb`) cell verification with hostile-input bounds and exact round-trip laws across all three Scala targets, plus cross-platform symlink-safe JVM file storage (`GoldenFiles`).
- Unify virtual-time timers (`VirtualClock`), scripted multi-step verification (`TestHarness` with resize-aware `CellDiff.Grid`), and framing-preserving raw ANSI stream decoding (`RawInputDriver`) for sleep-free deterministic testing.
- Ship an interactive `--playground` workbench, `--gallery` `Debugger` (`d`) example, acceptance/BDD tests, fresh screenshots, and journey documentation.

**Non-Goals:**
- Changing existing `Snapshot.diff`, `Snapshot.diffCells`, `CellDiff.Grid.applyDamage(damage)`, `Tui.drive`, or `Tui.runEventDriven` wire protocols.
- Adding third-party dependencies to `modules/tui`, `modules/tui-terminal`, or `modules/tui-demo`.
- Performing file I/O inside `modules/tui` (file-backed golden helpers stay strictly in JVM `modules/tui-terminal`).

## Decisions

### INSP-1. Lazy layout-tree capture with strictly positive clip bounds and monotonic layers (Call)

Normal interactive rendering (`TestApp.paint`, `Tui.drive`, `Tui.runEventDriven`) only invokes `layout.draw(drawing)` and `layout.validRegions(drawing)`. `Layout[M]` therefore carries a lazy inspection thunk `inspectFor: Drawing => Vector[RawLayoutNode] = _ => Vector.empty` (mirroring `regionsFor` and `anchorsFor`) so normal frames perform zero inspection allocation or measurement.

```scala
opaque type LayerDepth = Int
object LayerDepth:
  val base: LayerDepth = 0
  def parse(value: Int): Option[LayerDepth] = Option.when(value >= 0)(value)
  extension (d: LayerDepth)
    def depth: Int = d
    def next: LayerDepth = if d < Int.MaxValue then d + 1 else d

opaque type NodeIndex = Int
object NodeIndex:
  val zero: NodeIndex = 0
  def parse(value: Int): Option[NodeIndex] = Option.when(value >= 0)(value)
  extension (i: NodeIndex) def index: Int = i

opaque type PositiveColumns = Int
object PositiveColumns:
  val one: PositiveColumns = 1
  def parse(value: Int): Option[PositiveColumns] = Option.when(value > 0)(value)
  extension (c: PositiveColumns)
    def value: Int = c
    def toColumns: Columns = Columns(c)

enum ClipStatus:
  case WithinBounds
  case ClippedHorizontal(columns: PositiveColumns)
  case ClippedVertical(rows: PositiveRows)
  case ClippedBoth(columns: PositiveColumns, rows: PositiveRows)

  def isClipped: Boolean = this != WithinBounds
  def overflowColumns: Columns = this match
    case ClippedHorizontal(c) => c.toColumns
    case ClippedBoth(c, _) => c.toColumns
    case _ => Columns(0)
  def overflowRows: Rows = this match
    case ClippedVertical(r) => r.toRows
    case ClippedBoth(_, r) => r.toRows
    case _ => Rows(0)

object ClipStatus:
  def fromSizes(assigned: Viewport, intrinsic: Viewport): ClipStatus =
    val oc = PositiveColumns.parse(intrinsic.columns.count - assigned.columns.count)
    val or = PositiveRows.parse(intrinsic.rows.count - assigned.rows.count)
    (oc, or) match
      case (None, None) => WithinBounds
      case (Some(c), None) => ClippedHorizontal(c)
      case (None, Some(r)) => ClippedVertical(r)
      case (Some(c), Some(r)) => ClippedBoth(c, r)

/** Makes unidentifiable focusable nodes unrepresentable at compile time. */
enum NodeIdentity:
  case Passive(id: Option[Id])
  case Focusable(id: Id)

  def idOption: Option[Id] = this match
    case Passive(opt) => opt
    case Focusable(id) => Some(id)

  def isFocusable: Boolean = this.isInstanceOf[Focusable]

enum NodeKind:
  case Root, HStack, VStack, Grid, ZStack, Panel, Border, Dialog, Padding, Align
  case Scroll, VirtualList, Control, Overlay, Popover, Toast, Scope, Leaf

final class LayoutNode private[app] (
    val index: NodeIndex,
    val kind: NodeKind,
    val label: Option[PrintableCells],
    val identity: NodeIdentity,
    val assigned: Rect,
    val intrinsic: Viewport,
    val clipped: ClipStatus,
    val layer: LayerDepth,
    val children: Vector[LayoutNode]
):
  def id: Option[Id] = identity.idOption
  def isFocusable: Boolean = identity.isFocusable

final class LayoutTree private[app] (
    val viewport: Viewport,
    val root: LayoutNode,
    val focus: Option[Id],
    val hovered: Option[Id],
    val conflicts: Set[Id],
    val routingDepth: LayerDepth
):
  def flatten: Vector[LayoutNode]
  def nodeAt(index: NodeIndex): Option[LayoutNode]
  def findById(id: Id): Option[LayoutNode]
  def hitTest(point: Point): Vector[LayoutNode]
  def overflowNodes: Vector[LayoutNode]
  def renderTree: String
```

- **Complete container coverage:** `View.split` (`HStack`/`VStack`), `View.gridWith` (`Grid`), `View.zstack` (`ZStack`), `View.frame` (`Panel`/`Border`/`Dialog`), `View.pad` (`Padding`), `View.align` (`Align`), `View.scope` (`Scope`), `View.interactiveControl` (`Control`), `View.hitRegions` / `View.contextualHitRegions` / `View.text` / `View.styled` / `View.line` / `View.paragraph` / `View.richText` (`Leaf`), `Kit.scroll` (`Scroll`), `VirtualListView` (`VirtualList`), `Workspace.deck` (active pane's `inspectFor`), `View.overlayLayout` (`Overlay` / `Popover`), and `Feedback.applyToastsDynamic` (`Toast`) all compose `inspectFor` lazily.
- **Strictly monotonic `LayerDepth` across stacked overlays, portals, and toasts:** Rather than always assigning `LayerDepth(1)`, `overlayLayout` and `Feedback.applyToastsDynamic` compute `baseMax = max(base.routing.depth, maxLayer(baseNodes, baseRegions))` and shift the added overlay/portal/toast nodes and hit regions by `baseMax.next` so base (`0`) < modal/popover 1 (`1`) < nested popover 2 (`2`) < corner toasts (`3`) never collide.
- **`Phase.Stopped` behavior:** `TestApp.inspect` on a stopped `TestApp` returns a valid `LayoutTree` containing only `NodeKind.Root` at `snapshot.size`, empty children, `focus = None`, `hovered = None`, `conflicts = Set.empty`, `routingDepth = LayerDepth.base`.

### ZSTK-1. Non-modal `View.zstack` and wide-Unicode-safe visual debugger overlay (Call)

```scala
enum LayerOrigin:
  case Aligned(horizontal: Alignment, vertical: VerticalAlignment)
  case Offset(point: Point)

final case class ZLayer[+M](
    view: View[M],
    origin: LayerOrigin = LayerOrigin.Aligned(Alignment.Left, VerticalAlignment.Top)
)

enum DebugLayerToggle:
  case Bounds, Labels, Findings

final case class DebugOverlayOptions(
    layers: Set[DebugLayerToggle] = Set(DebugLayerToggle.Bounds, DebugLayerToggle.Labels, DebugLayerToggle.Findings),
    selectedNode: Option[NodeIndex] = None,
    highlightFindings: Vector[AuditFinding] = Vector.empty
)
```

- **`View.zstack[M](base: View[M], overlays: ZLayer[M]*): View[M]` sizing and clamping:**
  - `base` is laid out at full `size`.
  - For each `ZLayer(child, origin)`, each axis checks `child.spec.{width,height}.sizing`: ONLY explicit `Some(Sizing.Fill(_))` fills the axis; `None` and `Some(Sizing.Fit)` measure via `child.measure(size, theme)` (matching `View.align` so `ZLayer(View.text("HUD"), Aligned(Right, Top))` does not blank the top row).
  - `(dx, dy)` is computed from `origin` (`Aligned` within `size`, or `Offset(point)` clamped to `size`), and `visibleRect = Rect(Point(dx, dy), childArea).intersect(Rect.atOrigin(size))` clips `child`'s `regionsFor`, `anchorsFor`, `toastsFor`, `inspectFor`, and `bindings` (marking any binding clipped to empty as `BindingVisibility.ScrolledOut` or dropping out-of-viewport bounds) so no coordinate can exceed `size`.
  - Routing, `backdrop`, `portals`, and `toastsFor` merge across `base` and `overlays` using the same modal-promotion rule as `View.split`.
  - Pixel compositing uses a `CellRow`-based cell canvas repairing any orphaned half of a width-2 CJK/emoji glyph to a styled space.
- **`LayoutDebugger.annotate(snapshot: Snapshot, tree: LayoutTree, theme: Theme = Theme.dark, options: DebugOverlayOptions = DebugOverlayOptions()): Snapshot`:** Uses the same wide-Unicode-safe `CellRow` canvas, drawing wireframe edges (`┌─┐│└┘`), clipped `[kind#id]` badges, a distinct focus/accent outline for `selectedNode`, and failure-role outlines for `highlightFindings` rects, strictly clamped to `snapshot.size` down to `1x1`.

### AUDT-1. Zero-false-positive typed `FrameAudit` engine (Owner)

```scala
enum AuditSeverity:
  case Info, Warning, Error

enum AuditRule:
  case DuplicateId, OverlappingControls, OutOfBounds, OccludedControl
  case FocusMissing, FocusTargetAbsent, HoverMismatch
  case TabTrapped, UnreachableByTab, UnclickableTarget
  case LayoutOverflow, ZeroSizedControl

  def defaultSeverity: AuditSeverity = this match
    case DuplicateId | OverlappingControls | OutOfBounds | OccludedControl |
        FocusMissing | FocusTargetAbsent | HoverMismatch =>
      AuditSeverity.Error
    case UnreachableByTab | UnclickableTarget | LayoutOverflow | ZeroSizedControl =>
      AuditSeverity.Warning
    case TabTrapped =>
      AuditSeverity.Info

opaque type PositiveCount = Int
object PositiveCount:
  val one: PositiveCount = 1
  def parse(value: Int): Option[PositiveCount] = Option.when(value > 0)(value)
  extension (c: PositiveCount) def value: Int = c

opaque type DuplicateCount = Int
object DuplicateCount:
  val two: DuplicateCount = 2
  def parse(value: Int): Option[DuplicateCount] = Option.when(value >= 2)(value)
  extension (c: DuplicateCount) def value: Int = c

enum Occluder:
  case Control(id: Id)
  case Anonymous
  case MultipleControls(first: Id, second: Id, rest: Vector[Id])
  case MixedWithAnonymous(first: Id, rest: Vector[Id])

enum AuditFinding:
  case DuplicateId(id: Id, occurrences: DuplicateCount)
  case OverlappingControls(first: Id, second: Id, overlap: Rect, layer: LayerDepth)
  case OutOfBounds(subject: Option[Id], rect: Rect, viewport: Viewport)
  case OccludedControl(id: Id, coveredBy: Occluder, rect: Rect)
  case FocusMissing(targetCount: PositiveCount)
  case FocusTargetAbsent(focused: Id)
  case HoverMismatch(expected: Option[Id], actual: Option[Id], position: Point)
  case TabTrapped(id: Id)
  case UnreachableByTab(id: Id)
  case UnclickableTarget(id: Id)
  case LayoutOverflow(subject: Option[Id], kind: NodeKind, assigned: Rect, intrinsic: Viewport)
  case ZeroSizedControl(id: Id, kind: NodeKind)

  def rule: AuditRule
  def severity: AuditSeverity = rule.defaultSeverity
  def region: Option[Rect]
  def summary: String

enum TabAuditPolicy:
  case VerifyCycle, SkipCycle

final case class AuditConfig(
    excludedRules: Set[AuditRule] = Set.empty,
    tabAudit: TabAuditPolicy = TabAuditPolicy.VerifyCycle
)

final case class AuditReport(viewport: Viewport, findings: Vector[AuditFinding]):
  def errors: Vector[AuditFinding]
  def warnings: Vector[AuditFinding]
  def infos: Vector[AuditFinding]
  def isClean: Boolean            // errors.isEmpty
  def isStrictClean: Boolean      // errors.isEmpty && warnings.isEmpty
  def withMinSeverity(min: AuditSeverity): AuditReport
  def render: String
```

**Visibility and accuracy invariants (zero false positives):**
1. **`BindingVisibility` and `Layout.activeBindingsFor`:** `private[app] enum BindingVisibility { case Visible, ScrolledOut, KeyboardOnly }` on `Binding`.
   - `Kit.scroll` checks intersection against `clamped` (current scroll offset, before `ensured` projection) and preserves any existing non-`Visible` visibility for nested scrolls.
   - `Workspace.deck` supplies dynamic `Layout.activeBindingsFor` returning only the active pane's bindings for the current `Drawing` (propagated through containers).
   - `Kit.tabs` marks its static-page synthetic binding as `KeyboardOnly`.
   - `UnclickableTarget` only inspects `BindingVisibility.Visible` targets missing a visible `HitRegion`.
2. **Duplicate IDs across both bindings and hit regions:** `DuplicateId` counts duplicates in both `layout.bindings` and raw `regionsFor(drawing)` (catching colliding `Kit.scroll` `vtrack`/`vthumb` IDs) with `DuplicateCount >= 2`.
3. **Same-layer focusable overlap & typed `Occluder`:** `OverlappingControls` checks pairs of distinct `PressFocus.Focus` regions sharing the same `LayerDepth`. `OccludedControl` computes exact viewport-clamped cell coverage against later-painted regions on the same layer and constructs `Occluder.Control`, `Occluder.Anonymous`, `Occluder.MultipleControls`, or `Occluder.MixedWithAnonymous` with zero forged sentinel IDs and empty/singleton multi-occluders unrepresentable at compile time.
4. **Scroll-aware overflow:** `LayoutOverflow` (`Warning`) skips `NodeKind.Scroll`, `NodeKind.VirtualList`, and descendants inside a `NodeKind.Scroll` subtree.
5. **Directly testable focus/hover invariants (`AuditSubject`):** `FrameAudit.auditModel(subject: AuditSubject, config: AuditConfig)` accepts explicit `(viewport, frame, tree, targets, rawRegions, focus, hovered, pointerPosition)` so `FocusMissing`, `FocusTargetAbsent`, and `HoverMismatch` are directly verified in `FrameAuditTest`. `TestApp.audit` delegates to `auditModel` (and on `Phase.Stopped` checks only frame bounds; on `layout.targets.isEmpty` such as `0x0` resize, never flags `FocusPath`'s retained resize memory).
6. **Non-mutating `Tab`-cycle termination:** Steps `Tab` on an immutable copy up to `targets.size + 1` times, stopping immediately on `cur.stopped`, `cur.focus == prevFocus`, or returning to `startFocus` after `>= 1` step. Stalling on a target with `local(Key.Tab).isDefined` emits `TabTrapped(id)` (`Info`) without emitting spurious `UnreachableByTab` for targets blocked behind the trap; stalling without a local `Tab` handler or completing a partial cycle emits `UnreachableByTab(id)` (`Warning`) for each unvisited target.

### GOLD-1. Canonical cross-platform `GoldenCodec` (v1) and symlink-safe JVM `GoldenFiles` (Call)

Unify `private[tui] EffectiveStyle` in `RenderDiff.scala` into public `CellStyle`:

```scala
final case class CellStyle(
    foreground: Option[Ink],
    background: Option[Ink],
    attributes: Set[Attribute]
):
  def isDefault: Boolean = foreground.isEmpty && background.isEmpty && attributes.isEmpty
  def toStyle: Style

enum GoldenMode:
  case PlainText, Styled

opaque type GoldenName = String
object GoldenName:
  // Lowercase-only ^[a-z0-9]([a-z0-9._-]{0,126}[a-z0-9])?$, rejects "..",
  // and rejects Windows reserved stems (con, prn, aux, nul, com1..9, lpt1..9) before first '.'.
  def parse(raw: String): Option[GoldenName]

opaque type ThemeTag = String
object ThemeTag:
  // Non-empty ^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$ (no CR/LF/whitespace).
  def parse(raw: String): Option[ThemeTag]

enum GoldenError:
  case EmptyInput
  case InputTooLarge(actual: CharCount, max: GoldenCharLimit)
  case InvalidHeader(line: LineNumber)
  case UnsupportedVersion(found: String)
  case InvalidViewport(detail: String)
  case ViewportLimitExceeded(size: Viewport)
  case InvalidMode(found: String)
  case InvalidThemeTag(found: String)
  case UnknownHeaderKey(key: String, line: LineNumber)
  case RowCountMismatch(expected: Rows, actual: Rows)
  case InvalidTextRow(row: Rows, detail: String)
  case RowWidthMismatch(row: Rows, expected: Columns, actual: Columns)
  case PaletteLimitExceeded(max: PaletteLimit)
  case InvalidStyleLegend(line: LineNumber, detail: String)
  case InvalidStyleRow(row: Rows, detail: String)
  case StyleWidthMismatch(row: Rows, expected: Columns, actual: ColumnSum)
  case WideStyleSplit(row: Rows, column: Columns)
  case UnexpectedTrailingContent(line: LineNumber)

final class GoldenFrame private (
    val viewport: Viewport,
    val mode: GoldenMode,
    val rows: Vector[CellRow],
    val themeTag: Option[ThemeTag]
)
object GoldenFrame:
  def capture(snapshot: Snapshot, mode: GoldenMode = GoldenMode.PlainText, themeTag: Option[ThemeTag] = None): GoldenFrame
  def fromRows(viewport: Viewport, mode: GoldenMode, rows: Vector[CellRow], themeTag: Option[ThemeTag] = None): Either[GoldenError, GoldenFrame]

final case class StyleCellDiff(column: Columns, expected: CellStyle, actual: CellStyle)
final case class GoldenRowDiff(
    row: Rows,
    expected: ExpectedRow,
    actual: ActualRow,
    firstDiffColumn: Columns,
    styleDiffs: Vector[StyleCellDiff]
)
enum GoldenVerdict:
  case Match
  case ViewportMismatch(expected: Viewport, actual: Viewport)
  case ModeMismatch(expected: GoldenMode, actual: GoldenMode)
  case Diff(rows: Vector[GoldenRowDiff])
```

- **Canonical `# moon-lander-tui-golden v1` grammar:**
  - Always emits LF (`\n`); decoder normalizes CRLF to LF before parsing.
  - Limits: `maxInputChars = 2 * 1024 * 1024`, `maxColumns = 512`, `maxRows = 512`, `maxPaletteEntries = 4096`.
  - Header lines in order: `# moon-lander-tui-golden v1`, `viewport: <W>x<H>`, `mode: plain|styled`, optional `theme: <ThemeTag>`, then `--- text ---` (rejecting any unknown header key or version != `v1`).
  - Text rows: exactly `H` lines framed as `|<row>|`. Outer `|` delimiters are stripped; `PrintableCells.sanitize(rawRow).value == rawRow` must hold (rejecting raw ESC/control/bidi chars via `InvalidTextRow`), and display width must equal `W`.
  - Style section (iff `mode == Styled`): `--- styles ---`, contiguous palette lines `s0: ...` through `s<K-1>: ...` (`default` or tokens from `fg=<ink>`, `bg=<ink>`, `bold`, `dim`, `italic`, `underline`, `reverse`, `strike` in fixed canonical order on encode; `<ink>` is lowercase named `Ink` or lowercase `#rrggbb` with case-insensitive hex decode), followed by `H` row lines `r<i>: s<id>*<count> ...` (or `r<i>:` when `W == 0`), summing counts in `Long` with `1 <= count <= W`, validating exact width `== W` and matching style IDs across every width-2 lead + continuation pair (`WideStyleSplit`). Trailing non-empty content fails with `UnexpectedTrailingContent`.
- **JVM file helper (`GoldenFiles` in `modules/tui-terminal`):**
  ```scala
  enum GoldenPolicy:
    case VerifyOnly, Update

  enum GoldenFileError:
    case EncodeFailed(error: GoldenError)
    case DecodeFailed(error: GoldenError)
    case MissingBaseline(name: GoldenName)
    case PathEscape(name: GoldenName)
    case NotRegularFile(name: GoldenName)
    case DirectoryInvalid(detail: String)
    case FileTooLarge(name: GoldenName, actual: ByteCount, max: ByteLimit)
    case IoFailure(detail: String)

  object GoldenFiles:
    def verify(
        dir: java.nio.file.Path,
        name: GoldenName,
        actual: GoldenFrame,
        policy: GoldenPolicy = GoldenPolicy.VerifyOnly
    ): Either[GoldenFileError, GoldenVerdict]
  ```
  - Containment protocol (Linux, macOS `/var` -> `/private/var`, Windows): resolve `realDir = dir.toRealPath()` (creating `dir` under `Update` only after verifying its deepest existing ancestor via `toRealPath()`); check `target = realDir.resolve(s"${name.value}.golden")`; reject `Files.isSymbolicLink(target)` via `LinkOption.NOFOLLOW_LINKS` (blocks both live and dangling symlinks); if existing, reject non-regular files and verify `target.toRealPath().getParent == realDir` plus `Files.size(target) <= maxInputBytes` before reading; under `Update`, write UTF-8 LF bytes via `Files.createTempFile(realDir, s".${name.value}.", ".tmp")` with `finally` delete-if-exists cleanup and move with `ATOMIC_MOVE, REPLACE_EXISTING` falling back to `REPLACE_EXISTING` on `AtomicMoveNotSupportedException`.

### TIME-1. Immutable `VirtualClock`, resize-aware `TestHarness`, and framing-preserving `RawInputDriver` (Call)

```scala
opaque type VirtualMillis = Long    // >= 0L
opaque type DelayMillis = Long      // >= 0L
opaque type IntervalMillis = Long   // >= 1L
opaque type TimerId = Long          // monotonic >= 1L
opaque type MaxFirings = Int        // 1..100000
opaque type StepIndex = Int         // >= 0

enum TimerKind:
  case OneShot
  case Repeating(interval: IntervalMillis)

enum AdvanceStatus:
  case Completed, Capped

final case class ScheduledTimer[+M](
    id: TimerId,
    dueAt: VirtualMillis,
    kind: TimerKind,
    message: M
)

enum ScriptStep[+M]:
  case Press(key: Key)
  case Paste(raw: String)
  case Click(point: Point, button: MouseButton = MouseButton.Left)
  case MoveTo(point: Point)
  case Wheel(direction: WheelDirection, point: Point)
  case Drag(from: Point, to: Point, button: MouseButton = MouseButton.Left)
  case Resize(size: Viewport)
  case Send(message: M)
  case ScheduleOnce(delay: DelayMillis, message: M)
  case ScheduleEvery(interval: IntervalMillis, message: M)
  case CancelTimer(id: TimerId)
  case Advance(delta: DelayMillis, maxFirings: MaxFirings = MaxFirings.default)
  case TickNext

final case class RecordedStep[+M](
    index: StepIndex,
    step: ScriptStep[M],
    snapshot: Snapshot,
    damage: CellDamage,
    audit: AuditReport,
    advanceStatus: Option[AdvanceStatus] = None
)
```

- **`VirtualClock` overflow safety:** When a `Repeating(interval)` timer fires at `dueAt`, if `Long.MaxValue - dueAt.value < interval.value`, it is NOT re-enqueued (no strictly later timestamp exists), preventing 0ms burst loops at `Long.MaxValue`. `advanceToNext` returns `(nextClock, Vector[M])` delivering all timers sharing the earliest `dueAt` in ascending `TimerId` order (or empty `Vector` when no timers are scheduled).
- **Resize-aware `CellDiff.Grid` equivalence:** `CellDiff.Grid` gains additive `def applyDamage(damage: CellDamage, targetSize: Viewport): Grid` resetting to `Grid.fromSnapshot(Snapshot(targetSize, frame))` on `CellDamage.Repaint(frame)`. `TestHarness` retains `initialSnapshot: Snapshot`, and `verifyCellDiffEquivalence` folds `applyDamage(step.damage, step.snapshot.size)` across every `RecordedStep` verifying `equivalentTo(Grid.fromSnapshot(step.snapshot))` on every step including grow, shrink, and `1x1` resizes.
- **`RawInputDriver` framing preservation (`modules/tui-terminal`):**
  ```scala
  enum RawDecoderStatus:
    case Ready, DrainingPaste, Finished

  final case class RawFeedResult[S, M](
      app: TestApp[S, M],
      events: Vector[Event[Nothing]],
      status: RawDecoderStatus
  )
  ```
  - **Lifecycle state:** One private lifecycle enum `RawDriverState` (`case Open(utf8: Utf8StreamBuffer, source: ChunkCharSource, decoder: TerminalInput.Decoder)` vs `case Finished`), owned solely by `RawInputDriver` — zero separate boolean flags.
  - **Incomplete-chunk vs timeout separation:** `TerminalInput.scala` adds `private[tui] Read.Incomplete` (never returned by JLine `Screen.charSource`, so live terminal behavior is unchanged). During `feed(raw: String, app)` / `feedUtf8(bytes: IArray[Byte], app)`, `ChunkCharSource` checkpoints before each `decodeOne` call and returns `Read.Incomplete` when the buffered chunk ends mid-sequence:
    - In `DecodeMode.DrainingPaste`: `drainPasteRemainder` keeps `mode = DecodeMode.DrainingPaste(matched)` and stops cleanly until the next chunk supplies the closing `\u001b[201~`.
    - In `DecodeMode.Normal`: if `decodeOne` encounters `Read.Incomplete` on a trailing `\u001b`, incomplete CSI/SS3/SGR body, trailing high surrogate, or unclosed `\u001b[200~` paste (below `maxPasteChars`), `ChunkCharSource` rolls back to the checkpoint so the incomplete tail stays buffered for the next `feed`.
    - `feedUtf8(bytes: IArray[Byte], app)` accepts immutable `IArray[Byte]` and uses a persistent `CharsetDecoder` (`CodingErrorAction.REPLACE`) carrying partial multi-byte UTF-8 sequences across chunks.
    - Explicit `flushTimeout(app)` temporarily switches `ChunkCharSource` to return `Read.Expired` (emitting bare `Key.Escape` or flushing an unclosed paste), and `finish(app)` flushes the UTF-8 decoder with `endOfInput = true`, delivers `Read.Eof`, and transitions to `RawDriverState.Finished`.

### PLAY-1. Interactive `--playground` workbench and `--gallery` `Debugger` (`d`) (Call)

- `Playground.scala` in `modules/tui-demo` provides a runnable interactive component inspector launched via `java @target/tui.args --playground` on `Tui.runEventDriven` (zero idle redraws).
- **State modeling:** Pure immutable `Playground.State` with closed enums `TargetPreset` (`FormAndPopover`, `DashboardGrid`, `MultilingualScroll`, `VirtualStream`), `DefectMode` (`Clean`, `Injected`), `PreviewSize` (`Auto`, `Wide60x18`, `Compact36x12`, `Tiny24x8`), `OverlayMode` (`Enabled`, `Disabled`), `InspectorTab` (`Audit`, `Golden`, `Props`), and `PlaygroundFocus` (`Preview`, `Tree`, `Inspector`).
- **Click-to-inspect:** Clicking inside the preview pane maps to preview-local coordinates, queries `previewTree.hitTest(localPt)` to select the innermost node in the Layout Tree pane, and highlights its bounding box in the wireframe overlay.
- **Plain and machine modes:** `--playground --plain` prints a clean escape-free report of the target layout tree, audit summary, and golden verification status to stderr (empty stdout); `--playground --machine` exits 0 with empty stdout and stderr.
- **`Gallery.Sample.Debugger` (`d`):** Adds a focused in-gallery interactive debugger demo showing wireframe toggle (`o`), defect injection (`b`), and golden baseline compare (`g`) inside `--gallery`, backed by a multi-viewport `FrameAudit` sweep verifying all 17 gallery examples report zero `Error` findings across `120x36`, `80x24`, `40x12`, and `1x1`.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Lazy `inspectFor` thunks could forget to translate/clip inside a container (`pad`, `panel`, `align`, `split`, `grid`, `zstack`, `scroll`, `deck`, `overlay`, `toasts`). | Property-based law suite (`LayoutInspectorLaws`) verifies every node's `assigned` rect stays inside `[0, viewport)`, every visible focusable control's `LayoutNode.assigned` agrees with `TestApp.regionOf(id)` across all containers, and `LayoutDebugger.annotate` stays within exact viewport bounds down to `1x1`. |
| False-positive `FrameAudit` errors on valid `Kit` widgets (scrolled-off controls, compact `Workspace.deck`, static `Kit.tabs`, scrollbar tracks/thumbs, overlays). | Model `BindingVisibility`, `LayerDepth`, and same-layer `PressFocus.Focus` overlap strictly; prove zero `Error` findings by running `FrameAudit` across all 17 gallery examples across `120x36`, `80x24`, `40x12`, and `1x1`. |
| Wide CJK/emoji cells split when `View.zstack` or `LayoutDebugger.annotate` draws an overlay rectangle across the middle of a width-2 glyph. | Composite exclusively through `CellRow` cell arrays repairing any orphaned `Glyph(width=2)` or `Continuation` to a styled space, verified by property laws across arbitrary CJK/emoji frames and overlay rects. |
| Split escape/SGR/paste/UTF-8 chunks could leak keystrokes through `RawInputDriver`. | Add `Read.Incomplete` + checkpoint rollback + persistent `CharsetDecoder` with explicit `flushTimeout`/`finish` lifecycle and regression tests for all 5 split cases. |
| Default PR CI runs only Linux JVM and skips Windows/macOS `GoldenFiles` and Scala.js/Native `tui`. | Apply PR CI labels `ci:windows`, `ci:macos`, `ci:js`, `ci:native` on the PR and require `ci-ok` green across all four slices alongside local `mise run check`. |
