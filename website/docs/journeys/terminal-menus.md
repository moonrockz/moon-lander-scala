import Tabs from '@theme/Tabs';
import TabItem from '@theme/TabItem';

# Add a keyboard menu

The two-pane [skin example](terminal-skins.md) includes a **File** menu
and a **Pane** menu. Run it from this checkout in a terminal.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --panes
```

Press **Tab** to move to the artifacts pane, then **m** or **F9** to open
**File**. Press **Down** twice to reach **Selection**. Press **Enter** to
open the submenu. Switch tabs below to compare the two steps.

<Tabs>
<TabItem value="menu" label="File">

[![The File menu highlights Selection. A right arrow indicates a submenu.](./img/tui-menu.png)](./img/tui-menu.png "Open full-size screenshot")

</TabItem>
<TabItem value="selection" label="Selection">

[![The Selection submenu highlights Mark all. Clear marks is disabled because no files are marked.](./img/tui-selection.png)](./img/tui-selection.png "Open full-size screenshot")

</TabItem>
</Tabs>

Press **Enter** to choose **Mark all**. Only the artifacts pane changes.
Open the menu again to see the checked **Mark** item. Try **Pane** to move to the other side.
Press **q** while browsing to quit. All the files are simulated.

| Key while open | Action |
| --- | --- |
| Up / Down | Wrap between enabled entries, skipping separators and disabled commands |
| Home / End | Select the first or last enabled entry |
| Enter | Invoke the selected command or open its submenu |
| Right | Open a branch, otherwise move to the next group at the root |
| Left | Return to the parent or move to the previous group at the root |
| `[` / `]` | Switch groups from any depth |
| Esc | Go back one level or dismiss the root |
| F9 | Close the whole menu |

A submenu takes the place of its parent in the dropdown. Going back restores
the parent's selection. Empty or fully disabled menus still accept Esc.
Unhandled keys, including application shortcuts, stay inside the menu.
Ctrl-C and EOF still stop the application.

## Build a menu from typed commands

Use `MenuBar` for the closed strip and keep a `MenuBar.Open` in your app
state while navigating. The application chooses the opening key and what
happens after a command runs. Here, a job dashboard offers a check item,
a submenu and an unavailable command.

```scala
import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}
import moonrockz.lander.tui.app.Menu.Item.*

enum JobAction:
  case Toggle, Reset

enum Screen:
  case Browse
  case Choosing(session: MenuBar.Open[JobAction])

case class Model(mark: Mark, screen: Screen = Screen.Browse)

enum Msg:
  case Show, Close
  case Move(session: MenuBar.Open[JobAction])
  case Run(action: JobAction)

def commands(mark: Mark): MenuBar[JobAction] =
  MenuBar(Menu("Jobs", Vector(
    Check("Pin", mark, JobAction.Toggle),
    Separator,
    Branch(Menu("Options", Vector(Command("Reset", JobAction.Reset)))),
    Disabled("Publish")
  )))

def update(s: Model, msg: Msg): Action[Model] =
  val next = msg match
    case Msg.Show => s.copy(screen = Screen.Choosing(commands(s.mark).open))
    case Msg.Move(menu) => s.copy(screen = Screen.Choosing(menu))
    case Msg.Close => s.copy(screen = Screen.Browse)
    case Msg.Run(JobAction.Toggle) =>
      Model(if s.mark == Mark.Clear then Mark.Marked else Mark.Clear)
    case Msg.Run(JobAction.Reset) => Model(Mark.Clear)
  Action.Continue(next)

def draw(s: Model): View[Msg] =
  val body = View.text(s"Build: ${s.mark}")
  s.screen match
    case Screen.Browse => Kit.menuBar(commands(s.mark))(body)
    case Screen.Choosing(menu) =>
      Kit.menuBar(Id("jobs-menu"), menu)(
        Msg.Move.apply, Msg.Run.apply, Msg.Close
      )(body)

val app = App[Model, Msg](
  Model(Mark.Clear), update, draw, _ => true, s => Block.line(s.mark.toString),
  (_, key) => Option.when(key == Key.Text('m') || key == Key.F9)(Msg.Show),
  Theme.midnight
)
@main def verifyMenu(): Unit =
  val start = TestApp(app, Viewport(Columns(36), Rows(8)))
  val opened = start.press(Key.Text('m'))
  assert(opened.press(Key.Enter).state == Model(Mark.Marked))
  assert(opened.press(Key.Escape).snapshot == start.snapshot)
```

Each bar has at least one group. The closed strip takes no focus. Use a
focused view's `.shortcuts` to open a menu for that view, as the pane demo
does, or an application shortcut as above. The open menu takes modal focus.
After dismissal, the previous control regains focus if it is still present.
Use `Action.Focus` to deliberately move to a different control.

A session captures the commands and check marks available when it opens.
The check item displays the supplied `Mark`. Its command updates your model.
If background data changes the meaning or availability of commands, dismiss
or rebuild the session. Validate any consequential action when handling it.

## Styling and narrow terminals

The strip follows the active group horizontally, and the dropdown scrolls
vertically to keep its selection visible. At one row only the popup is shown.
At one column only the cursor cue fits. Brackets around the active group,
a leading `>` on the current row and `[x]` on a checked item also work in
monochrome.

Configure [skin roles](terminal-skins.md) for the heading strip (`menu`),
current heading and item (`menu_selected`), dropdown (`menu_popup`),
unavailable rows (`menu_disabled`) and frame and rules (`menu_separator`).
The dropdown uses the theme's checked border glyphs.

The portable menu works with `TestApp` on JVM, Scala.js and Scala Native.
The interactive JVM host recognizes F9 as CSI `20~`. Use **m** in the
demo if the terminal intercepts F9. Exhaustive matches on `Key` must cover
`Key.F9`. The control uses keyboard input only.
