package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

private[app] enum Routing:
  case Normal
  case Modal(below: Routing)

  def depth: Int = this match
    case Normal => 0
    case Modal(below) => 1 + below.depth

  def over(base: Routing): Routing = this match
    case Normal | Modal(Normal) => Modal(base)
    case Modal(below) => Modal(below.over(base))

final private[app] case class Binding[+M](
    id: Id,
    local: Key => Option[M],
    keys: Vector[Shortcut[M]] = Vector.empty
):
  def handle(key: Key): Option[M] = local(key).orElse(keys.find(_.key == key).map(_.message))

/** A covered layer remembers which panel to paint but cannot show an active control. */
final private[app] case class Drawing(layers: Vector[Option[Id]], focus: Focus):
  def pane: Option[Id] = layers.lastOption.flatten
  def active: Option[Id] = if focus == Focus.Active then pane else None
  def background(routing: Routing): Drawing =
    Drawing(layers.take(routing.depth + 1), Focus.Inactive)

/** Draw only after the runtime has resolved focus against visible controls. */
final private[app] case class Layout[+M](
    bindings: Vector[Binding[M]],
    draw: Drawing => Block,
    routing: Routing = Routing.Normal
):
  lazy val conflicts: Set[Id] = bindings
    .groupBy(_.id)
    .collect {
      case (key, matches) if matches.size > 1 => key
    }
    .toSet
  lazy val targets: Vector[Binding[M]] = bindings.filterNot(b => conflicts(b.id))

/** A declarative subtree. The parent reserves fixed extents first, then divides leftover cells. */
final class View[+M] private[app] (
    private[app] val layout: (Viewport, Theme) => Layout[M],
    private[app] val fixedWidth: Option[Columns] = None,
    private[app] val fixedHeight: Option[Rows] = None
):
  def width(value: Columns): View[M] = new View(layout, Some(value), fixedHeight)
  def height(value: Rows): View[M] = new View(layout, fixedWidth, Some(value))

  def withTheme(theme: Theme): View[M] = new View(
    (size, _) =>
      val child = layout(size, theme)
      child.copy(draw = focus => child.draw(focus).resolve(theme))
    ,
    fixedWidth,
    fixedHeight
  )

  /** Paint the entire assigned rectangle. Inner backgrounds and explicit colors win. */
  def surface(role: Role): View[M] = new View(
    (size, theme) =>
      val local = theme.copy(normal = theme.style(role))
      val child = layout(size, local)
      child.copy(draw = focus =>
        val lines = child.draw(focus).lines
        Block(Vector.tabulate(size.rows.count) { row =>
          lines
            .lift(row)
            .getOrElse(Line.plain(""))
            .pad(size.columns)
            .resolve(local)
            .mapStyle(span => local.normal ++ span.style)
        }))
    ,
    fixedWidth,
    fixedHeight
  )

  private[app] def decorated(role: Role): View[M] = new View(
    (size, theme) =>
      if theme.roles.contains(role) then surface(role).layout(size, theme)
      else layout(size, theme),
    fixedWidth,
    fixedHeight
  )

  /** A modal owns all routing, including unhandled keys and empty viewports. */
  def modal: View[M] =
    new View(
      (size, theme) =>
        val child = layout(size, theme)
        child.copy(routing = child.routing.over(Routing.Normal))
      ,
      fixedWidth,
      fixedHeight
    )

  /** Center a modal within the available space, retaining styled cells outside its rectangle. */
  def overlay[N >: M](top: View[N], limit: Viewport): View[N] =
    overlayAt(top, limit, None)

  private[app] def overlayAt[N >: M](
      top: View[N],
      limit: Viewport,
      anchor: Option[(Columns, Rows)]
  ): View[N] = new View(
    (size, theme) =>
      val width = size.columns.count.min(limit.columns.count)
      val height = size.rows.count.min(limit.rows.count)
      val x =
        anchor.fold((size.columns.count - width) / 2)(_._1.count.min(size.columns.count - width))
      val y = anchor.fold((size.rows.count - height) / 2)(_._2.count.min(size.rows.count - height))
      val base = layout(size, theme)
      val above = top.layout(Viewport(Columns(width), Rows(height)), theme)
      above.copy(
        routing = above.routing.over(base.routing),
        draw = focus =>
          val below = base.draw(focus.background(base.routing)).lines
          val lines = above.draw(focus).lines
          Block(Vector.tabulate(below.size.max(y + height)) { index =>
            val line = below.lift(index).getOrElse(Line.plain(""))
            if index < y || index >= y + height then line
            else
              val middle = lines.lift(index - y).getOrElse(Line.plain("")).pad(Columns(width))
              line.pad(Columns(x)) ++ middle ++ line.drop(Columns(x + width))
          })
      )
    ,
    fixedWidth,
    fixedHeight
  )

  /** Handle keys left unclaimed by the focused child, before app shortcuts. */
  def shortcuts[N >: M](keys: Shortcut[N]*): View[N] = new View(
    (size, theme) =>
      val child = layout(size, theme)
      if child.routing != Routing.Normal then child
      else
        child.copy(bindings = child.bindings.map { binding =>
          binding.copy(keys = binding.keys ++ keys)
        })
    ,
    fixedWidth,
    fixedHeight
  )

  /** Reserve the last row for shortcuts on the focused control followed by application hints. */
  def withHints(global: Shortcut[?]*): View[M] = new View((size, theme) =>
    if size.rows.count < 2 then layout(size, theme)
    else
      val rows = size.rows.count - 1
      val child = layout(size.copy(rows = Rows(rows)), theme)
      child.copy(draw = focus =>
        val local = child.targets.find(b => focus.active.contains(b.id)).toVector.flatMap(_.keys)
        val keys = if child.routing == Routing.Normal then local ++ global else local
        val line = Shortcut.row(keys, theme, size.columns)
        Block(child.draw(focus).lines.padTo(rows, Line.plain("")) :+ line))
  )

  /** Mark the active panel even when color is disabled. */
  def panel(title: String): View[M] = frame(title, View.Frame.Panel).decorated(Role.Panel)

  private[app] def dialogFrame(title: String): View[M] =
    frame(title, View.Frame.Dialog).decorated(Role.Dialog)

  /** Collapse the border when it would leave no content cells. */
  def border(title: String): View[M] = frame(title, View.Frame.Border)

  private def frame(title: String, kind: View.Frame): View[M] = new View(
    (size, theme) =>
      val width = size.columns.count
      val height = size.rows.count
      if width < 3 || height < 3 then layout(size, theme)
      else
        val inner = Viewport(Columns(width - 2), Rows(height - 2))
        val child = layout(inner, theme)
        child.copy(draw = focus =>
          val body = child.draw(focus).lines
          val hot =
            kind == View.Frame.Panel && focus.active.exists(id => child.targets.exists(_.id == id))
          val dialog = kind == View.Frame.Dialog
          val rule =
            if dialog then Role.DialogFrame else if hot then Role.FocusFrame else Role.Frame
          val label =
            if dialog then Role.DialogTitle else if hot then Role.FocusTitle else Role.Title
          val accent = theme.style(rule, if hot then Tone.Active else Tone.Hint)
          val heading = theme.style(label, if hot then Tone.Active else Tone.Heading)
          val frame = theme.borders
          def glyph(g: BorderGlyph) = Line.border(g, accent)
          val edge = glyph(frame.vertical)
          val mark = if hot then Line.styled("*", accent) else glyph(frame.top.horizontal)
          val caption = (" " + title + " ").take(width - 3)
          val top = glyph(frame.top.left) ++ mark ++ Line.styled(caption, heading) ++
            Line.border(frame.top.horizontal, accent, Columns(width - 3 - caption.length)) ++ glyph(
              frame.top.right
            )
          val bottom = glyph(frame.bottom.left) ++
            Line.border(frame.bottom.horizontal, accent, inner.columns) ++ glyph(frame.bottom.right)
          val lines = Vector.tabulate(inner.rows.count)(i =>
            edge ++ body.lift(i).getOrElse(Line.plain("")).pad(inner.columns) ++ edge
          )
          Block((top +: lines) :+ bottom))
      end if
    ,
    if kind == View.Frame.Panel then None else fixedWidth,
    if kind == View.Frame.Panel then None else fixedHeight
  )
end View

object View:
  private enum Frame:
    case Panel, Border, Dialog
  def withTheme[M](theme: Theme)(child: View[M]): View[M] = child.withTheme(theme)

  def themed[M](choose: Theme => View[M]): View[M] =
    new View((size, theme) => choose(theme).layout(size, theme))

  def styled(raw: String, style: Style): View[Nothing] =
    canvas(_ => Block(Vector(Line.styled(raw, style)))).height(Rows(1))

  /** Resolve breakpoints against the actual space assigned to this subtree. */
  def responsive[M](choose: Viewport => View[M]): View[M] =
    new View((size, theme) => choose(size).layout(size, theme))

  def canvas(draw: Viewport => Block): View[Nothing] =
    new View((size, _) => Layout(Vector.empty, _ => draw(size).fit(size)))

  def text(raw: String, tone: Tone = Tone.Normal): View[Nothing] =
    canvas(_ => Block.line(raw, tone)).height(Rows(1))

  /** Only the focused control's handler is consulted for input. */
  def control[M](id: Id)(handle: Key => Option[M])(draw: (Viewport, Focus) => Block): View[M] =
    new View((size, _) =>
      val visible = size.columns.count > 0 && size.rows.count > 0
      Layout(
        Option.when(visible)(Binding(id, handle)).toVector,
        drawing =>
          draw(size, if drawing.active.contains(id) then Focus.Active else Focus.Inactive).fit(size)
      )
    )

  def row[M](children: View[M]*): View[M] = split(Axis.Horizontal, children.toVector)
  def column[M](children: View[M]*): View[M] = split(Axis.Vertical, children.toVector)

  /** Fixed tracks reserve their extent before flexible tracks divide the remaining space. */
  enum Track[+D]:
    case Fixed(size: D)
    case Flex

  /** Place cells in row-major order. Tracks override child extents. Missing cells are blank, and
    * children beyond the last track are ignored.
    */
  def grid[M](columns: Vector[Track[Columns]], rows: Vector[Track[Rows]])(
      cells: View[M]*
  ): View[M] =
    val items = cells.iterator
    val bands = rows.map { height =>
      val tiles = columns.map { width =>
        val child = items.nextOption().getOrElse(text(""))
        width match
          case Track.Fixed(n) => child.width(n)
          case Track.Flex => new View(child.layout)
      }
      val band = row(tiles*)
      height match
        case Track.Fixed(n) => band.height(n)
        case Track.Flex => band
    }
    column(bands*)
  end grid

  private enum Axis:
    case Horizontal, Vertical

  private def split[M](axis: Axis, children: Vector[View[M]]): View[M] = new View((size, theme) =>
    val extents = axis match
      case Axis.Horizontal => children.map(_.fixedWidth.map(_.count))
      case Axis.Vertical => children.map(_.fixedHeight.map(_.count))
    val total = if axis == Axis.Horizontal then size.columns.count else size.rows.count
    val extra = extents.flatten.foldLeft(total)((left, n) => (left - n).max(0))
    val shares = extents.count(_.isEmpty).max(1)
    val (_, _, parts) =
      children.zip(extents).foldLeft((total, extra % shares, Vector.empty[(Viewport, Layout[M])])) {
        case ((left, remainder, done), (child, fixed)) =>
          val bonus = if fixed.isEmpty && remainder > 0 then 1 else 0
          val cells = fixed.getOrElse(extra / shares + bonus).min(left)
          val area = axis match
            case Axis.Horizontal => size.copy(columns = Columns(cells))
            case Axis.Vertical => size.copy(rows = Rows(cells))
          (left - cells, remainder - bonus, done :+ (area -> child.layout(area, theme)))
      }
    val modal = parts.reverseIterator.map(_._2).find(_.routing != Routing.Normal)
    val controls = modal.fold(parts.flatMap(_._2.bindings))(_.bindings)
    Layout(
      controls,
      active =>
        val rendered = parts.map { (area, part) =>
          val block =
            part.draw(if modal.forall(_ eq part) then active else active.background(part.routing))
          area -> block.lines
        }
        axis match
          case Axis.Vertical =>
            Block(rendered.flatMap { (area, lines) =>
              lines.padTo(area.rows.count, Line.plain(""))
            })
          case Axis.Horizontal =>
            val height = rendered.map(_._2.size).maxOption.getOrElse(0)
            Block(Vector.tabulate(height) { i =>
              rendered.foldLeft(Line.plain("")) { case (out, (area, lines)) =>
                out ++ lines.lift(i).getOrElse(Line.plain("")).pad(area.columns)
              }
            })
      ,
      modal.fold(Routing.Normal)(_.routing)
    )
  )
end View

enum Focus:
  case Active, Inactive
