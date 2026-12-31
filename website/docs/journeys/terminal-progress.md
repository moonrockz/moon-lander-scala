# Watch tasks in a terminal

Use the optional `moon-lander-tui` library to track a small batch of work on
JVM, Scala.js or Scala Native. Add `moon-lander-tui-terminal` for the JVM
driver. The driver brings in the portable library, Kyo and JLine. Existing
Moon-Lander applications can keep their current dependencies.

## Try the toolchain fixture

Run these commands from the repository root. Starting Java outside sbt
gives the demo its own terminal.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args
```

The fixture checks a simulated cache, resolves Scala and reports a
deliberate checksum failure for sbt. It never probes or installs tools.
The simulated failure is data and the demo exits successfully.

Press **Down** twice to select sbt. The activity log shows why it failed.
The progress bar counts all three tools, including the failed one.
Select the screenshot to open it at full size.

[![The dashboard shows Java and Scala done, sbt selected with a checksum mismatch, and 3/3 complete.](./img/tui-progress.png)](./img/tui-progress.png "Open full-size screenshot")

| Key | Action |
| --- | --- |
| ↓ / ↑ or **j** / **k** | Move between tools or scroll the focused log. |
| **Enter** on a tool | Toggle inspection. Wide screens keep the table alongside the details. |
| **Tab** / **Shift-Tab** | Change focus when the activity log is visible (14 or more rows). |
| **g** | Open the [editable task plan](terminal-grids.md#try-the-task-grid). Press **g** again to return. |
| **/** | Search commands. Type `q`, then press **Enter** to open the quit dialog. |
| **Esc** | Close the current dialog, palette or inspection. |
| **q** on the dashboard | Quit immediately. **Ctrl-C** works anywhere. |

Run `mise exec -- java @target/tui.args --plain` for a single report on stderr.

```text
Toolchain resolution
[done] java 25 (temurin)
[done] scala 3.9.0 (coursier)
[failed] sbt 2.1.2 (mise) - checksum mismatch
```

Run `mise exec -- java @target/tui.args --machine` to consume the same
events silently. This leaves both standard output streams available to
the caller. To check this in a script, capture the Java process separately
from the sbt build, which prints its own logs.

## Use the same controls for a build

Choose keys with stable value equality. The board keeps the first occurrence
of each key and starts with the first key selected. Test your rendering
without opening a terminal.

```scala
import moonrockz.lander.tui.*

enum Task:
  case Compile, Test

val tasks = Board.start(Task.Compile, Task.Test)
val build = ProgressView[Task](
  "Build",
  _.toString,
  task => View.line(s"Task $task") ++ View.line("Runner local", Tone.Hint)
)

val running = tasks.update(Update(Task.Compile, Status.Running("compiling sources")))
val tests = running.update(Update(Task.Compile, Status.Done))
  .update(Update(Task.Test, Status.Failed("exit 1")))
  .navigate(Navigation.Next)
  .navigate(Navigation.ToggleDetails)

val preview = build.render(tests, Viewport(Columns(32), Rows(8))).text
```

Each task can move from queued to running, report further activity and
finish with `Done` or `Failed(reason)`. It can also finish directly from
queued. Unknown keys, attempts to requeue and reports after completion
have no effect. Start a fresh board for a retry.

On the JVM, pass a quick poll from your task runner. For example, adapt
a queue of `Update[Task]` values to the following function.

```scala
import kyo.*

def watch(poll: => Option[Update[Task]] < Async): Board[Task] < Async =
  Tui.run(tasks, build)(poll)
```

The driver polls once per interactive turn. `None` means temporarily idle.
Return promptly so the driver can read keys and notice resizes. Send a
final outcome for every key, including skipped or cancelled work represented
as a failure with a reason. Otherwise an unattended run will keep waiting.
Once all items finish, polling stops. Interactive users can keep inspecting
the results. Quitting returns the current board. The caller owns task
execution and decides whether to stop work after an early return.

## Output and portability

- `Output.Auto` uses a JLine JNI system terminal when all three standard
  streams are terminals, the terminal has a usable width and `TERM` is a
  supported ANSI family such as xterm, screen or tmux. `CI` in the environment,
  a pipe, a dumb terminal or missing native support selects a plain report.
- `Output.Plain` (demo `--plain`) waits for completion without reading keys
  and prints the summary once. `Output.Machine` (demo `--machine`) suppresses
  the UI entirely. Both leave stdout available for the application's payload.
- `Color.Auto` respects a nonempty `NO_COLOR`. `Color.Never` (demo
  `--no-color`) and `Color.Always` override automatic color in interactive
  mode only. Monochrome interaction still uses cursor controls.
- Narrow layouts clip lines and keep the selection visible. The fixture
  hides version and provider columns first. The compact progress list
  shortens status labels to initials. The renderer replaces controls and non-ASCII
  characters in application text with `?`. [Table themes](terminal-themes.md)
  also support checked box-drawing characters for borders. Full Unicode width
  handling, mouse input and scrolling long detail text are outside this slice.
- The live adapter targets POSIX terminals. It uses a scoped alternate
  screen, disables signal processing for Ctrl-C and restores the native
  settings after closing JLine, including on Kyo interruption and failure.
  Give one session exclusive use of the terminal. Forced process death can
  prevent cleanup. The launch file enables native access on the pinned JDK.
  When embedding on JDK 25, pass `--enable-native-access=ALL-UNNAMED`
  for a classpath application. Without native access the driver stays plain.
  Live terminal checks ran on macOS. Linux terminal behavior and Windows
  consoles remain unverified. JS and Native consumers can use the pure
  renderer and provide their own I/O.

## Next steps

[Compose an application](terminal-apps.md) to handle custom messages
and keyboard focus, or [build a grid](terminal-grids.md) to edit a task plan.
