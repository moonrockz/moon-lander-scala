# Reusable TUI scale, performance and pluggable syntax highlighting

## Why

With forms, chrome, feedback widgets, multiline editing, undo/redo, fuzzy search, and OSC 52 clipboard in place, large-scale developer tools in `moon-lander-scala`—such as live 100,000-row task/log explorers, responsive build dashboards, and code/config editors—hit four architectural ceilings:

1. **Syntax highlighting in `Kit.textArea`:** Developers editing Scala, JSON, TOML, Markdown, or structured logs need readable, themeable syntax highlighting that works purely across JVM, Scala.js, and Scala Native while also supporting real AST-based **Tree-sitter** highlighting (plus declarative grammars and LSP-style semantic overlays) without locking the framework to one engine or native dependency.
2. **Large-collection virtualization:** `Kit.list` and `Kit.table` materialize every row up front, making 100,000-row logs or task streams prohibitively slow.
3. **Event-driven runtime responsiveness:** `Tui.drive` currently sleeps 40 ms between interactive poll iterations, adding latency to background Kyo message updates and waking needlessly when idle.
4. **Cell-granularity incremental terminal output:** `Snapshot.diff` currently rewrites entire rows with `\u001b[2K` and emits redundant SGR resets on every span, even when a single character or spinner frame changes.

## What Changes

Add pluggable syntax highlighting, virtualized lists, cell-granularity diffing, and an event-driven Kyo terminal driver across `moon-lander-tui`, optional JVM `moon-lander-tui-treesitter`, and `moon-lander-tui-terminal`, showcase them together in a runnable `--explorer` workspace and two new `--gallery` examples (`Virtual` and `Syntax`), and publish module and journey guides:

- **Pluggable syntax highlighting (`modules/tui` + optional `modules/tui-treesitter`):**
  - Core cross-compiled syntax model (`SyntaxToken`, `TokenSpan`, `HighlightedLine`, `LanguageId`, `HighlighterId`, `LineRange`, `CaptureName`, `Utf8ByteOffset`, `CaptureMapping`, `Utf8SpanMapper`, `SyntaxHighlighter`) and 11 semantic `Role.Syntax*` roles in `Skin.scala` / `Theme.scala` (with high-contrast defaults across `Theme.dark`, `Theme.midnight`, and TOML `[tui.skin.syntax_*]` overrides).
  - **Strategy 1 — Stateful Lexical Scanner (`LexicalHighlighter`):** Pure cross-compiled line-scanner carrying explicit `LexState` across lines (handling nested Scala `/* /* */ */` block comments and `"""..."""` triple-quoted strings) with built-in Scala, JSON, TOML, Markdown, Diff, and Plain languages.
  - **Strategy 2 — Declarative Pattern Grammar (`GrammarHighlighter`):** Pure cross-compiled TextMate-inspired `SyntaxGrammar` engine with checked regex and delimited rules plus bounded per-line scan guards, with built-in Logfmt and Gherkin grammars.
  - **Strategy 3 — Semantic Token Overlay & Combinators (`SemanticHighlighter`, `compose`, `withFallback`):** Pure LSP/compiler-style span overlay and composition/fallback combinators.
  - **Strategy 4 — Tree-sitter AST + Query Highlighting (`modules/tui-treesitter`, `moon-lander-tui-treesitter`):** Optional JVM module backed by MIT-licensed `io.github.bonede:tree-sitter`, `tree-sitter-scala`, and `tree-sitter-json` (bundling Linux/macOS/Windows natives) with `TreeSitterLanguage` (built-in Scala and JSON + custom grammars), viewport-scoped `TSQueryCursor.setPointRange`, single-owner `NativeLifecycle`, `AutoCloseable`, and Kyo `Resource.acquireRelease` cleanup.
  - Additive `highlighter: Option[SyntaxHighlighter] = None` parameter on `Kit.textArea` rendering syntax tokens strictly below `Caret` and `Selection` precedence while highlighting only visible viewport lines.
- **Virtualized list (`modules/tui`):** `ItemIndex`, `ItemCount`, `Overscan`, `HeightIndex` (`Uniform` O(1) and `Variable` O(log N) prefix-sum binary search), `ScrollAnchor` (`Top` / `FollowTail`), `VirtualListState` (`adjustForPrepend`, `ensureSelectedVisible`), and `Kit.virtualList` rendering strictly `O(viewport.rows + 2 * overscan)` items even for 100,000+ rows, with keyboard, mouse click/wheel, and proportional scrollbar track/thumb drag.
- **Cell-granularity incremental diffing (`modules/tui` + `modules/tui-terminal`):** Pure `CellEntry` (`Glyph`, `Continuation`), `CellRow`, `CellSpanPatch`, `CellDamage`, and `Snapshot.diffCells` (preserving 2-column wide Unicode glyph boundaries, coalescing short gaps, fast-pathing unchanged rows, keeping `Snapshot.diff` backward-compatible), SGR delta coalescing in `TerminalStyle.writeSequence`, and DEC Mode 2026 synchronized frame output (`\u001b[?2026h` ... `\u001b[?2026l`) in `Tui.Screen.drawCells`.
- **Event-driven Kyo runtime (`modules/tui-terminal`):** `RedrawSchedule` (`OnDemand`, `Periodic`) and `Tui.runEventDriven` driven by Kyo `Channel[M]` with immediate message wakeups, burst batching, `SIGWINCH` resize notifications, zero idle redraws, and scoped `inputFiber` teardown before `Screen.close()`, while keeping `Tui.run` and `Tui.runApp` backward-compatible.
- **Demos, acceptance and docs:** Runnable `--explorer` simulated 100,000-row log/task explorer with live multi-strategy syntax-highlighted code editor (`Explorer.scala`), `--gallery` examples `v` (`Virtual`) and `h` (`Syntax`), cross-platform unit/property/acceptance/BDD tests, live macOS PTY checks, fresh screenshots, `website/docs/modules/tui-treesitter.md`, and `website/docs/journeys/terminal-scale-highlighting.md`.

```mermaid
journey
  title Scale terminal workflows to 100k rows with pluggable syntax highlighting and incremental rendering
  section Highlighting
    JScale.syntax Highlight code with Lexical, Grammar, Semantic overlay and Tree-sitter strategies: 5: Developer
  section Virtualization
    JScale.vlist Browse and follow 100,000 uniform or variable-height rows in O(visible) time: 5: Developer
  section Rendering
    JScale.diff Emit minimal cell-granularity patches with Unicode wide-glyph safety and SGR coalescing: 5: Developer
  section Runtime
    JScale.events Wake immediately on Kyo Channel messages, input and SIGWINCH without 40ms idle sleeps: 5: Developer
  section Application
    JScale.explorer Inspect a 100k-row simulated log stream alongside a live syntax-highlighted editor: 5: Developer
```

### Out of scope

- Language Server Protocol (LSP) transport/client wiring, code completion popups, or compiler diagnostics fetching (the `SemanticHighlighter` strategy provides the pure span-injection boundary for callers that bring their own semantic tokens).
- Soft line-wrapping inside `Kit.textArea` or rope/piece-table storage for multi-hundred-megabyte files (lines remain `Vector[Grapheme]` with horizontal scrolling).
- Native Tree-sitter bindings on Scala.js (`web-tree-sitter` WASM) or Scala Native (C FFI); those targets share the pure `CaptureMapping`, `Utf8SpanMapper`, `LexicalHighlighter`, `GrammarHighlighter`, and `SemanticHighlighter` APIs directly.
- Layout debugger overlays, automated overlap/unreachable audits, and golden-frame diff tooling (Milestone 6).

## Capabilities

### New Capabilities

- `terminal-scale-highlighting`: Pluggable syntax highlighting strategies (`LexicalHighlighter`, `GrammarHighlighter`, `SemanticHighlighter`, pure Tree-sitter `CaptureMapping`/`Utf8SpanMapper`, and optional JVM `TreeSitterHighlighter` in `moon-lander-tui-treesitter`) integrated into `Kit.textArea`; O(visible) uniform and variable-height `Kit.virtualList` with `FollowTail` and prepend-stable anchoring; cell-granularity `Snapshot.diffCells` with wide-cluster integrity, SGR coalescing, and DEC 2026 synchronized output; Kyo `Channel[M]` event-driven `Tui.runEventDriven`; and runnable `--explorer` and `--gallery` (`v`, `h`) showcases.

### Modified Capabilities

<!-- Existing archived specs under `openspec/specs/` do not change requirements. `Kit.textArea`'s `highlighter` parameter defaults to `None`, `Role.Syntax*` extends `SkinSettings`, `Snapshot.diff` and `Tui.run`/`Tui.runApp` remain backward-compatible, and `moon-lander-tui-treesitter` is a new optional JVM module. -->

## Tracking

Requested directly by the user as Milestone 5 of the TUI roadmap (including pluggable syntax highlighting with Tree-sitter and complementary strategies) on branch `feat/tui-scale-highlighting`.

## Impact

- `modules/tui` (`moon-lander-tui`): pure Scala 3, zero third-party dependencies, cross-compiled on JVM, Scala.js, and Scala Native (`Syntax.scala`, `VirtualList.scala`, `RenderDiff.scala`, `Skin.scala`, `Theme.scala`, `Editor.scala`, `Kit.scala`, `App.scala`).
- `modules/tui-treesitter` (`moon-lander-tui-treesitter`): new optional JVM-only published module depending on `tui.jvm`, `kyo("kyo-core")`, `io.github.bonede:tree-sitter:0.26.6`, `tree-sitter-scala:0.24.0`, and `tree-sitter-json:0.24.8` (all MIT-licensed with Linux/macOS/Windows natives).
- `modules/tui-terminal` (`moon-lander-tui-terminal`): cell-granularity `Tui.Screen.drawCells`, SGR coalescing in `TerminalStyle`, and event-driven `Tui.runEventDriven` / `RedrawSchedule`; zero new dependencies.
- `modules/tui-demo` (`tuiDemo`): JVM-only unpublished fixture; adds `--explorer` (`Explorer.scala`), updates `Toolchain.scala`, and adds `Virtual` (`v`) and `Syntax` (`h`) to `--gallery` (`Gallery.scala`).
- `modules/acceptance`: JVM-only `cucumber-scala` BDD scenarios and `kyo-test` acceptance suites (`ExplorerAcceptanceTest`, updated `GalleryTest`).
- `build.sbt`, `.config/mise/config.toml`, `scripts/release/verify.sh`, `website/`, and `modules/tui/README.md`: register `tuiTreesitter`, publish `website/docs/modules/tui-treesitter.md` and `website/docs/journeys/terminal-scale-highlighting.md` with fresh screenshots.
