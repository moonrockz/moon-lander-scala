# Style terminal tables

Use the same table for a one-shot report and a selectable list. A theme
controls the borders, spacing and emphasis. Your data stays typed, so a
column can highlight a failed task using its exit code.

See [Skin a two-pane terminal app](terminal-skins.md) for application-wide colors, panel borders, selection, marks, dialogs and keyboard hints.

## Try a theme

From the repository root, prepare the demo once. The first Java command
prints a report. The second opens the interactive dashboard with the
example TOML theme. Press **g** to see the same theme on the editable task
grid. Press **q** to quit.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --table --theme rounded
mise exec -- java @target/tui.args --theme-file modules/tui-demo/moonrockz.toml
```

The report uses the final simulated results. It never installs a tool.

```text
╭───┬───────┬─────────┬──────────┬────────────────────────────╮
│ # │ Tool  │ Version │ Provider │ Status                     │
├───┼───────┼─────────┼──────────┼────────────────────────────┤
│ 0 │ java  │ 25      │ temurin  │ done                       │
│ 1 │ scala │ 3.9.0   │ coursier │ done                       │
│ 2 │ sbt   │ 2.1.2   │ mise     │ failed - checksum mismatch │
╰───┴───────┴─────────┴──────────┴────────────────────────────╯
```

In the interactive dashboard, press **Down** twice. The selected row
changes color, but the failure stays red and the index stays visible.

[![The Moonrockz table theme shows numbered rows with rounded borders and a cyan header. The selected sbt row has a red checksum error.](./img/tui-table.png)](./img/tui-table.png "Open full-size screenshot")

## Build a report

The Scala examples build on each other. The portable library works on
JVM, Scala.js and Scala Native. Only the call to `Tui.printReport` needs
the JVM driver.

```scala
import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{Id, Kit, View}

case class Job(name: String, exit: Int)
val jobs = Vector(Job("compile", 0), Job("test", 12))

val report = Table(jobs, Vector(
  Table.Column[Job]("Task", _.name),
  Table.column[Job, Int]("Exit", _.exit)(_.toString)
    .style(code => if code == 0 then Style.fg(Ink.Green) else Style.bold.fg(Ink.Red))
    .align(Alignment.Right)
))

val project = TableTheme.rounded.copy(
  header = Style.bold.fg(Ink.Cyan),
  alternateRow = Style.bg(Ink.Black),
  selectedRow = Style.bg(Ink.Blue),
  separators = Separators.EveryRow
)
val theme = Theme.dark.copy(table = project, failure = Style.bold.fg(Ink.Magenta))
val frame: Block = report.render(Viewport(Columns(60), Rows(10)), theme)
val plain: String = frame.text
```

`Table.Column.style` receives the entire row. The `Table.column` projection
above gives the callback an `Int` even though the cell displays text.
Use `Alignment.Left`, `Center` or `Right`. Standalone reports measure all
rows for unspecified widths. Set `width = Some(Columns(16))` to fix a
field's content width. The viewport bounds the result.

On the JVM, run this Kyo effect to write the report once on stderr.
It leaves stdin alone and never enters the alternate screen.

```scala
val printJobs = Tui.printReport() { width =>
  report.render(Viewport(width, Rows(20)), theme)
}
```

## Choose the scope

Set `theme = theme` on your [App](terminal-apps.md) to change the whole
screen. Wrap a panel with `View.withTheme` to change that subtree. A
table's own `report.withTheme(TableTheme.basic)` takes priority over
the surrounding table settings.

```scala
enum Msg:
  case Select(job: Job)
  case Inspect(job: Job)

def jobPanel(selected: Job): View[Msg] =
  View.withTheme(theme) {
    View.column(
      View.text("Results", Tone.Heading),
      Kit.table(Id("jobs"), report, selected)(Msg.Select.apply, Msg.Inspect.apply)
    )
  }
```

Selectable tables divide unassigned width among flexible columns and draw
the visible window. The [editable grid](terminal-grids.md) uses the same
theme with its own column widths. Use `Grid.Field.style` to style a field
from its row. Each stripe and zero-based index follows the row's position
in the current sort order and remains stable while scrolling. At small
sizes the renderer reduces decoration to keep data visible.

- Semantic tones include normal, heading, active, success, failure and hint.
  Use `View.styled` or `Line.styled` for explicit styles.
- Data cells combine the normal style, table body, odd-row overlay, active
  emphasis, cell style and finally selected-row style. Later colors win.
  Use `Style.default.set(Attribute.Bold, Emphasis.Off)` on a style value to remove
  inherited bold. Other attributes include dim, italic, underline, reverse and strike.
- Use `Ink` for the eight basic colors. `Ink.hex("#161B22")` returns an
  `Either[String, Ink]`. The host sends RGB directly. Actual color and
  attribute support depend on the terminal.

## Define borders and presets

`minimal` has no frame. `basic` uses ASCII, and `compact` removes its
padding. `rounded` and `heavy` use box drawing and show the index.
These are ordinary values. For example, change the middle rule without
affecting the header, then register the result under an application name.

```scala
val custom = BorderGlyph.parse('*').map { star =>
  val rule = BorderRule(star, star, star, star)
  project.copy(borders = Some(TableBorders.rounded.copy(row = rule)))
}
val settings = Map("preset" -> "tasks", "header.foreground" -> "#00D7FF")
val configured = custom.flatMap { tasks =>
  TableTheme.fromSettings(settings, TableTheme.presets.updated("tasks", tasks))
}
```

A `TableBorders` value supplies top, header, row and bottom rules and a
vertical glyph. Each rule has a left edge, fill, junction and right edge.
`BorderGlyph.parse` accepts printable ASCII and U+2500 through U+257F.
The renderer assumes these occupy one cell. Choose `basic` if a font or
locale displays them double-width. The JVM driver substitutes ASCII for
unencodable borders. Application text still replaces controls and non-ASCII
characters with `?`.

## Load user preferences

The demo reads an explicit `--theme-file PATH` using Moon Lander's
`TomlFormat`. Try editing a copy of `modules/tui-demo/moonrockz.toml`.

```toml
[tui.table]
preset = "rounded"
padding = 1
show_index = true
separators = "header"

[tui.table.header]
foreground = "#00D7FF"
bold = true

[tui.table.border]
foreground = "#6B7280"
dim = false
```

Use padding from 0 through 8 cells on each side and choose `none`,
`header` or `every` for separators. Rules require a frame. Style sections
are `header`, `border`, `body`, `index`, `alternate_row` and `selected_row`.
Each accepts `foreground` and `background` as #RRGGBB strings and boolean
attributes. The demo adds the `moonrockz` preset to the five library values.
The portable decoder accepts relative keys and strings, so applications
can choose their own configuration format.

The demo exits with status 2 on invalid settings and writes one sanitized
diagnostic to stderr. `--machine` suppresses both reports and diagnostics.
Redirected output, CI and `--plain` omit styling. `NO_COLOR=1` or
`--no-color` disables styling while preserving borders. See the
[output and portability guide](terminal-progress.md#output-and-portability)
for native access and terminal requirements.
