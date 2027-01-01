package moonrockz.lander.tui

/** Signed horizontal scroll step in display columns. */
opaque type ColumnDelta = Int
object ColumnDelta:
  val zero: ColumnDelta = 0
  def apply(steps: Int): ColumnDelta = steps
  extension (delta: ColumnDelta) def steps: Int = delta

/** Signed vertical scroll step in rows. */
opaque type RowDelta = Int
object RowDelta:
  val zero: RowDelta = 0
  def apply(steps: Int): RowDelta = steps
  extension (delta: RowDelta) def steps: Int = delta

/** Typed two-axis scroll displacement. */
final case class ScrollDelta(x: ColumnDelta = ColumnDelta.zero, y: RowDelta = RowDelta.zero)

/** Non-negative scroll position along both axes. */
final case class ScrollOffset(x: Columns = Columns(0), y: Rows = Rows(0))

/** Which axes a scroll container allows scrolling on. */
enum ScrollAxes:
  case Vertical, Horizontal, Both

  def allowsVertical: Boolean = this match
    case Vertical | Both => true
    case Horizontal => false

  def allowsHorizontal: Boolean = this match
    case Horizontal | Both => true
    case Vertical => false

/** Visibility rule for scrollbars. */
enum ScrollbarPolicy:
  case Auto, Always, Never

/** Checked positive scrollbar track length (`>= 1`). */
type TrackLength = ScrollbarMetrics.TrackLength

/** Checked non-negative scrollbar thumb offset (`0 <= start <= track - size`). */
type ThumbOffset = ScrollbarMetrics.ThumbOffset

/** Checked positive scrollbar thumb length (`1 <= size <= track`). */
type ThumbLength = ScrollbarMetrics.ThumbLength

/** Proportional scrollbar thumb geometry; constructible only through checked factory methods. */
final class ScrollbarMetrics private (
    val track: TrackLength,
    val start: ThumbOffset,
    val size: ThumbLength
):
  override def equals(other: Any): Boolean = other match
    case that: ScrollbarMetrics =>
      track == that.track && start == that.start && size == that.size
    case _ => false
  override def hashCode(): Int =
    31 * (31 * track.hashCode + start.hashCode) + size.hashCode
  override def toString: String = s"ScrollbarMetrics(track=$track, start=$start, size=$size)"

object ScrollbarMetrics:
  opaque type TrackLength = Int
  object TrackLength:
    extension (length: TrackLength) def value: Int = length

  opaque type ThumbOffset = Int
  object ThumbOffset:
    extension (offset: ThumbOffset) def value: Int = offset

  opaque type ThumbLength = Int
  object ThumbLength:
    extension (length: ThumbLength) def value: Int = length

  final private case class TrackSpan(value: Int)
  final private case class ContentSpan(value: Int)
  final private case class ViewportSpan(value: Int)
  final private case class OffsetSpan(value: Int)

  private def compute(
      track: TrackSpan,
      content: ContentSpan,
      viewport: ViewportSpan,
      offset: OffsetSpan
  ): Option[ScrollbarMetrics] =
    val trackLen = track.value
    val contentExtent = content.value
    val viewportExtent = viewport.value
    val currentOffset = offset.value
    if trackLen <= 0 then None
    else if contentExtent <= viewportExtent || contentExtent <= 0 || viewportExtent <= 0 then
      Some(new ScrollbarMetrics(trackLen, 0, trackLen))
    else
      val thumbSize =
        ((trackLen.toLong * viewportExtent.toLong) / contentExtent.toLong)
          .max(1L)
          .min(trackLen.toLong)
          .toInt
      val maxOff = (contentExtent - viewportExtent).max(1)
      val clamped = currentOffset.max(0).min(maxOff)
      val travel = trackLen - thumbSize
      val thumbStart =
        if travel == 0 then 0
        else
          (((clamped.toLong * travel.toLong) + (maxOff.toLong / 2L)) / maxOff.toLong).toInt
            .min(travel)
      Some(new ScrollbarMetrics(trackLen, thumbStart, thumbSize))
    end if
  end compute

  /** Compute vertical scrollbar thumb metrics; returns `None` when `track` is zero rows. */
  def vertical(
      track: Rows,
      content: Viewport,
      viewport: Viewport,
      offset: ScrollOffset
  ): Option[ScrollbarMetrics] =
    compute(
      TrackSpan(track.count),
      ContentSpan(content.rows.count),
      ViewportSpan(viewport.rows.count),
      OffsetSpan(offset.y.count)
    )

  /** Compute horizontal scrollbar thumb metrics; returns `None` when `track` is zero columns. */
  def horizontal(
      track: Columns,
      content: Viewport,
      viewport: Viewport,
      offset: ScrollOffset
  ): Option[ScrollbarMetrics] =
    compute(
      TrackSpan(track.count),
      ContentSpan(content.columns.count),
      ViewportSpan(viewport.columns.count),
      OffsetSpan(offset.x.count)
    )
end ScrollbarMetrics

/** Themeable single-column scrollbar glyphs and styles. */
final case class ScrollbarTheme(
    trackVertical: BorderGlyph,
    thumbVertical: BorderGlyph,
    trackHorizontal: BorderGlyph,
    thumbHorizontal: BorderGlyph,
    corner: BorderGlyph,
    trackStyle: Style = Style.dim,
    thumbStyle: Style = Style.default
)

object ScrollbarTheme:
  private def glyph(c: Char): BorderGlyph = BorderGlyph.parse(c).fold(sys.error, identity)

  /** Dashed track and heavy thumb stay distinct in both UTF-8 and US-ASCII mono fallbacks. */
  val unicode: ScrollbarTheme =
    ScrollbarTheme(glyph('┆'), glyph('┃'), glyph('┄'), glyph('━'), glyph(' '))

  val ascii: ScrollbarTheme =
    ScrollbarTheme(glyph('|'), glyph('#'), glyph('-'), glyph('='), glyph(' '))

/** Immutable scroll position owned by application state. No cached stale bounds are stored. */
final case class ScrollState(offset: ScrollOffset = ScrollOffset()):
  def maxOffset(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollOffset =
    val maxX =
      if axes.allowsHorizontal then (content.columns.count - viewport.columns.count).max(0) else 0
    val maxY =
      if axes.allowsVertical then (content.rows.count - viewport.rows.count).max(0) else 0
    ScrollOffset(Columns(maxX), Rows(maxY))

  /** Reset inactive axes to zero without requiring layout bounds (e.g. when switching modes). */
  def forAxes(axes: ScrollAxes): ScrollState =
    ScrollState(
      ScrollOffset(
        x = if axes.allowsHorizontal then offset.x else Columns(0),
        y = if axes.allowsVertical then offset.y else Rows(0)
      )
    )

  /** Clamp active axes to `[0, maxOffset]` and reset inactive axes to zero. */
  def clamp(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollState =
    val limit = maxOffset(axes, content, viewport)
    val x = if axes.allowsHorizontal then offset.x.count.min(limit.x.count) else 0
    val y = if axes.allowsVertical then offset.y.count.min(limit.y.count) else 0
    ScrollState(ScrollOffset(Columns(x), Rows(y)))

  def scrollBy(
      delta: ScrollDelta,
      axes: ScrollAxes,
      content: Viewport,
      viewport: Viewport
  ): ScrollState =
    val base = clamp(axes, content, viewport).offset
    val limit = maxOffset(axes, content, viewport)
    val nextX =
      if axes.allowsHorizontal then
        (base.x.count.toLong + delta.x.steps.toLong).max(0L).min(limit.x.count.toLong).toInt
      else 0
    val nextY =
      if axes.allowsVertical then
        (base.y.count.toLong + delta.y.steps.toLong).max(0L).min(limit.y.count.toLong).toInt
      else 0
    ScrollState(ScrollOffset(Columns(nextX), Rows(nextY)))
  end scrollBy

  def scrollVertical(
      delta: RowDelta,
      axes: ScrollAxes,
      content: Viewport,
      viewport: Viewport
  ): ScrollState =
    scrollBy(ScrollDelta(y = delta), axes, content, viewport)

  def scrollHorizontal(
      delta: ColumnDelta,
      axes: ScrollAxes,
      content: Viewport,
      viewport: Viewport
  ): ScrollState =
    scrollBy(ScrollDelta(x = delta), axes, content, viewport)

  def pageDown(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollState =
    scrollVertical(RowDelta((viewport.rows.count - 1).max(1)), axes, content, viewport)

  def pageUp(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollState =
    scrollVertical(RowDelta(-(viewport.rows.count - 1).max(1)), axes, content, viewport)

  def pageRight(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollState =
    scrollHorizontal(ColumnDelta((viewport.columns.count - 1).max(1)), axes, content, viewport)

  def pageLeft(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollState =
    scrollHorizontal(ColumnDelta(-(viewport.columns.count - 1).max(1)), axes, content, viewport)

  def toTop(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollState =
    val base = clamp(axes, content, viewport).offset
    ScrollState(base.copy(y = Rows(0)))

  def toBottom(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollState =
    val base = clamp(axes, content, viewport).offset
    val limit = maxOffset(axes, content, viewport)
    ScrollState(base.copy(y = limit.y))

  def toStart(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollState =
    val base = clamp(axes, content, viewport).offset
    ScrollState(base.copy(x = Columns(0)))

  def toEnd(axes: ScrollAxes, content: Viewport, viewport: Viewport): ScrollState =
    val base = clamp(axes, content, viewport).offset
    val limit = maxOffset(axes, content, viewport)
    ScrollState(base.copy(x = limit.x))

  /** Minimal vertical scroll to bring `[row, row + height)` into the viewport. */
  def ensureVisible(
      row: Rows,
      height: Rows,
      axes: ScrollAxes,
      content: Viewport,
      viewport: Viewport
  ): ScrollState =
    val base = clamp(axes, content, viewport)
    if !axes.allowsVertical || viewport.rows.count == 0 then base
    else
      val y = base.offset.y.count
      val target = row.count
      val span = height.count.max(1)
      val nextY =
        if target < y then target
        else if target.toLong + span.toLong > y.toLong + viewport.rows.count.toLong then
          (target.toLong + span.toLong - viewport.rows.count.toLong).min(target.toLong).toInt
        else y
      ScrollState(base.offset.copy(y = Rows(nextY))).clamp(axes, content, viewport)
  end ensureVisible

  /** Minimal horizontal scroll to bring `[column, column + width)` into the viewport. */
  def ensureVisibleColumn(
      column: Columns,
      width: Columns,
      axes: ScrollAxes,
      content: Viewport,
      viewport: Viewport
  ): ScrollState =
    val base = clamp(axes, content, viewport)
    if !axes.allowsHorizontal || viewport.columns.count == 0 then base
    else
      val x = base.offset.x.count
      val target = column.count
      val span = width.count.max(1)
      val nextX =
        if target < x then target
        else if target.toLong + span.toLong > x.toLong + viewport.columns.count.toLong then
          (target.toLong + span.toLong - viewport.columns.count.toLong).min(target.toLong).toInt
        else x
      ScrollState(base.offset.copy(x = Columns(nextX))).clamp(axes, content, viewport)
  end ensureVisibleColumn

  private[tui] def handle(
      key: app.Key,
      axes: ScrollAxes,
      content: Viewport,
      viewport: Viewport
  ): Option[ScrollState] =
    import app.Key
    key match
      case Key.Up | Key.Text('k') if axes.allowsVertical =>
        Some(scrollVertical(RowDelta(-1), axes, content, viewport))
      case Key.Down | Key.Text('j') if axes.allowsVertical =>
        Some(scrollVertical(RowDelta(1), axes, content, viewport))
      case Key.Left | Key.Text('h') if axes.allowsHorizontal =>
        Some(scrollHorizontal(ColumnDelta(-1), axes, content, viewport))
      case Key.Right | Key.Text('l') if axes.allowsHorizontal =>
        Some(scrollHorizontal(ColumnDelta(1), axes, content, viewport))
      case Key.PageUp if axes.allowsVertical =>
        Some(pageUp(axes, content, viewport))
      case Key.PageDown if axes.allowsVertical =>
        Some(pageDown(axes, content, viewport))
      case Key.PageUp if axes.allowsHorizontal =>
        Some(pageLeft(axes, content, viewport))
      case Key.PageDown if axes.allowsHorizontal =>
        Some(pageRight(axes, content, viewport))
      case Key.Home | Key.Text('g') if axes.allowsVertical =>
        Some(toTop(axes, content, viewport))
      case Key.End | Key.Text('G') if axes.allowsVertical =>
        Some(toBottom(axes, content, viewport))
      case Key.Home | Key.Text('g') if axes.allowsHorizontal =>
        Some(toStart(axes, content, viewport))
      case Key.End | Key.Text('G') if axes.allowsHorizontal =>
        Some(toEnd(axes, content, viewport))
      case _ => None
    end match
  end handle

  /** Non-letter paging keys safe as a fallback when interactive children own letter shortcuts. */
  private[tui] def handlePage(
      key: app.Key,
      axes: ScrollAxes,
      content: Viewport,
      viewport: Viewport
  ): Option[ScrollState] =
    import app.Key
    key match
      case Key.PageUp if axes.allowsVertical =>
        Some(pageUp(axes, content, viewport))
      case Key.PageDown if axes.allowsVertical =>
        Some(pageDown(axes, content, viewport))
      case Key.PageUp if axes.allowsHorizontal =>
        Some(pageLeft(axes, content, viewport))
      case Key.PageDown if axes.allowsHorizontal =>
        Some(pageRight(axes, content, viewport))
      case _ => None
  end handlePage

  /** Scroll by 3 cells per mouse wheel tick; Shift+Wheel pans horizontally when allowed. */
  private[tui] def handleWheel(
      direction: app.WheelDirection,
      modifiers: Option[app.ChordModifiers],
      axes: ScrollAxes,
      content: Viewport,
      viewport: Viewport
  ): Option[ScrollState] =
    import app.WheelDirection
    val step = 3
    val horizontalShift = modifiers.exists(_.shift) && axes.allowsHorizontal
    direction match
      case WheelDirection.Up =>
        if horizontalShift then Some(scrollHorizontal(ColumnDelta(-step), axes, content, viewport))
        else if axes.allowsVertical then
          Some(scrollVertical(RowDelta(-step), axes, content, viewport))
        else if axes.allowsHorizontal then
          Some(scrollHorizontal(ColumnDelta(-step), axes, content, viewport))
        else None
      case WheelDirection.Down =>
        if horizontalShift then Some(scrollHorizontal(ColumnDelta(step), axes, content, viewport))
        else if axes.allowsVertical then
          Some(scrollVertical(RowDelta(step), axes, content, viewport))
        else if axes.allowsHorizontal then
          Some(scrollHorizontal(ColumnDelta(step), axes, content, viewport))
        else None
      case WheelDirection.Left if axes.allowsHorizontal =>
        Some(scrollHorizontal(ColumnDelta(-step), axes, content, viewport))
      case WheelDirection.Right if axes.allowsHorizontal =>
        Some(scrollHorizontal(ColumnDelta(step), axes, content, viewport))
      case _ => None
    end match
  end handleWheel
end ScrollState
