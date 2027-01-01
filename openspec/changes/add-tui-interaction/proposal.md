# Rich keyboard, paste, mouse, hit testing and focus scopes

## Why

Terminal applications built with `moon-lander-tui` currently handle only single-character BMP keys, bare navigation keys, `Ctrl+<letter>`, and `F9`. They cannot distinguish modifier chords (`Ctrl+Left`, `Alt+F`, `Shift+Up`, `F1`–`F12`), accept pasted text or non-BMP emoji safely without triggering shortcuts, route mouse clicks, hover, drag or scroll-wheel events to laid-out widgets, isolate duplicate component IDs via scopes, or host interactive focusable controls inside `Kit.scroll`.

## What Changes

Add canonical keyboard modifier chords (`F1`–`F12`, `Insert`, `ChordKey`, `ChordModifiers`, `KeyChord`), non-BMP grapheme input (`Key.Cluster(KeyCluster)`), sanitized bracketed paste (`PasteText`, `Event.Paste`), geometry and hit-tested mouse routing (`Point`, `Rect`, `MouseButton`, `WheelDirection`, `MouseAction`, `MouseEvent`, `Event.Mouse`, `PointerState`), hierarchical scoped IDs (`Id./`, `Id.child`, `View.scope`), additive nested modal depth (`Routing.overlayOn`), backdrop dismissal and focus trapping (`View.overlay(..., onBackdrop)`, `View.focusTrap`), and interactive `Kit.scroll` over `View[M]` with single-step focus-driven `ensureVisible`. Upgrade the JVM JLine driver (`modules/tui-terminal`) with a pure bounded wire decoder (`TerminalInput`), buffered per-tick event draining with motion coalescing, configurable `MouseTracking` policy and an explicit `ScreenState` lifecycle with LIFO terminal-mode teardown. Extend the dual-pane `--panes` fixture into a Midnight Commander-style interactive workspace, add an interactive `Interact` example (`0`) to `--gallery`, add typed headless mouse/paste helpers to `TestApp`, and publish an illustrated user-journey guide.

```mermaid
journey
  title Build mouse, chord and focus-scoped terminal workspaces
  section Input
    JInteract.keys Decode chords, function keys and non-BMP input: 5: Developer
    JInteract.paste Insert sanitized bracketed paste safely: 5: Developer
  section Pointer and focus
    JInteract.mouse Route clicks, hover, wheel and scrollbar drag: 5: Developer
    JInteract.focus Scope IDs, trap modals and scroll focused controls into view: 5: Developer
  section Workspace
    JInteract.workspace Operate a dual-pane workspace by keyboard and mouse: 5: Developer
```

### Out of scope

- Multiline text editing, selection ranges, undo/redo, OSC 52 system clipboard and fuzzy command matching (Milestone 4).
- Virtualized lists, event-driven runtime wakeup (replacing the 40 ms driver poll), terminal capability auto-detection and inline non-alternate-screen rendering (Milestone 5).
- Time-dependent double-click/triple-click gesture recognition (all pointer interactions remain pure and deterministic without wall-clock state).
- Legacy X10/UTF-8 mouse encodings that break past column 223 (SGR 1006 extended mouse mode is targeted).
- Upstream `moonrockz/moon-lander` capability porting (this is a new Scala TUI capability).

## Capabilities

### New Capabilities

- `terminal-interaction`: Canonical keyboard chords, function keys, non-BMP grapheme input, sanitized bracketed paste, geometry-based mouse hit testing, hover/drag/wheel routing, scoped component IDs, focus trapping with backdrop dismissal, interactive scroll containers and JVM terminal protocol decoding with guaranteed cleanup.

### Modified Capabilities

<!-- No archived specs under `openspec/specs/` change requirements. Relative to the stacked unarchived change `add-tui-unicode-layout-scrolling`: `R37` extends `R35` (which scoped single-`Char` `Key.Text` to standalone printable BMP characters) by adding canonical non-BMP `Key.Cluster` input alongside `Key.Text` while preserving rejection of combining, bidi, format, control and unpaired-surrogate inputs; and JVM `TuiTest` updates two prior expectations where `Ctrl+Right`, `Shift+F9` and `🚀` were dropped so they verify the new decoded keys while retaining genuinely unsupported sequences (`\u001bO20~`, `\u001b[999~`) and combining/bidi/surrogate drops. -->

## Tracking

Requested directly by the user as Milestone 2 of the TUI roadmap, stacked on `feat/tui-unicode-layout-scrolling` after Milestone 1 (`add-tui-unicode-layout-scrolling`).

## Impact

- `modules/tui` (`moon-lander-tui`): pure Scala 3, zero I/O, zero Kyo runtime dependencies; cross-compiled on JVM, Scala.js and Scala Native.
- `modules/tui-terminal` (`moon-lander-tui-terminal`): JVM-only JLine driver; pure wire decoder (`TerminalInput`), buffered motion-coalescing event loop, configurable `MouseTracking` policy and explicit `ScreenState` LIFO teardown.
- `modules/tui-demo` (`tuiDemo`): JVM-only unpublished fixture; upgrades `--panes` to a Midnight Commander-style workspace with F-keys, chords, mouse and paste, and adds example `0` (`Interact`) to `--gallery`.
- `modules/acceptance`: JVM-only `cucumber-scala` BDD scenarios and `kyo-test` gallery verification.
- `website/` and `modules/tui/README.md`: Docusaurus user-journey guide (`terminal-interaction.md`), gallery/sidebar updates and fresh screenshots.
