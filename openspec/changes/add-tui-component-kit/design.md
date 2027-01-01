# Design

## Context

Milestones 1 and 2 (`add-tui-unicode-layout-scrolling`, `add-tui-interaction`) delivered pure Unicode 18.0.0 grapheme width and wrapping, constraint layout (`hstack`, `vstack`, `gridWith`, `pad`, `align`), 1D/2D `Kit.scroll` over interactive `View[M]`, canonical keyboard chords, sanitized bracketed paste, geometry-based mouse hit testing (`Point`, `Rect`, `HitRegion`, `HitTarget`, `PointerState`), collision-free hierarchical `Id` scopes, additive modal depth (`Routing.overlayOn`), overlay interior shields, and a bounded JVM wire decoder.

Building full terminal applications (such as configuration screens, dashboards, and wizards) now requires reusable form controls, layout chrome, feedback widgets, and anchored popovers that plug directly into the existing pure `View[M]` / `TestApp` / `Theme` architecture without introducing I/O, wall-clock nondeterminism, or primitive obsession.

See `proposal.md` for scope and `specs/terminal-component-kit/spec.md` for normative requirements `R43`–`R47`.

## Goals / Non-Goals

**Goals:**
- Keep `modules/tui` 100% pure Scala 3 (zero I/O, zero wall-clock calls, zero Kyo runtime dependencies), cross-compiled on JVM, Scala.js, and Scala Native.
- Obey the State Modelling Gate and Plain Type Gate across every new ADT (`CheckState`, `ToggleState`, `Orientation`, `InputMask`, `OptionCount`, `Severity`, `SelectState[+A]`, `MultiSelectState[A]`, `FieldLabel`, `IssueMessage`, `FieldNote`, `SpinnerStyle`, `SpinnerFrame`, `ToastId`, `PositiveTicks`, `ToastLimit`, `ToastLifetime`, `Toast`, `ToastStack`, `ToastCorner`, `Placement`, `PopoverGap`, `ValidationIssue`).
- Support keyboard, mouse, narrow terminals (`1x1`), and `NO_COLOR`/mono mode consistently across every component, with accurate intrinsic measurement inside `Kit.scroll` and `View.align`.
- Preserve full backward compatibility for existing `Role`, `Theme`, `View`, `Kit`, `TestApp`, `Tui`, and `Toolchain` callers.

**Non-Goals:**
- Multiline editing, selection ranges, undo/redo, OSC 52 clipboard, or fuzzy search (Milestone 4).
- Virtualized lists, event-driven runtime scheduling, inline non-alt-screen rendering, or terminal color-depth probing (Milestone 5).
- Disk/network persistence in `--settings` (simulated in-memory fixture only).

## Decisions

### CHR-1. Semantic Roles, Severity & Chrome Primitives (`Call`)

**Constraint:** Cards, badges, dividers, status bars, popovers, and toasts must integrate with `Theme.fromSettings` TOML skins and `Theme.midnight`, preserve distinct semantic colors for `Info`/`Success`/`Warning`/`Error` badges under both `Theme.dark` and `Theme.midnight`, degrade cleanly under `NO_COLOR`, measure intrinsically, and preserve child interactivity (including card footers and empty-state buttons).

**Chosen approach:**
1. Extend `enum Role` in `modules/tui/src/main/scala/moonrockz/lander/tui/Skin.scala` with:
   `Card`, `CardFrame`, `CardTitle`, `Badge`, `Divider`, `Popover`, `PopoverFrame`, `Toast`.
   `SkinSettings` derives snake_case keys (`card`, `card_frame`, `card_title`, `badge`, `divider`, `popover`, `popover_frame`, `toast`) automatically from `Role.values`. `Theme.midnight` defines cohesive defaults for all 8 roles (`Role.Badge -> Style.bg(Ink.Black).bold`, keeping foreground unset so semantic badge colors compose cleanly).
2. Add `enum Severity(val tone: Tone, val tag: String)`:
   - `Info` (`Tone.Heading`, `"INFO"`)
   - `Success` (`Tone.Success`, `"OK"`)
   - `Warning` (`Tone.Active`, `"WARN"`)
   - `Error` (`Tone.Failure`, `"ERR"`)
3. Public chrome API in `Kit` (`Chrome.scala` exposed via `Kit`):
   ```scala
   def badge(label: String, severity: Severity = Severity.Info): View[Nothing]
   def styledBadge(label: String, style: Style): View[Nothing]
   def divider(label: Option[String] = None): View[Nothing]
   def verticalDivider: View[Nothing]
   def card[M](
       title: Option[String] = None,
       badge: Option[Line] = None,
       footer: Option[View[M]] = None
   )(body: View[M]): View[M]
   def statusBar(
       left: Vector[Line],
       center: Vector[Line] = Vector.empty,
       right: Vector[Line] = Vector.empty,
       separator: String = " | "
   ): View[Nothing]
   def emptyState[M](
       title: String,
       detail: String,
       action: Option[View[M]] = None
   ): View[M]
   ```
   - **`Kit.badge`:** Computes semantic base style from `theme(severity.tone)` (falling back to distinct `Cyan.bold`/`Yellow.bold` for `Info`/`Warning` when a theme collapses `heading.foreground == active.foreground` as `Theme.midnight` does) and overlays `theme.roles.getOrElse(Role.Badge, Style.default.reverse)`, preserving all 4 severity colors under both `Theme.dark` and `Theme.midnight` while honoring TOML `badge.background` / `badge.foreground` overrides.
   - **`Kit.card`:** Framed container styled with `Role.Card`, `Role.CardFrame`, `Role.CardTitle` and 1-column horizontal inner padding. When `available.columns >= 5 && available.rows >= 3`, its `measureFn` subtracts 4 horizontal cols (2 border + 2 padding) and 2 vertical border rows before measuring `body` and `footer`, ensuring wrapped paragraphs inside `Kit.scroll` never under-measure. When collapsing on `< 5` cols or `< 3` rows, renders `body` and `footer` (preserving interactive `footer` bindings).
   - **`Kit.statusBar`:** Joins `left`, `center`, and `right` segments with sanitized `separator`. When `cw > 0 && lw + leftGap + cw + rightGap + rw <= w`, places `center` at `((w - cw) / 2).max(minX).min(maxX)` where `minX = if lw > 0 then lw + 1 else 0` and `maxX = (if rw > 0 then w - rw - 1 else w) - cw` (guaranteed zero overlap). Otherwise drops `center` and lays out `left` and `right` without overlap within `w`.
   - **`Kit.emptyState` & intrinsic control measurement:** Add optional `measure: (Viewport, Theme) => Viewport = (size, _) => size` to `View.interactiveControl`, give `Kit.button` intrinsic size `(Line.plain(s"> [ $label ]").width, Rows(1))`, and give every form/chrome/feedback control an exact `measureFn` so `Kit.emptyState` centers `title`, wrapped `detail`, and `action` cleanly inside `View.align(Alignment.Center, VerticalAlignment.Middle)` and `Kit.scroll` computes exact scrollable heights.

**Alternative rejected:** Using `theme.style(Role.Badge, severity.tone)` loses `Severity` colors whenever `Role.Badge` is populated; naive `center` at `(w - cw) / 2` overlaps wide `left`/`right` zones; default `measureFn = (size, _) => size` breaks centering on `Kit.button`.

### POP-1. Anchor Rects, `PopoverGeometry` & Single-Pass Portal Hoisting (`Call`)

**Constraint:** Both `View.popover` and open `Kit.select` dropdowns must float over padded, bordered, and scrolled containers relative to the screen-space anchor rectangle, flip automatically when near viewport edges, clamp strictly inside `[0, viewport)`, keep `0x0` modal isolation intact, respect `Workspace.deck` active-pane visibility, detect duplicate non-interactive `.anchor(id)` collisions without self-conflicting on `control(id).anchor(id)`, hide blocked global hints in `View.withHints`, keep `View.withToasts` clickable above open popovers/selects, and avoid double layout evaluation.

**Chosen approach:**
1. **Axis-safe `PopoverGap` and overflow-safe `PopoverGeometry.place`:**
   ```scala
   enum Placement:
     case BelowStart, BelowEnd, AboveStart, AboveEnd, RightStart, LeftStart

   /** Non-negative cell separation between anchor and popover (distinct from Columns/Rows). */
   opaque type PopoverGap = Int
   object PopoverGap:
     val zero: PopoverGap = 0
     val one: PopoverGap = 1
     def parse(cells: Int): Option[PopoverGap] = Option.when(cells >= 0)(cells)
     extension (gap: PopoverGap) def cells: Int = gap

   object PopoverGeometry:
     def place(
         anchor: Rect,
         desired: Viewport,
         viewport: Viewport,
         preferred: Placement = Placement.BelowStart,
         gap: PopoverGap = PopoverGap.zero
     ): Rect
   ```
   Exact `Long` arithmetic for all 6 `Placement` cases (returning `Rect.empty` if `viewport` or `desired` has 0 width or height):
   - `vw = viewport.columns.count.toLong`, `vh = viewport.rows.count.toLong`, `w = desired.columns.count.toLong.min(vw)`, `h = desired.rows.count.toLong.min(vh)`, `g = gap.cells.toLong`.
   - `ax = anchor.x.count.toLong`, `ay = anchor.y.count.toLong`, `ar = ax + anchor.width.count.toLong`, `ab = ay + anchor.height.count.toLong`.
   - `spaceBelow = (vh - ab - g).max(0L)`, `spaceAbove = (ay - g).max(0L)`, `spaceRight = (vw - ar - g).max(0L)`, `spaceLeft = (ax - g).max(0L)`.
   - `BelowStart`: `rawY = if spaceBelow >= h || spaceBelow >= spaceAbove then ab + g else ay - g - h`; `rawX = ax`.
   - `BelowEnd`: same `rawY`; `rawX = ar - w`.
   - `AboveStart`: `rawY = if spaceAbove >= h || spaceAbove >= spaceBelow then ay - g - h else ab + g`; `rawX = ax`.
   - `AboveEnd`: same `rawY`; `rawX = ar - w`.
   - `RightStart`: `rawX = if spaceRight >= w || spaceRight >= spaceLeft then ar + g else ax - g - w`; `rawY = ay`.
   - `LeftStart`: `rawX = if spaceLeft >= w || spaceLeft >= spaceRight then ax - g - w else ar + g`; `rawY = ay`.
   - Clamp: `x = rawX.max(0L).min(vw - w).toInt`, `y = rawY.max(0L).min(vh - h).toInt`, return `Rect(Point(Columns(x), Rows(y)), Viewport(Columns(w.toInt), Rows(h.toInt)))`.

2. **Single-pass `Layout`-level overlay, `Drawing`-aware `anchorsFor`, and unified portal hoisting:**
   Extend `private[app] case class Layout[+M]` with:
   - `anchorsFor: Drawing => Vector[(Id, Rect)] = (_: Drawing) => Vector.empty`
   - `portals: Vector[Portal[M]] = Vector.empty`
   where `private[app] final case class Portal[+M](anchorId: Id, popup: View[M], limit: Viewport, placement: Placement, gap: PopoverGap, onBackdrop: Option[M])`.
   - **Single-pass `View.overlayLayout`:** Factor `overlayAt` into `overlayLayout(base: Layout[N], size: Viewport, theme: Theme, top: View[N], limit: Viewport, anchor: Option[(Columns, Rows)], onBackdrop: Option[N], extraRegions: Vector[HitRegion[N]])` so overlaying onto an already-computed `base: Layout` NEVER re-evaluates `base.layout` (`O(1)` per overlay).
   - **Unified portal hoisting:** Both `view.popover(anchorId, popup, limit, placement = Placement.BelowStart, onBackdrop = None, gap = PopoverGap.zero)` and open `Kit.select` append a `Portal` to `Layout.portals` rather than overlaying locally inside a narrow or scrolled parent.
   - **Anchor registration & duplicate detection:** `View.interactiveControl(id)` emits `Vector(id -> bounds)`; `view.anchor(id)` emits `(id -> Rect.atOrigin(size)) +: child.anchorsFor(drawing).filterNot(_._1 == id)` (so `control(id).anchor(id)` overrides without self-conflict, while sibling duplicates produce `count > 1` and are ignored alongside `layout.conflicts`).
   - **Propagation invariants:**
     - `Layout.translate` / `Layout.clipRegions`: translate and clip `anchorsFor` (dropping empty clipped rects).
     - `View.scope(prefix)`: prefixes every anchor key with `prefix / id` and transforms each portal to `p.copy(anchorId = prefix / p.anchorId, popup = p.popup.scope(prefix))`.
     - `View.withTheme(theme)`: wraps each portal's `popup` in `.withTheme(theme)`.
     - `View.split` / `View.gridWith`: when any child has `routing != Routing.Normal` (modal), uses ONLY that modal child's `anchorsFor` and `portals` (suppressing background siblings).
     - `Workspace.deck`: selects any pane with `routing != Routing.Normal || portals.nonEmpty` first; otherwise exposes `anchorsFor = drawing => activePane(drawing).fold(Vector.empty)(_.anchorsFor(drawing))` so hidden panes never leak anchors.
     - `Kit.scroll`: at `0x0`, still lays out `content` at `0x0` solely to preserve `routing`, `backdrop`, and `portals` (keeping `bindings`, `anchorsFor`, `regionsFor`, and `draw` empty so `zero.focus.isEmpty` holds AND open modals/selects cannot leak `q`!). At non-empty sizes, shifts/clips `childLayout.anchorsFor` into `inner` and forwards `childLayout.portals`.
     - `View.withHints`: hides `global` hints whenever `child.routing != Routing.Normal || child.portals.nonEmpty`.
     - `View.overlayAt` / `overlayLayout`: discards `base.portals` (so background portals never pierce an outer modal) and retains `above.portals`.
   - **Portal resolution (`View.resolvePortals`):**
     - `TestApp.mount` passes `baseFocusHint = prior.layers.headOption.flatten.orElse(Option.when(prior.layers.size <= 1)(request).flatten)` to `View.resolvePortals(rawLayout, size, theme, baseFocusHint)` (bounded depth <= 4).
     - For each layer, evaluates `layerAnchors = current.anchorsFor(Drawing(Vector(baseFocusHint), Focus.Active))` ONCE before folding `current.portals`, looking up each portal's `anchorId` in `layerAnchors` (requiring exact count == 1 and `!current.conflicts(anchorId)`), placing via `PopoverGeometry.place` (or centered fallback if absent), and folding with `overlayLayout`.
     - `View.withToasts` resolves `base.portals` FIRST (using `View.resolvePortals`), then paints toasts and appends toast dismiss `HitRegion`s ON TOP so visible toasts remain clickable even while a `Kit.select` or `View.popover` is open!

```mermaid
sequenceDiagram
  participant Form as Kit.scroll(Form)
  participant Select as Kit.select(Open)
  participant Toasts as View.withToasts
  participant Root as TestApp.mount
  Select->>Form: anchor(id -> triggerRect) + Portal(id, popup)
  Form->>Toasts: shift/clip anchor + hoist Portal
  Toasts->>Toasts: resolvePortals(base) via PopoverGeometry + overlayLayout
  Toasts->>Root: overlay non-modal toast cards + dismiss HitRegions on top
```

**Alternative rejected:** Local `View.popover` delegation to `overlayAt` clips popovers inside `Kit.scroll` and narrow panes and causes `O(2^n)` double layout; static `Map[Id, Rect]` fails to filter `Workspace.deck` hidden panes and masks sibling duplicate non-interactive anchors.

### FRM-1. Typed Form Controls, `SelectState` & `MultiSelectState` (`Call`)

**Constraint:** Every form control must have a complete pure state ADT, atomic keyboard and mouse updates, viewport-aware click-to-caret mapping across plain/scrolled/wide-Unicode-masked inputs, non-modal edit-key isolation, and clear runtime ID targeting for `Kit.validationSummary`.

**Chosen approach:**
```scala
enum CheckState:
  case Unchecked, Checked
  def toggle: CheckState = if this == Checked then Unchecked else Checked
  def isChecked: Boolean = this == Checked

enum ToggleState:
  case Off, On
  def toggle: ToggleState = if this == On then Off else On
  def isOn: Boolean = this == On

enum Orientation:
  case Vertical, Horizontal

enum InputMask:
  case Plain, Masked

enum SelectState[+A]:
  case Closed(selected: A)
  case Open(selected: A, highlighted: Rows)
  def selected: A
  def isOpen: Boolean
  def open[B >: A](options: Vector[B]): SelectState[B] // stays Closed when options.isEmpty
  def move(delta: RowDelta, optionCount: OptionCount): SelectState[A]
  def highlight(index: Rows, optionCount: OptionCount): SelectState[A]
  def commit[B >: A](options: Vector[B]): SelectState[B]
  def cancel: SelectState[A]

final case class MultiSelectState[A](
    cursor: Rows = Rows(0),
    selected: Set[A] = Set.empty[A]
):
  def move(to: Rows, optionCount: OptionCount): MultiSelectState[A]
  def toggleAt(row: Rows, options: Vector[A]): MultiSelectState[A]
  def toggleCurrent(options: Vector[A]): MultiSelectState[A]

final case class ValidationIssue(field: Option[Id], label: FieldLabel, message: IssueMessage)
```

Public form signatures on `Kit` (`Forms.scala` exposed via `Kit`):
```scala
def checkbox[M](id: Id, label: String, state: CheckState)(onToggle: CheckState => M): View[M]
def toggle[M](id: Id, label: String, state: ToggleState)(onToggle: ToggleState => M): View[M]
def radioGroup[A, M](
    id: Id,
    options: Vector[A],
    selected: A,
    orientation: Orientation = Orientation.Vertical
)(label: A => String, onSelect: A => M): View[M]
def select[A, M](id: Id, options: Vector[A], state: SelectState[A])(
    label: A => String,
    change: SelectState[A] => M
): View[M]
def multiSelect[A, M](id: Id, options: Vector[A], state: MultiSelectState[A])(
    label: A => String,
    change: MultiSelectState[A] => M
): View[M]
def textField[M](id: Id, draft: Input, placeholder: String = "")(
    onEdit: Input => M,
    onSubmit: Option[String => M] = None
): View[M]
def passwordField[M](id: Id, draft: Input, placeholder: String = "")(
    onEdit: Input => M,
    onSubmit: Option[String => M] = None
): View[M]
def field[M](
    label: String,
    control: View[M],
    note: FieldNote = FieldNote.None
): View[M]
def validationSummary(issues: Vector[ValidationIssue]): View[Nothing]
def validationSummary[M](id: Id, issues: Vector[ValidationIssue], cursor: Rows)(
    move: Rows => M,
    jump: Id => M
): View[M]
```

#### `SelectState[+A]` Lifecycle

Single owner: application state `S`. Invalid states prevented: a `Closed` select cannot carry a stale `highlighted` cursor; opening with empty `options` stays `Closed`; out-of-bounds `highlighted` is clamped before navigation/rendering/commit; cancel never overwrites `selected`.

```mermaid
stateDiagram-v2
  [*] --> Closed
  Closed --> Open : Enter / Space / Down / Up / LeftClick (when options.nonEmpty)
  Open --> Open : Up / Down / Home / End / PageUp / PageDown / Wheel
  Open --> Closed : Enter / Space / ClickOption (commits clamped highlighted)
  Open --> Closed : Escape / BackdropClick (restores original selected)
```

- **Shared `Input` windowing (`Input.scala`):** Both `Input.draw(width, theme, focus, mask, placeholder)` and `Input.moveToColumn(column, width, priorFocus, mask)` use one shared `InputWindow` helper computing rendered cluster widths (`1` per cluster under `InputMask.Masked`, actual grapheme width under `InputMask.Plain`), left scroll offset, and active caret `|` offset (`1` col when `focus == Focus.Active`, `0` when `Focus.Inactive`). Empty active fields paint `|` followed by dim `placeholder`; empty inactive fields paint dim `placeholder`.
- **Non-modal edit-key isolation:** `Kit.textField` and `Kit.passwordField` claim all editing keys (`Left`, `Right`, `Home`, `End`, `Backspace`, `Delete`, `Ctrl(A|E|U|K)`, printable `Key.Text`/`Key.Cluster`) by returning `Some(onEdit(draft.edit(key)))` even at boundaries (preventing `Backspace` on an empty field or `Left` at col 0 from leaking to `View.shortcuts`/`app.shortcut`), while leaving `Tab`, `BackTab`, `Escape`, `Up`, `Down`, `F1`–`F12`, and chords free for navigation.
- **`Kit.multiSelect`:** Clicking row `idx` emits `change(state.toggleAt(Rows(idx), options))` atomically (updating both `cursor` and `selected` in one message).
- **`Kit.radioGroup`:** Vertical mode uses a shared vertical `windowStart` between `draw` and `onMouse`; Horizontal mode uses a shared horizontal scroll shift and display-column spans (matching `Kit.tabs`) so narrow viewports keep the selected option visible and clickable.
- **`Kit.validationSummary`:** Interactive overload is a single focusable control (1 Tab stop) navigating linked issues with `Up`/`Down`/`k`/`j`/wheel and emitting `jump(fieldId)` on `Enter` or left click. `ValidationIssue.field` holds the target control's full runtime `Id` (e.g. `preview / Id("host")` inside `.scope(preview)`).

### FBK-1. Deterministic Spinners, Alert Banners & Non-Modal Toast Stacks (`Call`)

**Constraint:** Spinners and expiring toast notifications must be 100% pure and deterministic, prevent `0`/negative ticks or visible caps, keep `Sticky` toasts alive under `Expires` floods, preserve monotonic `ToastId` across `clear`, and stack cleanly in all 4 corners without overlapping or clipping on short viewports.

**Chosen approach:**
```scala
enum SpinnerStyle(val frames: Vector[String]):
  case Dots extends SpinnerStyle(Vector("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"))
  case Line extends SpinnerStyle(Vector("-", "\\", "|", "/"))
  case Arc extends SpinnerStyle(Vector("◜", "◠", "◝", "◞", "◡", "◟"))
  case Pulse extends SpinnerStyle(Vector("○", "◎", "●", "◎"))

opaque type SpinnerFrame = Int // >= 0; .next wraps Int.MaxValue -> 0
opaque type ToastId = Long
opaque type PositiveTicks = Int // strictly >= 1; .decrement: Option[PositiveTicks]
opaque type ToastLimit = Int // strictly 1..8; default = 3

enum ToastLifetime:
  case Expires(remaining: PositiveTicks)
  case Sticky

final case class Toast(
    id: ToastId,
    severity: Severity,
    title: String,
    detail: String = "",
    lifetime: ToastLifetime = ToastLifetime.default
)

enum ToastCorner:
  case TopRight, TopLeft, BottomRight, BottomLeft

/** Bounded immutable toast queue with monotonic IDs (private constructor, no public copy). */
final class ToastStack private (
    val items: Vector[Toast],
    val maxVisible: ToastLimit,
    private val nextSeq: Long
):
  def isEmpty: Boolean
  def visible: Vector[Toast] // newest maxVisible.value toasts
  def hasExpiring: Boolean
  def push(
      severity: Severity,
      title: String,
      detail: String = "",
      lifetime: ToastLifetime = ToastLifetime.default
  ): (ToastStack, ToastId)
  def dismiss(id: ToastId): ToastStack
  def tick: ToastStack
  def clear: ToastStack // preserves monotonic nextSeq
```

Public feedback signatures:
```scala
// On Kit:
def spinner(
    frame: SpinnerFrame,
    label: String = "",
    style: SpinnerStyle = SpinnerStyle.Dots,
    tone: Tone = Tone.Active
): View[Nothing]

def alert(severity: Severity, title: String, detail: String = ""): View[Nothing]

def alert[M](
    id: Id,
    severity: Severity,
    title: String,
    detail: String,
    onDismiss: M
): View[M]

// On View[+M]:
def withToasts[N >: M](
    stack: ToastStack,
    corner: ToastCorner = ToastCorner.TopRight,
    onDismiss: Option[ToastId => N] = None
): View[N]
```

#### `ToastLifetime` & `ToastStack` Lifecycle

Single owner: application state `S` holds `ToastStack`. Every `Expires` entry has `remaining >= 1`; expired entries cannot exist inside `ToastStack`.

```mermaid
stateDiagram-v2
  [*] --> Active : push (monotonic ToastId; evicts oldest Expires first at cap 16)
  Active --> Active : tick (Sticky unchanged; Expires(n > 1) -> Expires(n - 1))
  Active --> Evicted : tick (Expires(1) -> None)
  Active --> Evicted : dismiss(id) / clear (nextSeq preserved)
```

- **Eviction policy:** `maxRetained = 16`. When `items.size >= maxRetained` on `push`, `ToastStack` drops the oldest `Expires` toast first so `Sticky` toasts survive `Expires` floods; only when all 16 retained toasts are `Sticky` is the oldest `Sticky` evicted. `tick` advances every retained toast (visible and hidden). `visible` returns the newest `maxVisible` toasts.
- **`View.withToasts` stacking:**
  - Resolves `base.portals` first via `View.resolvePortals` so toasts render above popovers/selects and remain clickable.
  - Omits toast painting when `size.columns < 14 || size.rows < 3` (leaving `base` fully usable).
  - For `TopLeft`/`TopRight`, stacks visible toasts downward from `y = 0`, stopping before any toast exceeds `size.rows`.
  - For `BottomLeft`/`BottomRight`, stacks visible toasts upward from `bottom = size.rows` (newest at bottom), stopping before `y < 0`.
  - Appends anonymous non-focusing dismiss `HitRegion`s ONLY for painted toasts (exact painted rect), never altering `base.bindings`, `base.routing`, or focus.

### DEM-1. `--settings` Tick Contract & `--gallery` Integration (`Call`)

**Constraint:** `Tui.drive` (`modules/tui-terminal/.../Tui.scala:178-188, 200-202, 230-231`) loops `batch(state)` until `app.finished(state)` in `Plain`, `Silent`, and non-TTY `Auto`, while `loop` polls `poll` in interactive TTY mode ONLY when `!app.finished(state)`.

**Chosen approach:**
- `Settings.app` starts in `VerifyPhase.Idle` with `ToastStack.empty`, and defines:
  `finished = s => !s.isAnimating` where `isAnimating = s.verify.isActive || s.toasts.hasExpiring`.
- **Idle initial state (`finished(initial) == true`):**
  - `--settings --plain`, `--settings --machine`, and non-TTY `--settings` (`open() == None`) exit `batch(app.initial)` immediately with one escape-free summary (or empty output for `--machine`) — zero hangs, zero changes to `Tui.scala`!
  - In interactive TTY mode (`Toolchain.scala`), a lazy 250 ms `TickSchedule` inside `poll` emits `Msg.Tick` only while `!finished` (avoiding background fibers in `--plain`/`--machine` and ensuring `SpinnerFrame.zero` renders before advancing). The moment the operator triggers `Verify & Save` (starting `VerifyPhase.Checking(SpinnerFrame.zero, remaining, candidate)`) or any `Expires` toast, `isAnimating` becomes `true` (`finished == false`), `Tui.drive` immediately polls `Msg.Tick` to animate the spinner and count down toast lifetimes, and returns to idle (`finished == true`) once verification and toasts finish!
  - In headless `TestApp`, tests send `Settings.Msg.Tick` explicitly for 100% deterministic verification.
- **`Gallery.scala`:** Replace `if ordinal < 9 then ... else '0'` with explicit per-`Sample` hotkey (`1`–`9`, `0`, `f` for `Forms`, `p` for `Feedback`), keeping both examples scoped under `Id("preview")` down to `1x1` with `<= 8` Tab stops (`< 12` per `GalleryTest`).

### Performance & Ergonomics

- `SpinnerFrame`, `ToastId`, `PositiveTicks`, `ToastLimit`, and `PopoverGap` are zero-allocation `opaque type`s.
- `CheckState`, `ToggleState`, `Orientation`, `InputMask`, `Severity`, `Placement`, `ToastCorner`, and `SpinnerStyle` are closed singleton enums with zero heap allocations per transition.
- Single-pass `overlayLayout` eliminates repeated `base.layout` evaluation when resolving popovers and portals.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Portal resolution interacts with `Workspace.deck`, `Kit.scroll` at `0x0`, `View.withHints`, and `View.withToasts` | All five interactions are explicitly specified in POP-1/FBK-1 and covered by dedicated regression tests in `ComponentKitTest`. |
| `Settings.app` starts idle so `batch` terminates immediately without requiring changes to `Tui.scala` | Interactive launch starts ready for immediate form editing and animates live on Verify/Save/toast actions; all 4 driver modes (`Interactive`, `Plain`, `Silent`, non-TTY `Auto`) are verified in `TuiTest` / `SettingsAcceptanceTest`. |
| Inline `Kit.textField`/`passwordField` editing could conflict with single-letter app shortcuts | Both fields claim all recognized editing keys (including boundary no-ops like `Backspace` on empty) while leaving `Tab`/`BackTab`/`Escape`/`F1`–`F12` free. |
