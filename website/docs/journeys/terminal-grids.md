# Build a terminal grid

Use `View.grid` to align panels across rows and columns. Use `Kit.grid`
inside a panel when the user needs to work with individual cells. For
simple row selection and activation, [use a table](terminal-apps.md#choose-a-control).

Use [table themes](terminal-themes.md) to customize the data grid's borders,
header, index and selection. Dashboard tracks keep their assigned sizes.

## Try the task grid

[Launch the toolchain demo](terminal-progress.md#try-the-toolchain-fixture)
in an interactive terminal.

Press **g**, then **Space** to mark Compile. Press **Right** to reach
Priority, then **s** to sort. Press **e**, **Backspace**, **9**, **Enter**.
Compile moves to the end of the sorted list with its mark intact. Enter
outside the editor opens the related tool. The task plan stays in memory
until the demo exits. It never runs a task.

[![Compile is still marked with a star at the bottom of the sorted grid. Brackets surround the new priority of 9.](./img/tui-grid.png)](./img/tui-grid.png "Open full-size screenshot")

| Key | In the grid |
| --- | --- |
| Arrows or **h/j/k/l** | Move between cells. The window follows on both axes. |
| **Space** | Toggle the current row's mark. Multiple rows can be marked. |
| **s** | Sort by the current field. Press again to reverse. |
| **+** / **-** | Widen or narrow the current field by one cell. |
| **e** | Edit Priority (1 through 9) or Note. Typing appends, Backspace deletes. |
| **Enter** / **Esc** while editing | Save or discard the draft. Validation errors leave it open. |
| **g** / **Esc** while browsing | Return to the dashboard. |

## Compose a responsive dashboard

This example places an editable list and a selection count side by side,
with a second row for keyboard hints. On a narrow screen the count and
its hint collapse together.

```scala
import moonrockz.lander.tui.{Columns, Rows, Viewport, View as Block}
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.app.View.Track.*

case class Task(name: String, note: String)
type Plan = Grid[Task, String]

val initialPlan = Grid(
  Vector(Task("Build", "Compile sources"), Task("Test", "Run suites")),
  (task: Task) => task.name
)(
  Grid.Field[Task]("Task", _.name, Columns(10)),
  Grid.Field[Task]("Note", _.note, Columns(24))
    .editable((task, text) => Right(task.copy(note = text)))
).freeze(Columns(1))

enum PlanMsg:
  case Changed(plan: Plan)
  case Open(task: Task)

def dashboard(plan: Plan): View[PlanMsg] = View.responsive { size =>
  val side = if size.columns.count >= 52 then Columns(16) else Columns(0)
  View.grid(
    columns = Vector(Flex, Fixed(side)),
    rows = Vector(Flex, Fixed(Rows(1)))
  )(
    Kit.grid(Id("tasks"), plan)(PlanMsg.Changed.apply, PlanMsg.Open.apply),
    View.text(s"${plan.marked.size} marked"),
    View.text("Space mark   e edit"),
    View.text("s sort")
  )
}

val program = App[Plan, PlanMsg](
  initialPlan,
  (plan, msg) => msg match
    case PlanMsg.Changed(next) => Action.Continue(next)
    case PlanMsg.Open(_) => Action.Exit(plan)
  ,
  dashboard,
  _ => true,
  plan => Block.line(s"${plan.marked.size} marked")
)
val marked = TestApp(program, Viewport(Columns(60), Rows(6))).press(Key.Text(' '))
```

The example starts headless. `marked.state.marked` now contains
`"Build"`. Try editing its note and checking that the task stays marked.

```scala
val editing = marked.press(Key.Right).press(Key.Text('e'))
val saved = editing.press(Key.Text('!')).press(Key.Enter)
val note = saved.state.current.map(_.note) // Some("Compile sources!")
val stillMarked = saved.state.marked.contains("Build") // true
```

Enter in the editor commits the draft. Enter while browsing sends `Open`, which exits this sample.
The [application guide](terminal-apps.md#connect-the-jvm-driver) shows
how to run the same program interactively with `Tui.runApp(program)(None)`.

## Size the layout

Tracks override the children's own size hints. Fixed tracks reserve space
first. Flexible tracks divide what remains, with spare cells going to
earlier tracks. Supply children left to right, then top to bottom. Missing
cells stay blank and extra children are ignored.

## Refresh data and validate edits

The data grid uses stable keys. `plan.current` returns the active row,
`plan.column` its zero-based field index, and `plan.marked` the marked keys.
Use `plan.replace(rows)` to refresh the data. The first occurrence of a
duplicate key wins. Removed rows lose their marks and any pending edit.
An edit applies to the latest row with that key. A writer can return
`Left(reason)` to keep the draft open. Changing the key is rejected.

To reject empty notes, change the writer in the example to use a validated
field. The error appears in the grid and the user can correct the draft.

```scala
val requiredNote = Grid.Field[Task]("Note", _.note, Columns(24))
  .editable { (task, text) =>
    if text.trim.isEmpty then Left("Enter a note")
    else Right(task.copy(note = text))
  }
```

## Sort and scroll

Fields sort by displayed text unless you provide a typed order. For
example, `.sortBy(_.note.length)` sorts by the length of a task's note.
Widths include the two brackets around the active cell and have a four-cell minimum before clipping. `.freeze(Columns(1))`
pins the first field while there is room. The active cell takes priority
on tiny screens. If an editor is clipped to zero size, it retains its
draft and blocks shortcuts until it is visible again.

The grid targets in-memory batches. It sorts the full data set and formats
the visible rows for display. The caller decides how to persist edits.
