# Keyboard chords, paste, mouse and focus scopes

Interactive terminal applications often outgrow bare arrow keys and flat
focus lists. `moon-lander-tui` adds canonical keyboard chords, function
keys, sanitized bracketed paste, geometry-based mouse hit testing, scoped
component IDs, modal backdrop dismissal and interactive scrollable
containers—all tested headlessly through the same pure interpreter the
JVM terminal driver runs.

## Try the interactive workspace and gallery

Run the dual-pane Midnight Commander-style fixture or jump straight to
example **0** (`Interact`) in the component gallery:

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --panes
mise exec -- java @target/tui.args --gallery
```

[![The Midnight Commander-inspired dual-pane workspace with a renamed emoji entry marked in /project, a marked active file in /artifacts, a clickable menu bar and the F1 through F10 shortcut strip.](./img/tui-panes-workspace.png)](./img/tui-panes-workspace.png "Open full-size screenshot")

In `--panes`:

- Press **F1** for shortcuts, **F3** or **Enter** to inspect, **F5** to
  preview a simulated copy, **F6** to rename a fixture alias (supporting
  emoji and bracketed paste), **F7** to filter a pane (**Ctrl+R** clears),
  **F9** or **Alt+F** for File, **Alt+P** for Pane, **Ctrl+Left** /
  **Ctrl+Right** to jump between panes, and **F10** or **q** to quit.
- Click pane rows to focus and select, click an active row to inspect,
  scroll with the mouse wheel, click **File** or **Pane** in the top bar
  to open or switch menus, and click outside any modal or menu to dismiss
  it via its backdrop.

In `--gallery`, press **0** to explore interactive scrolling, focus-driven
visibility, chords (**F5**, **Alt+R**), paste/emoji editing and backdrop
dismissal:

[![Gallery example 0 showing interactive buttons inside Kit.scroll, focus-driven scrolling to the bottom button, a live scrollbar thumb and multilingual note text edited via paste.](./img/tui-interact.png)](./img/tui-interact.png "Open full-size screenshot")

## Canonical keyboard chords and non-BMP input

`Key` adds `F1` through `F12`, `Insert`, `Key.Cluster(KeyCluster)` for
standalone non-BMP or multi-codepoint grapheme clusters, and
`Key.Chord(KeyChord)` for non-empty `ChordModifiers`.

`Key.chord` normalizes redundant combinations into their dedicated `Key`
cases so shortcut matching has one canonical representation:

```scala
import moonrockz.lander.tui.app.*

val backTab   = Key.chord(ChordKey.Tab, ChordModifiers.Shift)       // Key.BackTab
val interrupt = Key.chord(ChordKey.Alpha(Letter.C), ChordModifiers.Ctrl) // Key.Interrupt
val ctrlRight = Key.ctrl(ChordKey.Right)                            // Ctrl+Right
val altFile   = Key.alt(ChordKey.Alpha(Letter.F))                   // Alt+F
val shiftSp   = KeySymbol.parse(' ').map(s => Key.shift(ChordKey.Symbol(s)))
val rocket    = Key.text("🚀")                                      // Some(Key.Cluster(...))
```

`Key.text` accepts standalone printable BMP characters as `Key.Text(Char)`
and standalone printable non-BMP clusters as `Key.Cluster(KeyCluster)`,
rejecting controls, combining marks, bidi overrides, unpaired surrogates,
orphan regional indicators and Hangul Jamo code points.

## Sanitized bracketed paste

When the JVM terminal enables bracketed paste (`ESC[?2004h`), pasted text
arrives atomically as `Event.Paste(text: PasteText)`. `PasteText.fromRaw`
sanitizes every line through `PrintableCells.sanitize` and collapses
non-empty lines cleanly for single-line controls (`Input`, `Kit.input`,
`Kit.palette` and `Kit.grid` cell editing) without firing embedded
application shortcuts, `q`, `Enter` or `Esc`:

```scala
import moonrockz.lander.tui.app.*

val pasted = PasteText.fromRaw("q\u001b[31m\r\n東京 🚀\n")
// pasted.singleLine.value == "q?[31m 東京 🚀"
val updated = Input("note: ").paste(pasted)
```

On the JVM driver, `TerminalInput` bounds paste capture (`65536` chars),
handles overlapping `\u001b\u001b[201~` end markers and exits cleanly on
timeout if a terminal never sends the closing marker.

## Mouse hit testing, wheel bubbling and scrollbar drag

Every `View` layout combinator (`pad`, `align`, `border`, `panel`,
`hstack`, `vstack`, `gridWith`, `overlay`, `Workspace`, `Kit.scroll`)
transforms and clips interactive `HitRegion`s alongside rendered text.
Built-in controls support pointer interaction out of the box:

- **`Kit.button`:** left click focuses and invokes `onPress`.
- **`Kit.list`, `Kit.table`, `Kit.tree`:** left click focuses and selects
  the rendered row (respecting `Separators.EveryRow` and scroll windows);
  clicking an already-focused active row activates it; wheel scrolls.
- **`Kit.tabs` & `Kit.menuBar`:** click rendered Unicode tabs or menu
  group titles directly; clicking another menu title on row 0 switches
  groups while open; clicking outside a dialog or menu dismisses it via
  its backdrop.
- **`Kit.scroll`:** wheel events bubble from hovered child controls to the
  scroll container; clicking scrollbar tracks pages; dragging scrollbar
  thumbs scrubs proportionally across `[0, maxOffset]` even if the pointer
  drifts outside the scrollbar lane.

Configure SGR 1006 pointer tracking on the JVM driver via `MouseTracking`:

```scala
import moonrockz.lander.tui.*

// MouseTracking.All (default for Tui.runApp), MouseTracking.Buttons, or MouseTracking.Off
Tui.runApp(app, output = Output.Auto, color = Color.Auto, mouse = MouseTracking.All)(poll)
```

`Tui.Screen` tracks acquired terminal modes in a single lifecycle state
(`ScreenState`) and tears down only enabled modes in strict LIFO order
(mouse tracking, bracketed paste, alternate screen, then `termios`) on
normal exit, Ctrl-C, exceptions or Kyo fiber interruption. Buffered mouse
motion events coalesce per frame so rapid pointer sweeps never delay
clicks or `Ctrl+C`.

## Scoped IDs, focus traps and interactive scrolling

Reuse subtrees without ID collisions using `View.scope(prefix: Id)`.
Because `Id` stores a non-empty path of segments, names containing `/`
(such as `Id("/project")`) never collide with scoped child paths:

```scala
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.{View as Ui, *}

val left  = Kit.button(Id("open"), "Open", "L").panel("Left").scope(Id("/project"))
val right = Kit.button(Id("open"), "Open", "R").panel("Right").scope(Id("/artifacts"))
val screen = Ui.hstack(gap = Columns(1))(left, right)
// Focus IDs: Id("/project") / Id("open") and Id("/artifacts") / Id("open")
```

`Action.Focus(state, Id("/artifacts"))` resolves by exact ID first and
then by scope prefix, focusing the first visible control inside that
scope. `View.overlay(top, limit, onBackdrop = Some(dismiss))` and
`View.focusTrap(Some(dismiss))` isolate keyboard and pointer routing and
preserve additive modal depth so nested modals inside overlays restore
the exact lower-layer control on close.

`Kit.scroll` also accepts interactive `View[M]` children: tabbing onto an
off-screen control updates `ScrollState` once to bring it into view while
still allowing free mouse-wheel and scrollbar scrolling afterward.

## Headless deterministic testing

`TestApp` exposes typed helpers (`Point`, `Columns`, `Rows`) for chords,
paste, clicks, hover, wheel and multi-step drags without a terminal:

```scala
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.demo.Panes

val start = TestApp(Panes.app, Viewport(Columns(86), Rows(16)))
val renamed = start
  .press(Key.F6)
  .paste(" 🚀\n")
  .press(Key.Enter)
val switched = renamed
  .press(Key.alt(ChordKey.Alpha(Letter.P)))
  .click(Columns(2), Rows(0))
val dismissed = switched.click(Columns(70), Rows(10))
```

## Platform coverage

All chord, paste, geometry, hit-testing, focus-scope and interactive
scroll APIs live in pure `moon-lander-tui` and cross-compile across JVM,
Scala.js and Scala Native. Live terminal protocol decoding (`TerminalInput`)
and SGR 1006 / bracketed-paste mode management run on the JVM via
`moon-lander-tui-terminal`.
