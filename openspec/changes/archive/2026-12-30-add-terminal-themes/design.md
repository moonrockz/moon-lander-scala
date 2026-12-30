# Theme resolution

## Decisions

- **Call**. Pass an immutable Theme through layout, with explicit subtree overrides. Resolve semantic tones and compose table body, alternating row, typed cell and selection styles before diffing. Later colors win, attributes accumulate. Encode only in the JVM host. Keep the existing dashboard geometry by default.
- **Call**. Use a public TableTheme with optional TableBorders, separate top/header/row/bottom rules, padding, optional zero-based index and separator policy. Presets are ordinary values. Share row framing between standalone Table, Kit.table and Kit.grid. Keep grid field widths, draft, marking and sorting independent of decoration. Drop decoration when cramped to keep active content and edit feedback visible.
- **Call**. Keep application text ASCII-sanitized. Admit only printable ASCII and box drawing through a checked glyph constructor. Map unsupported box characters to ASCII at the host. Assume box characters occupy one column. Honor plain, machine and monochrome policies independently.
- **Call**. Decode named preset overrides from settings with bounded padding, checked RGB and explicit errors. Let apps supply their own preset map. The demo adapts the existing TOML parser and reads an explicitly requested file before starting the terminal.

## Review and API

The independent review by theme_review found ambiguous diagnostic routing and lost content under the selection marker. Give the first data cell priority over markers. Index and stripe by absolute position in the current order, including when scrolled. Resolve styles in immutable TextRun values for structural comparison. Invalid options and files exit nonzero with a sanitized single-line stderr message, suppressed in machine mode. Test hostile keys through a subprocess.

Use Theme, Style, TableTheme, TableBorders and Table[A] values. TableTheme.fromSettings accepts a map of relative keys and a map of named presets, returning Either[String, TableTheme]. Support preset, padding (0 through 8), show_index (true or false), separators (none, header or every) and role-specific foreground/background (#RRGGBB) and boolean attributes. Reject unknown fields and malformed values.

## Representation and cost

- **Call**. Keep the new API in the pure model. The immutable products are `Style(foreground: Option[Ink], background: Option[Ink], modifiers: Map[Attribute, Emphasis])`, `Theme`, `TableTheme`, `TableBorders`, `BorderRule` and `Table[A]`. Opaque `Rgb24`, `CellPadding` and `BorderGlyph` admit only checked values. `Emphasis.On` and `Emphasis.Off` allow explicit overrides. Missing attributes inherit. Role-based styles compose before the driver sees a span.
- **Call**. `Table.render(Viewport, Theme): View` measures all rows for flexible fields. `Kit.table` shares remaining width instead and locates selection by equality. The grid keeps its existing cursor and model. Only visible rows allocate spans, proportional to the visible cells and separators. Compare complete immutable lines on redraw. Theme values have no lifecycle or global state.
- **Call**. The existing driver owns all session transitions and cleanup. The one-shot `Tui.printReport(output: Output, color: Color, fallback: Columns)(render: Columns => View): Unit < Sync` probes size without opening a session and uses the same encoding and output policy. No new backend contract. Verify with portable rendering laws, JVM encoding tests, process scenarios and a local terminal probe.
