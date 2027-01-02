# Reusable TUI developer tooling: layout debugger, frame audits, golden frames and playground

## Why

With cross-platform Unicode layout, mouse/keyboard interaction, forms, feedback overlays, multiline editing, fuzzy search, 100k-row virtualization, pluggable syntax highlighting, cell diffing, and an event-driven runtime in place, application teams building complex terminal UIs in `moon-lander-scala` still lack first-class diagnostic and testing tools for four recurring failures:

1. **Opaque layout geometry:** When a panel clips, collapses, or misaligns on narrow terminals, developers have no hierarchical layout tree, intrinsic-vs-assigned inspection, hit-test ancestry query, or visual bounding-box overlay to diagnose why.
2. **Silent interaction defects:** Overlapping focusable controls, occluded hit regions, broken `Tab` traversal, lost focus, or inconsistent hover state are tedious to assert by hand on every screen and viewport.
3. **Brittle snapshot assertions:** Ad-hoc `app.text.contains(...)` checks miss subtle alignment regressions, wide Unicode clipping errors, and style/theme regressions, while raw string comparisons produce unreadable failures across platforms.
4. **Flaky timing and raw-input tests:** Testing spinners, periodic ticks, toast timeouts, and raw ANSI/SGR mouse escape sequences without a pure virtual clock and headless decoder harness forces sleeps or JLine terminal boilerplate.

## What Changes

Add a pure cross-compiled developer tooling suite in `moon-lander-tui`, optional JVM file-backed golden storage and raw ANSI input testing in `moon-lander-tui-terminal`, an interactive `--playground` workbench plus a `Debugger` (`d`) example in `--gallery`, and an illustrated journey guide:

- **Hierarchical layout inspection, Z-stack layering, and visual debugger (`modules/tui`):**
  - Lazy zero-hot-path layout tree capture (`LayerDepth`, `NodeIndex`, `PositiveColumns`, `ClipStatus`, `NodeIdentity`, `NodeKind`, `LayoutNode`, `LayoutTree` with `hitTest`, `findById`, `overflowNodes`, and `renderTree`) exposed via `TestApp.inspect`.
  - Non-modal layered composition (`LayerOrigin`, `ZLayer`, `View.zstack`) compositing aligned or offset child rectangles with wide-Unicode `CellRow` safety and viewport intersection clamping.
  - Pure visual overlay renderer (`DebugLayerToggle`, `DebugOverlayOptions`, `LayoutDebugger.annotate`) painting bounding boxes, node labels, selected-node highlights, and audit-finding markers without corrupting width-2 clusters or overflowing viewport bounds.
- **Automated frame and interaction audits (`modules/tui`):**
  - Typed audit model (`AuditSeverity`, `AuditRule`, `PositiveCount`, `DuplicateCount`, `Occluder`, `AuditFinding`, `TabAuditPolicy`, `AuditConfig`, `AuditSubject`, `AuditReport`) and `FrameAudit.run` / `FrameAudit.auditModel` / `TestApp.audit` / `TestApp.auditViewports`.
  - Detects duplicate binding and hit-region IDs, same-layer overlapping focusable controls, out-of-bounds regions or frames, 100%-occluded controls, missing or absent focus targets, hover state mismatches, `Tab`-trapped vs unreachable targets, unclickable visible targets, non-scrollable layout overflow, and zero-sized controls — while respecting `BindingVisibility` (`ScrolledOut`, `KeyboardOnly`), dynamic `Layout.activeBindingsFor` (for `Workspace.deck`), `PressFocus.Preserve` scrollbar parts, and higher modal/popover/toast layers with zero false positives across all gallery examples.
- **Canonical golden-frame comparisons and codec (`modules/tui` + `modules/tui-terminal`):**
  - Pure cross-compiled `GoldenMode` (`PlainText`, `Styled`), `GoldenName`, `ThemeTag`, `LineNumber`, `CharCount`, `GoldenCharLimit`, `PaletteLimit`, `ColumnSum`, `GoldenDocument`, `ExpectedRow`, `ActualRow`, unified `CellStyle`, `GoldenFrame` (private constructor + smart constructors), `GoldenError`, `GoldenCodec` (versioned UTF-8 LF format encoding all 6 `Attribute`s and `Ink.Rgb` with hostile-input size/palette/RLE bounds and exact round-trip laws), `StyleCellDiff`, `GoldenRowDiff`, `GoldenVerdict`, and `Golden.compare` with display-width-aligned caret diffs.
  - JVM-only `ByteCount`, `ByteLimit`, `GoldenPolicy` (`VerifyOnly`, `Update`), `GoldenFileError`, and `GoldenFiles.verify` in `modules/tui-terminal` with cross-platform real-path and symlink containment (`NOFOLLOW_LINKS`, macOS `/var` -> `/private/var`, Windows reserved names) and atomic LF writes.
- **Simulated time, scripted session recorder, and raw-input driver (`modules/tui` + `modules/tui-terminal`):**
  - Pure immutable `VirtualMillis`, `DelayMillis`, `IntervalMillis`, `TimerId`, `MaxFirings`, `AdvanceStatus`, `TimerKind`, `ScheduledTimer`, `VirtualClock`, `StepIndex`, `ScriptStep`, `RecordedStep`, and `TestHarness` uniting `TestApp`, virtual timers, per-step `FrameAudit`, and resize-aware `CellDiff` equivalence verification across JVM, Scala.js, and Scala Native.
  - JVM-only `RawDecoderStatus`, `RawFeedResult`, and `RawInputDriver` (`IArray[Byte]` UTF-8 + `String` feeds, explicit `flushTimeout` / `finish`) in `modules/tui-terminal` preserving incomplete escape, SGR-1006, surrogate, UTF-8, and oversized bracketed-paste framing synchronously through `TerminalInput.Decoder`.
- **Interactive playground, gallery debugger, acceptance and docs (`modules/tui-demo`, `modules/acceptance`, `website/`):**
  - Runnable `--playground` developer workbench (`Playground.scala`) with live preview canvas, toggleable wireframe debugger overlay (`o`), click-to-inspect layout tree, live audit panel with defect injection (`b`), live golden capture/diff (`g`/`m`), viewport presets (`v`), and theme cycling (`t`).
  - New `Debugger` (`d`) sample in `--gallery` (`Gallery.scala`) plus global multi-viewport `FrameAudit` regression across all 17 gallery examples, BDD Gherkin scenarios, live macOS PTY verification, fresh screenshots, and `website/docs/journeys/terminal-developer-tooling.md`.

```mermaid
journey
  title Inspect, audit and golden-test terminal interfaces with deterministic developer tooling
  section Layout Debugger
    JDev.inspect Capture hierarchical LayoutTree, hit-test coordinates and render wireframe overlays: 5: Developer
  section Frame Audits
    JDev.audit Detect overlaps, occlusion, overflow and focus or hover inconsistencies automatically: 5: Developer
  section Golden Tests
    JDev.golden Encode, decode and diff plain or styled frames with wide-Unicode precision: 5: Developer
  section Test Harness
    JDev.harness Drive virtual clocks, scripted sessions and raw ANSI input streams without sleeps: 5: Developer
  section Playground
    JDev.playground Inspect components, toggle defects and diff goldens live in the terminal playground: 5: Developer
```

### Out of scope

- Runtime profiling flamegraphs, heap allocation samplers, or interactive Scala REPL/debugger attachment.
- Image/PNG screenshot rendering inside `modules/tui` (golden frames stay pure deterministic text + cell styles).
- Recording or replaying live OS PTY byte streams across processes (the raw-input driver exercises `TerminalInput.Decoder` directly in memory).
- Changing existing `Snapshot.diff`, `Snapshot.diffCells`, `Tui.drive`, or `Tui.runEventDriven` wire protocols.

## Capabilities

### New Capabilities

- `terminal-developer-tooling`: Lazy zero-hot-path hierarchical `LayoutTree` capture, `View.zstack` layered composition, and `LayoutDebugger.annotate` wireframe overlay; typed `FrameAudit` engine detecting layout, overlap, occlusion, overflow, focus, hover, and `Tab`-cycle defects without false positives; pure cross-compiled `GoldenFrame` / `GoldenCodec` / `Golden.compare` plus JVM `GoldenFiles`; deterministic `VirtualClock` / `TestHarness` plus JVM `RawInputDriver`; and runnable `--playground` and `--gallery` (`d`) showcases.

### Modified Capabilities

<!-- Existing specs under `openspec/specs/` do not change requirements. `TestApp` gains additive `inspect`, `audit`, and `auditViewports` methods; `View` gains additive `zstack`; `CellDiff.Grid` gains additive `applyDamage(damage, targetSize)`; and `Layout[M]` captures inspection metadata lazily without altering rendering behavior. -->

## Tracking

Requested directly by the user as Milestone 6 of the TUI roadmap on branch `feat/tui-developer-tooling`.

## Impact

- `modules/tui` (`moon-lander-tui`): pure Scala 3, zero third-party dependencies, cross-compiled on JVM, Scala.js, and Scala Native (`LayoutInspector.scala`, `FrameAudit.scala`, `Golden.scala`, `TestHarness.scala`, plus additive hooks in `View.scala`, `App.scala`, `Kit.scala`, `Workspace.scala`, `VirtualList.scala`, `Feedback.scala`, `RenderDiff.scala`).
- `modules/tui-terminal` (`moon-lander-tui-terminal`): JVM-only `GoldenFiles.scala`, `RawInputDriver.scala`, and `Read.Incomplete` support in `TerminalInput.scala`; zero new dependencies.
- `modules/tui-demo` (`tuiDemo`): JVM-only unpublished fixture; adds `--playground` (`Playground.scala`), updates `Toolchain.scala`, and adds `Debugger` (`d`) to `--gallery` (`Gallery.scala`).
- `modules/acceptance`: JVM-only `cucumber-scala` BDD scenarios and `kyo-test` acceptance suites (`PlaygroundAcceptanceTest`, updated `GalleryTest` with all-17-sample multi-viewport `FrameAudit`).
- `website/` and `modules/tui/README.md`: publish `website/docs/journeys/terminal-developer-tooling.md` with fresh screenshots, update `website/docs/journeys/terminal-gallery.md`, `website/sidebars.ts`, and `modules/tui/README.md`.
