# Moon Lander terminal UI

The UI is optional. Applications provide work and own cancellation. The
portable model describes what to display and how keys change the state.
Only the JVM driver acquires a terminal.

## Choose a module

| Use case | sbt project in this checkout | Artifact |
| --- | --- | --- |
| Render and test in memory | `tui.jvm`, `tui.js`, `tui.native` | `moon-lander-tui` |
| Run a JVM terminal session | `tuiTerminal` | `moon-lander-tui-terminal` |
| Add JVM Tree-sitter AST highlighting | `tuiTreesitter` | `moon-lander-tui-treesitter` |
| Try the simulated toolchain, gallery, explorer and playground | `tuiDemo` | Local example only |

In this build, use `.dependsOn(tuiTerminal)` for a JVM app. The driver
includes the portable model, Kyo and JLine. Shared sources can use the
portable project with `.dependsOn(tui)` from a cross-project. Both library
artifacts use the `io.github.moonrockz` organization.

## Try the demo

From the repository root, run Java separately so sbt leaves the terminal
available to the application.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args
```

Run `mise exec -- java @target/tui.args --gallery` to try the
[component gallery](../../website/docs/journeys/terminal-gallery.md).
Use `1` through `9`, `0`, `f`, `p`, `e`, `z`, `v`, `h` and `d` to jump to an example, `t` to switch themes and `Esc`
to return to the list.

Press Enter to inspect a tool, Tab to focus the activity log, or `g` to
edit a task plan. Press `q` on the dashboard to quit. The demo never
installs tools or executes tasks. The sbt checksum failure is simulated.

[![Java and Scala have finished successfully. The selected sbt row and the log both show a checksum mismatch.](../../website/docs/journeys/img/tui-progress.png)](../../website/docs/journeys/img/tui-progress.png "Open full-size screenshot")

Use `--plain` for one report on stderr or `--machine` to suppress all UI
output. Redirection and CI select plain output automatically. When a
caller owns both streams, select `Output.Machine` explicitly. Use
`--no-color` or set `NO_COLOR=1` to disable color.

For a one-shot report run `mise exec -- java @target/tui.args --table`.
Use `--theme rounded` or `--theme-file modules/tui-demo/moonrockz.toml` with
the dashboard or report. See [Style terminal tables](../../website/docs/journeys/terminal-themes.md)
for custom borders, semantic colors, typed cell styles and named presets.

Try `mise exec -- java @target/tui.args --tree` for a one-shot package plan.
Add `--ascii` for ASCII connectors. The [tree guide](../../website/docs/journeys/terminal-trees.md)
covers `Tree.branch`, `Tree.leaf`, styled details, explicit references and
optional navigation with `Kit.styledTree`.

Run `mise exec -- java @target/tui.args --workspace` to review simulated files.
Press `?` for help. See the [workspace guide](../../website/docs/journeys/terminal-workspaces.md)
for keyboard navigation, tabs, filtered lists, prompts, patch previews and scoped actions.

Try `--panes` for a Midnight Commander-style simulated dual-pane workspace
with function keys (**F1**–**F10**), modifier chords, bracketed paste and
mouse clicks. See [Keyboard chords, paste, mouse and focus scopes](../../website/docs/journeys/terminal-interaction.md)
and the [application skin guide](../../website/docs/journeys/terminal-skins.md).

Try `--settings` for a simulated Mission Control configuration workspace
with inline form fields, masked passwords, anchored select dropdowns,
cards, badges, deterministic spinners, clickable toasts and help popovers.
See [Forms, chrome, feedback and popovers](../../website/docs/journeys/terminal-component-kit.md).

Try `--commit` for a simulated Conventional Commit composer with a
grapheme-accurate multiline `Kit.textArea`, bounded undo/redo history,
ranked Unicode `Kit.fuzzyPalette` and sanitized OSC 52 clipboard copy.
See [Multiline editing, undo/redo, fuzzy search and clipboard](../../website/docs/journeys/terminal-editing.md).

Try `--explorer` for a simulated 100,000-row virtualized log/task explorer
(`Kit.virtualList`) paired with a live multi-strategy syntax-highlighted
`Kit.textArea` (Tree-sitter AST, Lexical, Declarative Grammar, Semantic
Overlay and Plain), cell-granularity diffing, DEC Mode 2026 synchronized
output and Kyo `Channel`-driven `Tui.runEventDriven`.
See [Scale, virtual lists, syntax highlighting and event-driven runtime](../../website/docs/journeys/terminal-scale-highlighting.md).

Try `--playground` for an interactive developer tooling workbench with lazy
`LayoutTree` inspection, toggleable `LayoutDebugger` wireframe overlays,
click-to-inspect hit testing, automated `FrameAudit` checks with live defect
injection, canonical `# moon-lander-tui-golden v1` capture/diff, virtual-time
`TestHarness`, and framing-preserving `RawInputDriver`.
See [Developer tooling: layout debugger, frame audits, goldens and harnesses](../../website/docs/journeys/terminal-developer-tooling.md).

Press **m** or **F9** in the pane example to open [keyboard menus](../../website/docs/journeys/terminal-menus.md), including checked commands and submenus.

## Build a workflow

- [Track progress](../../website/docs/journeys/terminal-progress.md) with
  `Board[A]`, `ProgressView[A]` and `Tui.run`. See this guide for JVM native
  access, terminal cleanup and platform limits.
- [Compose an app](../../website/docs/journeys/terminal-apps.md) with
  `App[S, M]`, `View[M]`, `Kit.table` and `Tui.runApp`.
- [Unicode text, layout and scrolling](../../website/docs/journeys/terminal-layout.md)
  with grapheme display widths, wrapping, `View.hstack`/`vstack`/`gridWith`,
  `Insets`, and `Kit.scroll`.
- [Keyboard chords, paste, mouse and focus scopes](../../website/docs/journeys/terminal-interaction.md)
  with `Key.chord`, `PasteText`, SGR 1006 mouse hit testing, `View.scope`,
  focus traps and interactive `Kit.scroll`.
- [Forms, chrome, feedback and popovers](../../website/docs/journeys/terminal-component-kit.md)
  with `Kit.textField`, `Kit.passwordField`, `Kit.select`, `Kit.multiSelect`,
  `Kit.radioGroup`, `Kit.toggle`, `Kit.checkbox`, `Kit.card`, `Kit.badge`,
  `Kit.statusBar`, `Kit.spinner`, `Kit.alert`, `View.withToasts` and `View.popover`.
- [Multiline editing, undo/redo, fuzzy search and clipboard](../../website/docs/journeys/terminal-editing.md)
  with `TextBuffer`, `EditorState`, `Kit.textArea`, `History`, `Fuzzy`,
  `Kit.fuzzyPalette`, `ClipboardText`, `Action.Copy` and `Osc52`.
- [Scale, virtual lists, syntax highlighting and event-driven runtime](../../website/docs/journeys/terminal-scale-highlighting.md)
  with `SyntaxHighlighter`, `LexicalHighlighter`, `GrammarHighlighter`,
  `SemanticHighlighter`, `TreeSitterHighlighter`, `Kit.virtualList`,
  `Snapshot.diffCells` and `Tui.runEventDriven`.
- [Developer tooling: layout debugger, frame audits, goldens and harnesses](../../website/docs/journeys/terminal-developer-tooling.md)
  with `LayoutTree`, `LayoutDebugger`, `View.zstack`, `FrameAudit`,
  `GoldenFrame`, `GoldenCodec`, `GoldenFiles`, `VirtualClock`, `TestHarness`
  and `RawInputDriver`.
- [Create a dashboard and data grid](../../website/docs/journeys/terminal-grids.md)
  with `View.grid` and `Kit.grid`. The app decides whether to persist edits.
- [Read the fixture](../tui-demo/src/main/scala/moonrockz/lander/tui/demo/Toolchain.scala)
  for a scoped Kyo producer and a nonblocking message poll.

## Verify locally

`TestApp` runs the same layout, focus and update functions as the JVM driver.
The [grid tests](src/test/scala/moonrockz/lander/tui/GridTest.scala) show how to
send keys, resize, check validation errors and inspect immutable state.

```sh
mise exec -- sbt "tuiJVM/testFull; tuiJS/testFull; tuiNative/testFull; tuiTerminal/testFull; tuiTreesitter/testFull; acceptance/testFull"
```

For the full repository check, including browser tests and the documentation
build, follow the [quick start](../../README.md#quick-start).
