# Design: Unicode text, advanced layout and scrolling

## Context

`moon-lander-tui` is a pure, zero-dependency Scala 3 library cross-compiled across JVM, Scala.js and Scala Native. `moon-lander-tui-terminal` is the JVM-only JLine driver and `tuiDemo` hosts runnable examples including `--gallery`. Currently `PrintableCells` replaces all non-ASCII characters with `?`, layout geometry uses UTF-16 `.length`, `app.View` only supports fixed or equal-share splits, and scrolling exists only as ad-hoc row windowing inside individual widgets. The repository already pins Unicode `18.0.0` UCD inputs with SHA-256 verification under `scripts/unicode/`.

## Goals / Non-Goals

**Goals:**
- Pure, deterministic, cross-platform Unicode `18.0.0` grapheme segmentation and display-column measurement generated from SHA-256-verified UCD tables (identical across JVM, Scala.js and Scala Native with zero external dependencies).
- Closed sanitization that preserves printable Unicode while neutralizing terminal controls, bidirectional controls, invisible format hazards, unpaired surrogates, and boundary-merging sequences so span concatenation is strictly additive in display columns.
- Style-preserving word and character wrapping, truncation with checked ellipsis markers, and display-column alignment.
- Constraint-based flex/grid layout (`Fixed`, `Percent`, `Fit`, `Fill(Weight)`, min/max bounds, `Insets`, typed `Columns`/`Rows` gaps, `Justify`, `CrossAlign`, `VerticalAlignment`) with finite intrinsic measurement and CSS Flexbox §9.7 water-filling distribution.
- General-purpose 1D/2D `Kit.scroll` over `View[Nothing]` with immutable `ScrollState`, typed deltas, monotone 3-pass auto-scrollbar reflow, proportional `ScrollbarMetrics`, themeable `ScrollbarTheme` and `Role.ScrollbarTrack`/`ScrollbarThumb`.
- Full display-column migration across all existing controls and cluster-preserving charset fallback in `TerminalStyle`.
- Two new interactive gallery examples (8: Layout, 9: Scroll) with multilingual fixtures and a user-journey website guide.

**Non-Goals:**
- Full UAX #14 locale-specific line-breaking dictionary or UAX #29 GB9c multi-consonant Indic conjunct merging (each consonant + combining mark renders as a standard wcwidth cluster so every cluster fits `CellWidth.Narrow` or `CellWidth.Wide`).
- Non-BMP keyboard input (`Key.Text(value: Char)` remains single-`Char` BMP; supplementary Unicode typing, modifier chords and bracketed paste belong to Milestone 2).
- Interactive focusable child controls inside `Kit.scroll` (`Kit.scroll` scrolls pure display `View[Nothing]` subtrees; focus scopes and viewport-clipped child hit testing belong to Milestone 2).
- Changing `BorderGlyph` to accept wide or block characters (existing `ThemeTest` explicitly checks single-column ASCII/box-drawing bounds `0x20..0x7E` and `0x2500..0x257F`).

## Decisions

### UNI-1. Pinned Unicode 18.0.0 grapheme and display-width engine

- **Call** Generate compact sorted range tables (`UnicodeData.scala`) in `modules/tui` from SHA-256-verified Unicode `18.0.0` UCD files (`EastAsianWidth.txt`, `GraphemeBreakProperty.txt`, `emoji-data.txt`, `DerivedGeneralCategory.txt`, `PropList.txt`) via `scripts/unicode/GenerateTui.scala` (covered by `scripts/unicode/LICENSE.txt`). **Owner** `tui`.
- **Rationale:** Matches `scripts/unicode/Generate.scala`'s existing Unicode `18.0.0` pin, avoids hand-authored table drift, and guarantees identical results across JVM, Scala.js and Scala Native without JVM-only ICU/BreakIterator dependencies.
- **Fast path & performance:** `PrintableCells.sanitize` runs a zero-allocation ASCII check (`0x20 <= c <= 0x7E`) first. Pure ASCII strings return directly without copying or table lookups; `width`, `take`, and `drop` stay O(1)/direct-substring on ASCII runs. Non-ASCII lookups use binary search over packed primitive `Array[Int]` range endpoints.
- **Domain types (Plain type gate):**
  ```scala
  opaque type PrintableCells = String

  enum CellWidth(val columns: Columns):
    case Narrow extends CellWidth(Columns(1))
    case Wide extends CellWidth(Columns(2))

  final class Grapheme private[PrintableCells] (val value: String, val cellWidth: CellWidth):
    def width: Columns = cellWidth.columns

  opaque type Ellipsis = PrintableCells

  enum Wrap:
    case NoWrap, Word, Character

  enum Overflow:
    case Clip
    case Ellipsis(marker: tui.Ellipsis = tui.Ellipsis.unicode)
  ```
  - `Grapheme` cannot be constructed or copied with raw strings or arbitrary column widths anywhere outside `PrintableCells` (even inside `package tui`).
  - `Ellipsis.parse(raw: String): Either[String, Ellipsis]` rejects `raw.isEmpty`, rejects any string where `PrintableCells.sanitize(raw).value != raw` (so control escapes, bidi overrides, orphan combining marks and unpaired surrogates fail with `Left`), and enforces display width `1 <= width <= 8` columns. `Ellipsis.unicode` (`"…"`, width 1) and `Ellipsis.ascii` (`"..."`, width 3) are checked constants.
- **UAX #29 ruleset & concatenation-closure invariant:**
  - Supported UAX #29 rules: GB1–GB5, GB6–GB8 (Hangul `L`/`V`/`T`/`LV`/`LVT`), GB9 (`Extend`/`ZWJ`), GB9a (`SpacingMark`), GB11 (`Extended_Pictographic` + `Extend*` + `ZWJ` + `Extended_Pictographic`), GB12/GB13 (`Regional_Indicator` pairs), GB999.
  - Replaced with `'?'` (`CellWidth.Narrow`): C0 (`0x0000..0x001F`), DEL (`0x007F`), C1 (`0x0080..0x009F`), line/paragraph separators (`U+2028`, `U+2029`), bidi controls (`U+061C`, `U+200E..U+200F`, `U+202A..U+202E`, `U+2066..U+2069`), invisible format controls (`Cf` other than valid in-cluster `ZWJ`/`ZWNJ` and valid `🏴`-terminated tag sequences `U+E0020..U+E007F`, including `U+00AD`, `U+180E`, `U+200B`, `U+2060..U+2064`, `U+FEFF`, `U+FFF9..U+FFFB`), `Prepend` scalars, unpaired UTF-16 surrogates, and Unicode noncharacters (`0xFDD0..0xFDEF`, `0x*FFFE`, `0x*FFFF`).
  - Boundary-closure sanitization:
    1. Leading/orphan `Extend`, `SpacingMark`, `ZWJ`, `Hangul V`, or `Hangul T` with no preceding base in the same string become `'?'`.
    2. Dangling trailing `ZWJ` (not followed by `Extended_Pictographic` in the same string) becomes `'?'`.
    3. Unpaired trailing `Regional_Indicator` (odd count) becomes `'?'`.
    4. Uncomposed trailing `Hangul L` (not followed by `V`/`LV`/`LVT` in the same string) becomes `'?'`.
  - Consequence: every `Grapheme` has width `1` (`Narrow`) or `2` (`Wide`), and NO UAX #29 join rule can fire across the boundary of two concatenated `PrintableCells` values:
    - `PrintableCells.sanitize(a.value + b.value).clusters == a.clusters ++ b.clusters`
    - `PrintableCells.sanitize(a.value + b.value).width == Columns(a.width.count + b.width.count)`
    - `PrintableCells.sanitize(cells.value) == cells` (idempotence)
  - Slicing & wrapping rules:
    - `take(k)`: keeps whole clusters with total width `<= k`.
    - `drop(k)`: drops `k` columns; if `k` splits a `Wide` cluster at an odd boundary, replaces that cluster with one leading space `" "` (inheriting the span's style) so `line.drop(k).width == Columns((line.width.count - k.count).max(0))` always holds.
    - `Line.truncate(width, Overflow.Ellipsis(marker))`: if `line.width <= width`, returns `line`; if `width < marker.width`, clips `line` to `width` without appending the marker; otherwise keeps `width - marker.width` columns and appends `marker` inheriting the style of the last kept span (or the line's first span style/tone when `width == marker.width`).
    - `Line.wrap(width, mode)`: returns `Vector.empty` for `width == Columns(0)`; preserves empty lines as `Vector(Line.plain(""))` for `width > 0`; breaks on whitespace (and CJK wide boundaries in `Wrap.Word`) with grapheme fallback for overlong tokens; if `width == Columns(1)` encounters a `Wide` cluster on an empty line, emits `'?'` (width 1) in that span's style so wrapping always terminates in O(N) with `line.width <= width`.
    - `View.paragraph(raw, wrap, tone, align)`: splits `raw` on `\r\n` and `\n` into logical paragraphs first, then sanitizes and wraps each paragraph line (while `Line.plain` and `View.text` continue sanitizing `\n` to `'?'`).

### UNI-2. Narrow charset fallback and BMP Unicode key decoding in `tui-terminal`

- **Call** Upgrade `TerminalStyle.write` to encode cluster-by-cluster when `charset.newEncoder().canEncode(text)` is false. **Owner** `tuiTerminal`.
  - Box-drawing fallback preserves existing `TableBorders` mappings (`'─'|'━'|'═' -> '-'`, `'│'|'┃'|'║' -> '|'`, corners/junctions -> `'+'`) and maps dashed scrollbar tracks distinctly (`'┆' -> ':'`, `'┄' -> '.'`).
  - Any other unencodable cluster falls back to `"?" * cluster.width.count`, preserving display column counts on `US_ASCII` and `Windows-1252`.
- **Call** Share one pure predicate `Unicode.isKeyChar(c: Char): Boolean` across `Tui.Screen.read()`, `Input.edit`, `Grid.edit`, and `Kit.palette`. **Owner** `tui` / `tuiTerminal`.
  - Accepts only standalone printable BMP base characters (`c >= ' '`, `PrintableCells.sanitize(c.toString)` produces one cluster equal to `c.toString` and not a control, surrogate, bidi control, `Cf`, `Extend`, `SpacingMark`, `Prepend`, Hangul `L`/`V`/`T`, or noncharacter).
  - Guarantees `Input` insert-then-backspace round-trip and prevents invisible controls from entering `Grid.Draft` or `Kit.Search`. Non-BMP typing remains out of scope until Milestone 2 widens `Key`.

### LAY-1. Constraint-based sizing, insets, grids and water-filling flex solver

- **Call** Express every layout parameter through dedicated domain types (zero raw `Int`s for weights, percentages or gaps). **Owner** `tui`.
- **Domain types (Plain type gate):**
  ```scala
  opaque type Weight = Int        // >= 1; Weight.one, Weight.parse(n): Either[String, Weight]
  opaque type Percent = Int       // 0..100; Percent.zero, Percent.full, Percent.parse(n): Either[String, Percent]

  enum Sizing[+D]:
    case Fixed(size: D)
    case Fill(weight: Weight = Weight.one)
    case Percent(value: tui.Percent)
    case Fit

  final case class Insets(
      top: Rows = Rows(0),
      right: Columns = Columns(0),
      bottom: Rows = Rows(0),
      left: Columns = Columns(0)
  )

  enum Justify:
    case Start, Center, End, SpaceBetween, SpaceAround, SpaceEvenly

  enum CrossAlign:
    case Stretch, Start, Center, End

  enum VerticalAlignment:
    case Top, Middle, Bottom
  ```
  - Gaps use `Columns` on horizontal APIs (`View.hstack(gap: Columns = Columns(0), ...)`, grid `columnGap: Columns`) and `Rows` on vertical APIs (`View.vstack(gap: Rows = Rows(0), ...)`, grid `rowGap: Rows`).
- **Backward compatibility & CrossAlign:**
  - Unspecified axes default to `Sizing.Fill(Weight.one)` (tracked internally as default vs explicit) so existing `View.row`, `View.column`, `View.text`, `View.grid` calls stay unchanged.
  - When a stack uses `CrossAlign != CrossAlign.Stretch`, children whose cross axis was not explicitly sized measure their intrinsic cross extent via `measure` (clamped to container cross extent) and align at `Start`, `Center`, or `End`.
  - `View.paragraph` and `View.richText` default to horizontal `Fill(1)` and vertical `Fit`.
- **Finite intrinsic measurement:** `View[+M]` carries `measure: (Viewport, Theme) => Viewport`. Measurement always receives a finite viewport and never invokes `layout` with unbounded sentinels (`Int.MaxValue`).
- **Safe water-filling flex solver (CSS Flexbox §9.7, `Long`/`BigInt` arithmetic):**
  1. `effectiveGap: Long = if n <= 1 then 0L else gap.toLong.min((total.toLong - n.toLong).max(0L) / (n - 1).toLong)` — guarantees every child can receive at least 1 cell when `total >= n`, avoiding decorative gap starvation.
  2. `avail: Long = (total.toLong - (n - 1).toLong * effectiveGap).max(0L)`.
  3. Non-fill children (`Fixed`, `Percent`, `Fit`) resolve to their target clamped to `[min, max.max(min)]` and bounded sequentially to remaining `avail`.
  4. Active `Fill(weight)` children share `free = (avail - nonFillSum).max(0L)`:
     - If `sum(min_i) > free` (overconstrained), allocate `free` proportionally to `min_i` (largest remainder) so `sum == free <= avail` without overflow.
     - Otherwise loop (at most `n` passes) using exact `BigInt` scaled fractions `free * w_i` vs `bound * totalWeight`: compute total discrepancy `sum(clamped_i * totalWeight - free * w_i)`. If `> 0`, freeze only `min` violators; if `< 0`, freeze only `max` violators; if `== 0`, freeze both. When no child violates bounds, round active shares by largest remainder so `sum == free`.
  5. Apply `Justify` offsets to leftover `avail - sum(allocated)`.
  6. `view.pad(insets)` uses `Long` inset sums (`left + right`, `top + bottom`) and collapses padding on an axis to zero whenever `insetsSum >= available` on a non-empty viewport, keeping focusable children reachable at `1x1`.
- **2-phase `View.grid`:**
  - Extended `View.Track[+D]` adds `Weighted(weight: Weight)`, `Percent(value: tui.Percent)`, and `Fit` alongside `Fixed(size: D)` and `Flex`.
  - Grid cells are placed in a `rows x cols` matrix with child sizing/min/max stripped on track axes (tracks override child extents). Phase 1 resolves `colWidths` once across all rows (using max measured cell width per `Track.Fit` column). Phase 2 resolves `rowHeights` once using `colWidths` (so wrapped paragraphs measure their height at their assigned column width).

### SCR-1. Immutable scroll state, proportional scrollbars and `Kit.scroll`

- **Call** Keep `ScrollState` strictly minimal (no cached stale content or viewport dimensions) and use distinct typed deltas and scrollbar dimensions. **Owner** `tui`.
- **Domain types & State modelling gate:**
  ```scala
  opaque type ColumnDelta = Int
  opaque type RowDelta = Int
  final case class ScrollDelta(x: ColumnDelta = ColumnDelta.zero, y: RowDelta = RowDelta.zero)

  final case class ScrollOffset(x: Columns = Columns(0), y: Rows = Rows(0))
  final case class ScrollState(offset: ScrollOffset = ScrollOffset())

  enum ScrollAxes:
    case Vertical, Horizontal, Both

  enum ScrollbarPolicy:
    case Auto, Always, Never

  opaque type TrackLength = Int   // >= 1
  opaque type ThumbOffset = Int   // >= 0
  opaque type ThumbLength = Int   // >= 1

  final case class ScrollbarMetrics private (
      track: TrackLength,
      start: ThumbOffset,
      size: ThumbLength
  )

  final case class ScrollbarTheme(
      trackVertical: BorderGlyph,
      thumbVertical: BorderGlyph,
      trackHorizontal: BorderGlyph,
      thumbHorizontal: BorderGlyph,
      corner: BorderGlyph,
      trackStyle: Style = Style.dim,
      thumbStyle: Style = Style.default
  )
  ```
  - `ScrollbarMetrics.vertical(track: Rows, content: Viewport, viewport: Viewport, offset: ScrollOffset): Option[ScrollbarMetrics]` and `.horizontal(track: Columns, ...)` return `None` when `track.count == 0`, guaranteeing `1 <= size <= track` and `0 <= start <= track - size`.
  - `ScrollbarTheme.unicode` uses `┆` (track V), `┃` (thumb V), `┄` (track H), `━` (thumb H), `' '` (corner) — all valid `BorderGlyph`s with distinct UTF-8 AND US-ASCII mono appearances (`:`/`|`, `.`/`-`). `ScrollbarTheme.ascii` uses `|`/`#`, `-`/`=`.
  - `Role` adds `ScrollbarTrack` and `ScrollbarThumb` (automatically decoded in `SkinSettings` as `scrollbar_track.*` and `scrollbar_thumb.*`).
- **Lifecycle, focus/routing contract and 3-pass reflow:**
  - Signature: `Kit.scroll[M](id: Id, state: ScrollState, axes: ScrollAxes = ScrollAxes.Vertical, scrollbars: ScrollbarPolicy = ScrollbarPolicy.Auto)(content: View[Nothing])(onScroll: ScrollState => M): View[M]`.
  - Owner: the application holds immutable `ScrollState` and updates it via `onScroll`. Because `content` is `View[Nothing]`, `Kit.scroll` owns `id` as a single focusable control with no off-screen child bindings or modal routing ambiguity.
  - Inactive axes always zero: `ScrollState.clamp(axes, content, viewport)` sets `x = Columns(0)` when `axes == Vertical` and `y = Rows(0)` when `axes == Horizontal`. Every transition clamps the current offset against `(axes, content, viewport)` before applying any delta.
  - Monotone 3-pass scrollbar lane resolution:
    ```mermaid
    flowchart LR
      Init["Init showV/showH from ScrollbarPolicy (only if perp >= 2)"] --> Measure["Measure content at inner viewport (if canH and measuredW > innerW, re-measure height at measuredW)"]
      Measure --> Update["Update nextV/nextH monotonically (false -> true only)"]
      Update -- "Changed (max 3 passes)" --> Measure
      Update -- "Fixed point" --> Render["Render content at resolved contentSize, clip at clamped offset, attach bars"]
    ```
    Because `(showV, showH)` transitions monotonically in `{false, true}^2`, at most 3 measure passes always reach the exact fixed point (handling `H bar -> V bar -> paragraph reflow` cascades). When `canH` is active and `measuredW > innerW`, re-measuring height at `measuredW` guarantees rendered height matches `contentSize.rows` with zero phantom blank rows. `Sizing.Percent` inside `Kit.scroll` resolves against the resolved content layout viewport.

### CTL-1. Existing control Unicode alignment rules

- **Call** Migrate every control from UTF-16 `.length`/`.take`/`.drop` to display `Columns` and `Grapheme` boundaries. **Owner** `tui`.
  - `Table`, `MenuView`, `Kit.tabs`, `Kit.palette`, `View.border`/`panel`/`overlay`: measure, pad, clip and drop strictly in display `Columns`.
  - `Document`: match case-insensitively across `Line` grapheme clusters so `locate` returns exact cluster-aligned `(start: Columns, width: Columns)` even under length-changing Unicode case folding (e.g. `'İ'`).
  - `Input`: step `Left`/`Right`/`Backspace`/`Delete` by `Grapheme` cluster; keep `caret: Columns` equal to display columns before cursor; pan `draw(width, theme)` in display columns.
  - `Grid` / `GridView`: drop trailing `Grapheme` cluster on `Backspace`, accept `Unicode.isKeyChar` on `Key.Text`, slice draft tails by display `Columns`, and render `'?'` (width 1) when `inner == 1` and the draft's trailing grapheme is `Wide`.

### GAL-1. Gallery extension

- **Call** Extend `Gallery.Sample` with `Sample.Layout` (key `8`) and `Sample.Scroll` (key `9`), keeping `Gallery.Screen` as one sum type where `Idle` prevents modal stacking. **Owner** `tuiDemo`.
  - `Example.Showcase(justify: Justify, wrap: Wrap, scroll: ScrollState)` — responsive multilingual dashboard (`東京基地`, `Estación Madrid`, `Résumé`, `🚀`, `e\u0301`) with weighted/percent/fit cards, `Insets`, `a` (cycle `Justify`) and `w` (cycle `Wrap`).
  - `Example.Scroller(scroll: ScrollState, axes: ScrollAxes, bars: ScrollbarPolicy)` — scrollable multilingual briefing and wide telemetry report with `a` (cycle `ScrollAxes`, calling `scroll.forAxes(nextAxes)` so inactive axes reset to zero), `b` (cycle `ScrollbarPolicy`), and scroll keys.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Terminal emulators disagree on obscure emoji or Ambiguous (`A`) width characters. | Follow Unicode `18.0.0` `EastAsianWidth=W|F`, default `Emoji_Presentation=Yes`, VS15/VS16, ZWJ, and RI pairs; treat Ambiguous (`A`) as width 1 (standard UTF-8 terminal convention, matching box drawing). Document this trade-off in the guide. |
| Real-PTY terminal smoke tests are not executed in GitHub Actions CI (`.github/workflows/ci.yml` has no PTY job). | Run deterministic JVM `TuiTest` (`DumbTerminal`) and `cucumber-scala` subprocess suites in CI on Linux/macOS/Windows, and run a local macOS PTY smoke check before landing. |
| Existing `ViewTest`, `ViewLaws`, `TreeTest` asserted `界` became `?`, and `GalleryTest` checked UTF-16 `.length`. | Update those assertions to test control-escape sanitization, Unicode width 2 for `界`, and display-column bounds (`line.width.count <= size.columns.count`). |
| `View.canvas` inside `Kit.scroll` has no intrinsic dimensions unless sized. | Provide `View.block(Block)` and `.width`/`.height` so callers supply finite content extents without sentinel sizes. |
| Appending `scrollbar: ScrollbarTheme = ScrollbarTheme.unicode` to `Theme` case class. | Added as the last defaulted parameter (pre-1.0 `early-semver`), preserving all existing call sites. |
