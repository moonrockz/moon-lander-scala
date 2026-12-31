# Build a keyboard workspace

Compose a list, a scrollable preview and an activity log with the same
[application and headless driver](terminal-apps.md) used by the other controls.
The workspace APIs are available in this checkout. The 0.1.0 artifacts predate them.

## Try the review fixture

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --workspace
```

Run the second command in a terminal. The example uses four invented files
and in-memory patches. No repository is opened and no commands are run.
Press `/`, type `readme`, then press Enter to apply the filter. Press Enter
again to open the preview. Press Space to request staging.

[![The simulated README.md patch is visible behind a confirmation dialog. The status line still shows 0 staged.](./img/tui-stage.png)](./img/tui-stage.png "Open full-size screenshot")

Press Enter to confirm. The status line changes to `1 staged`.
Press `1` and `]` to inspect the staged list. Quit and restart to reset it.

| Keys | Result |
| --- | --- |
| Tab / Shift-Tab | Cycle panes in either direction |
| `1` / `2` / `3` | Focus changes, activity or preview |
| `z` | Toggle zoom on the current pane |
| `+` / `-` | Adjust the sidebar width in split mode |
| Up / Down or `k` / `j` | Move the selection or scroll activity |
| Page Up / Page Down, Home / End | Move a page or to an endpoint in the list or patch |
| `[` / `]` | Change file tabs or jump between preview hunks |
| Left / Right or `h` / `l` | Pan along the selected preview line |
| `/` | Filter file names, or search patch text from the preview |
| `n` / `N` | Wrap to the next or previous matching line |
| Space | Propose staging or unstaging the selected file |
| Enter / Esc | Submit or cancel a prompt, confirm or dismiss a dialog |
| `?` | Open scrollable shortcut help. Esc closes it |
| `q` | Quit while browsing |

In a prompt use Left, Right, Home, End, Backspace and Delete to edit.
Ctrl-A and Ctrl-E move to the ends. Ctrl-U clears the prefix and Ctrl-K
clears the suffix. Submit an empty filter to see every file again.

## Compose a list and preview

This example can also browse job logs. The application chooses when to
replace the document and which events change focus.

```scala
import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}

case class Job(name: String, output: Vector[Line])
type Jobs = Picker[Job, String]
case class State(jobs: Jobs, doc: Document)

enum Msg:
  case Pick(jobs: Jobs)
  case Read(doc: Document)
  case Inspect, Quit

val jobs = Picker(Vector(
  Job("build", Vector(Line.plain("Compiled", Tone.Success))),
  Job("test", Vector(Line.plain("Test failed", Tone.Failure)))
))(_.name, _.name)

def select(rows: Jobs): State =
  State(rows, Document(rows.current.toVector.flatMap(_.output)))

val preview = Id("output")
val quit = Shortcut(Key.Text('q'), "quit", Msg.Quit)
val app = App[State, Msg](
  select(jobs),
  (s, message) => message match
    case Msg.Pick(next) => Action.Continue(select(next))
    case Msg.Read(doc) => Action.Continue(s.copy(doc = doc))
    case Msg.Inspect => Action.Focus(s, preview)
    case Msg.Quit => Action.Exit(s)
  ,
  s =>
    val list = Kit.list[Job, String, Msg](Id("jobs"), s.jobs)(
      job => Line.plain(job.name), Msg.Pick.apply, _ => Msg.Inspect
    )
    val output = Kit.viewer(preview, s.doc)(Msg.Read.apply)
    Workspace(Vector(list.panel("Jobs")), output.panel("Output"))
      .shortcuts(quit).withHints()
  ,
  _ => true,
  s => Block(s.doc.lines)
)

val start = TestApp(app, Viewport(Columns(80), Rows(12)))
val opened = start.press(Key.Down).press(Key.Enter)
val compact = opened.resize(Viewport(Columns(26), Rows(6)))
assert(compact.focus.contains(preview))
assert(compact.text.contains("Test failed"))
```

Pass the same app to `Tui.runApp` on the JVM. Use `Event.Message` or
`TestApp.send` for background changes. For a live service, supply a nonblocking
poll and a completion predicate as in [the app guide](terminal-apps.md).

## Focus and layout

- `Workspace` stacks side panes beside a main pane. It reserves at least 16
  columns for the sidebar and 24 for the main view. Below 44 columns, below
  three rows per side pane, or in `Workspace.Mode.Zoom`, only the selected
  pane is painted. Tab and direct focus still reach the others. Give each
  pane a focusable control and stable, unique IDs.
- `.panel(title)` marks active borders with a star even in monochrome.
  `Action.Focus(next, id)` changes focus after updating the view. Missing or
  duplicate IDs fall back to the first available unique control. Closing
  an overlay restores the previous layer's target, including after a resize.
- `Kit.tabs(id, pages, selected)(label, change, body)` mounts only the
  selected page. The ID gives static pages a focus target. Reuse the same
  control ID across interactive pages. The focused control gets first use
  of the bracket keys, so keep hunk navigation and tabs in separate panes.
- `.shortcuts(...)` adds fallback actions to focused controls. Local keys win,
  followed by the innermost shortcuts and finally the app shortcut.
  `.withHints(...)` shows scoped shortcuts followed by any supplied global
  hints, deduplicated by key. Use `Kit.hints` for a standalone strip.
  Global hints do not install handlers. Modals isolate unhandled keys.

## Model changes and text

`Picker(rows)(key, label)` excludes all duplicate keys before filtering.
`replace` preserves selection by key when possible. `filter` matches a
case-insensitive substring. A missing selection falls back to the first
match. An empty result has no activation. A `Kit.input` draft belongs to
the caller until submission, so cancellation can leave the model untouched.

`Document(lines, sections)` takes styled lines and zero-based `Rows`
marking section starts. `Document.patch` recognizes common unified diff
prefixes for display. It does not validate or apply patches. Use
`doc.find(query)` to locate and underline the first occurrence per matching
line. Navigation wraps by line. The cursor and horizontal offset are
independent of terminal I/O. Arbitrary input text follows the existing
printable ASCII cell policy.

Use `--workspace --plain` for a summary on stderr or `--workspace --machine`
for silence. CI and redirection use plain output automatically.
See [terminal support](terminal-progress.md) for platform limits.
The shared controls run on JVM, Scala.js and Scala Native. The interactive
JLine host runs on the JVM. It supports keyboard input, including unreserved
Ctrl letters, and ignores unsupported CSI modifiers. Ctrl-C and EOF always
exit. Existing exhaustive matches on `Key` or `Action` need to cover the new
navigation, Ctrl and focus cases.
