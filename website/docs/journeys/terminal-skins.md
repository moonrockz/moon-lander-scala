import Tabs from '@theme/Tabs';
import TabItem from '@theme/TabItem';

# Skin a two-pane terminal app

A skin controls which cells show focus, which rows carry marks and how the
app fills empty space. The same styles work in a file browser, a build queue
or a pair of deployment lists. This guide uses the APIs in this checkout.

## Try the file browser

From the repository root, run the first two commands in a terminal. Quit
with **q**, then run the last command to try a different palette.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --panes
mise exec -- java @target/tui.args --panes --theme-file modules/tui-demo/harbor.toml
```

The example uses two in-memory listings. It never opens, copies or deletes
the displayed files. Only an explicit theme path is read.

1. Press **Tab** to move to the artifacts pane. The active panel has a star in its title bar.
2. Press **Down**, then **Space** to mark `test.log`. Move the cursor off it and back.
3. Press **Enter** to inspect the file. **Esc** closes the dialog and restores the cursor.
4. Narrow the terminal. The info column disappears first. In compact mode,
   one pane fills the view and **Tab** still reaches the other one.

Compare the same selection after step 2. Both skins use `>` for the
cursor and `+` for the mark. Look at the active frame and the row for `test.log`.

<Tabs>
<TabItem value="midnight" label="Midnight">

[![Midnight uses blue panes, a cyan frame around the artifacts pane and a yellow highlight on test.log.](./img/tui-midnight.png)](./img/tui-midnight.png "Open full-size screenshot")

</TabItem>
<TabItem value="harbor" label="Harbor">

[![Harbor uses navy panes with rounded borders, a teal frame around the artifacts pane and a gold highlight on test.log.](./img/tui-harbor.png)](./img/tui-harbor.png "Open full-size screenshot")

</TabItem>
</Tabs>

Press **m** or **F9** to open the [keyboard menus](terminal-menus.md). **File** acts on the current pane. **Pane** moves focus.

Try `--no-color` to check monochrome cues. `--plain` prints a summary on
stderr. `--machine` suppresses the UI and diagnostics. Add `--theme midnight`
to the [review workspace](terminal-workspaces.md) to use the same skin on
a different app. The file browser defaults to `midnight`. Other examples
keep their previous defaults.

## Choose the scope

Use `theme = Theme.midnight` on an `App` or `.withTheme(theme)` on a single
view. The following example builds a reusable task list. The caller supplies
the marked jobs independently of the picker, so a refresh or focus change
can keep the same marks.

```scala
import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}

val night = Theme.midnight
  .updated(Role.FocusTitle, Style.fg(Ink.Black).bg(Ink.Green))
  .updated(Role.MarkedCursor, Style.fg(Ink.Black).bg(Ink.Yellow).bold)
  .copy(borders = TableBorders.rounded)

type Jobs = Picker[String, String]
enum Msg:
  case Move(next: Jobs)
  case Inspect(job: String)

def tasks(jobs: Jobs, marked: Set[String]): View[Msg] =
  val list = Kit.list[String, String, Msg](
    Id("queue"), jobs, job => if marked(job) then Mark.Marked else Mark.Clear
  )(job => Line.plain(job), Msg.Move.apply, Msg.Inspect.apply)
  val status = View.text(s" ${marked.size} marked").surface(Role.Status)
  View.column(list.panel("Queue"), status).withTheme(night)

val queue = tasks(Picker(Vector("build", "test"))(identity, identity), Set("test"))
```

`surface` fills the entire rectangle assigned by the parent, including the
remaining columns of short lines and any empty rows. It preserves the
view's fixed size. For example, the status line above stays one row high.
An inner surface, explicit cell color or scoped theme can override the
inherited color. Use `theme.style(Role.Status)` to resolve a style when
drawing a custom control.

The list draws the item's styles, then the active or inactive cursor, then
the mark, then the matching combined role. Each layer can change one
attribute and inherit the others. A grid uses its own mark set. Selectable
tables and grids use the cursor roles on data cells, with
[`TableTheme.selectedRow`](terminal-themes.md) taking final precedence.
The table's border and separator policy remains independent of the panel.

## Supply a user skin

Copy `modules/tui-demo/harbor.toml` or start with these overrides. Missing
settings keep the base palette. A skin alone keeps the rounded frame and
index of the `--table` report. To choose a different report layout, include a
[`[tui.table]` section](terminal-themes.md#load-user-preferences).

```toml
[tui.skin]
borders = "rounded"

[tui.skin.panel]
background = "#11243A"

[tui.skin.marked_cursor]
foreground = "black"
background = "#FFD875"
bold = true

[tui.skin.inactive_cursor]
underline = false
```

| Section under `tui.skin` | Where it appears |
| --- | --- |
| `normal`, `heading`, `active`, `success`, `failure`, `hint` | Semantic text tones |
| `panel`, `frame`, `title`, `focus_frame`, `focus_title` | Pane background, lines and titles |
| `cursor`, `inactive_cursor` | Current row with and without keyboard focus |
| `marked`, `marked_cursor`, `marked_inactive_cursor` | Marked rows and their cursor combinations |
| `dialog`, `dialog_frame`, `dialog_title`, `dialog_action` | Confirmation surface and controls |
| `input`, `caret` | Editable draft and insertion point |
| `menu`, `menu_selected`, `status` | Tab strip, selected tab and application status surface |
| `menu_popup`, `menu_disabled`, `menu_separator` | Dropdown background, disabled commands and separators |
| `hotkey`, `caption` | Key and action text in the hint strip |

`foreground` and `background` accept `#RRGGBB` or black, red, green,
yellow, blue, magenta, cyan and white. Use booleans for `bold`, `dim`,
`italic`, `underline`, `reverse` and `strike`. Set `borders` to `basic`,
`light`, `rounded` or `heavy`. Applications can supply their own checked
`TableBorders` in Scala.

The pure decoder accepts relative keys, for example
`Theme.fromSettings(Map("cursor.background" -> "cyan"), Theme.midnight)`.
It returns an `Either[String, Theme]`. The JVM demo accepts UTF-8 TOML files up to 1 MiB. It rejects
unknown roles, invalid colors and incorrect value types with exit status 2.
It sanitizes any diagnostic before printing it. This is Moon Lander's own
format. It does not read Midnight Commander INI files.

## Check monochrome and platform behavior

Lists use `>` for the active cursor, `*` for the inactive cursor and `+`
for a mark. At widths of one or two columns, `}` and `#` mean a marked
active and inactive cursor respectively. At one column only the cue fits.

The portable renderer works on JVM, Scala.js and Scala Native. The interactive
JLine driver runs on the JVM. Terminals control the actual palette and
attribute support. Choose `basic` for ASCII frames. Application text keeps
the existing printable ASCII policy. See [terminal support](terminal-progress.md#output-and-portability)
for color preferences and fallback behavior.
