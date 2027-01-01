## ADDED Requirements

### Requirement: R31 Grapheme-aware Unicode cells
When application text contains printable Unicode characters, the library SHALL segment grapheme clusters using pinned Unicode 18.0.0 tables, measure display width in terminal columns (1 or 2 per cluster), preserve cluster boundaries across concatenation, slicing and padding, and replace controls, bidi overrides, format hazards, unpaired surrogates and boundary-unsafe code points with `?`.

#### Scenario: JLayout.unicode R31 Wide glyphs and combining marks
- **WHEN** a line mixes ASCII, wide CJK glyphs, combining accents, emoji clusters and terminal escapes
- **THEN** control escapes become `?`, printable clusters keep their terminal display width, adjacent spans never merge clusters across boundaries, and odd-column clipping or dropping never splits a cluster or shifts later columns

#### Scenario: JLayout.unicode R31 Narrow charset fallback
- **WHEN** the JVM terminal prints Unicode text, borders or scrollbars to a stream whose charset cannot encode them
- **THEN** each unencodable cluster falls back to ASCII cells of the same display column width without emitting control escapes and scrollbar track and thumb stay visually distinct

### Requirement: R32 Width-aware text wrapping and truncation
When text is wrapped or truncated, the library SHALL break lines by word or grapheme boundaries within the target column width, preserve span styles across line breaks, and apply checked overflow markers without exceeding the assigned width.

#### Scenario: JLayout.wrap R32 Styled multilingual paragraph
- **WHEN** a styled line or multiline paragraph with wide glyphs and long tokens wraps to a narrow column budget
- **THEN** every output line fits within the column budget, terminates even at width one, and preserves each span's style across breaks

#### Scenario: JLayout.wrap R32 Ellipsis truncation
- **WHEN** a line exceeds its column budget under an ellipsis overflow policy
- **THEN** the rendered line ends with the ellipsis in the last kept span's style within the budget, or clips the line text cleanly when the budget is narrower than the ellipsis

### Requirement: R33 Constrained flex and grid layout
When composing views in stacks or grids, the layout SHALL support fixed, percentage, intrinsic-fit and weighted-fill sizing, minimum and maximum bounds, padding insets, gaps, main-axis justification and cross-axis alignment while keeping every rendered frame inside the viewport.

#### Scenario: JLayout.compose R33 Water-filling bounds
- **WHEN** weighted sibling views declare minimum or maximum bounds, including simultaneous min/max violations or overconstrained minimums
- **THEN** the layout resolves bounded shares cleanly and keeps total allocation within the viewport without overflow

#### Scenario: JLayout.compose R33 Spacing yields on tiny viewports
- **WHEN** padding insets or gaps would leave zero cells for children on a non-empty viewport
- **THEN** decorative spacing yields so focusable child controls stay visible and bounded

### Requirement: R34 General-purpose scrolling and scrollbars
When a display view is placed inside a scroll container, the container SHALL measure finite intrinsic dimensions, clamp active scroll offsets, zero inactive axes, clip composed content to the inner viewport, draw proportional scrollbars according to policy, and handle keyboard scroll commands.

#### Scenario: JLayout.scroll R34 Two-axis scrolling and resize clamping
- **WHEN** the operator scrolls a composite multilingual view vertically or horizontally, cycles scroll axes and resizes the terminal
- **THEN** active offsets clamp to current content bounds, inactive axes reset to zero, scrollbar thumbs track viewport position and rendered frames fit the viewport

#### Scenario: JLayout.scroll R34 Auto scrollbar reflow
- **WHEN** an auto-scrollbar container holds wrapped paragraphs and wide rows that trigger one or both scrollbars
- **THEN** scrollbar lane reservation converges to a fixed point so every reflowed line fits the inner width and remains reachable

### Requirement: R35 Unicode-safe existing controls
While rendering or editing multilingual data in tables, trees, documents, inputs, grids, tabs, menus, panels and overlays, existing controls SHALL measure and clip by display columns and accept only standalone printable BMP characters for single-key editing stepped by grapheme cluster.

#### Scenario: JLayout.unicode R35 Multilingual table, overlay and input
- **WHEN** a table renders wide CJK cells, a panel frames a Unicode title, an overlay covers half a wide cell, a document highlights a match, and an input edits wide text
- **THEN** column borders remain aligned, the split wide cell becomes a space, search highlights exact display columns, and cursor editing steps by grapheme cluster while rejecting control or combining keys

### Requirement: R36 Multilingual layout and scrolling gallery examples
When running the component gallery, the demo SHALL include interactive layout and scroll examples with multilingual fixtures that stay reachable and bounded across resizes, print escape-free catalogue output in plain mode, and remain silent in machine mode.

#### Scenario: JLayout.explore R36 Interactive gallery previews
- **WHEN** a developer opens the layout or scroll preview, cycles wrapping, justification, scroll axes or scrollbar policies and resizes to one cell
- **THEN** focus stays on the preview, every line stays within display column bounds, and plain or machine output honors output mode
