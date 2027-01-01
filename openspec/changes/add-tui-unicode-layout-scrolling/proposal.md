# Unicode text, advanced layout and scrolling

## Why

Terminal applications built with `moon-lander-tui` currently replace every non-ASCII character with `?`, measure cells by UTF-16 string length, limit composition to fixed or equal-share tracks, and lack a general-purpose scrollable container. Multilingual labels, wide CJK or emoji glyphs, wrapped paragraphs, weighted or percentage panels, padding, alignment and scrollable composed views cannot be built without ad-hoc string slicing and custom windowing.

## What Changes

Add grapheme-aware Unicode cell measurement, style-preserving wrapping and truncation, constraint-based flex/grid layout with intrinsic sizing and insets, and a general-purpose scrollable container with scrollbars. Upgrade existing controls (`Table`, `Tree`, `Document`, `Input`, `Grid`, `MenuBar`, `Kit.tabs`, `Kit.palette`, `View.border`/`panel`/`overlay`) and the JVM terminal fallback (`TerminalStyle`, `Tui`) to preserve display-column geometry across Unicode text and narrow charsets. Extend the interactive component gallery with multilingual layout and scrolling examples and publish a companion user-journey guide.

```mermaid
journey
  title Build multilingual responsive terminal layouts
  section Unicode text
    JLayout.unicode Render multilingual cells without escapes: 5: Developer
    JLayout.wrap Wrap and truncate styled text cleanly: 5: Developer
  section Layout and scrolling
    JLayout.compose Compose constrained stacks and grids: 5: Developer
    JLayout.scroll Scroll composed views with scrollbars: 5: Developer
  section Explore
    JLayout.explore Try multilingual layout and scrolling in the gallery: 5: Developer
```

### Out of scope

- Mouse events, hit testing, keyboard modifier chords, bracketed paste and non-BMP keyboard input (`Key.Text` stays single-`Char` BMP in this milestone).
- Scrolling subtrees containing focusable interactive child controls (focus scopes and viewport-clipped child hit testing belong to Milestone 2).
- Multiline text editing, undo/redo, clipboard integration and fuzzy command search.
- Virtualized infinite lists, event-driven runtime scheduling, inline non-alternate-screen rendering and terminal capability auto-detection.
- Upstream `moonrockz/moon-lander` capability porting (this is a new Scala TUI capability).

## Capabilities

### New Capabilities

- `terminal-layout`: Grapheme-aware Unicode cells with control-sequence sanitization, width-aware wrapping and truncation, constraint-based sizing/padding/alignment layout, and general-purpose 1D/2D scrolling with scrollbars.

### Modified Capabilities

<!-- No existing spec requirement changes; existing requirements forbid terminal control sequences and preserve display-column alignment. -->

## Tracking

Requested directly by the user as Milestone 1 of the TUI roadmap (following PR #97).

## Impact

- `modules/tui` (`moon-lander-tui`): pure Scala 3, zero I/O, zero Kyo runtime dependencies; cross-compiled on JVM, Scala.js and Scala Native.
- `modules/tui-terminal` (`moon-lander-tui-terminal`): JVM-only JLine driver; cluster-aware non-UTF-8 fallback and printable BMP Unicode key decoding.
- `modules/tui-demo` (`tuiDemo`): JVM-only unpublished fixture; adds responsive multilingual layout and scrollable telemetry examples to `--gallery`.
- `modules/acceptance`: JVM-only `cucumber-scala` BDD scenarios and `kyo-test` gallery verification.
- `scripts/unicode/`: SHA-256-pinned Unicode 18.0.0 table generator for `modules/tui`.
- `website/` and `modules/tui/README.md`: Docusaurus user-journey guide, gallery update and sidebar navigation.
