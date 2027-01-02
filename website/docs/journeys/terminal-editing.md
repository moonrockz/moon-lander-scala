# Multiline editing, undo/redo, fuzzy search and clipboard

Developer-focused terminal applications such as commit composers, log
inspectors and command palettes need grapheme-accurate multiline text
editing, deterministic undo/redo history, ranked Unicode fuzzy search
and safe clipboard integration. `moon-lander-tui` implements all four
capabilities as pure, cross-compiled Scala 3 data structures and
composable controls, while `moon-lander-tui-terminal` streams validated
OSC 52 clipboard frames and decodes xterm `modifyOtherKeys` chords on
interactive JVM sessions.

## Try the commit composer and gallery

Run the simulated Conventional Commit composer (`--commit`) or jump to
examples **e** (`Editor`) and **z** (`Fuzzy`) in the component gallery:

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --commit
mise exec -- java @target/tui.args --gallery
```

[![The simulated Conventional Commit composer showing the sidebar with commit type, header-width and undo/redo badges, staged files, the Message Composer card with Subject and numbered multiline Kit.textArea body, a top-right Copied selection toast and the bottom status bar showing the Yank size.](./img/tui-commit-editor.png)](./img/tui-commit-editor.png "Open full-size screenshot")

In `--commit`:

- The sidebar shows commit-type and header-width badges (`50` ideal /
  `72` maximum display columns), live undo/redo counts, simulated
  staged files and quick action buttons.
- **Tab** / **Shift+Tab** moves across the sidebar buttons, the inline
  `Subject` field (`Kit.textField`) and the numbered multiline `Body`
  editor (`Kit.textArea`). Clearing `Subject` surfaces a
  `Kit.validationSummary` whose **Enter** or click jumps focus back to
  the field.
- Both `Subject` and `Body` support word navigation (**Ctrl+Left** /
  **Ctrl+Right**, **Alt+Left** / **Alt+Right**, **Alt+B** / **Alt+F**)
  and word deletion (**Ctrl+W**, **Alt+Backspace**, **Alt+D**,
  **Ctrl+Delete**).
- Inside `Body`, edit across multiple lines with Unicode graphemes,
  extend selections with **Shift+Arrows** or mouse drag, undo and redo
  with **Ctrl+Z** / **Ctrl+Y** (and **Ctrl+Shift+Z** on CSI-u /
  `modifyOtherKeys` terminals), copy with **Alt+C** (or
  **Ctrl+Shift+C**), and cut with **Ctrl+X**.
- Press **Ctrl+P** from anywhere to open the ranked `Kit.fuzzyPalette`.
  Type abbreviations such as `bc` to insert a `BREAKING CHANGE:`
  trailer, `tfix` to switch to `fix(tui)`, or `cfcm` to copy the full
  commit message via OSC 52 and post a confirmation toast.
- Press **Ctrl+V** while focused on `Subject` or `Body` to paste the
  in-app yank buffer.
- In CI or redirected streams, `--plain` writes the formatted
  Conventional Commit once to stderr with zero escape sequences,
  leaving stdout clean. `--machine` writes nothing.

In `--gallery`, press **e** for the interactive `Kit.textArea` preview
or **z** for the ranked Unicode `Kit.fuzzyPalette` preview (try queries
like `csc`, `fms`, `café` or `東京`):

[![Gallery example z showing the ranked Unicode Kit.fuzzyPalette matching the NFC query café against the NFD candidate Inspect Cafe\u0301 checksum with Role.Match highlights and right-aligned detail captions.](./img/tui-editing-gallery.png)](./img/tui-editing-gallery.png "Open full-size screenshot")

## Grapheme-accurate multiline editor

Multiline editing separates pure buffer geometry (`TextBuffer`),
bounded undo/redo (`EditorState`) and view composition (`Kit.textArea`):

- **Typed coordinates:** `LineIndex`, `ClusterOffset`, `TextPos`,
  ordered `TextRange` (`start <= end`) and encapsulated non-empty
  `TextSelection` (`anchor != focus`) inside `TextCursor` (`Caret` or
  `Selecting`).
- **Display-width fidelity:** Vertical cursor motion remembers a
  preferred display column across shorter lines and lands cleanly on
  2-cell wide CJK and emoji grapheme clusters without splitting code
  points.
- **Tab policy:** `TabPolicy.FocusTraversal` (the default) lets **Tab**
  move to the next control; `TabPolicy.InsertSpaces` inserts two spaces
  locally while **Shift+Tab** (`Key.BackTab`) always escapes focus.
- **Caret follow and scrolling:** `EditorState` tracks
  `ViewportFollow` (`FollowCaret` vs `ManualScroll`) so typing,
  external updates and resizes keep the caret visible while mouse wheel
  scrolling lets users inspect distant lines without jumping back.

```scala
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*

val editorView: View[Msg] = Kit
  .textArea(
    id = Id("body"),
    state = model.body,
    placeholder = "Explain why this change is needed...",
    lineNumbers = LineNumbers.Shown,
    tabPolicy = TabPolicy.FocusTraversal
  ) {
    case EditorEvent.Change(next) => Msg.BodyChanged(next)
    case EditorEvent.Copy(clip)   => Msg.Copied(clip)
    case EditorEvent.Cut(next, clip) => Msg.Cut(next, clip)
  }
  .minHeight(Rows(6))
```

Single-line `Input` (`Kit.textField`, `Kit.passwordField`, `Kit.input`)
shares the same supplementary-plane-safe Unicode word classifier as
`TextBuffer`, giving single-line and multiline fields identical word
motion and word deletion semantics.

## Deterministic bounded undo/redo

`History[A]` stores an immutable bounded undo/redo stack configured by
`HistoryLimit` (`1..512`, default `100`) without timers or wall-clock
coupling:

- `record(next, EditGroup.Typing)` and `record(next, EditGroup.Deleting)`
  coalesce consecutive same-group edits into one undo step while
  clearing redo.
- `record(next, EditGroup.Standalone)` (paste, newline, cut, external
  commands) always creates a dedicated checkpoint.
- `replaceCurrent(next)` updates cursor or selection state without
  pushing an undo checkpoint or clearing redo, while breaking the
  active coalescing group so subsequent typing starts a fresh undo
  step.
- `undo` and `redo` step backward and forward idempotently and reset
  coalescing state.

```scala
val h0 = History.initial("draft", HistoryLimit.default)
val h1 = h0.record("draft!", EditGroup.Typing).record("draft!!", EditGroup.Typing)
assert(h1.undoCount == 1)
assert(h1.undo.current == "draft")
assert(h1.undo.redo.current == "draft!!")
```

## Ranked Unicode fuzzy search and `Kit.fuzzyPalette`

`Fuzzy` ranks subsequence matches over sanitized grapheme clusters
(`FuzzyQuery.fromRaw(raw)`) using exact `O(m·n)` dynamic programming
(with a linear-time fallback sharing the same scoring function when
queries exceed `64` clusters or candidates exceed `256` clusters):

- **Unicode case and accent folding:** Case-folds per grapheme cluster
  using `Locale.ROOT`, folds Greek final sigma (`ς` → `σ`) and applies
  cross-platform Latin NFC/NFD folding so NFC `"café"` matches NFD
  `"Cafe\u0301"` identically on JVM, Scala.js and Scala Native.
- **Boundary-aware ranking:** Prefers exact matches, prefixes,
  consecutive runs, word/path separators (` `, `/`, `-`, `_`, `.`, `:`)
  and camelCase transitions, breaking ties by shorter candidate length
  and then original input order.
- **Highlight roles:** `Kit.fuzzyPalette` accepts
  `Vector[Kit.PaletteItem[M]]` (label, message and optional
  right-aligned detail) and overlays `Role.Match` onto the matched
  grapheme positions without erasing row selection styling. TOML skins
  can restyle `[tui.skin.match]` independently.

```scala
val items = Vector(
  Kit.PaletteItem("Format current file", Msg.Format, Some("Ctrl+Shift+F")),
  Kit.PaletteItem("Inspect Cafe\u0301 checksum", Msg.CheckCafe, Some("Unicode"))
)

val overlay = root.overlay(
  Kit.fuzzyPalette(Id("palette"), items, model.search)(Msg.SearchChanged.apply, Msg.ClosePalette),
  Viewport(Columns(58), Rows(14)),
  Some(Msg.ClosePalette)
)
```

## Safe OSC 52 clipboard and `Action.Copy`

Applications request clipboard copies declaratively via `Action.Copy`:

```scala
case Msg.CopyCommit =>
  val clip = ClipboardText.fromRaw(state.formattedMessage)
  Action.Copy(state, clip, ClipboardTarget.System)
```

- **`ClipboardText`:** Sanitizes every line via `PrintableCells` and
  truncates on a grapheme boundary at `65,536` UTF-8 bytes (counting
  `'\n'` separators), guaranteeing Base64 payloads stay within
  `87,384` characters (safely inside xterm and tmux limits).
- **`Osc52`:** Pure cross-compiled RFC 4648 Base64 codec that encodes
  `ClipboardWrite` into an opaque ST-terminated `Osc52Frame`
  (`ESC ] 52 ; <c|p> ; <base64> ESC \`) and strictly validates wire
  frames via `Osc52.parseFrame` / `Osc52.decodeWire` (rejecting
  read-query `?` frames, malformed Base64, invalid UTF-8, BEL
  terminators and oversized frames).
- **Driver and headless parity:** In `TestApp`, `Action.Copy` appends
  to a bounded `ClipboardLedger` (`clipboard`, `pendingCopies`,
  `drainCopies`, `pasteClipboard`) preserved across both running and
  stopped states. In `Tui.runApp`, interactive sessions flush pending
  OSC 52 frames before terminal teardown — including when an edit
  triggers copy and quit in the same batch — while `Output.Plain` and
  `Output.Machine` never emit OSC 52 sequences.

## Platform coverage and testing

| Capability | JVM | Scala.js | Scala Native |
| --- | :---: | :---: | :---: |
| `TextBuffer`, `EditorState`, `Kit.textArea`, `History`, `Fuzzy`, `Kit.fuzzyPalette`, `ClipboardText`, `Osc52` and `TestApp` | ✅ | ✅ | ✅ |
| Interactive `--commit` / `--gallery` session, `modifyOtherKeys` decoding and OSC 52 emission (`Tui.runApp`) | ✅ | — | — |
| Non-interactive `--plain` / `--machine` reports | ✅ | — | — |

Verify the cross-platform editing, navigation and acceptance suites
locally:

```sh
mise exec -- sbt "tuiJVM/testFull; tuiJS/testFull; tuiNative/testFull; tuiTerminal/testFull; acceptance/testFull"
```
