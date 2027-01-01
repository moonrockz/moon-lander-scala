# Design

## Context

Milestone 3 established typed form controls, chrome, feedback widgets, and single-pass anchored portals in `moon-lander-tui`. Applications still only have single-line `Input` (character-by-character editing with no word motions or undo) and substring-only `Kit.palette`, and lack any multiline text editor, selection range, undo/redo history, fuzzy ranking, or clipboard integration.

Milestone 4 keeps `modules/tui` 100% pure (zero I/O, zero wall-clock reads, zero JVM-only APIs; cross-compiled across JVM, Scala.js, and Scala Native) while extending `modules/tui-terminal` solely to flush pending `Action.Copy` writes as bounded OSC 52 sequences inside `Mode.Interactive` and decode xterm `modifyOtherKeys` (`27;<mod>;<cp>~`) chords in `TerminalInput`.

## Goals / Non-Goals

**Goals:**
- Provide a grapheme-accurate multiline `TextBuffer`, bounded deterministic `History[A]`, `EditorState`, and `Kit.textArea` with word motion, non-empty `TextSelection`, multiline paste, cell-overlay caret rendering, automatic caret scrolling (including external updates and resizes), left-button click/drag, configurable `TabPolicy`, and optional line numbers.
- Bring matching word navigation and word deletion to single-line `Input` (`Kit.textField`, `Kit.passwordField`, `Kit.input`).
- Provide Unicode-aware subsequence fuzzy matching (`FuzzyQuery`, `Fuzzy`, `FuzzyMatch`) with exact `O(m·n)` DP scoring, `O(m+n)` fallback, `Role.Match`, and `Kit.fuzzyPalette` without breaking `Kit.palette`.
- Provide sanitized, UTF-8 byte-bounded `ClipboardText`, pure cross-compiled `Osc52` (`encodeCopy`, `parseFrame`, `decodeWire`), `ClipboardLedger`, additive `Action.Copy`, headless `TestApp` clipboard inspection, and interactive-only OSC 52 emission in `Tui.Screen`.
- Enforce the State Modelling Gate and Plain Type Gate across every new public and private type, and provide structural `equals`/`hashCode`/`toString` on every encapsulated `final class`.
- Showcase all Milestone 4 capabilities in `--commit` (`CommitEditor.scala`) and `--gallery` (`e` Editor, `z` Fuzzy) with full cross-platform tests, live macOS PTY verification, screenshots, and a Docusaurus guide.

**Non-Goals:**
- Syntax highlighting, regex search-and-replace, multi-cursor editing, or virtualized megabyte buffers (future milestones).
- Soft line-wrapping inside `Kit.textArea` (lines scroll horizontally with automatic caret visibility, matching `Kit.viewer` and keeping `(LineIndex, ClusterOffset)` ↔ visual row coordinates 1-to-1 and `O(1)`).
- OS subprocess clipboard wrappers (`pbcopy`/`xclip`/`wl-copy`), enabling Kitty CSI-u wire mode globally, or reading remote terminal OSC 52 responses (bracketed paste already delivers host paste safely as `Event.Paste`, and an in-app yank register handles `Ctrl+V` deterministically).

## Decisions

### EDT-1. Multiline `TextBuffer`, `TextSelection`, `TextCursor`, `TabPolicy`, and Word Navigation (`Call`)

**Constraint:** Multiline editors easily accumulate contradictory state (`hasSelection: Boolean`, out-of-bounds `(line, col)` raw `Int`s, empty line vectors, un-sanitized raw strings, or empty `Selecting(p, p)` states). In addition, `TestApp.step` (`App.scala:269`) currently intercepts `Key.Tab | Key.BackTab` before `active.handle(key)`, which would make `TabPolicy.InsertSpaces` unreachable unless `TestApp.step` checks local `Tab` ownership first.

**Choice:** Model coordinates and non-empty selection as encapsulated checked types in `modules/tui/src/main/scala/moonrockz/lander/tui/app/Editor.scala` (each encapsulated `final class` defines structural `equals`, `hashCode`, and `toString`):

```scala
opaque type LineIndex = Int     // >= 0
opaque type ClusterOffset = Int // >= 0

final case class TextPos(line: LineIndex, column: ClusterOffset)
object TextPos:
  given Ordering[TextPos] // lexicographic (line.index, column.index)

final class TextRange private (val start: TextPos, val end: TextPos) // invariant: start <= end
object TextRange:
  def between(a: TextPos, b: TextPos): TextRange

/** Guaranteed non-empty selection (invariant: anchor != focus). Cannot be forged via apply/copy. */
final class TextSelection private (val anchor: TextPos, val focus: TextPos):
  def range: TextRange = TextRange.between(anchor, focus)
object TextSelection:
  def between(anchor: TextPos, focus: TextPos): Option[TextSelection] =
    Option.when(anchor != focus)(new TextSelection(anchor, focus))

enum TextCursor:
  case Caret(pos: TextPos, preferredColumn: Columns)
  case Selecting(selection: TextSelection, preferredColumn: Columns)

object TextCursor:
  def select(anchor: TextPos, focus: TextPos, preferredColumn: Columns): TextCursor =
    TextSelection.between(anchor, focus) match
      case Some(sel) => TextCursor.Selecting(sel, preferredColumn)
      case None => TextCursor.Caret(focus, preferredColumn)
```

`final class TextBuffer private (private val rawLines: Vector[Vector[Grapheme]], val cursor: TextCursor)` enforces:
1. `rawLines.nonEmpty` (empty buffer is `Vector(Vector.empty)`).
2. Every `TextPos` in `cursor` satisfies `0 <= line.index < rawLines.size` and `0 <= column.index <= rawLines(line.index).size`.
3. `TextCursor.Selecting` always holds a `TextSelection` whose `anchor != focus`.
4. Every `Grapheme` originates from `PrintableCells.sanitize`.
5. `insert(paste: PasteText)` inspects `paste.lines` directly (not `paste.isEmpty`), so newline-only pastes such as `PasteText.fromRaw("\n")` insert a real line break.

#### `TextCursor` Lifecycle

```mermaid
stateDiagram-v2
  [*] --> Caret : TextBuffer.empty / fromText
  Caret --> Selecting : Shift+Motion / Ctrl+A (non-empty) / Left-drag away
  Selecting --> Selecting : Shift+Motion / Left-drag (anchor != focus)
  Selecting --> Caret : Unmodified motion / anchor == focus / Edit / Paste / Delete
```

**Single owner:** `TextBuffer` owns both `rawLines` and `cursor` immutably; impossible states (`rawLines.isEmpty`, negative or out-of-range coordinates, empty `TextSelection`) cannot be constructed.

**Word boundaries (`WordMotion`):** Shared pure classifier over `Vector[Grapheme]` using `Character.codePointAt(g.value, 0)` (supplementary-plane safe) partitioning clusters into `Whitespace`, `Word` (`Character.isLetterOrDigit(cp) || cp == '_'`), and `Symbol` (punctuation/emoji). Used identically by `TextBuffer` and single-line `Input` for:
- `Ctrl+Left` / `Alt+Left` / `Alt+B`: move to start of previous word
- `Ctrl+Right` / `Alt+Right` / `Alt+F`: move to end of next word
- `Ctrl+W` / `Alt+Backspace`: delete previous word
- `Alt+D` / `Ctrl+Delete`: delete next word

Single-line `Input.isEditKey` is extended to claim all of these chords so inline `Kit.textField` and `Kit.passwordField` absorb them without leaking to application shortcuts.

**Options, `EditorState`, and atomic editor events:**
```scala
enum LineNumbers:
  case Hidden, Shown

enum TabPolicy:
  case FocusTraversal, InsertSpaces

enum ViewportFollow:
  case FollowCaret, ManualScroll

final case class EditorState(
    history: History[TextBuffer],
    scroll: ScrollState = ScrollState(),
    follow: ViewportFollow = ViewportFollow.FollowCaret
)

enum EditorEvent:
  case Change(state: EditorState)
  case Copy(text: ClipboardText)
  case Cut(state: EditorState, text: ClipboardText)
```

- **Local `Key.Tab` dispatch (`App.scala`):** In `TestApp.step`, `case Event.Press(Key.Tab)` checks `active.flatMap(_.local(Key.Tab))` first (strictly `.local`, NEVER `.handle` / outer `.shortcuts`, so no outer shortcut can hijack `Tab`); when `None` (true for every control except `Kit.textArea` under `TabPolicy.InsertSpaces`), it falls through to normal focus traversal. `Key.BackTab` (`Shift+Tab`) ALWAYS traverses focus so `TabPolicy.InsertSpaces` can never trap keyboard navigation.
- **Portable clipboard & redo bindings:** Primary portable bindings advertised in hints and guides are **`Alt+C`** (Copy), **`Ctrl+X`** (Cut), **`Ctrl+Z`** (Undo), and **`Ctrl+Y`** (Redo). `Ctrl+Shift+C` and `Ctrl+Shift+Z` are accepted as aliases on terminals that transmit CSI-u / `modifyOtherKeys` (`27;<mod>;<cp>~` added to `TerminalInput.decodeTilde`), while `Ctrl+C` remains `Key.Interrupt` unconditionally.
- **Empty-selection Copy/Cut:** When `cursor` is `TextCursor.Caret` (no active selection), `Alt+C`, `Ctrl+Shift+C`, and `Ctrl+X` absorb the key as a no-op `EditorEvent.Change(state)` — never emitting an empty `ClipboardWrite` (which would wipe the host clipboard) and never leaking the key to outer shortcuts.
- **Complete absorbed-key guard:** `EditorState.isEditKey(key, tabPolicy)` covers printable `Key.Text`/`Key.Cluster`, `Enter`, `Backspace`, `Delete`, `Left`/`Right`/`Up`/`Down`, `Home`/`End`, `PageUp`/`PageDown`, `Shift+Arrows`/`Home`/`End`, `Ctrl+Left`/`Right`/`Home`/`End`/`Delete`, `Alt+Left`/`Right`/`B`/`F`/`D`/`Backspace`/`C`, `Ctrl+A`/`E`/`K`/`U`/`W`/`X`/`Y`/`Z`, `Ctrl+Shift+C`/`Z`, and `Key.Tab` (when `TabPolicy.InsertSpaces`), ensuring boundary presses never leak to outer `Kit.scroll` or `app.shortcut`.
- **Caret rendering, auto-scroll, mouse drag & measurement:**
  - `Kit.textArea` renders the caret as a **cell overlay** using `Role.Caret` on the cluster at the caret (or a trailing space cell at EOL, passing the caret cluster's width `1` or `2` to `ensureCaretVisible`), keeping adjacent lines aligned vertically and mouse click columns 1-to-1 with `scroll.offset.x + localCol`.
  - `EditorState` sets `follow = ViewportFollow.FollowCaret` on buffer/cursor edits (including external updates like palette insertions) and `ViewportFollow.ManualScroll` on mouse wheel scrolling. Both rendering and pointer hit-testing compute the effective scroll (`if follow == FollowCaret then ensureCaretVisible(innerArea) else scroll.clamp(...)`), so external updates and terminal resizes immediately keep the caret visible without fighting manual wheel scrolling.
  - Mouse click (`MouseButton.Left` press) positions the caret; `PointerCapture.Drag` extends selection ONLY on `MouseAction.Drag(MouseButton.Left)` (ignoring right/middle drags).
  - `Kit.textArea` defines a bounded intrinsic `measure`: `(available, _) => Viewport(available.columns, Rows(buffer.lineCount.max(3).min(available.rows.count)))` so `Kit.field("Body", Kit.textArea(...))` never crushes sibling controls inside `vstack`.

**Performance:** Single-line edits update one entry in `Vector[Vector[Grapheme]]` (`O(log N)` structural sharing); rendering slices only the visible `area.rows` window (`O(viewportRows * viewportCols)`).

---

### HIS-1. Bounded Deterministic Undo / Redo (`History[A]`) (`Call`)

**Constraint:** Undo/redo must be 100% pure, deterministic (no wall-clock debouncing), memory-bounded, and impossible to put into contradictory `canUndo`/`canRedo` states.

**Choice:** Encapsulated `final class History[A]` (with structural `equals`/`hashCode`/`toString`) using opaque `HistoryLimit` (`1..512`, default `100`) and explicit `EditGroup` (`Typing`, `Deleting`, `Standalone`):

```scala
opaque type HistoryLimit = Int // 1..512
object HistoryLimit:
  val default: HistoryLimit = 100
  val min: HistoryLimit = 1
  val max: HistoryLimit = 512
  def parse(value: Int): Option[HistoryLimit]

enum EditGroup:
  case Typing, Deleting, Standalone

final class History[A] private (
    private val past: Vector[A],
    val current: A,
    private val future: Vector[A],
    val limit: HistoryLimit,
    private val lastGroup: EditGroup
):
  def canUndo: Boolean = past.nonEmpty
  def canRedo: Boolean = future.nonEmpty
  def undoCount: Int = past.size
  def redoCount: Int = future.size
  def record(next: A, group: EditGroup = EditGroup.Standalone): History[A]
  def replaceCurrent(next: A): History[A] // updates cursor/selection without adding checkpoint or clearing redo
  def breakGroup: History[A]
  def undo: History[A] // pops past.last, pushes current to future, resets lastGroup = Standalone
  def redo: History[A] // pops future.last, pushes current to past, resets lastGroup = Standalone
```

**State Rules:**
- **No-op suppression:** `record(next, _)` when `next == current` returns `this` unchanged (relies on structural `equals` of `TextBuffer`).
- **Coalescing:** Consecutive non-whitespace character insertions use `EditGroup.Typing` and consecutive single-character `Backspace`/`Delete` edits use `EditGroup.Deleting`; switching between `Typing` and `Deleting`, inserting whitespace, pressing `Enter`, pasting, word-deleting, cutting, replacing a selection, or moving the cursor (`replaceCurrent`/`breakGroup`) resets `lastGroup = EditGroup.Standalone` so each forms a distinct checkpoint.
- **Undo/Redo group reset:** Both `undo` and `redo` unconditionally reset `lastGroup = EditGroup.Standalone` so subsequent typing after undo never mutates a restored checkpoint in place.
- **Bounds:** `past.size <= limit.value` and `future.size <= limit.value` hold on every transition.

---

### FZY-1. Unicode Fuzzy Matching & `Kit.fuzzyPalette` (`Call`)

**Constraint:** `Fuzzy.matchText` must obey the Plain Type Gate (no swappable `(String, String)` args), `FuzzyMatch` must prevent invalid `positions`, scoring must never let scattered matches beat exact/prefix matches, DP runtime must be `O(m·n)` (not `O(m·n^2)`), Unicode folding must stay cross-platform (no JVM-only `java.text.Normalizer`), and `Role.Match` must respect custom TOML overrides (`match.bold = false`) and `Theme.midnight` cyan selection bars.

**Choice:** Add `modules/tui/src/main/scala/moonrockz/lander/tui/app/Fuzzy.scala` and `Role.Match` in `Skin.scala` / `Theme.midnight`:

```scala
/** Sanitized, pre-folded fuzzy search query distinct from candidate labels. */
final class FuzzyQuery private (
    val raw: String,
    private[app] val clusters: Vector[Grapheme],
    private[app] val folded: Vector[String]
):
  def isEmpty: Boolean = clusters.isEmpty
  def nonEmpty: Boolean = clusters.nonEmpty
object FuzzyQuery:
  val empty: FuzzyQuery
  def fromRaw(raw: String): FuzzyQuery

opaque type FuzzyScore = Int // signed Int (far-right matches may score negative)
object FuzzyScore:
  val zero: FuzzyScore = 0
  given Ordering[FuzzyScore]
  extension (score: FuzzyScore) def value: Int = score

/** Checked fuzzy match whose positions are strictly increasing and valid candidate cluster indices. */
final class FuzzyMatch[+A] private (
    val item: A,
    val score: FuzzyScore,
    val positions: Vector[ClusterOffset]
)
object FuzzyMatch:
  def unapply[A](m: FuzzyMatch[A]): (A, FuzzyScore, Vector[ClusterOffset])

object Fuzzy:
  val maxDpQueryClusters: Int = 64
  val maxDpCandidateClusters: Int = 256
  def matchText(query: FuzzyQuery, candidate: String): Option[(FuzzyScore, Vector[ClusterOffset])]
  def search[A](query: FuzzyQuery, items: Vector[A])(label: A => String): Vector[FuzzyMatch[A]]
```

**Unicode folding & `O(m·n)` scoring algorithm:**
1. **Per-cluster cross-platform folding:** Sanitize candidate into `PrintableCells` clusters (`cClusters`). Fold each cluster with `foldCluster(g)`: lowercase via `Locale.ROOT`, normalize Greek final sigma `'ς' -> 'σ'`, and fold common precomposed Latin NFC ↔ base+combining NFD pairs (e.g. `é` ↔ `e\u0301`, `ó` ↔ `o\u0301`, `á` ↔ `a\u0301`, `í` ↔ `i\u0301`, `ú` ↔ `u\u0301`, `ñ` ↔ `n\u0303`, `ü` ↔ `u\u0308`, `ö` ↔ `o\u0308`, `ä` ↔ `a\u0308`, `ç` ↔ `c\u0327`) into one canonical folded string while keeping exact 1-to-1 `ClusterOffset` indices and zero JVM-only APIs. (Multi-character case expansions such as `"ß"` vs `"ss"` remain distinct per-cluster keys by design.)
2. **Fast rejection:** If `query.isEmpty`, return `Some((FuzzyScore.zero, Vector.empty))`. Otherwise perform an `O(n)` forward subsequence scan; return `None` immediately if not a subsequence.
3. **Exact `O(m·n)` 2-row DP (`m <= 64 && n <= 256`):**
   - Cell bonuses:
     - Start of string (`c == 0`): `+24`
     - Word-separator boundary (after `' '`, `'/'`, `'-'`, `'_'`, `'.'`, `':'`): `+14`
     - CamelCase boundary (`Character.isLowerCase(prevCp) && Character.isUpperCase(curCp)`): `+12`
     - Consecutive match (`prev == c - 1`): `+20` (replaces boundary bonus via `max(consecutive, boundary)` so camelCase + consecutive cannot double-stack above a literal prefix)
     - Exact case match: `+2`
     - Leading gap penalty before first match (`q == 0`): `-2 * c`; internal gap penalty: `-1` per skipped cluster
   - Post-alignment bonuses:
     - Exact prefix (`positions.head == 0 && positions.last == m - 1`): `+24`
     - Exact full folded match (`m == n`): `+64`
   - Recurrence tracks running `bestNonConsec = max(bestNonConsec - 1, prevRow(c - 1) - 1)` alongside `prevRow(c - 1)` in `O(1)` per cell -> strict `O(m·n)` time and `O(m·n)` parent-index table (`<= 64 KB`).
4. **Fallback (`m > 64 || n > 256`):** `O(m + n)` greedy subsequence positions scored by the exact same scoring function so fallback and DP scores stay comparable.
5. **Deterministic ranking:** `Fuzzy.search` sorts by `(score.value DESC, candidateClusterCount ASC, originalIndex ASC)`.

**Upgraded Palette (`Kit.PaletteItem` + `Kit.fuzzyPalette`):**
```scala
final case class PaletteItem[+M](
    label: String,
    message: M,
    detail: Option[String] = None
)

def fuzzyPalette[M](id: Id, items: Vector[PaletteItem[M]], search: Kit.Search)(
    edit: Kit.Search => M,
    dismiss: M
): View[M]
```
- **Skin-safe match highlight:** Overlay `Role.Match` onto the row's resolved base style without appending `.bold` after lookup:
  ```scala
  val matchStyle =
    theme.roles.get(Role.Match).fold(rowStyle ++ theme.active.bold.underline)(rowStyle ++ _)
  ```
  `Theme.midnight` defines `Role.Match -> Style.bold.underline` (background-transparent, preserving Blue on unselected rows and Cyan on selected rows), while custom TOML `match.bold = false` is honored verbatim.
- **Responsive body inside border:** Wrap the palette control in `View.responsive` INSIDE `.border("Commands")` so `PageUp`/`PageDown` step by the true visible `optionRows`.

---

### CLP-1. Sanitized Byte-Bounded Clipboard & Interactive-Only OSC 52 (`Call`)

**Constraint:** OSC 52 wire framing is a security and stability boundary: unbounded payloads lock terminals, `"?"` queries leak clipboard contents, un-flushed copies before `Exit`/`Interrupt` lose user work, and emitting OSC 52 in `Plain`/`Machine` corrupts output streams.

**Choice:**
1. Pure domain types in `modules/tui/src/main/scala/moonrockz/lander/tui/app/Clipboard.scala` (structural `equals`/`hashCode`/`toString` on every encapsulated `final class`):
   ```scala
   final class ClipboardText private (val lines: Vector[PrintableCells], val utf8Bytes: Int):
     def text: String = lines.map(_.value).mkString("\n")
     def isEmpty: Boolean = utf8Bytes == 0
     def nonEmpty: Boolean = utf8Bytes > 0
     def toPaste: PasteText
   object ClipboardText:
     val maxBytes: Int = 65536
     val empty: ClipboardText
     def fromRaw(raw: String): ClipboardText // counts '\n' separator bytes; truncates on grapheme boundary <= maxBytes
     def fromPaste(paste: PasteText): ClipboardText

   enum ClipboardTarget(val selector: Char):
     case System extends ClipboardTarget('c')
     case Primary extends ClipboardTarget('p')

   final case class ClipboardWrite(
       text: ClipboardText,
       target: ClipboardTarget = ClipboardTarget.System
   )

   opaque type Osc52Frame = String
   object Osc52:
     val maxBase64Chars: Int = 87384 // ceil(65536 / 3) * 4
     def encodeCopy(write: ClipboardWrite): Osc52Frame
     def parseFrame(raw: String): Option[Osc52Frame]
     def decodeWire(raw: String): Option[ClipboardWrite]
     def decodeCopy(frame: Osc52Frame): Option[ClipboardWrite]
   ```
   - `parseFrame` / `decodeWire` validate `\u001b]52;` prefix, `'c'|'p'` selector, `;`, Base64 payload length `<= maxBase64Chars` BEFORE allocating, strict RFC 4648 Base64 (rejecting `"?"`, whitespace, invalid chars, bad padding, non-zero trailing pad bits), strict UTF-8 decoding (rejecting malformed byte sequences rather than substituting `\uFFFD`), `utf8Bytes <= 65536`, and `\u001b\\` ST terminator.
2. **Single-owner `ClipboardLedger` on `TestApp` (`App.scala`):**
   ```scala
   final class ClipboardLedger private (
       val last: Option[ClipboardWrite],
       val pending: Vector[ClipboardWrite]
   ) // invariants: pending.size <= 64; pending.nonEmpty => last == pending.lastOption
   ```
   - Stored on `TestApp` outside `Phase` (preserved across BOTH `Phase.Running` and `Phase.Stopped`, threaded through `dispatch`, `dispatchAll`, `finishPointer`, `Event.Resize`, and `paint`).
   - Added `Action.Copy(state: S, text: ClipboardText, target: ClipboardTarget = ClipboardTarget.System)`.
   - `TestApp` exposes `clipboard: Option[ClipboardWrite]`, `pendingCopies: Vector[ClipboardWrite]`, `pasteClipboard: TestApp[S, M]`, and `private[tui] def drainCopies: (TestApp[S, M], Vector[ClipboardWrite])`.
3. **Interactive-only host emission (`Tui.scala`):**
   - `Tui.Screen.writeOsc52(frame: Osc52Frame)` writes `frame.raw`, flushes, and checks `if out.checkError() then throw new IOException("failed to write OSC 52 clipboard frame")` ONLY while `state` is `ScreenState.Entered(_)`.
   - `Tui.drive` drains and writes pending OSC 52 frames immediately after `stepped` AND after `advance` **before** checking `if stopped`, guaranteeing `[Alt+C, q]` and `[Alt+C, Ctrl+C]` emit the OSC 52 frame before teardown disable sequences.
   - `Mode.Plain` and `Mode.Silent` (`batch`) handle `Action.Copy(next, _, _) => batch(next)` with zero OSC 52 output.

#### Clipboard Lifecycle

```mermaid
sequenceDiagram
  participant User
  participant TextArea as Kit.textArea
  participant App as App.update
  participant TestApp as TestApp (ClipboardLedger)
  participant Screen as Tui.Screen (JVM)

  User->>TextArea: Alt+C / Ctrl+X (with selection)
  TextArea->>App: EditorEvent.Copy / Cut(next, ClipboardText)
  App->>TestApp: Action.Copy(nextState, clipboardText, System)
  TestApp->>TestApp: ledger.record(write) (kept across Running/Stopped)
  TestApp->>Screen: drainCopies() before stopped check
  alt Mode.Interactive & ScreenState.Entered
    Screen->>User: ESC ] 52 ; c ; <base64> ESC \
  else Mode.Plain / Mode.Silent
    Screen-->>Screen: suppressed (zero escape bytes)
  end
```

---

### DEM-1. Simulated `--commit` Composer & `--gallery` (`e`, `z`) (`Call`)

**Choice:**
- Add `CommitEditor.scala` (`java @target/tui.args --commit`):
  - Typed `CommitType` (`Feat`, `Fix`, `Docs`, `Refactor`, `Test`, `Chore`), opaque `CommitSubject` (`parse(commitType, raw)` checking non-blank subject and formatted header `s"${commitType.prefix}: $subject"` display width `<= 72` columns, with live badge `<= 50` `OK`, `51..72` `WARN`, `> 72` `ERR`).
  - Subject `Kit.textField` and multiline body `Kit.textArea` (`LineNumbers.Shown`, `TabPolicy.FocusTraversal`), each with its own `.shortcuts(Shortcut(Key.Ctrl(Control.V), "Paste", ...))` so `Ctrl+V` pastes the yank register directly into whichever field has focus.
  - `Ctrl+P` opens `Kit.fuzzyPalette` (10+ categorized commit actions with right-aligned details); `Kit.validationSummary` jumps focus straight to `subject`; `ToastStack` renders top-right feedback with `finished = s => !s.toasts.hasExpiring` (idle initially so `--plain`/`--machine` exit immediately while interactive copy toasts expire via `Toolchain.scala`'s lazy `TickSchedule`).
  - Purely in-memory (zero `.git` reads/writes); `--plain` emits the formatted Conventional Commit text to stderr (empty stdout), `--machine` emits nothing.
- Add `Sample.Editor` (`e`, using `TabPolicy.FocusTraversal`) and `Sample.Fuzzy` (`z`, starting non-modal with a live preview and button/key opening `Kit.fuzzyPalette`) to `Gallery.scala` (`14` total gallery examples, keeping `GalleryTest` Tab traversal `<= 12` steps down to `1x1`).

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Terminal emulators or multiplexers (`tmux`) may ignore OSC 52 unless `set-clipboard on` is enabled | Pair `Action.Copy` with an in-app yank register (`Ctrl+V`) and visual toast confirmation; document OSC 52 terminal requirements in `terminal-editing.md`. |
| Standard terminals send `0x03` (`Interrupt`) for `Ctrl+Shift+C` and `0x1A` (`Ctrl+Z`) for `Ctrl+Shift+Z` without CSI-u | Advertise `Alt+C` (Copy) and `Ctrl+Y` (Redo) as primary portable shortcuts; treat `Ctrl+Shift+C`/`Ctrl+Shift+Z` as CSI-u/`modifyOtherKeys` aliases and never intercept `Key.Interrupt`. |
| `O(m·n)` DP in `Fuzzy.matchText` could allocate on giant inputs | Pre-check subsequence in `O(n)` with zero allocation, cap DP at `64 × 256`, and score `O(m+n)` fallback positions with the exact same scoring function. |
| Per-cluster Unicode folding does not expand multi-char ligatures (`"ß"` ↔ `"ss"`) | Document exact cross-platform per-cluster folding contract (`Locale.ROOT` + Greek `ς`→`σ` + Latin NFC/NFD normalization) with zero JVM-only `java.text.Normalizer` dependency. |
