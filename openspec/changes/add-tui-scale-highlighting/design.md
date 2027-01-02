# Design

## Context

Milestones 1–4 built a pure cross-compiled TUI core (`moon-lander-tui`: Unicode layout, scrolling, input chords/mouse/paste, component kit, multiline editor, undo/redo, fuzzy search, and OSC 52 clipboard) and a JVM JLine driver (`moon-lander-tui-terminal`). Four performance and developer-experience ceilings now block 100,000-row log/task explorers and rich code/config editors:

1. `Kit.textArea` renders unstyled plain lines with no syntax highlighting or pluggable language/engine abstraction.
2. `Kit.list` and `Kit.table` materialize every row on every frame (`O(N)`).
3. `Snapshot.diff` and `Tui.Screen.draw` rewrite whole lines with `\u001b[2K` and emit redundant SGR resets between spans.
4. `Tui.drive` sleeps `40.millis` between poll turns, adding latency to background messages and waking needlessly when idle.

Milestone 5 solves all four cleanly while preserving `moon-lander-tui` as a zero-dependency pure Scala 3 library across JVM, Scala.js, and Scala Native, isolating native Tree-sitter dependencies inside a new optional JVM module (`modules/tui-treesitter` / `moon-lander-tui-treesitter`, `package moonrockz.lander.tui.treesitter`), and keeping every existing public API and wire format (`Snapshot.diff`, `Tui.run`, `Tui.runApp`) backward-compatible.

## Goals / Non-Goals

**Goals:**
- Provide a unified, open-closed `SyntaxHighlighter` strategy abstraction in `moon-lander-tui` supporting four distinct, composable mechanisms:
  1. Stateful line-scanning lexical highlighting (`LexicalHighlighter`: Scala 3, JSON, TOML, Markdown, Diff, Plain)
  2. Declarative TextMate-inspired pattern/delimited grammar highlighting (`GrammarHighlighter`: Logfmt, Gherkin, and user-defined grammars with anchored prefix matching and per-line caps)
  3. External semantic token overlays & combinators (`SemanticHighlighter`, `SyntaxHighlighter.compose`, `SyntaxHighlighter.withFallback`)
  4. Real Tree-sitter AST + `highlights.scm` query highlighting (`TreeSitterHighlighter` in optional JVM module `moon-lander-tui-treesitter`, sharing pure cross-compiled `CaptureMapping` and `Utf8SpanMapper` in `moon-lander-tui`).
- Add 11 themeable `Role.Syntax*` roles to `Skin.scala` / `Theme.scala` mapping all 19 `SyntaxToken` variants cleanly with accessible defaults across `Theme.dark`, `Theme.midnight` (preserving `Role.Input` background without Cyan-on-Cyan clashes), and TOML skins, and wire `highlighter: Option[SyntaxHighlighter] = None` into `Kit.textArea` with strict precedence `Caret > Selection > SyntaxToken > Role.Input/Base`.
- Provide O(visible) `Kit.virtualList` supporting O(1) uniform and O(log N) variable-height `HeightIndex` (with `Long` prefix sums and `Option[ItemIndex]` lookup), `ScrollAnchor.FollowTail`, prepend-stable anchoring (`adjustForPrepend`), keyboard/mouse interaction, and proportional scrollbar track/thumb drag.
- Provide pure cell-granularity `Snapshot.diffCells` (`CellRow`, `CellDamage`, `CellSpanPatch`, `TailErase`) with exact 2-column wide Unicode glyph boundary expansion, BCE-safe `\u001b[0m` + `\u001b[K` ordering, effective SGR delta coalescing (`TerminalStyle.writeSequence`), and DEC Mode 2026 synchronized output on `Repaint` and multi-patch (`patches.size > 1`) draws (`Tui.Screen.drawCells`).
- Provide Kyo `Channel[M]` event-driven `Tui.runEventDriven` with single-consumer wake-channel multiplexing (zero dropped events), `TestApp.sendBatch`, `RedrawSchedule` (`OnDemand` / `Periodic` with checked `TickInterval`), coalesced `SIGWINCH` wakeup, zero idle redraws, and deterministic scoped fiber teardown before `Screen.close()`.
- Enforce the State Modelling Gate and Plain Type Gate on every new public and private signature.
- Showcase all Milestone 5 capabilities in `--explorer` (`Explorer.scala`) and `--gallery` (`v` Virtual, `h` Syntax) with full cross-platform tests, live macOS PTY verification, screenshots, module docs, and journey guide.

**Non-Goals:**
- Full LSP JSON-RPC client or compiler daemon integration (provided for via `SemanticHighlighter` overlay boundary).
- Soft-wrapped multiline editing or piece-table storage for multi-hundred-megabyte files.
- Scala.js WASM (`web-tree-sitter`) or Scala Native C FFI Tree-sitter bindings in this milestone (the pure `CaptureMapping`, `Utf8SpanMapper`, `LexicalHighlighter`, `GrammarHighlighter`, and `SemanticHighlighter` APIs already cross-compile to all three targets).
- Automated layout inspection, frame overlap audits, and golden-frame diff tooling (Milestone 6).

## Decisions

### SH-1. Pluggable `SyntaxHighlighter` Core, Lexical/Grammar/Semantic Strategies, and `Kit.textArea` (`Call`)

**Constraint:** Highlighting spans, line ranges, UTF-8 byte points, and grammar rules must be unforgeable under the Plain Type Gate, cross-compile cleanly on JVM, Scala.js (ECMAScript `RegExp`), and Scala Native, never hang on adversarial 50,000-char lines, preserve nested inner tokens (such as `$name` or `\n` inside strings), and never corrupt `Theme.midnight`'s `Role.Input` background.

**Choice:** Model the pure highlighting domain in `modules/tui/src/main/scala/moonrockz/lander/tui/app/Syntax.scala` (every encapsulated `final class` provides structural `equals`, `hashCode`, and `toString`):

```scala
opaque type LanguageId = String     // non-blank lowercase identifier
opaque type HighlighterId = String  // non-blank strategy identifier
opaque type CaptureName = String    // non-blank Tree-sitter capture name
opaque type Utf8ByteOffset = Int    // >= 0
opaque type NestDepth = Int         // >= 1

/** Ordered UTF-8 point and range (start <= end by construction; prevents swapping bounds). */
final case class Utf8Point(line: LineIndex, byteOffset: Utf8ByteOffset)
final class Utf8Range private (val start: Utf8Point, val end: Utf8Point)
object Utf8Range:
  def parse(start: Utf8Point, end: Utf8Point): Option[Utf8Range] // Some iff start <= end

/** Half-open line range [start, end) with start <= end by construction. */
final class LineRange private (val start: LineIndex, val end: LineIndex):
  def isEmpty: Boolean = start == end
  def nonEmpty: Boolean = start != end
  def size: Int = end.index - start.index

enum SyntaxToken:
  case Keyword, TypeName, Function, Variable, Constant
  case StringLit, NumberLit, Comment, Operator, Punctuation
  case Attribute, Property, Tag, Heading, Emphasis, Link
  case DiffAdd, DiffRemove, Error

/** Guaranteed non-empty cluster span (start < end) within one line. */
final class TokenSpan private (val start: ClusterOffset, val end: ClusterOffset, val token: SyntaxToken)

/** Strictly sorted, non-overlapping, in-bounds token spans for one line. */
final class HighlightedLine private (val spans: Vector[TokenSpan])
```

- **Nested / overlapping span resolution (`HighlightedLine.fromSpans` & `HighlightedLine.overlay`):**
  - `HighlightedLine.fromSpans` clamps spans to `[0, lineLength)`, drops empty spans, and layers spans from broadest/outermost to narrowest/innermost (breaking identical-range ties by later arrival order) using `overlay` splitting — when a narrower/later span `[a, b)` intersects an existing span `[x, y)`, the existing span splits cleanly into `[x, a)` + `[a, b)` + `[b, y)`! Thus inner captures (`@variable` / `@constant` inside `@string`) are NEVER dropped while the invariant (strictly sorted, non-overlapping, in-bounds `TokenSpan`s) holds unconditionally.
- **Strategy trait (`SyntaxHighlighter`):**
  ```scala
  trait SyntaxHighlighter:
    def id: HighlighterId
    def language: LanguageId
    /** Return `None` only when an optional engine is unavailable/closed (triggering `withFallback`). */
    def highlightActive(lines: Vector[PrintableCells], visible: LineRange): Option[Vector[HighlightedLine]]
    final def highlightRange(lines: Vector[PrintableCells], visible: LineRange): Vector[HighlightedLine] =
      if visible.isEmpty then Vector.empty
      else highlightActive(lines, visible).getOrElse(Vector.fill(visible.size)(HighlightedLine.empty))
    final def highlight(lines: Vector[PrintableCells]): Vector[HighlightedLine] =
      if lines.isEmpty then Vector.empty
      else
        val end = LineIndex.parse(lines.size).getOrElse(LineIndex.zero)
        highlightRange(lines, LineRange.between(LineIndex.zero, end))
  ```
- **Strategy 1 — `LexicalHighlighter` (stateful line scanner):**
  - Explicit `enum LexState`: `Normal`, `BlockComment(depth: NestDepth)`, `TripleString`, `FencedCode(fence: FenceKind)` (`enum FenceKind { case Backtick, Tilde }`).
  - Handles Scala 3 edge cases cleanly: nested `/* /* */ */` block comments (ignoring quotes inside comments), `//` line comments (ignored inside strings/comments), `"""..."""` and `""""...""""` multiline strings, single-line strings with `\"` escapes, char literals `'a'`/`'\''` vs Scala 3 quote tokens `'{`, backticked identifiers `` `type` ``, `@annotations`, numbers (`0xFF`, `1_000L`, `3.14f`), `UpperCamel` type names, operators, and punctuation.
  - Built-in languages: `LexicalHighlighter.scala`, `.json`, `.toml`, `.markdown`, `.diff`, `.plain`.
  - Caps per-line tokenization cleanly at `maxLineChars = 4096` clusters so pathological 50,000-char lines remain instant.
- **Strategy 2 — `GrammarHighlighter` (declarative TextMate-inspired grammar):**
  - Plain-type-safe rule types (no bare booleans, no empty delimiters, no invalid regexes):
    ```scala
    final class NonEmptyToken private (val value: String) // non-empty, printable
    enum CaseSensitivity { case Sensitive, Insensitive }
    enum SpanScope { case SingleLine, Multiline }
    final class CheckedRegex private (val pattern: String, private[app] val compiled: scala.util.matching.Regex)
    enum GrammarRule:
      case KeywordSet(words: Set[NonEmptyToken], token: SyntaxToken, caseSensitivity: CaseSensitivity)
      case LinePrefix(prefix: NonEmptyToken, token: SyntaxToken)
      case Delimited(open: NonEmptyToken, close: NonEmptyToken, escape: Option[Char], scope: SpanScope, token: SyntaxToken)
      case Pattern(regex: CheckedRegex, token: SyntaxToken)
    ```
  - Explicit cross-line state `enum GrammarState { case Normal; case InDelimited(ruleIndex: RuleIndex) }` handles `SpanScope.Multiline` delimited rules identically across lines.
  - Matches anchored prefixes at current offset (`findPrefixMatchOf` on `CharSequence` slice) with `maxLineChars = 4096` cap, ensuring $O(L \times R)$ linear scan time and strictly portable JVM/JS/Native regexes (built-in `GrammarHighlighter.logfmt` and `GrammarHighlighter.gherkin` avoid JVM-only flags like `(?i)` or `\A`).
- **Strategy 3 — `SemanticHighlighter` & Combinators:**
  - `final case class SemanticSpan(line: LineIndex, span: TokenSpan)`
  - `SemanticHighlighter(language, spans)` serves O(visible) lookup by `LineIndex`.
  - `SyntaxHighlighter.compose(base, overlay)` merges `overlay` over `base` per visible line via `HighlightedLine.overlay`.
  - `SyntaxHighlighter.withFallback(primary, fallback)` delegates to `fallback` whenever `primary.highlightActive(...)` returns `None`.
- **Pure Tree-sitter wire bridge (`CaptureMapping` & `Utf8SpanMapper` in `modules/tui`):**
  - `CaptureMapping` resolves dotted capture names by hierarchical prefix fallback (`"function.method.call"` → `"function.method"` → `"function"` → `SyntaxToken.Function`).
  - `Utf8SpanMapper.mapRange(lines: Vector[PrintableCells], visible: LineRange, range: Utf8Range, token: SyntaxToken): Vector[(LineIndex, TokenSpan)]` clips `[range.start.line, range.end.line]` to `[visible.start, visible.end)` **before** walking UTF-8 bytes, skips blank interior lines and zero-width col-0 tails when `range.end.line > range.start.line && range.end.byteOffset == 0`, and snaps partial UTF-8 byte offsets cleanly onto whole `Grapheme` clusters (never splitting CJK/emoji/combining marks).
- **Theme mapping (`Skin.scala`, `Theme.scala`) & `Kit.textArea` rendering:**
  - Add 11 roles to `enum Role`: `SyntaxKeyword`, `SyntaxType`, `SyntaxFunction`, `SyntaxString`, `SyntaxNumber`, `SyntaxComment`, `SyntaxOperator`, `SyntaxAttribute`, `SyntaxConstant`, `SyntaxProperty`, `SyntaxError`.
  - Complete explicit mapping for all 19 `SyntaxToken` variants via `Theme.syntaxStyle(token: SyntaxToken): Style` (returning a foreground/attribute **overlay** — NEVER prepending `theme.normal` — so `baseStyle ++ syntaxStyle` preserves `Role.Input`'s background!):
    - `Keyword` / `Heading` → `Role.SyntaxKeyword` (dark: `Magenta.bold`, midnight: `Blue.bold`)
    - `TypeName` / `Tag` → `Role.SyntaxType` (dark: `Cyan`, midnight: `Magenta.bold`)
    - `Function` / `Link` → `Role.SyntaxFunction` (dark: `Blue.bold`, midnight: `Blue.underline`)
    - `StringLit` / `Emphasis` → `Role.SyntaxString` (dark: `Green`, midnight: `Black.underline`)
    - `NumberLit` → `Role.SyntaxNumber` (dark: `Yellow`, midnight: `Red.bold`)
    - `Comment` → `Role.SyntaxComment` (dark: `Style.dim`, midnight: `White`)
    - `Operator` → `Role.SyntaxOperator` (dark: `Cyan`, midnight: `Blue`)
    - `Attribute` → `Role.SyntaxAttribute` (dark: `Yellow`, midnight: `Magenta`)
    - `Constant` → `Role.SyntaxConstant` (dark: `Yellow.bold`, midnight: `Red`)
    - `Property` → `Role.SyntaxProperty` (dark: `Cyan`, midnight: `Black.bold`)
    - `Error` → `Role.SyntaxError` (dark: `Red.bold.underline`, midnight: `Red.bold.underline`)
    - `DiffAdd` → `theme.success.copy(background = None)`
    - `DiffRemove` → `theme.failure.copy(background = None)`
    - `Punctuation` → `theme.hint.copy(background = None)`
    - `Variable` → `Style.default`
  - Notice every `Theme.midnight` syntax overlay avoids `Ink.Cyan` foreground on `Role.Input`'s `Ink.Cyan` background and preserves `Cyan` background cleanly across highlighted tokens and spaces alike!
  - `Kit.textArea(..., highlighter: Option[SyntaxHighlighter] = None)` computes highlights strictly for visible rows `[offY, (offY + rowsCount).min(buf.lineCount))` and applies exact precedence per cluster: `Caret > Selection > (baseStyle ++ syntaxStyle) > baseStyle`.

---

### SH-2. Optional JVM Tree-sitter Module (`modules/tui-treesitter`, `Owner`)

**Constraint:** `io.github.bonede:tree-sitter` manages C heap pointers (`TSLanguage`, `TSParser`, `TSQuery`, `TSTree`, `TSQueryCursor`), loads native libraries via `System.load` inside unsynchronized `NativeUtils.loadedLibs`, throws `LinkageError` (`ExceptionInInitializerError` / `NoClassDefFoundError`) on unsupported platforms, triggers JDK 25 stderr warnings when `--enable-native-access` is absent, requires 3-arg `TSQueryCursor.exec(query, root, source)` for predicates, treats `setPointRange((0,0), (0,0))` as unbounded, and ships no bundled `highlights.scm` files.

**Choice:** Create optional JVM-only module `modules/tui-treesitter` (`moon-lander-tui-treesitter`, `package moonrockz.lander.tui.treesitter`), registered in `build.sbt` (`root.aggregate`, `checkTestCounts`, `tuiDemo.dependsOn(tuiTreesitter)`, JVM-only restriction comment, `Test / fork := true`, `Test / javaOptions += "--enable-native-access=ALL-UNNAMED"`), `.config/mise/config.toml` (`test:jvm`), `scripts/release/verify.sh`, `website/modules.ts`, `website/src/components/Module.tsx` (JVM-only target mapping `tuiTreesitter/moonrockz/lander/tui/treesitter.html`), and `website/docs/modules/tui-treesitter.md`.

- **Lifecycle State Modelling (`NativeLifecycle`):**

| State | Held data | Valid transitions |
| --- | --- | --- |
| `Open` | `(language: TSLanguage, parser: TSParser, query: TSQuery)` | `highlightActive` → `Open`; `close()` → `Closed` (LIFO close: `query`, `parser`, `language`) |
| `Closed` | none | `highlightActive` → `None`; `close()` → `Closed` (idempotent no-op) |

```mermaid
stateDiagram-v2
  [*] --> Open : TreeSitterHighlighter.open (serialized native load + nativeAccess check; partial failure closes LIFO)
  Open --> Open : highlightActive (under instance lock; 3-arg exec + setPointRange; closes cursor & tree in finally)
  Open --> Closed : close() (releases query, parser, language in LIFO order)
  Closed --> Closed : close() (idempotent) / highlightActive -> None
```

- **Forbidden combinations eliminated by construction:** No separate `closed: Boolean` flag; cannot hold a null `query` with a live `parser`; cannot leak `TSLanguage` on `close()` or partial `open()` failure; cannot run `TSParser` concurrently on two threads (`synchronized(lock)`); cannot race `NativeUtils.loadedLibs` (global `TreeSitterHighlighter.nativeLoadLock` serializes `open()`).
- **JDK 25 & platform safety:** `open()` checks `classOf[org.treesitter.TSParser].getModule.isNativeAccessEnabled` FIRST — returning `Left(TreeSitterError.NativeUnavailable("native access disabled"))` before touching any JNI class if disabled (so `--plain` / `--machine` runs without `--enable-native-access` stay 100% stderr-clean!) — and catches `NonFatal(_) | _: LinkageError`.
- **Vetted embedded queries & viewport execution:** `TreeSitterLanguage.scala` and `TreeSitterLanguage.json` embed vetted `highlights.scm` queries matched to `tree-sitter-scala:0.24.0` and `tree-sitter-json:0.24.8`. `highlightActive(lines, visible)` short-circuits on `visible.isEmpty`, caps buffers above `maxBytes = 512 * 1024` (returning `None` so `withFallback(LexicalHighlighter)` takes over seamlessly), parses UTF-8 source, calls `cursor.setPointRange(new TSPoint(visible.start.index, 0), new TSPoint(visible.end.index, 0))` and 3-arg `cursor.exec(query, root, source)`, collects captures via `Utf8SpanMapper` (clipped to `visible`) + `HighlightedLine.fromSpans`, and closes `cursor` and `tree` in `finally`.
- **Kyo `Resource` integration:** `TreeSitterHighlighter.resource(language)` binds `open` / `close()` to `Resource.acquireRelease` with typed `Abort[TreeSitterError]`.

---

### VL-1. O(visible) Virtualized List (`modules/tui/app/VirtualList.scala`, `Call`)

**Constraint:** 100,000+ rows must render in O(visible) time, empty lists (`ItemCount.zero`) must never crash, `prefixSums` and `offsetOf` must not overflow 32-bit `Int`, leaving `FollowTail` must never teleport to row 0, rendered items must match `HeightIndex` rows exactly for click hit-testing, and `ItemSelection` must disallow impossible `(Focus, Boolean)` states.

**Choice:**
```scala
opaque type ItemIndex = Int    // >= 0
opaque type ItemCount = Int    // >= 0
opaque type Overscan = Int     // 0..64 (default 4)
opaque type PositiveRows = Int // >= 1

enum ItemSelection:
  case Unselected
  case Selected(focus: Focus)

enum ScrollAnchor:
  case Top, FollowTail
```
- **`HeightIndex`** (sealed ADT — `Uniform(count: ItemCount, itemHeight: PositiveRows)` and `Variable(heights: Vector[PositiveRows], prefixSums: Vector[Long])`):
  - `totalRowsLong: Long` and `totalRows: Rows` (clamped at `Int.MaxValue`).
  - `offsetOf(idx: ItemIndex): Rows` computed in `Long` clamped to `Int.MaxValue` (`O(1)` for both Uniform and Variable).
  - `itemAtRow(row: Rows): Option[ItemIndex]`: returns `None` when `count.value == 0`; O(1) division for `Uniform`; O(log N) binary search over `Vector[Long]` for `Variable`.
  - `heightOf(idx: ItemIndex): PositiveRows`.
- **`VirtualListState`:**
  - `effectiveScroll(heights, viewportRows)`: `FollowTail` → `maxScroll`, `Top` → clamped `scrollRow`.
  - Every relative navigation/scroll (`Up`, `Down`, `PageUp`, `PageDown`, `Wheel`, thumb drag) anchors from `val baseScroll = effectiveScroll(heights, viewportRows)` before computing the new `scrollRow` — leaving `FollowTail` steps smoothly from the bottom without jumping to row 0!
  - When `selected == None`, `Down` selects the first visible item (or `0`) and `Up` selects the last visible item (or `count - 1`).
  - `adjustForPrepend(added: ItemCount, newHeights: HeightIndex)`: uses `Long` arithmetic for `scrollRow + addedRows` and clamps `selected` cleanly to `newHeights.count` (or `None` when empty).
- **`Kit.virtualList[M]`:**
  - Signature: `renderItem: (ItemIndex, Columns, ItemSelection) => Block` (pure block renderer; each item is padded/clipped to exact `heights.heightOf(idx).value` rows before top/bottom partial viewport slicing, guaranteeing 1-to-1 mouse click hit-testing!).
  - Invokes `renderItem` strictly for `[firstVisible - overscan .. lastVisible + overscan]`.
  - Hides scrollbar whenever `size.columns.count < 2` (matching `Kit.scroll`).

---

### RD-1. Cell-Granularity Incremental Diffing & SGR Coalescing (`modules/tui/app/RenderDiff.scala` + `modules/tui-terminal`, `Call`)

**Constraint:** Must preserve existing `Snapshot.diff` and `Tui.drive` wire compatibility (`TuiTest.scala:109`), preserve 2-column wide Unicode cluster boundaries (including unclipped width-2 glyphs at `width - 1`), avoid BCE background color bleed and `Theme.midnight` background erasure, avoid spurious SGR resets for `Emphasis.Off` styles and empty runs, and reconcile DEC Mode 2026 strictly for `Repaint` and multi-patch (`patches.size > 1`) draws.

**Choice:**
```scala
enum CellEntry:
  case Glyph(cluster: Grapheme, style: Style)
  case Continuation(style: Style)

enum TailErase:
  case KeepTail, ClearToEol

final case class CellSpanPatch(
    row: Rows,
    column: Columns,
    spans: Vector[TextRun],
    tail: TailErase
)

enum CellDamage:
  case Repaint(frame: Block)
  case Patches(patches: Vector[CellSpanPatch])
```
- **Row materialization (`CellRow.fromLine(line, width)`):** Clips any width-2 glyph landing at `width - 1` into a single space with the glyph's style so every `CellRow` has exact length `width.count` and every `Continuation` is immediately preceded by a width-2 `Glyph`.
- **Vertical shrink:** `Snapshot.diffCells(previous)` iterates `0 until math.max(old.frame.lines.size, frame.lines.size)` (matching `Snapshot.diff`), emitting clearing patches for removed trailing rows.
- **Wide-cluster safety & gap coalescing:** Identical rows (`oldLine == newLine`) skip in O(1); dirty columns expand across any width-2 lead/`Continuation` boundary in BOTH old and new rows; adjacent dirty runs separated by `<= 3` columns merge into one `CellSpanPatch`.
- **BCE-safe `TailErase.ClearToEol`:** Set ONLY when every trailing cell from patch end to `width` in the new row is a default-styled space (`Style.default` normalized) AND the old row had non-blank/styled content there. In `Tui.Screen.drawCells`, `\u001b[0m` is ALWAYS emitted BEFORE `\u001b[K` so BCE terminals never bleed the previous span's background!
- **Normalized SGR delta coalescing (`TerminalStyle.writeSequence`):** Normalizes each `Style` to `(foreground, background, activeAttributes)` (ignoring `Emphasis.Off` keys that emit no SGR code!), skips empty `cells.isEmpty` runs, shares `TerminalStyle`'s charset fallback, emits zero SGR in `Palette.Mono`, suppresses redundant SGR when adjacent effective styles match, and emits one `\u001b[0m` at end of patch if non-default.
- **DEC Mode 2026 & `Tui.drive` compatibility:** `Tui.drive` (`Tui.run` / `Tui.runApp`) keeps `draw(diff)` so existing wire contracts and `TuiTest:109` stay 100% untouched; `Tui.runEventDriven` uses `drawCells(diffCells)` wrapping `CellDamage.Repaint` and `CellDamage.Patches(ps)` with `\u001b[?2026h` ... `\u001b[?2026l` whenever `ps.size > 1` (zero 16-byte overhead on single-patch edits).

---

### EV-1. Event-Driven Single-Wake Kyo Runtime (`modules/tui-terminal/Tui.scala`, `Owner`)

**Constraint:** Racing `.take` across multiple Kyo `Channel`s drops elements dequeued by losing fibers. Calling `TestApp.send` 256 times runs `app.view` 256 times. Unbounded `Duration` allows `0` / negative busy-spins. `Plain`/`Silent` calling `messages.take` before checking `app.finished(state)` deadlocks idle-initial apps.

**Choice:**
- **Checked domain types & single-wake ADT:**
  ```scala
  opaque type TickInterval = Duration // >= 1.millis && isFinite
  enum RedrawSchedule[+M]:
    case OnDemand
    case Periodic(interval: TickInterval, onTick: M)

  private enum ResizeSignal { case Idle, Pending }
  private enum MessagesLifecycle { case Open, Closed }
  private enum Wake[+M]:
    case Input(events: Vector[Event[Nothing]])
    case Msg(value: M)
    case MessagesClosed
    case Resize
    case Tick(value: M)
  ```
- **Single-owner lifecycle & zero-drop funnel:**

| Component | Owner | State | Guarantee |
| --- | --- | --- | --- |
| `wake: Channel[Wake[M]]` | Event loop | Single consumer (`wake.take` — never raced!) | Zero dropped keys, `Ctrl+C`, `EOF`, or `M` |
| `msgFiber` | Scoped under `acquireRelease` | Reads `messages.take` exclusively, forwards `Wake.Msg(m)` / `Wake.MessagesClosed` to `wake` | Strict FIFO ordering; never races main loop |
| `inputFiber` | Scoped under `acquireRelease` | Bounded `source.peek(ReadWait.Idle)` (`50L` ms); decodes full batch, puts `Wake.Input(events)` to `wake` | Terminates within ~50 ms on interrupt or `EOF` |
| `tickFiber` | Optional scoped child (`Option[Fiber]`) | Spawned only when `Periodic` & `!app.finished(state)` | Zero timers & zero redraws when idle or `finished` |
| `WINCH` signal | `AtomicReference[ResizeSignal]` | `compareAndSet(Idle, Pending)` → `wake.unsafe.offer(Wake.Resize)` | Non-blocking on signal thread; previous handler restored safely if non-null |

```mermaid
stateDiagram-v2
  [*] --> Acquired : open() terminal device
  Acquired --> Entered : screen.enter() + register WINCH + spawn inputFiber & msgFiber
  Entered --> Waiting : drawCells(diffCells) + flushCopies; arm tickFiber iff Periodic && !finished; wake.take
  Waiting --> Stepping : drain wake.poll (<= 256) -> step input + TestApp.sendBatch(msgs) -> 1 layout/paint
  Stepping --> Waiting : !stopped
  Stepping --> Closing : stopped / Interrupt / Eof / error
  Closing --> Closed : interruptAwait(tickFiber, inputFiber, msgFiber) -> restore WINCH -> screen.close()
```

- **`TestApp.sendBatch(messages: Vector[M])` (`App.scala`):** Dispatches a burst of messages through `TestApp.dispatchAll`, mounting/rendering `app.view` **once** at the end of the burst (stopping early on `Action.Exit` while preserving `ClipboardLedger`).
- **`Plain`/`Silent` & `Interactive` channel semantics:**
  - `Plain`/`Silent`: checks `if app.finished(state)` **before** reading `messages`, ignores `Periodic` ticks, exits immediately on `finished`, `Action.Exit`, or `Closed`, and never acquires a terminal or emits escapes.
  - `Interactive`: keeps forwarding `messages` until `Closed` regardless of `app.finished(state)`, disarms `Periodic` while `app.finished(state)`, and when `Wake.MessagesClosed` arrives stops waiting on `messages` while keeping the terminal interactive until quit / `Ctrl+C` / `EOF`.

---

### DEMO-1. `--explorer` Workspace, `--gallery` (`v`, `h`), and Externalized Resource Ownership (`Owner`)

- **`Gallery.application(launch: Theme, treeSitter: Option[SyntaxHighlighter] = None)`:** `Gallery` NEVER acquires native Tree-sitter handles internally. Headless `Gallery.app` passes `None` (using `LexicalHighlighter.scala`), while `Toolchain.scala` acquires `TreeSitterHighlighter.resource(TreeSitterLanguage.scala)` ONLY in interactive `--gallery` sessions (never in `--plain` / `--machine`). `'h'` uses `TabPolicy.FocusTraversal` and keeps focusable controls well under 12 so `GalleryTest`'s Tab cycle invariant passes.
- **`Explorer.scala` (`--explorer`):** Combines a 100,000-row `Kit.virtualList` (with `FollowTail`, live streaming toggle fed via Kyo `Channel[Explorer.Msg]` in `Toolchain.scala`, and `Rendered: X / 100,000` badge) with an editable syntax-highlighted `Kit.textArea` cycling **Tree-sitter (Scala)** (with `withFallback(LexicalHighlighter.scala)`), **Lexical (Scala)**, **Tree-sitter (JSON)**, **Grammar (Logfmt)**, **Semantic Overlay**, and **Plain**, plus live incremental diff telemetry (`Last diff: N patches`). Interactive `--explorer` runs via `Tui.runEventDriven` with Kyo `Resource`-managed `TreeSitterHighlighter`s; `--plain` / `--machine` skip native Tree-sitter loading entirely.

## Risks / Trade-offs

- **Native platform coverage:** `io.github.bonede:tree-sitter` bundles Linux (`x86_64`, `aarch64`), macOS (`x86_64`, `aarch64`), and Windows (`x86_64`) natives (no Windows ARM64 yet). `TreeSitterHighlighter.open` gates on `isNativeAccessEnabled` and catches `NonFatal | LinkageError`, degrading cleanly via `withFallback`.
- **CI platform coverage:** Default PR CI runs Linux x86_64 only; PR CI for this change will request `ci:macos`, `ci:windows`, `ci:js`, and `ci:native` labels so Tree-sitter JNI loading and cross-platform suites are verified across all three operating systems.
- **DEC Mode 2026 compatibility:** Modern terminals honor `\u001b[?2026h`/`l`; legacy terminals ignore unknown DEC private modes per ECMA-48.
