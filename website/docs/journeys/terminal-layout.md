# Unicode text, layout and scrolling

Compose multilingual terminal screens with grapheme-aware display widths,
style-preserving wrapping, constraint-based stacks and grids, and
general-purpose scroll containers with scrollbars.

Try examples **8** and **9** in the [component gallery](terminal-gallery.md)
to see responsive multilingual layouts and two-axis scrolling live.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --gallery
```

[![Multilingual layout preview showing Tokyo, Madrid and Rocket badges, wrapped CJK and accented text, and aligned metrics cards.](./img/tui-layout.png)](./img/tui-layout.png "Open full-size screenshot")

## Unicode cells, wrapping and truncation

`PrintableCells` segments Unicode `18.0.0` grapheme clusters and measures
display width in terminal `Columns` (`1` or `2` per cluster) identically on
JVM, Scala.js and Scala Native. Terminal control sequences, bidirectional
override controls, invisible format hazards, unpaired surrogates and
boundary-merging fragments become `?`, so adjacent styled spans never corrupt
borders or shift following columns.

```scala
import moonrockz.lander.tui.*

val badge = Line.plain("東京基地 ", Tone.Heading) ++ Line.plain("Cafe\u0301 🚀", Tone.Active)
val width: Columns = badge.width // Columns(16)
val wrapped: Vector[Line] = badge.wrap(Columns(10), Wrap.Word)
val short: Line = badge.truncate(Columns(10), Overflow.Ellipsis())
val centered: Line = Line.plain("東京").align(Columns(8), Alignment.Center)
```

- `Line.clip`, `Line.drop` and `Line.pad` operate in display columns. Dropping
  into the middle of a wide glyph emits one space so overlays and horizontal
  scroll never shift trailing columns.
- `Ellipsis.parse` validates custom truncation markers (non-empty, safe
  printable text, `1` to `8` display columns). When the column budget is
  narrower than the marker, `Line.truncate` clips the text without appending
  the marker.
- `View.paragraph` and `View.richText` split explicit line breaks and wrap
  within their assigned width while preserving span styles. Single-line
  `Line.plain` and `View.text` keep replacing embedded newlines with `?`.
- On narrow output charsets such as `US_ASCII` or `Windows-1252`, the JVM
  driver replaces each unencodable cluster with `?` repeated for its display
  width, maps box-drawing glyphs to ASCII, and keeps dashed scrollbar tracks
  (`:`, `.`) distinct from thumbs (`|`, `-`).

## Constrained stacks and grids

`View.hstack` and `View.vstack` support typed `Columns` / `Rows` gaps,
`Justify` main-axis distribution, `CrossAlign` cross-axis alignment, `Insets`
padding, and weighted, percentage, fixed or intrinsic-fit sizing with minimum
and maximum bounds.

```scala
import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.*

val p35 = Percent.parse(35).fold(sys.error, identity)
val screen: View[Nothing] = View.vstack(gap = Rows(1))(
  View.hstack(gap = Columns(1), justify = Justify.SpaceBetween)(
    View.text("東京基地", Tone.Heading).fitWidth,
    View.text("🚀 LIVE", Tone.Success).fitWidth
  ),
  View.hstack(gap = Columns(1))(
    View.paragraph("Uplink nominal across 東京基地 and Estación Madrid.")
      .pad(Insets.symmetric(horizontal = Columns(1)))
      .border("Briefing")
      .fillWidth(Weight.two)
      .minWidth(Columns(18)),
    View.text("Ready").align(Alignment.Center, VerticalAlignment.Middle)
      .border("Status")
      .percentWidth(p35)
      .minWidth(Columns(12))
  )
)
```

- Weighted siblings resolve bounds with water-filling: clamped siblings freeze
  at their `min` or `max` limit while unconstrained siblings share the exact
  leftover space.
- `View.gridWith` resolves `Track.Fit`, `Track.Weighted`, `Track.Percent`,
  `Track.Fixed` and `Track.Flex` in two phases so fit columns align across
  every row and wrapped rows measure at their assigned column width.
- On tiny viewports, decorative padding and gaps collapse before starving
  focusable child controls.

## Scroll composed views with scrollbars

Store an immutable `ScrollState` in your application state and pass any
composed `View[Nothing]` into `Kit.scroll`.

```scala
import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.*

val scrollable = App[ScrollState, ScrollState](
  initial = ScrollState(),
  update = (_, next) => Action.Continue(next),
  view = state =>
    Kit.scroll(
      id = Id("feed"),
      state = state,
      axes = ScrollAxes.Both,
      scrollbars = ScrollbarPolicy.Auto
    )(screen)(identity),
  finished = _ => true,
  summary = _ => Block.line("Scrolled summary")
)
```

[![Scrollable telemetry preview showing multilingual station table, pinned axis header, and proportional vertical and horizontal scrollbars.](./img/tui-scroll.png)](./img/tui-scroll.png "Open full-size screenshot")

- `ScrollState` keeps only non-negative `ScrollOffset(x, y)` and clamps live
  against measured content and inner viewport bounds on every resize and key
  press (`Up`/`Down`/`Left`/`Right`, `j`/`k`/`h`/`l`, `PageUp`/`PageDown`,
  `Home`/`End`, `g`/`G`). Switching `ScrollAxes` resets inactive axes to zero.
- `ScrollbarPolicy.Auto` converges in up to three measurement passes so
  paragraphs reflow cleanly when a scrollbar column is reserved, and hides
  scrollbars on `1`-cell viewports so content remains visible.
- Customize scrollbar appearance with `ScrollbarTheme.unicode` (default),
  `ScrollbarTheme.ascii`, or the `scrollbar_track.*` and `scrollbar_thumb.*`
  [skin roles](terminal-skins.md).

## Platform coverage and trade-offs

- **Cross-platform core (`moon-lander-tui`):** Pure Scala 3 with zero runtime
  dependencies; Unicode tables, wrapping, layout and scrolling run identically
  on JVM, Scala.js and Scala Native.
- **Width convention:** Follows Unicode `18.0.0` `EastAsianWidth` (`W`/`F`)
  and `Emoji_Presentation`, with Ambiguous (`A`) characters treated as width 1
  to match standard UTF-8 terminals and box-drawing borders. Multi-consonant
  Indic conjunct merging (UAX #29 GB9c) is excluded so every cluster has
  single- or double-column width.
- **Single-key input boundary:** `Key.Text(Char)` accepts standalone printable
  BMP characters (`Unicode.isKeyChar`) and ignores combining marks, controls
  and non-BMP input. Full modifier chords, supplementary key input, bracketed
  paste and interactive focusable children inside scroll containers are
  planned for the next interaction milestone.
