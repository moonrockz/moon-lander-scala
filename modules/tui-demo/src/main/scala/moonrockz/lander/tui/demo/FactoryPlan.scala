package moonrockz.lander.tui.demo

import moonrockz.lander.tui.*

/** A display fixture only. The application chooses every occurrence and its order. */
private object FactoryPlan:
  private def task(name: String, target: String): Tree.Label =
    Tree.Label(name, Some(Line.styled(target, Style.fg(Ink.Cyan))))

  private val plan = Tree.branch(task("server:package", "[linux, x64]"))(
    Tree.branch(task("server:compile", "[native, release]"))(
      Tree.branch(Tree.Label("web:bundle"))(
        Tree.leaf(task("web:compile", "[js, release]")),
        Tree.leaf(Tree.Label("web:assets")),
        Tree.leaf(Tree.Label("project:version"))
      ),
      Tree.leaf(Tree.Label("server:sources"))
    )
  )

  def render(width: Columns, connectors: TreeTheme): View =
    plan.render(Viewport(width, Rows(Int.MaxValue)), Theme.dark.copy(tree = connectors))(identity)
end FactoryPlan
