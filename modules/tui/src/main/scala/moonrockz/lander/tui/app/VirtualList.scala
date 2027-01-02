package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Non-negative zero-based item index inside a virtualized list. */
opaque type ItemIndex = Int

object ItemIndex:
  val zero: ItemIndex = 0
  def parse(value: Int): Option[ItemIndex] = Option.when(value >= 0)(value)
  given Ordering[ItemIndex] = Ordering.Int
  extension (item: ItemIndex) def index: Int = item

/** Non-negative total item count inside a virtualized list. */
opaque type ItemCount = Int

object ItemCount:
  val zero: ItemCount = 0
  def parse(value: Int): Option[ItemCount] = Option.when(value >= 0)(value)
  given Ordering[ItemCount] = Ordering.Int
  extension (count: ItemCount)
    def value: Int = count
    def isEmpty: Boolean = count == 0
    def nonEmpty: Boolean = count > 0

/** Bounded overscan item count (`0..64`, default `4`) rendered outside the visible viewport. */
opaque type Overscan = Int

object Overscan:
  val zero: Overscan = 0
  val default: Overscan = 4
  val max: Overscan = 64
  def parse(value: Int): Option[Overscan] = Option.when(value >= 0 && value <= max)(value)
  extension (o: Overscan) def value: Int = o

/** Strictly positive row height (`>= 1`) so zero-height virtual items are unrepresentable. */
opaque type PositiveRows = Int

object PositiveRows:
  val one: PositiveRows = 1
  def parse(value: Int): Option[PositiveRows] = Option.when(value >= 1)(value)
  extension (r: PositiveRows)
    def value: Int = r
    def toRows: Rows = Rows(r)

/** Three-state item selection eliminating impossible `(Focus, Boolean)` combinations. */
enum ItemSelection:
  case Unselected
  case Selected(focus: Focus)

/** Whether a virtualized list holds an explicit pinned scroll row or sticks to the tail on appends.
  * Placing `scrollRow` inside `Top` makes stale scroll offsets alongside `FollowTail`
  * unrepresentable.
  */
enum ScrollAnchor:
  case Top(scrollRow: Rows = Rows(0))
  case FollowTail

/** Whether an explicit navigation step should stay pinned at `Top` or preserve `FollowTail`. */
enum AnchorPreference:
  case Pin, KeepTail

/** Uniform O(1) or variable O(log N) row-height index using overflow-safe `Long` prefix sums. */
final class HeightIndex private (private val repr: HeightIndex.Repr):
  import HeightIndex.Repr

  def count: ItemCount = repr match
    case Repr.Uniform(n, _) => n
    case Repr.Variable(hs, _) => ItemCount.parse(hs.size).getOrElse(ItemCount.zero)

  def totalRowsLong: Long = repr match
    case Repr.Uniform(n, h) => n.value.toLong * h.value.toLong
    case Repr.Variable(_, sums) => sums.last

  def totalRows: Rows = Rows(totalRowsLong.min(Int.MaxValue.toLong).toInt)

  def heightOf(idx: ItemIndex): PositiveRows = repr match
    case Repr.Uniform(_, h) => h
    case Repr.Variable(hs, _) =>
      if idx.index < hs.size then hs(idx.index) else PositiveRows.one

  def offsetOfLong(idx: ItemIndex): Long = repr match
    case Repr.Uniform(n, h) => idx.index.min(n.value).toLong * h.value.toLong
    case Repr.Variable(_, sums) => sums(idx.index.min(sums.size - 1))

  def offsetOf(idx: ItemIndex): Rows =
    Rows(offsetOfLong(idx).min(Int.MaxValue.toLong).toInt)

  /** Map a visual row offset to the covering `ItemIndex`, returning `None` when empty. */
  def itemAtRow(row: Rows): Option[ItemIndex] =
    val n = count.value
    if n == 0 then None
    else
      val target = row.count.toLong
      repr match
        case Repr.Uniform(_, h) =>
          val raw = (target / h.value.toLong).min((n - 1).toLong).toInt
          ItemIndex.parse(raw)
        case Repr.Variable(_, sums) =>
          val clamped = target.min((totalRowsLong - 1L).max(0L))
          var lo = 0
          var hi = n - 1
          while lo < hi do
            val mid = (lo + hi) >>> 1
            if sums(mid + 1) <= clamped then lo = mid + 1
            else hi = mid
          ItemIndex.parse(lo)
    end if
  end itemAtRow

  override def equals(other: Any): Boolean = other match
    case that: HeightIndex => repr == that.repr
    case _ => false

  override def hashCode(): Int = repr.hashCode()
  override def toString: String = s"HeightIndex(count=${count.value}, totalRows=$totalRowsLong)"
end HeightIndex

object HeightIndex:
  private enum Repr:
    case Uniform(count: ItemCount, itemHeight: PositiveRows)
    case Variable(heights: Vector[PositiveRows], prefixSums: Vector[Long])

  val empty: HeightIndex = uniform(ItemCount.zero, PositiveRows.one)

  def uniform(count: ItemCount, itemHeight: PositiveRows = PositiveRows.one): HeightIndex =
    new HeightIndex(Repr.Uniform(count, itemHeight))

  def variable(heights: Vector[PositiveRows]): HeightIndex =
    val sums = Vector.newBuilder[Long]
    var acc = 0L
    sums += 0L
    var i = 0
    while i < heights.size do
      val h = heights(i).value.toLong
      acc = if Long.MaxValue - acc < h then Long.MaxValue else acc + h
      sums += acc
      i += 1
    new HeightIndex(Repr.Variable(heights, sums.result()))
end HeightIndex

/** Immutable scroll, cursor and anchoring state for `Kit.virtualList`. */
final case class VirtualListState(
    selected: Option[ItemIndex] = None,
    anchor: ScrollAnchor = ScrollAnchor.Top(Rows(0)),
    overscan: Overscan = Overscan.default
):
  def scrollRowOption: Option[Rows] = anchor match
    case ScrollAnchor.Top(row) => Some(row)
    case ScrollAnchor.FollowTail => None

  def maxScroll(heights: HeightIndex, viewportRows: Rows): Rows =
    val maxLong = (heights.totalRowsLong - viewportRows.count.toLong).max(0L)
    Rows(maxLong.min(Int.MaxValue.toLong).toInt)

  def effectiveScroll(heights: HeightIndex, viewportRows: Rows): Rows =
    val maxS = maxScroll(heights, viewportRows)
    anchor match
      case ScrollAnchor.FollowTail => maxS
      case ScrollAnchor.Top(scrollRow) => Rows(scrollRow.count.min(maxS.count))

  def clamp(heights: HeightIndex, viewportRows: Rows): VirtualListState =
    val n = heights.count.value
    val nextSel =
      if n == 0 then None
      else selected.map(s => ItemIndex.parse(s.index.min(n - 1)).getOrElse(ItemIndex.zero))
    val nextAnchor = anchor match
      case ScrollAnchor.FollowTail => ScrollAnchor.FollowTail
      case ScrollAnchor.Top(_) => ScrollAnchor.Top(effectiveScroll(heights, viewportRows))
    copy(selected = nextSel, anchor = nextAnchor)

  /** Pin the viewport at its current `effectiveScroll`, smoothly leaving `FollowTail` without
    * jumping to row 0.
    */
  def unpin(heights: HeightIndex, viewportRows: Rows): VirtualListState =
    copy(anchor = ScrollAnchor.Top(effectiveScroll(heights, viewportRows)))

  /** Toggle between `FollowTail` (jumping to the tail) and `Top(effectiveScroll)` (staying in
    * place).
    */
  def toggleAnchor(heights: HeightIndex, viewportRows: Rows): VirtualListState = anchor match
    case ScrollAnchor.FollowTail => unpin(heights, viewportRows)
    case ScrollAnchor.Top(_) => followTail(heights)

  /** Adjust scroll offset and selected index when `added` items are prepended at the top so the
    * currently visible top item stays visually pinned without jumping.
    */
  def adjustForPrepend(added: ItemCount, newHeights: HeightIndex): VirtualListState =
    val n = newHeights.count.value
    val nextSel =
      if n == 0 then None
      else
        selected.map { s =>
          val shifted = (s.index.toLong + added.value.toLong).min((n - 1).toLong).toInt
          ItemIndex.parse(shifted).getOrElse(ItemIndex.zero)
        }
    anchor match
      case ScrollAnchor.FollowTail =>
        copy(selected = nextSel)
      case ScrollAnchor.Top(scrollRow) =>
        val addedOff =
          newHeights.offsetOfLong(ItemIndex.parse(added.value.min(n)).getOrElse(ItemIndex.zero))
        val nextRowLong =
          (scrollRow.count.toLong + addedOff).min(newHeights.totalRowsLong).min(Int.MaxValue.toLong)
        copy(selected = nextSel, anchor = ScrollAnchor.Top(Rows(nextRowLong.toInt)))
  end adjustForPrepend

  /** Scroll just enough to bring `idx` into `[effectiveScroll, effectiveScroll + viewportRows)`. */
  def ensureItemVisible(
      idx: ItemIndex,
      heights: HeightIndex,
      viewportRows: Rows,
      preference: AnchorPreference = AnchorPreference.Pin
  ): VirtualListState =
    val n = heights.count.value
    if n == 0 then copy(selected = None, anchor = ScrollAnchor.Top(Rows(0)))
    else
      val clampedIdx = ItemIndex.parse(idx.index.min(n - 1)).getOrElse(ItemIndex.zero)
      val vp = viewportRows.count
      if vp <= 0 then copy(selected = Some(clampedIdx))
      else
        val maxS = maxScroll(heights, viewportRows).count
        val base = effectiveScroll(heights, viewportRows).count
        val top = heights.offsetOfLong(clampedIdx)
        val height = heights.heightOf(clampedIdx).value.toLong
        val bottom = top + height
        val nextOff =
          if top < base.toLong then top
          else if bottom > base.toLong + vp.toLong then
            if height >= vp.toLong then top else bottom - vp.toLong
          else base.toLong
        val clamped = nextOff.max(0L).min(maxS.toLong).toInt
        val finalAnchor =
          if preference == AnchorPreference.KeepTail && clamped == maxS then ScrollAnchor.FollowTail
          else ScrollAnchor.Top(Rows(clamped))
        copy(selected = Some(clampedIdx), anchor = finalAnchor)
      end if
    end if
  end ensureItemVisible

  /** Scroll by `delta` rows from `effectiveScroll` (leaving `FollowTail` smoothly without jumping
    * to row 0).
    */
  def scrollBy(delta: RowDelta, heights: HeightIndex, viewportRows: Rows): VirtualListState =
    val maxS = maxScroll(heights, viewportRows).count
    val base = effectiveScroll(heights, viewportRows).count
    val next = (base.toLong + delta.steps.toLong).max(0L).min(maxS.toLong).toInt
    val nextAnchor =
      if delta.steps < 0 then ScrollAnchor.Top(Rows(next))
      else if next == maxS && anchor == ScrollAnchor.FollowTail then ScrollAnchor.FollowTail
      else ScrollAnchor.Top(Rows(next))
    copy(anchor = nextAnchor)

  def scrollToRow(target: Rows, heights: HeightIndex, viewportRows: Rows): VirtualListState =
    val maxS = maxScroll(heights, viewportRows).count
    val clamped = target.count.min(maxS)
    copy(anchor = ScrollAnchor.Top(Rows(clamped)))

  def followTail(heights: HeightIndex): VirtualListState =
    val n = heights.count.value
    val lastSel = Option.when(n > 0)(ItemIndex.parse(n - 1).getOrElse(ItemIndex.zero))
    copy(selected = lastSel, anchor = ScrollAnchor.FollowTail)
end VirtualListState

private[app] object VirtualListView:
  private object Deltas:
    opaque type ItemDelta = Int
    def apply(steps: Int): ItemDelta = steps
    extension (d: ItemDelta) def steps: Int = d
  private type ItemDelta = Deltas.ItemDelta
  private val ItemDelta = Deltas

  /** Visible item slice `[first, last]` inclusive (plus overscan) for a given scroll & viewport. */
  def visibleItemBounds(
      heights: HeightIndex,
      scrollRow: Rows,
      viewportRows: Rows,
      overscan: Overscan
  ): Option[(ItemIndex, ItemIndex)] =
    val n = heights.count.value
    if n == 0 || viewportRows.count == 0 then None
    else
      val firstVis = heights.itemAtRow(scrollRow).getOrElse(ItemIndex.zero).index
      val lastRowLong =
        (scrollRow.count.toLong + viewportRows.count.toLong - 1L)
          .min((heights.totalRowsLong - 1L).max(0L))
          .min(Int.MaxValue.toLong)
      val lastVis = heights.itemAtRow(Rows(lastRowLong.toInt)).getOrElse(ItemIndex.zero).index
      val from = (firstVis - overscan.value).max(0)
      val to = (lastVis + overscan.value).min(n - 1)
      Some(
        (
          ItemIndex.parse(from).getOrElse(ItemIndex.zero),
          ItemIndex.parse(to).getOrElse(ItemIndex.zero)
        )
      )
    end if
  end visibleItemBounds

  def draw[M](
      id: Id,
      state: VirtualListState,
      heights: HeightIndex,
      scrollbar: ScrollbarPolicy
  )(
      renderItem: (ItemIndex, Columns, ItemSelection) => Block
  )(
      onState: VirtualListState => M,
      onActivate: Option[ItemIndex => M]
  ): View[M] =
    def showBar(area: Viewport): Boolean =
      if area.columns.count < 2 || area.rows.count == 0 then false
      else
        scrollbar match
          case ScrollbarPolicy.Never => false
          case ScrollbarPolicy.Always => true
          case ScrollbarPolicy.Auto => heights.totalRowsLong > area.rows.count.toLong

    new View[M](
      (area, theme) =>
        val hasBar = showBar(area)
        val innerCols = Columns((area.columns.count - (if hasBar then 1 else 0)).max(0))
        val innerVp = Viewport(innerCols, area.rows)
        val totalRows = heights.totalRows
        val contentVp = Viewport(innerCols, totalRows)
        val effScroll = state.effectiveScroll(heights, area.rows)
        val maxScroll = state.maxScroll(heights, area.rows)
        val vMetrics =
          if hasBar then
            ScrollbarMetrics
              .vertical(area.rows, contentVp, innerVp, ScrollOffset(Columns(0), effScroll))
          else None

        def stepSelect(delta: ItemDelta): Option[M] =
          val n = heights.count.value
          if n == 0 then None
          else
            val baseIdx = state.selected match
              case Some(s) =>
                (s.index.toLong + delta.steps.toLong).max(0L).min((n - 1).toLong).toInt
              case None =>
                if delta.steps >= 0 then heights.itemAtRow(effScroll).map(_.index).getOrElse(0)
                else
                  val bottomRow =
                    (effScroll.count.toLong + area.rows.count.toLong - 1L).min(Int.MaxValue.toLong)
                  heights.itemAtRow(Rows(bottomRow.toInt)).map(_.index).getOrElse(n - 1)
            val target = ItemIndex.parse(baseIdx).getOrElse(ItemIndex.zero)
            val pref =
              if target.index == n - 1 && delta.steps > 0 && state.anchor == ScrollAnchor.FollowTail
              then AnchorPreference.KeepTail
              else AnchorPreference.Pin
            val next = state.ensureItemVisible(target, heights, area.rows, pref)
            Option.when(next != state)(onState(next))
          end if
        end stepSelect

        def handleKey(key: Key): Option[M] =
          val n = heights.count.value
          val page = area.rows.count.max(1)
          key match
            case Key.Up | Key.Text('k') => stepSelect(ItemDelta(-1))
            case Key.Down | Key.Text('j') => stepSelect(ItemDelta(1))
            case Key.PageUp => stepSelect(ItemDelta(-page))
            case Key.PageDown => stepSelect(ItemDelta(page))
            case Key.Home =>
              if n == 0 then None
              else
                val next =
                  state.ensureItemVisible(ItemIndex.zero, heights, area.rows, AnchorPreference.Pin)
                Option.when(next != state)(onState(next))
            case Key.End =>
              if n == 0 then None
              else
                val next = state.followTail(heights)
                Option.when(next != state)(onState(next))
            case Key.Enter =>
              for
                act <- onActivate
                sel <- state.selected
                if sel.index < n
              yield act(sel)
            case _ => None
          end match
        end handleKey

        val baseCtrl = View.interactiveControl(id)(
          handle = handleKey,
          onMouse = (size, ev, localPt, _, priorFocus) =>
            ev.action match
              case MouseAction.Press(MouseButton.Left) =>
                val hitRowLong =
                  (effScroll.count.toLong + localPt.row.count.toLong).min(Int.MaxValue.toLong)
                if hitRowLong >= heights.totalRowsLong then None
                else
                  heights.itemAtRow(Rows(hitRowLong.toInt)).flatMap { idx =>
                    if priorFocus == Focus.Active && state.selected.contains(idx) &&
                      onActivate.isDefined
                    then onActivate.map(_(idx))
                    else
                      val next =
                        state.ensureItemVisible(idx, heights, size.rows, AnchorPreference.Pin)
                      Option.when(next != state)(onState(next))
                  }
              case MouseAction.Wheel(WheelDirection.Up) =>
                val next = state.scrollBy(RowDelta(-3), heights, size.rows)
                Option.when(next != state)(onState(next))
              case MouseAction.Wheel(WheelDirection.Down) =>
                val next = state.scrollBy(RowDelta(3), heights, size.rows)
                Option.when(next != state)(onState(next))
              case _ => None
        ) { (size, focus) =>
          val rowsCount = size.rows.count
          if rowsCount == 0 || size.columns.count == 0 then Block.empty
          else
            val renderedRows = Array.fill(rowsCount)(Line.plain("").pad(innerCols))
            val curScroll = effScroll.count.toLong
            visibleItemBounds(heights, effScroll, size.rows, state.overscan).foreach {
              case (first, last) =>
                var idx = first.index
                while idx <= last.index do
                  val itemIdx = ItemIndex.parse(idx).getOrElse(ItemIndex.zero)
                  val itemTop = heights.offsetOfLong(itemIdx)
                  val itemH = heights.heightOf(itemIdx).value
                  val selState =
                    if state.selected.contains(itemIdx) then ItemSelection.Selected(focus)
                    else ItemSelection.Unselected
                  val rawLines = renderItem(itemIdx, innerCols, selState).lines
                  // Intersect [itemTop, itemTop + itemH) with [curScroll, curScroll + rowsCount)
                  // so tall or overscan items never iterate outside the visible viewport rows.
                  val visStartRow = (curScroll - itemTop).max(0L)
                  val visEndRow = (curScroll + rowsCount.toLong - itemTop).min(itemH.toLong)
                  if visStartRow < visEndRow then
                    var r = visStartRow
                    while r < visEndRow do
                      val screenRow = (itemTop + r - curScroll).toInt
                      val line =
                        if r < rawLines.size.toLong then
                          rawLines(r.toInt).clip(innerCols).pad(innerCols)
                        else Line.plain("").pad(innerCols)
                      renderedRows(screenRow) = line
                      r += 1L
                  idx += 1
                end while
            }

            val sbTheme = theme.scrollbar
            val trackStyle = theme.roles
              .get(Role.ScrollbarTrack)
              .fold(theme.normal ++ sbTheme.trackStyle)(theme.normal ++ _)
            val thumbStyle = theme.roles
              .get(Role.ScrollbarThumb)
              .fold(
                theme.normal ++ sbTheme.thumbStyle ++
                  (if focus == Focus.Active then theme.active else Style.default)
              )(theme.normal ++ _)

            val finalLines = Vector.tabulate(rowsCount) { r =>
              val baseLine = renderedRows(r)
              vMetrics match
                case None => baseLine
                case Some(m) =>
                  val active = r >= m.start.value && r < m.start.value + m.size.value
                  val barCell =
                    if active then Line.border(sbTheme.thumbVertical, thumbStyle)
                    else Line.border(sbTheme.trackVertical, trackStyle)
                  baseLine ++ barCell
            }
            Block(finalLines)
          end if
        }

        val laid = baseCtrl.layout(area, theme)
        val vlistInspect: Drawing => Vector[RawLayoutNode] = _ =>
          Vector(
            RawLayoutNode(
              kind = NodeKind.VirtualList,
              label = None,
              identity = NodeIdentity.Focusable(id),
              assigned = Rect.atOrigin(area),
              intrinsic = Viewport(
                area.columns,
                Rows(heights.totalRowsLong.min(Int.MaxValue.toLong).toInt)
              )
            )
          )
        vMetrics match
          case None => laid.copy(inspectFor = vlistInspect)
          case Some(m) =>
            val trackRect = Rect(Point(innerCols, Rows(0)), Viewport(Columns(1), area.rows))
            val thumbRect = Rect(
              Point(innerCols, Rows(m.start.value)),
              Viewport(Columns(1), Rows(m.size.value))
            )
            val trackRegion = HitRegion[M](
              HitTarget.Control(id.child("vtrack"), PressFocus.Preserve, PointerCapture.None),
              trackRect,
              trackRect,
              Point.zero,
              (ev, local, _, _) =>
                ev.action match
                  case MouseAction.Press(MouseButton.Left) =>
                    val page = area.rows.count.max(1)
                    val delta =
                      if local.row.count < m.start.value then Some(RowDelta(-page))
                      else if local.row.count >= m.start.value + m.size.value then
                        Some(RowDelta(page))
                      else None
                    delta.flatMap { d =>
                      val next = state.scrollBy(d, heights, area.rows)
                      Option.when(next != state)(onState(next))
                    }
                  case MouseAction.Wheel(WheelDirection.Up) =>
                    val next = state.scrollBy(RowDelta(-3), heights, area.rows)
                    Option.when(next != state)(onState(next))
                  case MouseAction.Wheel(WheelDirection.Down) =>
                    val next = state.scrollBy(RowDelta(3), heights, area.rows)
                    Option.when(next != state)(onState(next))
                  case _ => None
            )
            val thumbRegion = HitRegion[M](
              HitTarget.Control(id.child("vthumb"), PressFocus.Preserve, PointerCapture.Drag),
              thumbRect,
              trackRect,
              Point.zero,
              (ev, _, refRect, _) =>
                ev.action match
                  case MouseAction.Drag(MouseButton.Left) =>
                    val travel = (area.rows.count - m.size.value).max(0)
                    val maxY = maxScroll.count
                    if travel > 0 && maxY > 0 then
                      val signedRow = ev.position.row.count - refRect.y.count
                      val centered = (signedRow - m.size.value / 2).max(0).min(travel)
                      val nextY =
                        ((centered.toLong * maxY.toLong + travel.toLong / 2L) / travel.toLong).toInt
                          .max(0)
                          .min(maxY)
                      val next = state.scrollToRow(Rows(nextY), heights, area.rows)
                      Option.when(next != state)(onState(next))
                    else None
                  case _ => None
            )
            laid.copy(
              regionsFor = drawing =>
                val baseRegions = laid.regionsFor(drawing).map { reg =>
                  if reg.id.contains(id) then
                    val clipped = reg.rect.copy(size = Viewport(innerCols, reg.rect.size.rows))
                    reg.copy(rect = clipped, referenceRect = clipped)
                  else reg
                }
                baseRegions ++ Vector(trackRegion, thumbRegion)
              ,
              inspectFor = vlistInspect
            )
        end match
      ,
      LayoutSpec(),
      (available, _) =>
        Viewport(
          available.columns,
          Rows(heights.totalRowsLong.min(available.rows.count.toLong).toInt)
        )
    )
  end draw
end VirtualListView
