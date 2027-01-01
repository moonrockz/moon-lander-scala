# Design

## Context

Milestone 1 (`add-tui-unicode-layout-scrolling`) added pure Unicode 18.0.0 grapheme measurement, style-preserving wrapping/truncation, constraint-based layout (`View.hstack`, `View.vstack`, `View.gridWith`, `.pad`, `.align`) and general-purpose scrolling (`Kit.scroll` over `View[Nothing]`). Today, however:

- `Key` in `modules/tui/.../app/App.scala` supports only BMP `Char` text, bare arrows/navigation, `Ctrl(Control)` and `F9`.
- `Event[+M]` has only `Press`, `Resize` and `Message` — no `Paste` or `Mouse`.
- `Layout[+M]` records keyboard `Binding`s and a `draw` function, with no laid-out `Rect` geometry for mouse hit testing, hover, wheel, drag capture or backdrop clicks.
- `Id(name: String)` is flat, so sibling instances of reusable subtrees collide in `Layout.conflicts`.
- `Routing.over` collapses nested modals inside overlays to depth 1.
- `Kit.scroll` accepts only `View[Nothing]`, preventing scrollable forms or button groups.
- `Tui.Screen` in `modules/tui-terminal` reads only one event per 40 ms tick, drops modified CSI sequences and supplementary Unicode pairs, calls `enter()` outside `acquire`, and does not enable or decode bracketed paste or SGR 1006 mouse events.

See `proposal.md` for scope and `specs/terminal-interaction/spec.md` for normative requirements `R37`–`R42`.

## Goals / Non-Goals

**Goals:**
- Keep `modules/tui` 100% pure Scala 3 with zero I/O and zero Kyo runtime dependencies, cross-compiled on JVM, Scala.js and Scala Native.
- Preserve full source compatibility for existing `Key`, `Id("...")` / `case Id(name)`, `View`, `Kit`, `TestApp` and `Tui.runApp` callers.
- Enforce "make invalid states impossible to express" and "parse, don't validate" across every new ADT (`ChordModifiers`, `ChordModifiers.SgrCode`, `KeyChord`, `KeyCluster`, `KeySymbol`, `PasteText`, `Point`, `Rect`, `MouseAction`, `HitTarget`, `PressFocus`, `PointerState`, `PointerCapture`, `Id`, `MouseTracking`, `ScreenState`, `Screen.ModeFrames`, `TerminalInput.Read`).
- Share one pure event/hit-test/focus interpreter (`TestApp`) between headless deterministic tests and the live JVM terminal driver.

**Non-Goals:**
- Multiline editing, selection ranges, undo/redo, OSC 52 clipboard and fuzzy command palette matching (Milestone 4).
- Virtualized infinite lists, event-driven Kyo runtime scheduling, inline non-alt-screen rendering and terminal color-depth auto-detection (Milestone 5).
- Wall-clock double-click / triple-click gestures or legacy X10/UTF-8 mouse encodings.

## Decisions

### INP-1. Canonical Keyboard Chords, Function Keys & Non-BMP Input (`Call`)

**Constraint:** `Key` must remain backward compatible with `Key.Up`, `Key.Text(c)`, `Key.Ctrl(Control.*)`, `Key.BackTab`, `Key.Interrupt`, `Key.Eof`, `Key.F9`, while adding `F1`–`F12`, `Insert`, non-BMP grapheme input and arbitrary modifier chords with zero duplicate canonical forms and zero unvalidated constructors.

**Chosen approach:** Extend `enum Key` and introduce private-constructor / closed-enum supporting ADTs in `modules/tui/src/main/scala/moonrockz/lander/tui/app/Interaction.scala` and `App.scala`:

```scala
/** All 26 ASCII letters for canonical keyboard chords (includes C, D, H, I, J, M for Alt/Shift chords). */
enum Letter:
  case A, B, C, D, E, F, G, H, I, J, K, L, M, N, O, P, Q, R, S, T, U, V, W, X, Y, Z
  def upper: Char = ('A' + ordinal).toChar
  def lower: Char = ('a' + ordinal).toChar

/** Non-letter printable BMP character for modifier chords (e.g. Shift+Space, Alt+/, Alt+1). */
opaque type KeySymbol = Char
object KeySymbol:
  def parse(ch: Char): Option[KeySymbol] =
    if Unicode.isKeyChar(ch) && !((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) then Some(ch)
    else None
  extension (s: KeySymbol) def value: Char = s

/** The 7 non-empty combinations of Shift, Alt and Ctrl (exact bijection with xterm CSI modifier 2..8). */
enum ChordModifiers:
  case Shift, Alt, Ctrl, ShiftAlt, ShiftCtrl, AltCtrl, ShiftAltCtrl
  def shift: Boolean = this == Shift || this == ShiftAlt || this == ShiftCtrl || this == ShiftAltCtrl
  def alt: Boolean = this == Alt || this == ShiftAlt || this == AltCtrl || this == ShiftAltCtrl
  def ctrl: Boolean = this == Ctrl || this == ShiftCtrl || this == AltCtrl || this == ShiftAltCtrl
  def label: String = ... // e.g. "Ctrl+Alt+Shift+"

object ChordModifiers:
  def fromXterm(parameter: Int): Option[ChordModifiers] = parameter match
    case 2 => Some(Shift)
    case 3 => Some(Alt)
    case 4 => Some(ShiftAlt)
    case 5 => Some(Ctrl)
    case 6 => Some(ShiftCtrl)
    case 7 => Some(AltCtrl)
    case 8 => Some(ShiftAltCtrl)
    case _ => None

/** Base keys eligible to carry ChordModifiers (never Interrupt, Eof, BackTab, Ctrl or nested Chord). */
enum ChordKey:
  case Up, Down, Left, Right, Home, End, PageUp, PageDown, Insert, Delete
  case Tab, Enter, Escape, Backspace
  case F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12
  case Alpha(letter: Letter)
  case Symbol(symbol: KeySymbol)

/** Canonical modified key. Constructible only via `Key.chord`, so redundant combinations cannot exist. */
final class KeyChord private[app] (val key: ChordKey, val modifiers: ChordModifiers):
  override def equals(other: Any): Boolean = ...
  override def hashCode(): Int = ...
  override def toString: String = ...
object KeyChord:
  def unapply(chord: KeyChord): (ChordKey, ChordModifiers) = (chord.key, chord.modifiers)

/** Validated non-BMP or multi-codepoint grapheme cluster that cannot duplicate a BMP `Key.Text(Char)`. */
final class KeyCluster private[app] (val cluster: Grapheme):
  def value: String = cluster.value
  def width: Columns = cluster.width
  override def equals(other: Any): Boolean = ...
  override def hashCode(): Int = ...
  override def toString: String = ...
object KeyCluster:
  def parse(raw: String): Option[KeyCluster] =
    if raw == null || raw.isEmpty then None
    else
      val cells = PrintableCells.sanitize(raw)
      if cells.value == raw && cells.clusters.size == 1 &&
        !(raw.length == 1 && Unicode.isKeyChar(raw.head))
      then Some(new KeyCluster(cells.clusters.head))
      else None
  def unapply(kc: KeyCluster): Some[Grapheme] = Some(kc.cluster)

enum Key:
  case Up, Down, Left, Right, Tab, BackTab, Enter, Escape, Backspace, Interrupt, Eof
  case Text(value: Char)
  case Cluster(value: KeyCluster)
  case Home, End, PageUp, PageDown, Insert, Delete
  case Ctrl(letter: Control)
  case F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12
  case Chord(value: KeyChord)
```

Canonicalization in `Key.chord(key: ChordKey, modifiers: ChordModifiers): Key`:
- `(ChordKey.Tab, ChordModifiers.Shift)` -> `Key.BackTab`
- `(ChordKey.Alpha(Letter.C), ChordModifiers.Ctrl)` -> `Key.Interrupt`
- `(ChordKey.Alpha(Letter.D), ChordModifiers.Ctrl)` -> `Key.Eof`
- `(ChordKey.Alpha(Letter.H), ChordModifiers.Ctrl)` -> `Key.Backspace`
- `(ChordKey.Alpha(Letter.I), ChordModifiers.Ctrl)` -> `Key.Tab`
- `(ChordKey.Alpha(Letter.J | Letter.M), ChordModifiers.Ctrl)` -> `Key.Enter`
- `(ChordKey.Alpha(l), ChordModifiers.Ctrl)` -> `Key.Ctrl(controlFor(l))`
- `(ChordKey.Alpha(l), ChordModifiers.Shift)` -> `Key.Text(l.upper)`
- All other pairs (including `(ChordKey.Symbol(s), ChordModifiers.Shift)` such as `Shift+Space` or `Shift+/`) -> `Key.Chord(new KeyChord(key, modifiers))`.

Convenience constructors: `Key.alt(key: ChordKey): Key`, `Key.ctrl(key: ChordKey): Key`, `Key.shift(key: ChordKey): Key` (taking typed `ChordKey`, never ambiguous raw `Char`), and `Key.text(raw: String): Option[Key]` which checks `raw != null && raw.nonEmpty`, returning `Some(Key.Text(raw.head))` iff `raw.length == 1 && Unicode.isKeyChar(raw.head)` and otherwise delegating to `KeyCluster.parse(raw).map(Key.Cluster.apply)` (so `Key.text("\u001b")` and `Key.text("\u0301")` return `None`, never `Key.Text('?')`).

`Unicode.isKeyCodePoint(cp: Int)` validates standalone printable Unicode scalar values: `cp >= 0x20 && cp <= 0x10ffff && !isSurrogate(cp) && !isUnsafe(cp) && !isExtend(cp) && !isSpacingMark(cp) && !isPrepend(cp) && cp != Zwj && cp != Zwnj && !isTag(cp) && !isRegionalIndicator(cp) && !isHangulL(cp) && !isHangulV(cp) && !isHangulT(cp)`. Law: `Unicode.isKeyCodePoint(cp) ==> PrintableCells.sanitize(Character.toString(cp)).value == Character.toString(cp)`.

**Alternative rejected:** Exposing `Key.Cluster(Grapheme)` publicly allows BMP `'a'` to be constructed as both `Key.Text('a')` and `Key.Cluster(...)`; collapsing `(Symbol, Shift)` erases `Shift+Space`; taking raw `Char` in `Key.alt` creates uppercase ambiguity vs terminal `ESC F`.

### INP-2. Sanitized Bracketed Paste (`Call`)

**Constraint:** Terminal paste payloads are untrusted external input that can carry `null`, ANSI escape sequences, CR/LF line breaks, trailing newlines, bidi overrides, unpaired surrogates or huge blobs.

**Chosen approach:** Introduce `PasteText` (private constructor, value `equals`/`hashCode`/`toString`) and `Event.Paste(text: PasteText)`:

```scala
/** Sanitized text pasted in one atomic event. Every line contains only safe PrintableCells. */
final class PasteText private (val lines: Vector[PrintableCells]):
  def text: String = lines.map(_.value).mkString("\n")
  def singleLine: PrintableCells =
    val nonEmpty = lines.iterator.map(_.value).filter(_.nonEmpty).toVector
    if nonEmpty.isEmpty then PrintableCells.empty
    else PrintableCells.sanitize(nonEmpty.mkString(" "))
  def isEmpty: Boolean = lines.forall(_.value.isEmpty)
  override def equals(other: Any): Boolean = ...
  override def hashCode(): Int = ...
  override def toString: String = ...

object PasteText:
  val empty: PasteText = new PasteText(Vector.empty)
  def fromRaw(raw: String): PasteText =
    if raw == null || raw.isEmpty then empty
    else
      val normalized = raw.replace("\r\n", "\n").replace('\r', '\n').replace('\t', ' ')
      val parts = normalized.split("\n", -1).toVector.map(PrintableCells.sanitize)
      new PasteText(parts)
```

Invariants: `PasteText.fromRaw(null) == PasteText.empty`, `p.isEmpty == p.singleLine.value.isEmpty`, `PasteText.fromRaw("\n").singleLine.value == ""`, and `PasteText.fromRaw("README.md\n").singleLine.value == "README.md"`.

Routing: `Binding[+M]` carries `onPaste: PasteText => Option[M] = _ => None`. `Event.Paste` routes strictly to the active focused binding's `onPaste` and never falls through to `View.shortcuts` or `App.shortcut`. `Input.paste(text: PasteText): Input` inserts `text.singleLine.clusters` at the caret in one step. `Kit.input`, `Kit.palette` and `Grid` (while editing) wire `onPaste`.

### GEO-1. Geometry, Hit Regions & Total Pointer Lifecycle (`Call`)

**Constraint:** Mouse events must match exact rendered coordinates through every layout combinator (`pad`, `align`, `border`/`panel`/`dialogFrame`, `hstack`/`vstack`/`row`/`column`, `gridWith`, `overlayAt`, `withHints`, `Workspace.deck`, `Kit.scroll`), support bidirectional scrollbar dragging, exclude duplicate-ID conflicts, bubble wheel events over nested controls, and never get stuck if `Release` is lost outside the terminal window.

**Chosen approach:** Add pure, `Long`-overflow-safe geometry types `Point(column: Columns, row: Rows)` and `Rect(origin: Point, size: Viewport)` (`contains`, `translate`, `intersect`, `isEmpty`) plus mouse ADTs:

```scala
enum MouseButton:
  case Left, Middle, Right

enum WheelDirection:
  case Up, Down, Left, Right

enum MouseAction:
  case Press(button: MouseButton)
  case Release(button: MouseButton)
  case Drag(button: MouseButton)
  case Move
  case Wheel(direction: WheelDirection)

final case class MouseEvent(
    action: MouseAction,
    position: Point,
    modifiers: Option[ChordModifiers] = None
)

private[app] enum PointerCapture:
  case None, Drag
```

#### Pointer Lifecycle (`PointerState`)

Single owner: `TestApp` (`Phase.Running`). Every transition is total; no boolean flags or mutable refs exist.

```mermaid
stateDiagram-v2
  [*] --> Idle
  Idle --> Hovering : Move / Wheel / Release / Press(miss or no-capture)
  Idle --> Dragging : Press(hit capture=Drag)
  Hovering --> Hovering : Move / Wheel / Release / Press(miss or no-capture)
  Hovering --> Dragging : Press(hit capture=Drag)
  Dragging --> Dragging : Drag(same button) while target present
  Dragging --> Hovering : Release(_) / Move (lost release) / Wheel(_) / Drag(other button) / target vanishes on layout
  Dragging --> Dragging : Press(new hit capture=Drag)
  Dragging --> Hovering : Press(miss or no-capture)
```

- **`Idle`**: no pointer input seen yet; `hovered == None`.
- **`Hovering(position: Point)`**: `hovered` is derived on demand by hit-testing `position` against `validRegions(layout, drawing)` (excluding `layout.conflicts` and duplicate non-`None` region IDs).
- **`Dragging(button: MouseButton, position: Point, target: Id)`**: active button press captured `target` (only when `region.capture == PointerCapture.Drag`). `Drag(button)` routes directly to `target` even if `position` moves outside `target.rect` (including above/left of a moving thumb!). `Release(button)` delivers to `target` and exits to `Hovering(position)`. `Move`, `Wheel(_)`, `Drag(other)`, or `Release(other)` immediately exit `Dragging` (preventing stuck drags when `Release` occurs outside the terminal window). `Press(_)` exits the old drag and re-evaluates hit testing as a fresh press. On any remount (`update`/`resize`), if `target` is absent from `validRegions`, `PointerState` resolves to `Hovering(position)`.

#### Hit-Region Composition, Signed Local Offsets & Wheel Bubbling

`HitRegion[+M]` carries:
- `target: HitTarget` (`HitTarget.Anonymous` or `HitTarget.Control(id, pressFocus, capture)`, making focusing or dragging without an `Id` unrepresentable)
- `rect: Rect` (visible clipped viewport hit box for `contains` tests)
- `referenceRect: Rect` (unclipped or static reference rect — equals `rect` for normal widgets, equals the full static scrollbar track rect for `vthumb`/`hthumb`, and shifts identically under `translate(dx, dy)`)
- `clipOffset: Point` (how many columns/rows were clipped from the top-left of this region when clipped inside `Kit.scroll`, so `localPt = Point(Columns(pos.col - rect.x + clipOffset.col), Rows(pos.row - rect.y + clipOffset.row))` always yields the exact unclipped child row/col!)
- `onMouse: (MouseEvent, Point, Rect, Focus) => Option[M]` (receives original screen `MouseEvent`, clip-corrected `localPt`, `referenceRect`, and prior `Focus`)

`View.overlayAt` emits an anonymous non-focusing shield `HitRegion` covering `Rect(Point(x, y), aboveArea)` behind `shifted.regionsFor(drawing)` so clicks on borders, titles, labels or padding inside an overlay are absorbed rather than firing `layout.backdrop`.

Routing rules in `TestApp`:
1. Filter `regions = layout.regionsFor(drawing)` to exclude any region whose `id` is in `layout.conflicts` or appears more than once with `id.isDefined` (duplicate IDs are disabled for both keyboard and mouse!).
2. For `MouseAction.Wheel(_)`: scan ALL matching regions containing `pos` in reverse paint order (`regions.reverseIterator.filter(_.rect.contains(pos))`) and dispatch the first `Some(msg)`. Hovering over a `Kit.button` inside `Kit.scroll` bubbles wheel events cleanly to `Kit.scroll`.
3. For `MouseAction.Press(btn)`: find topmost matching region. If found: focus its `id` (if `focusOnPress`), enter `Dragging(btn, pos, id)` only if `region.capture == PointerCapture.Drag && region.id.isDefined`, and invoke `region.onMouse`. If missed on a `Routing.Modal(_)` layer and `btn == MouseButton.Left`: invoke `layout.backdrop` if present (never leaking through to `base`).
4. For `MouseAction.Move`: exit any stale `Dragging` to `Hovering(pos)`; skip repainting the frame when `hovered` is unchanged and `onMouse` returns `None`.

```mermaid
sequenceDiagram
  participant User
  participant TestApp
  participant Layout
  participant Target
  User->>TestApp: Event.Mouse(Press(Left), pt)
  TestApp->>Layout: validRegions(drawing).reverseIterator.find(_.rect.contains(pt))
  alt Hit inside active region
    TestApp->>TestApp: focus target (if focusOnPress); Dragging iff capture==Drag
    TestApp->>Target: onMouse(event, clipCorrectedLocalPt, referenceRect, priorFocus)
    Target-->>TestApp: Option[M] -> update & remount
  else Miss on modal layer
    TestApp->>Layout: backdrop message (if any)
    Layout-->>TestApp: Option[M] -> dismiss & restore FocusPath
  else Miss on normal layer
    TestApp->>TestApp: Hovering(pt) (no-op)
  end
```

Mouse behavior & shared geometry helpers across built-in `Kit` controls:
- `Kit.button`: left press focuses and triggers `onPress` (`capture = None`).
- `Kit.list`: left press selects clicked row (activates only if already focused and on that row); wheel Up/Down moves selection.
- `Kit.table`: uses shared `TableFrame.rowAt(localRow: Rows, cursor: Rows): Option[Rows]` accounting for top border, header, header rule, `Separators.EveryRow` dividers (returns `None` on dividers/borders), and `TableFrame.start(cursor)` window offset; wheel Up/Down moves selection.
- `Kit.tree` / `Kit.styledTree`: left press selects row (toggles branch if clicking already-selected branch or disclosure column); wheel Up/Down moves selection.
- `Kit.tabs`: shared display-column span helper for scrolled Unicode tab labels so clicks target the exact rendered tab.
- `Kit.menuBar`:
  - Closed overload `Kit.menuBar[A, M](bar: MenuBar[A], onOpen: MenuBar.Open[A] => M)(body: View[M]): View[M]` (typed with `MenuBar.Open[A]`, using shared `MenuView.stripLayout` display-column spans; `MenuBar.openAt(group)` private/internal or `bar.openGroup(...)`).
  - Open `MenuView.open`: places top-strip group `HitRegion`s onto the modal layer (above `backdrop`) so clicking another group title on row 0 switches groups instead of triggering backdrop dismissal; clicking a popup item invokes/descends; clicking outside popup and header dismisses via `backdrop`.
- `Kit.dialog`, `Kit.input`, `Kit.palette`: populate `Layout.backdrop = Some(dismiss)`; `View.overlayAt(..., onBackdrop: Option[M] = None)` resolves `onBackdrop.orElse(above.backdrop)` so all existing 2-arg `overlay` calls gain backdrop dismissal automatically.
- `Kit.scroll`:
  - Viewport background region handles `Wheel` (3 rows/tick vertically, or 3 cols when `Horizontal` / `Shift+Wheel` / horizontal wheel).
  - Vertical/horizontal scrollbar lanes use two stacked regions per bar:
    - `vtrack` (`rect` = full bar, `capture = None`): `Press(Left)` above/below thumb pages `pageUp`/`pageDown` without starting drag capture.
    - `vthumb` (`rect` = painted thumb slice, `referenceRect` = full static track rect, `capture = Drag`): `Drag(Left)` computes signed track coordinate `event.position.row.count - referenceRect.y.count` clamped to `[0, travel]` and scrubs proportionally across `[0, maxOffset]` smoothly in both directions even when dragging above/below the bar!

### FOC-1. Collision-Free Hierarchical `Id`, Additive Modal Depth & Interactive `Kit.scroll` (`Call`)

**Constraint:** `Id` must remain compatible with `Id("foo")`, `id.name`, `case Id(name) =>` and `equals`/`hashCode`/`toString`, while preventing delimiter collisions when segment names contain `'/'` (e.g. `Id("/project")`). Nested modals inside overlays must preserve the overlay's focused control, `Action.Focus` must target scoped subtrees, and `Kit.scroll` must collapse cleanly at `0x0`.

**Chosen approach:**
1. **`Id` as non-empty segment vector with source-compatible `unapply` and value semantics:**
   ```scala
   final class Id private (val segments: Vector[String]):
     def name: String = segments.mkString("/")
     def /(child: Id): Id = new Id(segments ++ child.segments)
     def child(segment: String): Id = new Id(segments :+ segment)
     def stripPrefix(prefix: Id): Option[Id] =
       if segments.size > prefix.segments.size && segments.startsWith(prefix.segments) then
         Some(new Id(segments.drop(prefix.segments.size)))
       else None
     override def equals(other: Any): Boolean = other match
       case that: Id => segments == that.segments
       case _ => false
     override def hashCode(): Int = segments.hashCode()
     override def toString: String = s"Id($name)"

   object Id:
     def apply(name: String): Id = new Id(Vector(name))
     def path(first: String, more: String*): Id = new Id(first +: more.toVector)
     def unapply(id: Id): Some[String] = Some(id.name)
   ```
   `Id("a/b") != Id("a") / Id("b")`, guaranteeing zero delimiter collisions even when segment names contain `'/'`.
2. **`View.scope(prefix: Id)`:** Prefixes every descendant `Binding.id` and `HitRegion.id` with `prefix / id`, and translates incoming `Drawing` (`layers` and `hovered`) via `stripPrefix(prefix)` before passing to child `draw` and `regionsFor`.
3. **Additive `Routing.overlayOn` & `View.focusTrap`:**
   ```scala
   private[app] enum Routing:
     case Normal
     case Modal(below: Routing)
     def depth: Int = ...
     def overlayOn(base: Routing): Routing = this match
       case Normal => Modal(base)
       case Modal(below) => Modal(below.overlayOn(base))
   ```
   `overlayAt` uses `above.routing.overlayOn(base.routing)` (`depth = base.depth + 1 + above.depth`), ensuring that an inner `.modal` or `.focusTrap` opened inside a non-modal overlay pushes a distinct `FocusPath` layer and restores the overlay's exact focused control on close!
4. **Prefix-aware `FocusPath.resolve`:** Checks exact `b.id == req` first, then first descendant `b.id.stripPrefix(req).isDefined`, before falling back to `layout.targets.headOption`. Thus `Action.Focus(state, Id("preview"))` focuses an interactive `Kit.scroll` scoped under `Id("preview")`, and `Action.Focus(state, Id(side.title))` focuses a scoped pane.
5. **Interactive `Kit.scroll[M]`:** Widen `content: View[Nothing]` to `content: View[M]`:
   - If `area.columns.count == 0 || area.rows.count == 0`: return empty `Layout(Vector.empty, _ => Block.empty)` immediately (no leaked bindings at `0x0` under `ScrollAxes.Both`).
   - Every `Binding[+M]` carries its rect (`rect: Rect`, translated by every container during `layout()` and projected into viewport coordinates by `Kit.scroll`), `onFocus: Vector[M]` (so nested `Kit.scroll` containers compose outer-then-inner ensure-visible updates), and optional `fallback: Key => Option[M]` (evaluated strictly AFTER `local` and `keys` shortcuts).
   - If `content` lays out zero focusable bindings: `Kit.scroll` registers `id` itself (unchanged behavior).
   - If `content` lays out focusable child bindings:
     - Compute each child's `onFocus` directly from `childBinding.rect` (no `Drawing` needed!): apply `state.ensureVisible(rect.y, rect.height, ...)` / `ensureVisibleColumn(rect.x, rect.width, ...)` and emit `Some(onScroll(next))` only when `next != state`. `TestApp` dispatches `onFocus` at most once per explicit focus move (`Tab`/`BackTab`/`Action.Focus`), keeping `ScrollState` as single source of truth without fighting subsequent wheel/scrollbar scrolling.
     - Attach `PageUp`/`PageDown` as `fallback` (never overriding child `local` or `View.shortcuts` letter keys).
     - Translate child `HitRegion`s by `(-clamped.x, -clamped.y)`, clip to `Rect(Point(0, 0), inner)`, and accumulate top/left clip amounts into `HitRegion.clipOffset` so clicks on partially scrolled children resolve to the exact visible child row/column.

### DRV-1. Pure Bounded Terminal Input Decoder, Buffered Draining & `ScreenState` Lifecycle (`Call`)

**Constraint:** JLine `NonBlockingReader` returns raw `Int` sentinels (`-1` EOF, `-2` `READ_EXPIRED`); `?1003h` motion events can arrive at 60–150 Hz and must not backlog the 40 ms loop; hostile/unclosed paste or malformed CSI/SS3/SGR-1006/surrogate streams must never hang or leak input; and terminal modes must only be disabled if they were actually enabled.

**Chosen approach:**
1. **`MouseTracking` enum & `ScreenState` lifecycle enum (`modules/tui-terminal`):**
   ```scala
   enum MouseTracking:
     case Off, Buttons, All

   private[tui] enum ScreenState:
     case Acquired
     case Entered(mouse: MouseTracking)
     case Closed
   ```
   Single owner: `Sync.acquireReleaseWith` on the driving fiber.
   - `acquire` creates `Screen` in `ScreenState.Acquired` and immediately calls `enter()`:
     - Enters raw mode + `ISIG=false`; if that fails, `close()` sees `Acquired`, emits **zero** disable escape sequences, closes `device` and transitions to `Closed`.
     - Once raw mode succeeds, writes `\u001b[?1049h`, `\u001b[?2004h`, and mouse enable (if `Buttons`: `\u001b[?1000h\u001b[?1002h\u001b[?1006h`; if `All`: `\u001b[?1000h\u001b[?1002h\u001b[?1003h\u001b[?1006h`), flushes, and transitions to `ScreenState.Entered(mouse)`.
   - `close()` is idempotent:
     - `Entered(mouse)` -> transitions to `Closed`, writes LIFO disable sequences matching `mouse` (`?1006l?1003l?1002l?1000l` if enabled), `?2004l`, then `?1049l` inside `try ... finally device.close()`.
     - `Acquired` -> transitions to `Closed` and closes `device` with zero escape output.
     - `Closed` -> no-op.
   - `Tui.runApp` accepts `mouse: MouseTracking = MouseTracking.All`; `Tui.run` defaults to `MouseTracking.Off`.
2. **Buffered per-tick draining with motion coalescing:**
   `Tui.drive`'s interactive loop reads up to `maxRawReadsPerBatch = 512` raw buffered reads per turn using strictly positive bounded `ReadWait` values (`ReadWait.Poll = 1L` ms, never `0L` which blocks indefinitely in JLine), coalescing consecutive `MouseAction.Move`/`Drag` bursts (keeping the latest coordinate) and stopping after at most one non-motion event so discrete keystrokes still paint intermediate frames while `Tui.drive` skips the 40 ms idle sleep whenever buffered input or paste draining remains (`Ctrl+C` behind 100 queued mouse moves exits immediately!).
3. **Pure bounded `TerminalInput` decoder (`modules/tui-terminal`):**
   ```scala
   private[tui] enum Read:
     case CodeUnit(value: Char)
     case Expired
     case Eof

   private[tui] trait CharSource:
     def read(wait: ReadWait): Read
     def peek(wait: ReadWait): Read
   ```
   Wire rules:
   - Bounds: `maxCsiBytes = 64`, `maxPasteChars = 65536`, `maxPasteDrainChars = 262144`.
   - **UTF-16 surrogate pairs:** On high surrogate (`0xD800..0xDBFF`), call `peek(ReadWait.Escape)` (never `read` blindly!). Consume only if `Read.CodeUnit(low)` with `Character.isLowSurrogate(low)`; check `Unicode.isKeyCodePoint(cp)` and emit `Key.Cluster`. Unpaired high/low surrogates are dropped without swallowing a following `Ctrl+C` or key.
   - **Bracketed paste (`CSI 200 ~`):** 6-state KMP-style matcher for `\u001b[201~` (handles overlapping `\u001b\u001b[201~`), captures up to `maxPasteChars`, drains up to `maxPasteDrainChars` per tick, retains `DecodeMode.DrainingPaste(matched)` across ticks when a paste exceeds `maxPasteDrainChars` so trailing pasted content can never leak as commands, and terminates cleanly on `Read.Expired` (`ReadWait.Paste`) or `Read.Eof` so unclosed paste never hangs a live TTY.
   - **SGR 1006 mouse (`CSI < Cb ; Cx ; Cy M/m`):** Strict overflow-checked integer parse requiring `Cx >= 1`, `Cy >= 1`, `ChordModifiers.SgrCode.parse(Cb)` (`0 <= Cb < 128` and never both wheel bit 64 and motion bit 32 set), typed `SgrTerminator` rejecting `Wheel`/`Move` with `Release`, translating 1-based `(Cx, Cy)` to 0-based `Point(Columns(Cx - 1), Rows(Cy - 1))`.
   - **CSI / SS3 / Alt / CSI-u:** Accepts modifier `1` (or omitted) as unmodified and `2..8` via `ChordModifiers.fromXterm`; ignores Kitty `:3` key-release subparameters; drains SS3 parameter/intermediate bytes `0x20..0x3f` up to final byte `0x40..0x7E` (so `\u001bO20~z` drains cleanly and yields `'z'`).

### Performance & Ergonomics
- `KeySymbol` is a zero-allocation `opaque type = Char`; `ChordModifiers` is a 7-value singleton `enum`; `Point`/`Rect` reuse zero-overhead `Columns`/`Rows`.
- `TestApp` skips repainting when `MouseAction.Move` neither changes `hovered` nor dispatches a message.
- `TestApp` exposes typed headless helpers (zero raw `(Int, Int)`):
  - `.paste(raw: String)`
  - `.click(point: Point, button: MouseButton = MouseButton.Left)` and `.click(column: Columns, row: Rows)` (dispatches `Press` + `Release`)
  - `.moveTo(point: Point)` and `.moveTo(column: Columns, row: Rows)`
  - `.wheel(direction: WheelDirection, point: Point)` and `.wheel(direction: WheelDirection, column: Columns, row: Rows)`
  - `.drag(from: Point, to: Point, button: MouseButton = MouseButton.Left)` and `.dragPath(from: Point, steps: Vector[Point], button: MouseButton = MouseButton.Left)`
  - `.mouse(event: MouseEvent)`
  - `.hovered: Option[Id]`, `.regionOf(id: Id): Option[Rect]`

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Terminal emulators vary on `ESC` vs `Alt+key` timing and SGR mouse support | 30 ms peek window for `ESC` disambiguation; SGR 1006 ignored safely by terminals that don't emit it; `MouseTracking.Off` opt-out available. |
| Enabling mouse tracking changes native terminal text copy (requires Shift/Option drag) | `Tui.runApp` makes `mouse: MouseTracking` configurable; `Tui.run` defaults to `MouseTracking.Off`; `--panes` and `--gallery` work fully by keyboard too. |
| `TuiTest` previously checked that `Ctrl+Right`, `Shift+F9` and `🚀` were dropped | Update those two test cases explicitly to verify decoded `Key.Chord` and `Key.Cluster` while retaining genuinely unsupported sequences (`\u001bO20~`, `\u001b[999~`) and combining/bidi/unpaired-surrogate drop assertions. |
| GitHub Actions CI does not run macOS/Windows JVM `TuiTest` by default or real PTYs on any OS | Run local macOS PTY smoke checks recording SGR mouse, bracketed paste, F-keys and Ctrl-C mode/termios restoration before landing, and note `ci:macos`/`ci:windows` labels for PR CI. |
| Focus-driven `onFocus` dispatch could loop if `onScroll` fails to clamp | `TestApp` fires `onFocus` at most once per explicit focus transition (never recursively on remount) and `Kit.scroll` only sets `onFocus` when `next != state`. |
