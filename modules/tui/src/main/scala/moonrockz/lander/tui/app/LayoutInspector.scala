package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Non-negative layer depth (`0` for base screen, strictly incremented for modals/popovers/toasts).
  */
opaque type LayerDepth = Int

object LayerDepth:
  val base: LayerDepth = 0

  def parse(value: Int): Option[LayerDepth] =
    Option.when(value >= 0)(value)

  given Ordering[LayerDepth] = Ordering.Int

  extension (layer: LayerDepth)
    def depth: Int = layer
    def next: LayerDepth = if layer < Int.MaxValue then layer + 1 else layer
    def shiftBy(delta: LayerDepth): LayerDepth =
      (layer.toLong + delta.toLong).min(Int.MaxValue.toLong).toInt

/** Pre-order DFS index of a node inside a `LayoutTree`. */
opaque type NodeIndex = Int

object NodeIndex:
  val zero: NodeIndex = 0

  def parse(value: Int): Option[NodeIndex] =
    Option.when(value >= 0)(value)

  given Ordering[NodeIndex] = Ordering.Int

  extension (idx: NodeIndex) def index: Int = idx

/** Strictly positive column count (`>= 1`). */
opaque type PositiveColumns = Int

object PositiveColumns:
  val one: PositiveColumns = 1

  def parse(value: Int): Option[PositiveColumns] =
    Option.when(value > 0)(value)

  given Ordering[PositiveColumns] = Ordering.Int

  extension (cols: PositiveColumns)
    def value: Int = cols
    def toColumns: Columns = Columns(cols)

/** Typed overflow status making `Clipped(0, 0)` unrepresentable at compile time. */
enum ClipStatus:
  case WithinBounds
  case ClippedHorizontal(columns: PositiveColumns)
  case ClippedVertical(rows: PositiveRows)
  case ClippedBoth(columns: PositiveColumns, rows: PositiveRows)

  def isClipped: Boolean = this != WithinBounds

  def overflowColumns: Columns = this match
    case ClippedHorizontal(c) => c.toColumns
    case ClippedBoth(c, _) => c.toColumns
    case _ => Columns(0)

  def overflowRows: Rows = this match
    case ClippedVertical(r) => r.toRows
    case ClippedBoth(_, r) => r.toRows
    case _ => Rows(0)
end ClipStatus

object ClipStatus:
  def fromSizes(assigned: Viewport, intrinsic: Viewport): ClipStatus =
    val oc = PositiveColumns.parse(intrinsic.columns.count - assigned.columns.count)
    val or = PositiveRows.parse(intrinsic.rows.count - assigned.rows.count)
    (oc, or) match
      case (None, None) => WithinBounds
      case (Some(c), None) => ClippedHorizontal(c)
      case (None, Some(r)) => ClippedVertical(r)
      case (Some(c), Some(r)) => ClippedBoth(c, r)

/** Node identity making an unidentifiable focusable node unrepresentable at compile time. */
enum NodeIdentity:
  case Passive(id: Option[Id])
  case Focusable(id: Id)

  def idOption: Option[Id] = this match
    case Passive(opt) => opt
    case Focusable(id) => Some(id)

  def isFocusable: Boolean = this match
    case Focusable(_) => true
    case Passive(_) => false

  private[app] def scope(prefix: Id): NodeIdentity = this match
    case Passive(opt) => Passive(opt.map(prefix / _))
    case Focusable(id) => Focusable(prefix / id)
end NodeIdentity

/** Structural category of a rendered layout node. */
enum NodeKind:
  case Root, HStack, VStack, Grid, ZStack, Panel, Border, Dialog, Padding, Align
  case Scroll, VirtualList, Control, Overlay, Popover, Toast, Scope, Leaf

  def tag: String = this match
    case Root => "root"
    case HStack => "hstack"
    case VStack => "vstack"
    case Grid => "grid"
    case ZStack => "zstack"
    case Panel => "panel"
    case Border => "border"
    case Dialog => "dialog"
    case Padding => "pad"
    case Align => "align"
    case Scroll => "scroll"
    case VirtualList => "vlist"
    case Control => "ctrl"
    case Overlay => "overlay"
    case Popover => "popover"
    case Toast => "toast"
    case Scope => "scope"
    case Leaf => "leaf"
end NodeKind

/** Placement policy for a non-modal `View.zstack` overlay layer. */
enum LayerOrigin:
  case Aligned(horizontal: Alignment, vertical: VerticalAlignment)
  case Offset(point: Point)

/** A child layer composed inside `View.zstack` without trapping keyboard focus. */
final case class ZLayer[+M](
    view: View[M],
    origin: LayerOrigin = LayerOrigin.Aligned(Alignment.Left, VerticalAlignment.Top)
)

/** Unnumbered internal layout-tree node produced lazily by `Layout.inspectFor`. */
final private[app] case class RawLayoutNode(
    kind: NodeKind,
    label: Option[PrintableCells],
    identity: NodeIdentity,
    assigned: Rect,
    intrinsic: Viewport,
    layer: LayerDepth = LayerDepth.base,
    children: Vector[RawLayoutNode] = Vector.empty
):
  def translate(dx: Columns, dy: Rows): RawLayoutNode =
    if dx.count == 0 && dy.count == 0 then this
    else
      copy(
        assigned = assigned.translate(dx, dy),
        children = children.map(_.translate(dx, dy))
      )

  def clip(bounds: Rect): RawLayoutNode =
    copy(
      assigned = assigned.intersect(bounds),
      children = children.map(_.clip(bounds))
    )

  def scrollClip(scrollX: Columns, scrollY: Rows, inner: Viewport): RawLayoutNode =
    val x0 = assigned.x.count.toLong - scrollX.count.toLong
    val y0 = assigned.y.count.toLong - scrollY.count.toLong
    val x1 = x0 + assigned.width.count.toLong
    val y1 = y0 + assigned.height.count.toLong
    val cx0 = x0.max(0L).min(inner.columns.count.toLong)
    val cy0 = y0.max(0L).min(inner.rows.count.toLong)
    val cx1 = x1.max(0L).min(inner.columns.count.toLong)
    val cy1 = y1.max(0L).min(inner.rows.count.toLong)
    val clippedRect = Rect(
      Point(Columns(cx0.toInt), Rows(cy0.toInt)),
      Viewport(Columns((cx1 - cx0).max(0L).toInt), Rows((cy1 - cy0).max(0L).toInt))
    )
    copy(
      assigned = clippedRect,
      children = children.map(_.scrollClip(scrollX, scrollY, inner))
    )
  end scrollClip

  def scope(prefix: Id): RawLayoutNode =
    copy(
      identity = identity.scope(prefix),
      children = children.map(_.scope(prefix))
    )

  def shiftLayer(delta: LayerDepth): RawLayoutNode =
    if delta.depth == 0 then this
    else
      copy(
        layer = layer.shiftBy(delta),
        children = children.map(_.shiftLayer(delta))
      )

  def maxLayer: LayerDepth =
    children.foldLeft(layer)((acc, child) =>
      val cm = child.maxLayer
      if cm.depth > acc.depth then cm else acc
    )
end RawLayoutNode

/** Inspected layout node with deterministic pre-order `NodeIndex` and exact geometry. */
final class LayoutNode private[app] (
    val index: NodeIndex,
    val kind: NodeKind,
    val label: Option[PrintableCells],
    val identity: NodeIdentity,
    val assigned: Rect,
    val intrinsic: Viewport,
    val clipped: ClipStatus,
    val layer: LayerDepth,
    val children: Vector[LayoutNode]
):
  def id: Option[Id] = identity.idOption
  def isFocusable: Boolean = identity.isFocusable

  def badgeText: PrintableCells =
    val idSuffix = id.fold("")(i => s"#${i.name}")
    val lblSuffix = label.filter(_.value.nonEmpty).fold("")(l => s" ${l.value}")
    PrintableCells.sanitize(s"${kind.tag}$idSuffix$lblSuffix")

  override def equals(other: Any): Boolean = other match
    case that: LayoutNode =>
      index == that.index &&
      kind == that.kind &&
      label == that.label &&
      identity == that.identity &&
      assigned == that.assigned &&
      intrinsic == that.intrinsic &&
      clipped == that.clipped &&
      layer == that.layer &&
      children == that.children
    case _ => false

  override def hashCode(): Int =
    (index, kind, label, identity, assigned, intrinsic, clipped, layer, children).hashCode()

  override def toString: String =
    s"LayoutNode(${index.index}, $kind, ${id.map(_.name).getOrElse("-")}, $assigned, $clipped, L${layer.depth})"
end LayoutNode

/** Complete hierarchical layout snapshot captured lazily by `TestApp.inspect`. */
final class LayoutTree private[app] (
    val viewport: Viewport,
    val root: LayoutNode,
    val focus: Option[Id],
    val hovered: Option[Id],
    val conflicts: Set[Id],
    val routingDepth: LayerDepth
):
  /** All nodes in deterministic pre-order DFS order (`index == 0 .. size - 1`). */
  lazy val flatten: Vector[LayoutNode] =
    val out = Vector.newBuilder[LayoutNode]
    def walk(node: LayoutNode): Unit =
      out += node
      node.children.foreach(walk)
    walk(root)
    out.result()

  def nodeAt(index: NodeIndex): Option[LayoutNode] =
    flatten.lift(index.index)

  def findById(id: Id): Option[LayoutNode] =
    flatten.find(_.id.contains(id))

  def maxLayer: LayerDepth =
    flatten.foldLeft(LayerDepth.base)((acc, n) =>
      if n.layer.depth > acc.depth then n.layer else acc
    )

  /** Return outer-to-inner ancestry chain of the topmost painted node containing `point`. */
  def hitTest(point: Point): Vector[LayoutNode] =
    if !root.assigned.contains(point) then Vector.empty
    else
      var bestChain: Vector[LayoutNode] = Vector(root)
      var bestLayer: Int = root.layer.depth
      var bestOrder: Int = root.index.index

      def visit(node: LayoutNode, chain: Vector[LayoutNode]): Unit =
        val nextChain = chain :+ node
        val containsPt = node.assigned.contains(point)
        if containsPt then
          val ld = node.layer.depth
          val ord = node.index.index
          if ld > bestLayer || (ld == bestLayer && ord >= bestOrder) then
            bestLayer = ld
            bestOrder = ord
            bestChain = nextChain
        // Always descend because an overlay/popover child may sit outside its parent's clipped rect
        // or sit at a higher layer; non-matching non-overlay subtrees are filtered by containsPt.
        node.children.foreach(child =>
          if containsPt || child.layer.depth > node.layer.depth then visit(child, nextChain)
        )
      end visit

      root.children.foreach(c => visit(c, Vector(root)))
      bestChain
  end hitTest

  /** Non-scrollable nodes whose intrinsic dimensions exceed their assigned bounds. */
  def overflowNodes: Vector[LayoutNode] =
    val out = Vector.newBuilder[LayoutNode]
    def walk(node: LayoutNode, insideScroll: Boolean): Unit =
      val isScrollBox = node.kind == NodeKind.Scroll || node.kind == NodeKind.VirtualList
      if !insideScroll && !isScrollBox && node.clipped.isClipped then out += node
      val nextInside = insideScroll || node.kind == NodeKind.Scroll
      node.children.foreach(walk(_, nextInside))
    walk(root, false)
    out.result()

  /** Render an indented diagnostic tree summary safe for terminal logs and test failures. */
  def renderTree: String =
    val sb = new StringBuilder
    def walk(node: LayoutNode, depth: Int): Unit =
      if sb.nonEmpty then sb.append('\n')
      sb.append("  " * depth)
      sb.append(s"#${node.index.index} ${node.kind.tag}")
      node.id.foreach(id => sb.append(s" [${id.name}]"))
      node.label.filter(_.value.nonEmpty).foreach(lbl => sb.append(s" \"${lbl.value}\""))
      val r = node.assigned
      sb.append(s" (${r.x.count},${r.y.count} ${r.width.count}x${r.height.count})")
      if node.layer.depth > 0 then sb.append(s" L${node.layer.depth}")
      if node.isFocusable then sb.append(" focusable")
      if focus.exists(f => node.id.contains(f)) then sb.append(" *FOCUS*")
      if hovered.exists(h => node.id.contains(h)) then sb.append(" *HOVER*")
      node.clipped match
        case ClipStatus.WithinBounds => ()
        case ClipStatus.ClippedHorizontal(c) => sb.append(s" !clipW+${c.value}")
        case ClipStatus.ClippedVertical(rows) => sb.append(s" !clipH+${rows.value}")
        case ClipStatus.ClippedBoth(c, rows) => sb.append(s" !clip+${c.value}x${rows.value}")
      node.children.foreach(walk(_, depth + 1))
    end walk
    walk(root, 0)
    sb.toString
  end renderTree

  override def equals(other: Any): Boolean = other match
    case that: LayoutTree =>
      viewport == that.viewport &&
      root == that.root &&
      focus == that.focus &&
      hovered == that.hovered &&
      conflicts == that.conflicts &&
      routingDepth == that.routingDepth
    case _ => false

  override def hashCode(): Int =
    (viewport, root, focus, hovered, conflicts, routingDepth).hashCode()

  override def toString: String =
    s"LayoutTree(${viewport.columns.count}x${viewport.rows.count}, nodes=${flatten.size})"
end LayoutTree

object LayoutTree:
  private[app] def build(
      viewport: Viewport,
      children: Vector[RawLayoutNode],
      focus: Option[Id],
      hovered: Option[Id],
      conflicts: Set[Id],
      routingDepth: LayerDepth
  ): LayoutTree =
    var counter = 0
    def number(raw: RawLayoutNode): LayoutNode =
      val idx = NodeIndex.parse(counter).getOrElse(NodeIndex.zero)
      counter += 1
      val numberedChildren = raw.children.map(number)
      new LayoutNode(
        index = idx,
        kind = raw.kind,
        label = raw.label,
        identity = raw.identity,
        assigned = raw.assigned,
        intrinsic = raw.intrinsic,
        clipped = ClipStatus.fromSizes(raw.assigned.size, raw.intrinsic),
        layer = raw.layer,
        children = numberedChildren
      )
    end number
    val rootRaw = RawLayoutNode(
      kind = NodeKind.Root,
      label = None,
      identity = NodeIdentity.Passive(None),
      assigned = Rect.atOrigin(viewport),
      intrinsic = viewport,
      layer = LayerDepth.base,
      children = children
    )
    new LayoutTree(viewport, number(rootRaw), focus, hovered, conflicts, routingDepth)
  end build

  def empty(viewport: Viewport): LayoutTree =
    build(viewport, Vector.empty, None, None, Set.empty, LayerDepth.base)
end LayoutTree

/** Visual layers toggled in `LayoutDebugger.annotate`. */
enum DebugLayerToggle:
  case Bounds, Labels, Findings

/** Configuration for `LayoutDebugger.annotate`. */
final case class DebugOverlayOptions(
    layers: Set[DebugLayerToggle] = Set(
      DebugLayerToggle.Bounds,
      DebugLayerToggle.Labels,
      DebugLayerToggle.Findings
    ),
    selectedNode: Option[NodeIndex] = None,
    highlightFindings: Vector[AuditFinding] = Vector.empty
)

/** Fixed width-1 wireframe glyphs making empty or width-2 box characters unrepresentable. */
private[app] enum BoxChar(raw: String):
  case TopLeft extends BoxChar("┌")
  case TopRight extends BoxChar("┐")
  case BottomLeft extends BoxChar("└")
  case BottomRight extends BoxChar("┘")
  case Horizontal extends BoxChar("─")
  case Vertical extends BoxChar("│")
  case Plus extends BoxChar("+")
  case LeftBracket extends BoxChar("[")
  case RightBracket extends BoxChar("]")

  val grapheme: Grapheme = PrintableCells.sanitize(raw).clusters.head

/** Wide-Unicode-safe in-memory cell canvas shared by `View.zstack` and `LayoutDebugger`. */
final private[app] class CellCanvas private (
    val size: Viewport,
    private val defaultStyle: Style,
    private val grid: Array[Array[CellEntry]]
):
  private val cols = size.columns.count
  private val rows = size.rows.count
  private val padCell: CellEntry =
    if defaultStyle == Style.default then CellRow.blankCell
    else CellEntry.Glyph(CellRow.blankGrapheme, defaultStyle)

  private def repairSplitWide(row: Array[CellEntry], col: Columns): Unit =
    val x = col.count
    if x >= 0 && x < cols then
      row(x) match
        case CellEntry.Continuation(oldSt) =>
          if x - 1 >= 0 then row(x - 1) = CellEntry.Glyph(CellRow.blankGrapheme, oldSt)
          row(x) = CellEntry.Glyph(CellRow.blankGrapheme, oldSt)
        case CellEntry.Glyph(g, oldSt) if g.width.count == 2 =>
          row(x) = CellEntry.Glyph(CellRow.blankGrapheme, oldSt)
          if x + 1 < cols then row(x + 1) = CellEntry.Glyph(CellRow.blankGrapheme, oldSt)
        case _ => ()

  def setBoxChar(col: Columns, row: Rows, ch: BoxChar, style: Style): Unit =
    val x = col.count
    val y = row.count
    if y >= 0 && y < rows && x >= 0 && x < cols then
      val line = grid(y)
      repairSplitWide(line, col)
      line(x) = CellEntry.Glyph(ch.grapheme, style)

  /** Blit `srcRow` into row `dstY` starting at `dstX` across at most `maxWidth` columns, preserving
    * valid wide-Unicode lead/continuation invariants at both boundaries.
    */
  def blitRow(dstX: Columns, dstY: Rows, srcRow: CellRow, maxWidth: Columns): Unit =
    val y = dstY.count
    val x0 = dstX.count
    val x1 = (x0.toLong + maxWidth.count.toLong).min(cols.toLong).toInt
    if y >= 0 && y < rows && x0 < x1 then
      val line = grid(y)
      // Repair any background wide glyph straddling left or right blit edge
      repairSplitWide(line, Columns(x0))
      if x1 < cols && line(x1).isInstanceOf[CellEntry.Continuation] then
        repairSplitWide(line, Columns(x1))
      val srcCells = srcRow.cells
      var offset = 0
      val span = x1 - x0
      while offset < span do
        val dst = x0 + offset
        if offset < srcCells.size then
          srcCells(offset) match
            case CellEntry.Glyph(g, st) if g.width.count == 2 =>
              if offset + 2 <= span then
                line(dst) = CellEntry.Glyph(g, st)
                line(dst + 1) = CellEntry.Continuation(st)
                offset += 2
              else
                line(dst) = CellEntry.Glyph(CellRow.blankGrapheme, st)
                offset += 1
            case CellEntry.Continuation(st) =>
              // Never write a stray continuation at the start of a slice
              line(dst) = CellEntry.Glyph(CellRow.blankGrapheme, st)
              offset += 1
            case single @ CellEntry.Glyph(_, _) =>
              line(dst) = single
              offset += 1
        else
          line(dst) = padCell
          offset += 1
        end if
      end while
    end if
  end blitRow

  def drawLabel(
      startCol: Columns,
      row: Rows,
      maxWidth: Columns,
      text: PrintableCells,
      style: Style
  ): Unit =
    val y = row.count
    val x0 = startCol.count
    val x1 = (x0.toLong + maxWidth.count.toLong).min(cols.toLong).toInt
    if y >= 0 && y < rows && x0 < x1 then
      val srcRow = CellRow.fromLine(Line.styled(text.value, style), Columns(x1 - x0), defaultStyle)
      val actualW = text.width.count.min(x1 - x0)
      if actualW > 0 then blitRow(Columns(x0), Rows(y), srcRow, Columns(actualW))

  def drawBox(
      rect: Rect,
      borderStyle: Style,
      label: Option[PrintableCells],
      labelStyle: Style
  ): Unit =
    val clipped = rect.intersect(Rect.atOrigin(size))
    if !clipped.isEmpty then
      val x0 = clipped.x.count
      val y0 = clipped.y.count
      val w = clipped.width.count
      val h = clipped.height.count
      val x1 = x0 + w - 1
      val y1 = y0 + h - 1
      if w == 1 && h == 1 then setBoxChar(Columns(x0), Rows(y0), BoxChar.Plus, borderStyle)
      else if h == 1 then
        setBoxChar(Columns(x0), Rows(y0), BoxChar.LeftBracket, borderStyle)
        setBoxChar(Columns(x1), Rows(y0), BoxChar.RightBracket, borderStyle)
        label.foreach { l =>
          if w > 2 then drawLabel(Columns(x0 + 1), Rows(y0), Columns(w - 2), l, labelStyle)
        }
      else if w == 1 then
        var y = y0
        while y <= y1 do
          setBoxChar(Columns(x0), Rows(y), BoxChar.Vertical, borderStyle)
          y += 1
      else
        setBoxChar(Columns(x0), Rows(y0), BoxChar.TopLeft, borderStyle)
        setBoxChar(Columns(x1), Rows(y0), BoxChar.TopRight, borderStyle)
        setBoxChar(Columns(x0), Rows(y1), BoxChar.BottomLeft, borderStyle)
        setBoxChar(Columns(x1), Rows(y1), BoxChar.BottomRight, borderStyle)
        var x = x0 + 1
        while x < x1 do
          setBoxChar(Columns(x), Rows(y0), BoxChar.Horizontal, borderStyle)
          setBoxChar(Columns(x), Rows(y1), BoxChar.Horizontal, borderStyle)
          x += 1
        var y = y0 + 1
        while y < y1 do
          setBoxChar(Columns(x0), Rows(y), BoxChar.Vertical, borderStyle)
          setBoxChar(Columns(x1), Rows(y), BoxChar.Vertical, borderStyle)
          y += 1
        label.foreach { l =>
          if w >= 4 then drawLabel(Columns(x0 + 1), Rows(y0), Columns(w - 2), l, labelStyle)
        }
      end if
    end if
  end drawBox

  def toBlock: Block =
    Block(Vector.tabulate(rows)(r => CellRow.fromCells(grid(r).toVector).toLine))
end CellCanvas

private[app] object CellCanvas:
  def fromBlock(block: Block, size: Viewport, defaultStyle: Style = Style.default): CellCanvas =
    val cols = size.columns
    val rows = size.rows.count
    val grid = Array.tabulate(rows) { r =>
      block.lines
        .lift(r)
        .fold(CellRow.blank(cols, defaultStyle))(CellRow.fromLine(_, cols, defaultStyle))
        .cells
        .toArray
    }
    new CellCanvas(size, defaultStyle, grid)

/** Pure visual layout debugger rendering wireframe bounds, labels, selection, and audit markers. */
object LayoutDebugger:
  def annotate(
      snapshot: Snapshot,
      tree: LayoutTree,
      theme: Theme = Theme.dark,
      options: DebugOverlayOptions = DebugOverlayOptions()
  ): Snapshot =
    val size = snapshot.size
    if size.columns.count == 0 || size.rows.count == 0 then snapshot
    else
      val resolvedFrame = snapshot.frame.resolve(theme)
      val canvas = CellCanvas.fromBlock(resolvedFrame, size, theme.normal)
      val showBounds = options.layers.contains(DebugLayerToggle.Bounds)
      val showLabels = options.layers.contains(DebugLayerToggle.Labels)
      val showFindings = options.layers.contains(DebugLayerToggle.Findings)

      val normalBorder = theme.style(Role.Frame, Tone.Hint)
      val focusBorder = theme.style(Role.FocusFrame, Tone.Active)
      val labelStyle = theme.style(Role.Title, Tone.Heading)
      val selectedBorder = theme(Tone.Active).bold
      val selectedLabel = theme.roles.getOrElse(Role.Cursor, theme(Tone.Active).reverse)
      val errorStyle = theme(Tone.Failure).bold
      val warnStyle = theme(Tone.Active).bold

      if showBounds then
        val nodes = tree.flatten.filter { n =>
          n.kind != NodeKind.Root && !n.assigned.isEmpty &&
          (n.isFocusable || n.kind == NodeKind.Panel || n.kind == NodeKind.Dialog ||
            n.kind == NodeKind.Overlay || n.kind == NodeKind.Popover || n.kind == NodeKind.Toast ||
            n.kind == NodeKind.Scroll || n.kind == NodeKind.VirtualList ||
            n.kind == NodeKind.ZStack || n.clipped.isClipped)
        }
        nodes.foreach { node =>
          val isFocused = node.id.exists(id => tree.focus.contains(id))
          val border = if isFocused then focusBorder else normalBorder
          val lbl = Option.when(showLabels)(node.badgeText)
          canvas.drawBox(node.assigned, border, lbl, labelStyle)
        }

      if showFindings then
        options.highlightFindings.foreach { finding =>
          finding.region.foreach { rect =>
            val st = finding.severity match
              case AuditSeverity.Error => errorStyle
              case AuditSeverity.Warning => warnStyle
              case AuditSeverity.Info => normalBorder
            val tag = Option.when(showLabels)(
              PrintableCells.sanitize(s"!${finding.rule.tag}")
            )
            canvas.drawBox(rect, st, tag, st)
          }
        }

      options.selectedNode.flatMap(tree.nodeAt).foreach { selected =>
        val lbl = Option.when(showLabels)(selected.badgeText)
        canvas.drawBox(selected.assigned, selectedBorder, lbl, selectedLabel)
      }

      Snapshot(size, canvas.toBlock)
    end if
  end annotate
end LayoutDebugger
