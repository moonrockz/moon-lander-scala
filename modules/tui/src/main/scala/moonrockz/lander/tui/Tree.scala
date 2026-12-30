package moonrockz.lander.tui

/** One four-column connector per level. The space following each arm is implicit. */
final case class TreeTheme(
    fork: BorderGlyph,
    last: BorderGlyph,
    vertical: BorderGlyph,
    horizontal: BorderGlyph,
    style: Style = Style.dim
)

object TreeTheme:
  private def glyph(c: Char): BorderGlyph = BorderGlyph.parse(c).fold(sys.error, identity)
  val unicode: TreeTheme = TreeTheme(glyph('├'), glyph('└'), glyph('│'), glyph('─'))
  val ascii: TreeTheme = TreeTheme(glyph('+'), glyph('\\'), glyph('|'), glyph('-'))

/** An ordered occurrence supplied by the caller. Sharing a value never collapses a report. */
final case class Tree[+A](value: A, children: Vector[Tree[A]] = Vector.empty):
  def render(size: Viewport, theme: Theme = Theme.dark)(describe: A => Tree.Label): View =
    if size.columns.count == 0 then View.empty
    else
      val lines = Tree.walk(Vector(this), _ => true).take(size.rows.count).map { row =>
        row.draw(describe(row.node.value), size.columns, theme, Tone.Normal)
      }
      View(lines.toVector)

object Tree:
  def leaf[A](value: A): Tree[A] = Tree(value)
  def branch[A](value: A)(first: Tree[A], rest: Tree[A]*): Tree[A] =
    Tree(value, first +: rest.toVector)

  enum Kind:
    case Ordinary, Reference

  /** The optional detail line keeps its own spans when the label is selected or clipped. */
  final case class Label(text: String, details: Option[Line] = None, kind: Kind = Kind.Ordinary)

  object Label:
    def reference(text: String, details: Option[Line] = None): Label =
      Label(text, details, Kind.Reference)

  private[tui] enum Edge:
    case Fork, Last

  /** The nearest edge comes first. Descendants share their parent's path. */
  final private[tui] case class Row[A](node: Tree[A], path: List[Edge]):
    def draw(label: Label, width: Columns, theme: Theme, tone: Tone): Line =
      val tree = theme.tree
      val style = theme.normal ++ tree.style
      val arrow = if label.kind == Kind.Reference && width.count >= 4 then "-> " else ""
      val levels = (width.count - arrow.length - 1).max(0) / 4
      val prefix = path.take(levels) match
        case Nil => Line.plain("")
        case edge :: ancestors =>
          val elbow = if edge == Edge.Last then tree.last else tree.fork
          val arm =
            Line.border(elbow, style) ++ Line.border(tree.horizontal, style, Columns(2)) ++ Line
              .plain(" ")
          ancestors.foldLeft(arm) { (out, ancestor) =>
            val segment = ancestor match
              case Edge.Fork => Line.border(tree.vertical, style) ++ Line.plain("   ")
              case Edge.Last => Line.plain("    ")
            segment ++ out
          }
      val title = prefix ++ Line.plain(arrow + label.text, tone)
      val full = label.details.fold(title)(details => title ++ Line.plain(" ") ++ details)
      full.clip(width).resolve(theme)
    end draw
  end Row

  /** A pending sibling group has no parent for roots. An empty parent path identifies children of a
    * root, which still need their own elbow.
    */
  final private case class Pending[A](
      next: Tree[A],
      rest: Vector[Tree[A]],
      parent: Option[List[Edge]]
  )

  private[tui] def walk[A](roots: Vector[Tree[A]], expanded: A => Boolean): Iterator[Row[A]] =
    type Stack = List[Pending[A]]
    def push(nodes: Vector[Tree[A]], parent: Option[List[Edge]], stack: Stack): Stack =
      nodes.headOption.fold(stack)(node => Pending(node, nodes.tail, parent) :: stack)

    Iterator.unfold(push(roots, None, Nil)) {
      case Nil => None
      case Pending(node, siblings, parent) :: stack =>
        val edge = if siblings.isEmpty then Edge.Last else Edge.Fork
        val path = parent.fold(List.empty[Edge])(edge :: _)
        val later = push(siblings, parent, stack)
        val todo = if node.children.nonEmpty && expanded(node.value) then
          push(node.children, Some(path), later)
        else later
        Some(Row(node, path) -> todo)
    }
  end walk
end Tree
