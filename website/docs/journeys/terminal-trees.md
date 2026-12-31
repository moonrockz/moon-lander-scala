# Render a terminal tree

Use `Tree[A]` to present nested work in a report or a selectable control.
You supply an ordered tree of values and decide how each value should look.
The portable renderer works on JVM, Scala.js and Scala Native.

## Try the plan

From the repository root, run the JVM demo. It prints a simulated package
plan once on stderr without reading keys, opening a full-screen session,
provisioning tools or executing tasks.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --tree
```

[![The server package branches into compilation, a nested web bundle and server sources. Cyan brackets identify the build targets.](./img/tui-tree.png)](./img/tui-tree.png "Open full-size screenshot")

Use `--tree --plain` to keep the connectors and drop the colors.

```text
server:package [linux, x64]
└── server:compile [native, release]
    ├── web:bundle
    │   ├── web:compile [js, release]
    │   ├── web:assets
    │   └── project:version
    └── server:sources
```

Add `--ascii` for ASCII connectors. Redirection and CI disable styling automatically.
Where the charset of stderr has no box characters, the driver writes ASCII in
their place. Java uses the code page of the machine for redirected output, so
this is what you get on many Windows machines. Pass `-Dstderr.encoding=UTF-8`
to `java` to keep the box characters.
`--no-color` and a nonempty `NO_COLOR` also disable styling.
`--tree --machine` writes nothing to either stream.

## Build a report

Keep domain data in the nodes. The projection adds an optional detail line,
which can contain several independently styled spans. The renderer supplies
a single space between the name and details.

```scala
import moonrockz.lander.tui.{View as Block, *}

case class Task(name: String, target: Option[String] = None)

val bundle = Task("web:bundle")
val compile = Task("web:compile", Some("js, release"))
val assets = Task("web:assets")
val plan = Tree.branch(bundle)(Tree.leaf(compile), Tree.leaf(assets))

def describe(task: Task): Tree.Label =
  Tree.Label(task.name, task.target.map { target =>
    Line.styled(s"[$target]", Style.fg(Ink.Cyan))
  })

val size = Viewport(Columns(60), Rows(10))
val frame: Block = plan.render(size)(describe)
val text: String = frame.text
```

For children that are already in a vector, use `Tree(value, children)`.
An empty vector makes a leaf. The renderer visits nodes in preorder and
stops formatting when it reaches the height limit. Each connector uses four
columns. On narrow screens it drops the outermost levels first and keeps
at least one cell for a nonempty name. Details clip at the right edge.

## Show a shared prerequisite

Your application traverses the dependency graph, handles cycles and decides
when to show a reference. A repeated value appears again in full unless you
explicitly supply a reference label. The renderer never computes task counts.

```scala
val version = Tree.leaf(Tree.Label("project:version"))
val reuse = Tree.leaf(Tree.Label.reference("project:version"))
val packagePlan = Tree.branch(Tree.Label("package"))(
  Tree.branch(Tree.Label("web"))(version),
  Tree.branch(Tree.Label("server"))(reuse)
)
val shared = packagePlan.render(size)(identity)
```

```text
package
├── web
│   └── project:version
└── server
    └── -> project:version
```

The arrow is a visual cue. It disappears when there are fewer than four
columns for the label. Applications can also project a domain-specific
reference into `Tree.Label.reference` in their own `describe` function.

## Customize connectors

The default `TreeTheme.unicode` and `TreeTheme.ascii` are ordinary values.
Copy either to change the fork, last-child elbow, vertical continuation,
horizontal stroke or connector style. `BorderGlyph.parse` accepts printable
ASCII and single box-drawing characters. Use ASCII when the terminal displays
box drawing at double width.

```scala
val connectors = TreeTheme.ascii.copy(style = Style.dim.fg(Ink.Blue))
val theme = Theme.dark.copy(tree = connectors)
val ascii = plan.render(size, theme)(describe)
```

The JVM driver's `Tui.printReport` returns a Kyo effect. It supplies the
available width and follows the [output policy](terminal-progress.md#output-and-portability).

```scala
val printPlan = Tui.printReport() { width =>
  plan.render(Viewport(width, Rows(20)), theme)(describe)
}
```

## Add optional interaction

Use the same tree and projection with `Kit.styledTree` inside an
[application](terminal-apps.md). The caller owns the selection and the set
of expanded values. Give separately selectable occurrences distinct values,
even when their displayed names match. Up and Down select visible rows.
Left collapses a branch, Right expands it and Enter toggles it.

```scala
import moonrockz.lander.tui.app.{Id, Kit, View}

enum Msg:
  case Select(task: Task)
  case Toggle(task: Task)

def panel(selected: Task, expanded: Set[Task]): View[Msg] =
  Kit.styledTree(Id("plan"), Vector(plan), expanded, selected)(
    describe, Msg.Select.apply, Msg.Toggle.apply
  ).withTheme(theme)
```

`Kit.tree` still accepts a simple `A => String` label function and
`Kit.Node` is an alias for `Tree`. Controls collect the expanded rows for
navigation and scrolling. Use a report when no keyboard input is needed.
