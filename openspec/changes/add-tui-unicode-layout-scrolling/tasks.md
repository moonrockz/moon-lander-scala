# Tasks

## 1. Unicode 18.0.0 cells, wrapping and truncation (tracer bullet)

- [ ] 1.1 Add `scripts/unicode/GenerateTui.scala` (SHA-256-verified Unicode 18.0.0 UCD generator), generate `UnicodeData.scala`, and implement pure cross-platform `Unicode` (`CellWidth`, `isKeyChar`, UAX #29 segmentation, display width), `PrintableCells`, `Grapheme`, `Ellipsis`, `Wrap`, and `Overflow` in `modules/tui`; verify with `sbt "tuiJVM/testFull"` (`UnicodeTest` and `UnicodeLaws` covering UAX #29 conformance vectors, CJK, combining marks, ZWJ/flag emoji, Hangul Jamo, `Cf` hazards, concatenation-closure `(a ++ b).width == a.width + b.width`, odd-column slicing/dropping, `Ellipsis.parse` boundaries and `typeChecks` encapsulation, JLayout.unicode, R31).
- [ ] 1.2 Add style-preserving `Line.width`, `Line.truncate`, `Line.align`, `Line.wrap` and `View.wrap` in `modules/tui`, and update `ViewTest` / `ViewLaws` / `TreeTest` for Unicode display columns; verify with `sbt "tuiJVM/testFull"` (`UnicodeTest`, `ViewTest`, `ViewLaws`, `TreeTest`, JLayout.wrap, R32).
- [ ] 1.3 Upgrade `TerminalStyle` cluster-preserving charset fallback (including distinct ASCII scrollbar fallbacks `:`/`|` and `.`/`-`) and `Tui.Screen.read` BMP `Unicode.isKeyChar` decoding in `modules/tui-terminal`; verify with `sbt "tuiTerminal/testFull"` (`TerminalStyleTest` and `TuiTest`, JLayout.unicode, R31).

## 2. Advanced constraint-based layout

- [ ] 2.1 Define `Weight`, `Percent`, `Sizing`, `Insets`, `Justify`, `CrossAlign`, `VerticalAlignment` and extended `View.Track` ADTs with smart constructors and boundary tests in `modules/tui`; verify with `sbt "tuiJVM/testFull"` (`LayoutTest` boundary checks on both sides of `Weight` and `Percent` limits plus `typeChecks` non-exchangeability tests, JLayout.compose, R33).
- [ ] 2.2 Implement finite intrinsic `measure`, CSS Flexbox §9.7 water-filling flex solver (`Long`/`BigInt` overflow-safe, non-starving `effectiveGap`, overconstrained `min` handling), 2-phase `View.grid`, `View.hstack`, `View.vstack`, `View.spacer`, `View.paragraph`, `View.richText`, `View.block`, `View.line`, `.pad`, `.align`, and sizing/bound modifiers in `modules/tui`; verify with `sbt "tuiJVM/testFull"` (`LayoutTest` and `LayoutLaws` covering exact water-filling counterexamples, `Int.MaxValue` weights/insets, `Track.Fit` alignment, `CrossAlign`, narrow-viewport spacing collapse and zero overflow, JLayout.compose, R33).

## 3. General-purpose scrolling and scrollbars

- [ ] 3.1 Define immutable `ColumnDelta`, `RowDelta`, `ScrollDelta`, `ScrollOffset`, `ScrollAxes`, `ScrollbarPolicy`, `ScrollState`, `TrackLength`, `ThumbOffset`, `ThumbLength`, `ScrollbarMetrics`, `ScrollbarTheme` and `Role.ScrollbarTrack`/`ScrollbarThumb` skin roles with pure transition and geometry laws in `modules/tui`; verify with `sbt "tuiJVM/testFull"` (`ScrollLaws` and `typeChecks` tests proving delta non-exchangeability, active clamping, inactive-axis zeroing, monotonicity, boundary reachability and `ensureVisible`, JLayout.scroll, R34).
- [ ] 3.2 Implement `Kit.scroll` over `View[Nothing]` with monotone 3-pass auto-scrollbar reflow, cross-axis re-measurement under `ScrollAxes.Both`/`Horizontal`, 1D/2D clipping, keyboard handling and tiny-viewport scrollbar collapse in `modules/tui`; verify with `sbt "tuiJVM/testFull"` (`ScrollTest` and `SkinTest`, including H->V->wrap 3-pass convergence, `Both` mixed wrapped+wide content, and `ScrollAxes` toggling after horizontal pan, JLayout.scroll, R34).

## 4. Existing control Unicode migration

- [ ] 4.1 Migrate `Table`, `Tree`, `Document` (cluster-aligned case-insensitive matching), `Input` (grapheme-stepped editing), `Grid` / `GridView` (including `1x1` wide-draft fallback), `MenuView`, `Kit.tabs`, `Kit.palette`, and `View.border`/`panel`/`overlay` to display-column measurement and `Unicode.isKeyChar`; verify with `sbt "tuiJVM/testFull; tuiJS/testFull; tuiNative/testFull"` (all existing suites plus multilingual regression cases in `UnicodeTest`, `WorkspaceTest`, `GridTest`, `MenuTest`, JLayout.unicode, R35).

## 5. Gallery showcase, BDD acceptance and documentation

- [ ] 5.1 Add interactive Gallery examples `8` (responsive multilingual layout dashboard) and `9` (scrollable multilingual telemetry view) in `modules/tui-demo` and update `GalleryTest` to assert display-column bounds across all nine samples down to `1x1`; verify with `sbt "acceptance/testFull"` (`GalleryTest`, JLayout.explore, R36).
- [ ] 5.2 Add Cucumber-Scala Gherkin scenarios for Unicode fallback, text wrapping, multilingual layout and scrolling in `modules/acceptance` and verify interactive rendering and terminal cleanup in a local macOS pseudo-terminal; verify with `mise run test:acceptance` and PTY smoke run (JLayout.unicode, JLayout.wrap, JLayout.compose, JLayout.scroll, JLayout.explore, R31–R36).
- [ ] 5.3 Write `website/docs/journeys/terminal-layout.md` (with fresh screenshots), update `website/docs/journeys/terminal-gallery.md`, `website/sidebars.ts` and `modules/tui/README.md`, and verify with `mise run check:docs`.

## 6. Cross-platform Strict verification

- [ ] 6.1 Run independent code review, address findings, format sources (`mise run format`), and pass the full Strict gate (`mise run check`) across JVM, Scala.js, Scala Native, Cucumber-Scala, browser tests and Docusaurus build.

## Workflow follow-up

- Leave pull request creation, pushes, CI dispatch and releases for separate user approval.
- Archive the change once review and landing requirements are satisfied.
