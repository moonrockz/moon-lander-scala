# Scale, virtual lists, syntax highlighting and event-driven runtime

Large developer workspaces such as 100,000-row log explorers, task streams
and live code editors demand four capabilities working together: `O(visible)`
virtualized lists, pluggable syntax highlighting (including real Tree-sitter
AST queries), cell-granularity incremental terminal diffs with synchronized
output, and a zero-polling event-driven runtime.

`moon-lander-tui` implements the pure cross-compiled models (`VirtualList`,
`Syntax`, `RenderDiff`, `Kit.virtualList` and `Kit.textArea` syntax
highlighting), `moon-lander-tui-treesitter` adds optional JVM Tree-sitter
AST highlighting, and `moon-lander-tui-terminal` delivers `Tui.runEventDriven`
with SGR coalescing and DEC Mode 2026 synchronized output.

## Try the 100,000-row explorer and gallery

Run the simulated `--explorer` workspace or jump to examples **v** (`Virtual`)
and **h** (`Syntax`) in the component gallery:

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --explorer
mise exec -- java @target/tui.args --gallery
```

[![The 100,000-row simulated scale explorer showing the virtualized FollowTail stream on the left with visible-window badges and the live Tree-sitter Scala syntax-highlighted Kit.textArea editor on the right.](./img/tui-explorer.png)](./img/tui-explorer.png "Open full-size screenshot")

In `--explorer`:

- The left pane displays **100,000 simulated log rows** inside
  `Kit.virtualList` using `O(visible)` rendering and `ScrollAnchor.FollowTail`.
  Press **Up** / **Down** / **PageUp** / **PageDown** / **Home** / **End** or
  scroll/drag the scrollbar; press **Enter** to inspect a row.
- Press **s** (or activate **Stream**) to toggle live event-driven row bursts
  delivered via `Tui.runEventDriven` and `RedrawSchedule.Periodic`. Pausing
  disarms the periodic timer immediately so idle sessions trigger zero redraws.
- Press **f** to toggle `ScrollAnchor.FollowTail` vs pinned `ScrollAnchor.Top`.
- Press **m** (or **Ctrl+L** / activate **Mode**) to cycle the right-hand
  `Kit.textArea` live across all syntax highlighting strategies:
  **Tree-sitter (Scala)**, **Lexical (Scala)**, **Tree-sitter (JSON)**,
  **Grammar (Logfmt)**, **Semantic Overlay** and **Plain Text**.
- **Tab** into the editor to type or edit Unicode code with line numbers,
  selection, undo/redo (**Ctrl+Z** / **Ctrl+Y**) and OSC 52 copy (**Alt+C**).
- In CI or redirected streams, `--plain` writes a clean escape-free summary to
  stderr without loading native Tree-sitter libraries or emitting JDK 25
  warnings. `--machine` writes nothing to stdout or stderr.

In `--gallery`, press **v** for the `Kit.virtualList` preview (toggle between
100,000 uniform rows and 2,000 variable-height rows with **h**) or **h** for
the multi-strategy `Kit.textArea` syntax preview:

[![Gallery example h showing live Tree-sitter AST syntax highlighting inside Kit.textArea alongside the component catalogue and strategy switcher.](./img/tui-scale-gallery.png)](./img/tui-scale-gallery.png "Open full-size screenshot")

## Pluggable syntax highlighting strategies

`SyntaxHighlighter` is an open-closed pure trait in `moon-lander-tui`. Every
built-in and custom engine produces viewport-scoped `HighlightedLine` values
whose `TokenSpan`s are strictly sorted, non-overlapping and in-bounds (with
nested captures such as string interpolations or escapes splitting outer spans
cleanly instead of dropping inner tokens):

| Strategy | Module | Targets | Best for |
| --- | --- | :---: | --- |
| `LexicalHighlighter` | `moon-lander-tui` | JVM / JS / Native | Zero-dependency stateful line scanning (Scala 3, JSON, TOML, Markdown, Diff, Plain) |
| `GrammarHighlighter` | `moon-lander-tui` | JVM / JS / Native | Declarative TextMate-inspired keyword, delimited and regex grammars (Logfmt, Gherkin, custom) |
| `SemanticHighlighter` + `compose` | `moon-lander-tui` | JVM / JS / Native | External LSP/compiler semantic token overlays layered over any base highlighter |
| `TreeSitterHighlighter` | `moon-lander-tui-treesitter` | JVM | Real AST + `highlights.scm` queries (Scala 3, JSON, custom `io.github.bonede:tree-sitter-*` grammars) |

Wire any strategy (or composition) directly into `Kit.textArea`:

```scala
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*

val combined: SyntaxHighlighter =
  SyntaxHighlighter.compose(LexicalHighlighter.scala, mySemanticOverlay)

val editorView: View[Msg] = Kit.textArea(
  id = Id("code"),
  state = model.editor,
  lineNumbers = LineNumbers.Shown,
  highlighter = Some(combined)
)(handleEditorEvent)
```

Styling follows strict precedence per grapheme cluster:
`Caret > Selection > SyntaxToken > Role.Input/Base`. All 19 `SyntaxToken`
variants map onto 11 themeable `Role.Syntax*` roles (`[tui.skin.syntax_keyword]`,
`syntax_type`, `syntax_function`, `syntax_string`, `syntax_number`,
`syntax_comment`, `syntax_operator`, `syntax_attribute`, `syntax_constant`,
`syntax_property`, `syntax_error`), tuned across `Theme.dark` and high-contrast
`Theme.midnight` without background bleed.

For JVM Tree-sitter setup, scoped Kyo resource cleanup and pure fallback via
`SyntaxHighlighter.withFallback`, see the
[moon-lander-tui-treesitter module guide](../modules/tui-treesitter.md).

## `O(visible)` virtualized lists (`Kit.virtualList`)

`Kit.virtualList` decouples row geometry (`HeightIndex`) from item rendering
so 100,000+ rows render in strictly `viewport.rows + 2 * overscan` item calls:

- **Typed domain indices:** `ItemIndex`, `ItemCount`, `Overscan` (`0..64`),
  `PositiveRows` (`>= 1`), `ItemSelection` (`Unselected` / `Selected(focus)`)
  and `ScrollAnchor` (`Top` / `FollowTail`).
- **Uniform and variable heights:** `HeightIndex.uniform` gives `O(1)`
  offset and row lookup; `HeightIndex.variable` precomputes overflow-safe
  `Vector[Long]` prefix sums for `O(log N)` lookup and exact `Option[ItemIndex]`
  empty-list handling.
- **Stable scroll anchoring:** Stepping up from `ScrollAnchor.FollowTail`
  anchors from `effectiveScroll` without jumping to row 0, and
  `VirtualListState.adjustForPrepend` keeps the visible viewport stable when
  historical entries are prepended.

```scala
val heights = HeightIndex.uniform(ItemCount.parse(100_000).get, PositiveRows.one)

val streamView: View[Msg] = Kit.virtualList(
  id = Id("logs"),
  state = model.list,
  heights = heights
) { (index, width, selection) =>
  View(Vector(renderLogLine(index, width, selection)))
}(
  onState = Msg.ListChanged.apply,
  onActivate = Some(Msg.InspectRow.apply)
)
```

## Cell-granularity diffing, SGR coalescing and DEC Mode 2026

`Snapshot.diffCells(previous)` computes minimal `CellDamage` patches
(`CellDamage.Repaint` or `CellDamage.Patches`) in pure cross-compiled code:

- Expands dirty spans across 2-column CJK/emoji lead and continuation cell
  boundaries in both previous and next rows, and clips width-2 clusters at
  `width - 1` cleanly.
- Coalesces short gaps (`<= 3` columns) and skips identical rows in `O(1)`.
- Uses `TailErase.ClearToEol` only over default-styled blank tails, and
  `Tui.Screen.drawCells` always emits `\u001b[0m` strictly before `\u001b[K`
  for BCE terminal safety.
- `TerminalStyle.writeSequence` tracks normalized `EffectiveStyle` across
  contiguous runs, suppressing redundant SGR codes and resets while preserving
  charset fallback and `Palette.Mono`.
- `Tui.Screen.drawCells` frames `Repaint` and multi-patch (`patches.size > 1`)
  interactive updates with DEC Mode 2026 synchronized output
  (`\u001b[?2026h` ... `\u001b[?2026l`), omitting the 16-byte wrapper on
  single-patch keystroke edits. Existing `Snapshot.diff` and `Tui.runApp` wire
  behavior remain untouched for backward compatibility.

## Event-driven Kyo runtime (`Tui.runEventDriven`)

`Tui.runEventDriven` replaces fixed 40 ms polling loops with a single-consumer
wake channel driven by a Kyo `Channel[M]` and typed `RedrawSchedule[M]`:

```scala
import kyo.*
import moonrockz.lander.tui.*

val schedule = RedrawSchedule.Periodic(
  interval = TickInterval.parse(150.millis).get,
  onTick = Msg.StreamTick
)

val effect: State < Async =
  Tui.runEventDriven(app, messagesChannel, output, color, MouseTracking.All, schedule)
```

- **Zero-drop single-wake funnel:** Background messages, terminal input,
  coalesced `SIGWINCH` signals and optional `Periodic` ticks all funnel into
  one wake channel consumed by the render loop — never racing `.take` across
  channels and preserving strict FIFO message ordering.
- **Burst batching:** Up to 256 queued events drain per frame via
  `TestApp.sendBatch`, executing `app.view` and layout once for the entire
  burst.
- **Zero idle redraws:** In `RedrawSchedule.OnDemand` (or once `app.finished`
  becomes true under `Periodic`), idle interactive sessions perform zero
  redraws and zero `app.view` calls.
- **Deterministic LIFO teardown:** On exit, `Ctrl+C`, `EOF`, exception or
  fiber interruption, pending OSC 52 copies flush before teardown, background
  fibers stop and await completion, `SIGWINCH` restores safely, and terminal
  modes/termios restore before `interruptAwait` returns.

## Platform coverage and testing

| Capability | JVM | Scala.js | Scala Native |
| --- | :---: | :---: | :---: |
| `SyntaxHighlighter`, `LexicalHighlighter`, `GrammarHighlighter`, `SemanticHighlighter`, `CaptureMapping`, `Utf8SpanMapper`, `Kit.virtualList`, `HeightIndex`, `Snapshot.diffCells`, `TestApp.sendBatch` | ✅ | ✅ | ✅ |
| `TreeSitterHighlighter` (`moon-lander-tui-treesitter`, Linux/macOS/Windows) | ✅ | — | — |
| `Tui.runEventDriven`, `TerminalStyle.writeSequence`, DEC Mode 2026, `--explorer` | ✅ | — | — |

Verify the suites locally:

```sh
mise exec -- sbt "tuiJVM/testFull; tuiJS/testFull; tuiNative/testFull; tuiTerminal/testFull; tuiTreesitter/testFull; acceptance/testFull"
```
