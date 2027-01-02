# Reusable TUI editing and navigation: multiline editor, undo/redo, fuzzy search and clipboard

## Why

With form controls, layout chrome, feedback widgets, and anchored popovers in place, real developer workflows in `moon-lander-tui`—such as authoring commit messages, editing configuration snippets, and jumping quickly across large command lists—still lack four core capabilities: a grapheme-accurate multiline text editor with selection and word navigation, deterministic undo/redo history, ranked fuzzy search with highlighted match spans, and terminal-safe clipboard integration. Providing these as pure, cross-compiled Scala 3 models and controls paired with bounded OSC 52 host emission in `moon-lander-tui-terminal` unlocks rich authoring and rapid navigation workflows while keeping plain, machine, and headless test outputs strictly clean.

## What Changes

Add pure editing, history, fuzzy search, and clipboard primitives to `moon-lander-tui`, wire bounded OSC 52 clipboard output and `modifyOtherKeys` decoding into `moon-lander-tui-terminal`, showcase them together in a runnable `--commit` Conventional Commit editor fixture and two new `--gallery` examples (`Editor` and `Fuzzy`), and publish an illustrated guide:

- **Multiline editor and word navigation:** `LineIndex`, `ClusterOffset`, `TextPos`, `TextRange`, `TextSelection`, `TextCursor`, `TextBuffer`, `LineNumbers`, `TabPolicy`, `ViewportFollow`, `EditorState`, `EditorEvent`, and `Kit.textArea` supporting grapheme-accurate multiline editing, preserved preferred-column vertical motion, word motion/deletion (`Ctrl+Left`/`Right`, `Alt+Left`/`Right`, `Alt+B`/`F`, `Ctrl+W`, `Alt+Backspace`, `Alt+D`, `Ctrl+Delete`), selection (`Shift+Arrows`, `Shift+Home`/`End`, `Ctrl+A`, left-button mouse click/drag), multiline bracketed paste, cell-overlay caret rendering, automatic viewport caret scrolling (including on external edits and resizes), optional line numbers, and `TestApp` local `Key.Tab` handling (`TabPolicy.InsertSpaces` while `Shift+Tab` always traverses focus); also upgrades single-line `Input` (`Kit.textField`/`Kit.passwordField`/`Kit.input`) with matching word motion and word deletion.
- **Deterministic undo/redo history:** `HistoryLimit`, `EditGroup`, and encapsulated `History[A]` providing pure bounded undo/redo stacks with explicit deterministic edit-group coalescing, integrated into `EditorState` (`Ctrl+Z` undo, `Ctrl+Y` primary redo plus `Ctrl+Shift+Z` on CSI-u terminals) and reusable across any immutable model.
- **Ranked fuzzy search and command palette:** `FuzzyQuery`, `FuzzyScore`, `FuzzyMatch[A]`, `Fuzzy.matchText`, `Fuzzy.search` (per-cluster `Locale.ROOT` case folding with Greek final-sigma normalization `ς` → `σ` and pure cross-platform Latin NFC/NFD diacritic folding, `O(m·n)` bounded DP scoring with `O(m+n)` fallback, exact matched `ClusterOffset` positions, and shorter-candidate + original-order tie-breaking), `Role.Match`, `Kit.PaletteItem[M]`, and `Kit.fuzzyPalette` highlighting matched characters alongside optional command details while keeping `Kit.palette` backward-compatible.
- **Safe clipboard integration:** `ClipboardText` (sanitized, UTF-8 byte-bounded including newline bytes), `ClipboardTarget` (`System`/`Primary`), `ClipboardWrite`, `ClipboardLedger` (preserved across `Running` and `Stopped` phases), opaque `Osc52Frame`, pure cross-compiled RFC 4648 Base64 `Osc52.encodeCopy` and strict wire validator `Osc52.parseFrame`/`decodeWire`, additive `Action.Copy`, headless `TestApp.clipboard`/`pasteClipboard`, and interactive-only OSC 52 emission in `Tui.Screen` (flushed before exit/teardown, never emitted in `Plain` or `Machine` mode).
- **Demos, acceptance and docs:** Runnable `--commit` simulated Conventional Commit composer (`CommitEditor.scala`) wired into `Toolchain.scala`, new `Editor` (`e`) and `Fuzzy` (`z`) examples in `--gallery` (`Gallery.scala`), deterministic unit/property/acceptance/BDD tests across JVM, Scala.js, and Scala Native, live macOS PTY verification, fresh screenshots, and `website/docs/journeys/terminal-editing.md`.

```mermaid
journey
  title Author multiline text and navigate commands with fuzzy search and clipboard
  section Editing
    JEdit.textarea Compose multiline text with word motion, selection, paste and caret scrolling: 5: Developer
  section History
    JEdit.history Step backward and forward through bounded deterministic undo/redo checkpoints: 5: Developer
  section Navigation
    JEdit.fuzzy Rank commands by fuzzy subsequence score with highlighted match spans: 5: Developer
  section Clipboard
    JEdit.clipboard Copy and cut sanitized text via Action.Copy and bounded OSC 52 frames: 5: Developer
  section Application
    JEdit.commit Author a simulated Conventional Commit with fuzzy command palette and gallery demos: 5: Developer
```

### Out of scope

- Syntax highlighting, language-server diagnostics, and soft-wrapped virtualized editors for multi-megabyte files (Milestone 5 / future milestones).
- Virtualized 100k-row lists, event-driven runtime wakeup, inline non-alternate-screen rendering, and terminal color-depth auto-detection (Milestone 5).
- Executing real `git commit`, reading `.git/`, or spawning OS clipboard subprocesses (`pbcopy`/`xclip`) outside interactive OSC 52 (the `--commit` demo stays purely simulated and in-memory).
- Upstream `moonrockz/moon-lander` capability porting (this is a new Scala TUI capability).

## Capabilities

### New Capabilities

- `terminal-editing-navigation`: Pure grapheme-accurate multiline text editor (`TextBuffer`, `EditorState`, `Kit.textArea`) with word navigation, selection, multiline paste, cell-overlay caret rendering, and automatic caret scrolling; single-line `Input` word editing parity; deterministic bounded undo/redo (`History[A]`); ranked Unicode fuzzy search (`Fuzzy`) and highlighted `Kit.fuzzyPalette`; sanitized byte-bounded clipboard model (`ClipboardText`, `Osc52`, `Action.Copy`) with interactive-only JVM OSC 52 emission; and runnable `--commit` and `--gallery` (`e`, `z`) showcases.

### Modified Capabilities

<!-- Existing archived specs under `openspec/specs/` do not change requirements. `Action.Copy` is additive to `Action[+S]`, `Role.Match` extends `SkinSettings`, `Input` word motions extend editing keys, local `Key.Tab` handling only activates for controls explicitly claiming `Key.Tab` while `Shift+Tab` always traverses focus, and `Kit.palette` remains backward-compatible. -->

## Tracking

Requested directly by the user as Milestone 4 of the TUI roadmap, stacked onto Milestone 3 on branch `feat/tui-component-kit`.

## Impact

- `modules/tui` (`moon-lander-tui`): pure Scala 3, zero I/O, zero Kyo runtime dependencies; cross-compiled on JVM, Scala.js, and Scala Native.
- `modules/tui-terminal` (`moon-lander-tui-terminal`): additive `Action.Copy` flushing in `Tui.drive`, interactive-only `Tui.Screen.writeOsc52`, and `modifyOtherKeys` (`27;<mod>;<cp>~`) decoding in `TerminalInput`; zero new dependencies.
- `modules/tui-demo` (`tuiDemo`): JVM-only unpublished fixture; adds `--commit` (`CommitEditor.scala`), updates `Toolchain.scala`, and adds `Editor` (`e`) and `Fuzzy` (`z`) to `--gallery` (`Gallery.scala`).
- `modules/acceptance`: JVM-only `cucumber-scala` BDD scenarios and `kyo-test` acceptance suites (`CommitEditorAcceptanceTest`, updated `GalleryTest`).
- `website/` and `modules/tui/README.md`: illustrated guide `website/docs/journeys/terminal-editing.md`, fresh screenshots, sidebar and README updates.
