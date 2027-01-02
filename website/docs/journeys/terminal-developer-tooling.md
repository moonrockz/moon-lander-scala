# Developer tooling: layout debugger, frame audits, goldens and harnesses

Building reliable terminal UIs requires the same observability and regression
safety as GUI frameworks: inspecting resolved geometry at any coordinate,
catching overlapping or occluded controls automatically, comparing plain and
styled golden frames without platform flakiness, and driving virtual-time
animations or chunked ANSI/VT streams without `Thread.sleep`.

`moon-lander-tui` provides pure cross-compiled models (`LayoutInspector`,
`LayoutDebugger`, `View.zstack`, `FrameAudit`, `GoldenFrame`, `GoldenCodec`,
`Golden`, `VirtualClock`, and `TestHarness`) across JVM, Scala.js, and Scala
Native with zero per-frame hot-path cost. `moon-lander-tui-terminal` adds
symlink-safe JVM golden baselines (`GoldenFiles`) and a framing-preserving raw
input driver (`RawInputDriver`).

## Try the interactive playground and gallery debugger

Run the simulated `--playground` developer workbench or jump to example **d**
(`Debugger`) inside `--gallery`:

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --playground
mise exec -- java @target/tui.args --gallery
```

[![The interactive developer tooling playground showing the wireframe layout overlay and injected defect markers in the Preview pane on the left, the live Layout Tree on the top right, and wrapped FrameAudit errors in the Inspector pane on the bottom right.](./img/tui-playground.png)](./img/tui-playground.png "Open full-size screenshot")

In `--playground` (running on `Tui.runEventDriven` with `RedrawSchedule.OnDemand`
so idle sessions trigger zero redraws):

- Press **1**–**4** (or **p**) to switch between four simulated targets:
  **Form & Popover**, **Dashboard Grid**, **Multilingual Scroll**, and
  **Virtual Stream**.
- Press **o** (or **Enter** / **Space** in the Preview pane) to toggle the
  `LayoutDebugger.annotate` wireframe overlay on or off.
- **Click** anywhere inside the Preview pane to hit-test `LayoutTree.hitTest`
  and jump straight to that node in the **Layout Tree** and **Props** tab, or
  step through nodes with **Up** / **Down**.
- Press **b** to toggle intentional defects (duplicate IDs, overlapping
  `View.zstack` controls, and banner overflow) and watch **Audit** findings,
  red wireframe markers, and **Golden:DIFF** update live while the host
  playground shell itself remains audit-clean.
- Press **g** to capture the current preview frame as a live `GoldenFrame`
  baseline, **m** to toggle between `plain` and `styled` golden verification,
  **v** to cycle preview viewport presets (`Auto`, `60x18`, `36x12`, `24x8`),
  **[** / **]** to switch Inspector tabs (`Audit`, `Golden`, `Props`), and
  **t** to cycle themes (`Orbit`, `Midnight`, `Contrast`, or a custom skin).
- In CI or redirected streams, `--playground --plain` prints a clean
  escape-free inspection summary to stderr (empty stdout) and
  `--playground --machine` exits 0 with empty stdout and stderr.

In `--gallery`, press **d** for a compact in-gallery **Debugger** preview with
live overlay (**o**), defect injection (**b**), golden capture (**g**), and
mode toggle (**m**):

[![Gallery example d showing LayoutDebugger wireframes, live FrameAudit error badges, and Golden Diff status alongside the 17-example component catalogue.](./img/tui-debugger-gallery.png)](./img/tui-debugger-gallery.png "Open full-size screenshot")

## Lazy layout inspection, `View.zstack` and visual wireframes

Normal interactive rendering (`Tui.runApp`, `Tui.runEventDriven`, `TestApp`)
never allocates a `LayoutTree`. Calling `TestApp.inspect` lazily evaluates
`Layout.inspectFor` across every container (`hstack`, `vstack`, `grid`,
`zstack`, `panel`, `border`, `dialogFrame`, `pad`, `align`, `scope`,
`Kit.scroll`, `Kit.virtualList`, `Workspace.deck`, modals, popovers, and
toasts):

```scala
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*

val running = TestApp(myApp, Viewport(Columns(80), Rows(24)))
val tree: LayoutTree = running.inspect

val chain: Vector[LayoutNode] = tree.hitTest(Point(Columns(10), Rows(3)))
val clipped: Vector[LayoutNode] = tree.overflowNodes
val annotated: Snapshot = LayoutDebugger.annotate(
  running.snapshot,
  tree,
  myApp.theme,
  DebugOverlayOptions(
    selectedNode = chain.lastOption.map(_.index),
    highlightFindings = running.audit.findings
  )
)
```

- **Compile-time invariants:** `LayerDepth`, `NodeIndex`, and `PositiveColumns`
  are checked opaque types; `ClipStatus` (`WithinBounds`, `ClippedHorizontal`,
  `ClippedVertical`, `ClippedBoth`) makes `Clipped(0, 0)` unrepresentable; and
  `NodeIdentity` (`Passive(Option[Id])` vs `Focusable(Id)`) makes unidentifiable
  focusable controls unrepresentable.
- **Monotonic layers:** Stacked overlays, portals, and toasts receive strictly
  increasing `LayerDepth` values (`0 < 1 < 2 < 3`), and `LayoutTree.hitTest`
  returns the topmost painted layer's outer-to-inner ancestry chain.
- **Non-modal `View.zstack`:** Layers non-modal badges, HUDs, or overlays via
  `LayerOrigin.Aligned` or `LayerOrigin.Offset` while sizing non-`Fill` layers
  intrinsically, clamping offsets inside the viewport, merging modal/portal/toast
  routing, and repairing any split width-2 CJK/emoji cells cleanly.

## Automated frame, layout, focus and hover audits (`FrameAudit`)

`TestApp.audit`, `TestApp.audit(config)`, `TestApp.auditViewports(viewports)`,
and pure `FrameAudit.auditModel(subject, config)` verify 12 typed `AuditRule`s
without mutating application state:

| Rule | Severity | What it catches |
| --- | :---: | --- |
| `DuplicateId` | `Error` | Colliding IDs (`DuplicateCount >= 2`) across both bindings and raw hit regions (including scrollbar sub-parts) |
| `OverlappingControls` | `Error` | Distinct same-layer focusable controls with non-empty intersection |
| `OccludedControl` | `Error` | Focusable control 100% covered by later same-layer regions, reported via typed `Occluder` (`Control`, `Anonymous`, `MultipleControls`, `MixedWithAnonymous`) |
| `OutOfBounds` | `Error` | Frame lines or hit regions exceeding the viewport |
| `FocusMissing` / `FocusTargetAbsent` | `Error` | Missing focus when targets exist, or focus pointing outside active targets |
| `HoverMismatch` | `Error` | Pointer hover state disagreeing with topmost hit region (or stale hover without pointer) |
| `UnreachableByTab` | `Warning` | Focus targets missed during a non-mutating `Tab`-cycle sweep (`Action.Exit`-safe) |
| `UnclickableTarget` | `Warning` | Visible focusable control lacking a clickable hit region |
| `LayoutOverflow` / `ZeroSizedControl` | `Warning` | Non-scrollable intrinsic clipping or zero-area focusable controls |
| `TabTrapped` | `Info` | Control intentionally handling `Key.Tab` locally (e.g. `TabPolicy.InsertSpaces`) without false `UnreachableByTab` noise |

Scroll containers (`Kit.scroll`), compact `Workspace.deck` panes, static
`Kit.tabs` pages, `PressFocus.Preserve` scrollbar tracks/thumbs, `0x0` resizes,
stopped apps, and stacked overlays/popovers/toasts produce **zero false-positive
`Error` findings** — verified across all 17 `--gallery` examples at `120x36`,
`80x24`, `40x12`, and `1x1`.

## Canonical golden-frame codec and JVM baselines

`GoldenFrame`, `GoldenCodec`, and `Golden.compare` run identically on JVM,
Scala.js, and Scala Native using the versioned UTF-8 LF `# moon-lander-tui-golden v1`
format:

```scala
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*

val actual = GoldenFrame.capture(running.snapshot, GoldenMode.Styled, ThemeTag.parse("orbit"))
val encoded: Either[GoldenError, GoldenDocument] = GoldenCodec.encode(actual)
val roundTripped: Either[GoldenError, GoldenFrame] = encoded.flatMap(GoldenCodec.decode)

// JVM-only symlink-safe baseline verification (VerifyOnly never writes to disk)
val name = GoldenName.parse("dashboard-grid-orbit").get
val verdict: Either[GoldenFileError, GoldenVerdict] =
  GoldenFiles.verify(baselinesDir, name, actual, GoldenPolicy.VerifyOnly)
```

- **Plain and styled modes:** `GoldenMode.PlainText` compares display columns
  only; `GoldenMode.Styled` encodes all 6 `Attribute`s (`bold`, `dim`, `italic`,
  `underline`, `reverse`, `strike`), named `Ink`s, and 24-bit `Ink.Rgb`
  (`#rrggbb`) normalized via unified `CellStyle`.
- **Hostile-input defense:** `GoldenCodec.decode` enforces size (`2 MiB`),
  viewport (`512x512`), and palette (`4096`) caps, sums RLE counts in `Long`,
  rejects raw ESC/control/bidi bytes, rejects wide-glyph style splits, and
  returns typed `GoldenError` values.
- **Display-width-aligned diffs:** `GoldenVerdict.Diff.render` places its `^`
  caret pointer under the exact display column even after width-2 CJK or emoji
  clusters, and lists per-cell `StyleCellDiff` deltas.
- **Cross-platform file safety (`GoldenFiles`):** `GoldenName` rejects path
  separators, traversal tokens, uppercase collisions, leading/trailing dots,
  and Windows reserved device names (`con`, `nul`, `com1`–`com9`, `lpt1`–`lpt9`).
  `GoldenFiles.verify` resolves `toRealPath()` (supporting macOS `/var` ->
  `/private/var`), rejects live and dangling symlinks via `NOFOLLOW_LINKS`,
  writes atomically via unique temp files, and falls back cleanly on
  `AtomicMoveNotSupportedException`.

## Virtual clock, scripted harness and raw ANSI driver

Test animations, periodic ticks, resize sequences, and chunked VT streams with
zero wall-clock sleeps:

```scala
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*

val session = TestHarness
  .start(myApp, Viewport(Columns(60), Rows(16)))
  .run(
    Vector(
      ScriptStep.ScheduleEvery(IntervalMillis.parse(50L).get, Msg.Tick),
      ScriptStep.Advance(DelayMillis.parse(150L).get),
      ScriptStep.Resize(Viewport(Columns(32), Rows(10))),
      ScriptStep.TickNext
    )
  )

assert(session.allAuditsClean)
assert(session.verifyCellDiffEquivalence)
```

- **`VirtualClock`:** Pure immutable scheduler enforcing `IntervalMillis >= 1L`,
  bounding bursts via `MaxFirings` (`AdvanceStatus.Capped`), delivering
  simultaneous timers in FIFO `TimerId` order via `advanceToNext`, and stopping
  repeating timers cleanly at `Long.MaxValue`.
- **`TestHarness`:** Records every `Snapshot`, `CellDamage`, `AuditReport`, and
  `Option[AdvanceStatus]`, and proves `CellDiff.Grid.applyDamage(damage, targetSize)`
  matches full repaints across grow, shrink, and `1x1` resizes.
- **`RawInputDriver` (JVM):** Feeds raw UTF-16 `String` or immutable
  `IArray[Byte]` UTF-8 chunks through `TerminalInput.Decoder` while preserving
  split escape sequences (`\u001b` + `[A`), split SGR-1006 mouse packets, split
  UTF-16 surrogates, split multi-byte UTF-8 sequences, and normal or oversized
  (`> 262,144` chars) bracketed-paste framing across chunk boundaries. Explicit
  `flushTimeout` simulates inter-escape timeouts (emitting bare `Key.Escape`)
  and `finish` flushes trailing UTF-8 bytes and delivers `Key.Eof`.

## Platform coverage and verification

| Capability | JVM | Scala.js | Scala Native |
| --- | :---: | :---: | :---: |
| `LayoutInspector`, `LayoutTree`, `LayoutDebugger`, `View.zstack`, `View.clickableControl`, `FrameAudit`, `GoldenFrame`, `GoldenCodec`, `Golden`, `VirtualClock`, `TestHarness`, `CellStyle` | ✅ | ✅ | ✅ |
| `GoldenFiles`, `RawInputDriver` (`moon-lander-tui-terminal`, Linux/macOS/Windows) | ✅ | — | — |
| `--playground`, `--gallery` `Debugger` (`d`) (`tuiDemo`) | ✅ | — | — |

Run all developer-tooling unit, law, terminal, and acceptance suites:

```sh
mise exec -- sbt "tuiJVM/testFull; tuiJS/testFull; tuiNative/testFull; tuiTerminal/testFull; acceptance/testFull"
```
