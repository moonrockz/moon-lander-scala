# Compose a terminal application

Try the [component gallery](terminal-gallery.md) to see the controls respond to your keyboard and compare themes.
Add [keyboard menus](terminal-menus.md) to give operators a list of available commands.

The design draws on [RUIn in Blood](https://github.com/anomalyco/blood/tree/dev/pkg/tui).
An `App[S, M]` describes how messages change state and how state becomes
a screen. The same program runs in memory and in the JVM terminal.
Here is a complete counter with two buttons.

```scala
import moonrockz.lander.tui.{Columns, Rows, Viewport, View as Block}
import moonrockz.lander.tui.app.*

enum Msg:
  case Increment, Quit

val counter = App[Int, Msg](
  initial = 0,
  update = (count, message) => message match
    case Msg.Increment => Action.Continue(count + 1)
    case Msg.Quit => Action.Exit(count)
  ,
  view = count => View.column(
    View.text(s"Count $count"),
    Kit.button(Id("add"), "Add", Msg.Increment),
    Kit.button(Id("quit"), "Quit", Msg.Quit)
  ),
  finished = _ => true,
  summary = count => Block.line(s"Count $count")
)

val start = TestApp(counter, Viewport(Columns(40), Rows(8)))
val added = start.press(Key.Enter).resize(Viewport(Columns(16), Rows(3)))
val ready = added.press(Key.Tab)
val end = ready.press(Key.Enter)
```

`added.text` contains `Count 1`, `ready.focus` is `Some(Id("quit"))` and
`end.stopped` is true. Try `start.send(Msg.Increment)` to inject a background
message. Each operation returns a new value, so tests can reuse any earlier
step. Use `snapshot.frame` to inspect styled lines and `snapshot.diff` to
check which rows changed.

## Connect the JVM driver

Add the following to the same source file to run the counter as a Kyo effect.
Use the [JVM launch settings](terminal-progress.md#output-and-portability)
to enable keyboard input.

```scala
import kyo.{Async, <}
import moonrockz.lander.tui.Tui

def run: Int < Async = Tui.runApp(counter)(None)
```

This counter has no background work, so `finished` always returns true.
An unattended run can immediately summarize the initial count. An interactive
run still accepts input until exit. For a live dashboard, supply a quick
`Option[M] < Async` poll and derive completion from your task states. The
[toolchain fixture](terminal-progress.md#try-the-toolchain-fixture) uses a scoped
Kyo fiber and channel. The driver serializes keyboard and background
messages, and returns the final state on exit.

## Layout and focus

- `app.View[M]` composes controls. The import above names the flat
  `tui.View` type `Block` for summaries and custom drawing. Use
  `ProgressView.widget` to embed the existing build list in a larger view.
- `View.row` and `View.column` reserve fixed widths or heights and share
  remaining space evenly. Use `View.responsive` to change the layout for
  the available space. Add a titled `.border` or center a modal with
  `.overlay`. The driver redraws changed rows and clears removed rows.
  It repaints the whole screen on entry and resize.
- `Kit.table` and `Kit.tree` keep the selected row visible. Use distinct
  values for selection. `Kit.log` follows the tail at offset `Rows(0)`.
  `Kit.progress` counts successful and failed outcomes. Store selection,
  expanded nodes, log offset and palette search in your state.
- Give each control a stable `Id`. Focus follows that ID across updates
  and falls back to the first visible target. Duplicate IDs in the active
  scope disable those controls and appear in `TestApp.conflicts`. A focused
  control handles keys before application shortcuts. `Kit.dialog` and
  `Kit.palette` isolate input, including unhandled keys. Interrupt and EOF
  always stop the application.

Press **/** in the [toolchain demo](terminal-progress.md#try-the-toolchain-fixture)
to see how a palette takes focus. Press **Esc** to return to the same tool.

[![The Commands palette floats above the tool list with Toggle inspection selected, followed by Task grid and Quit demo.](./img/tui-commands.png)](./img/tui-commands.png "Open full-size screenshot")

[Style a table](terminal-themes.md) with a shared application theme,
a panel override or a style computed from each row.

[Render a tree](terminal-trees.md) to show dependencies with styled
details, custom connectors and optional keyboard navigation.

[Build a keyboard workspace](terminal-workspaces.md) for focusable panes, tabs,
searchable lists, input prompts and a scrollable patch preview.

## Choose a control

For a list of build steps, a table can send selection and activation messages
without an editor. Keep the selected key in your application state. This
example uses the imports above, a fixed first column and gives the runner the remaining width.

```scala
case class Step(name: String, runner: String)

enum StepMsg:
  case Select(step: Step)
  case Inspect(step: Step)

def stepList(steps: Vector[Step], selected: Step): View[StepMsg] =
  Kit.table(
    Id("steps"), steps, selected,
    Vector(
      Kit.Column[Step]("Step", _.name, Some(Columns(16))),
      Kit.Column[Step]("Runner", _.runner)
    )
  )(StepMsg.Select.apply, StepMsg.Inspect.apply)
```

Up and Down emit `Select`. Update the selection before rendering the next
frame. Enter emits `Inspect` for the selected step. For cell navigation,
sorting and validated edits, [build a data grid](terminal-grids.md).
