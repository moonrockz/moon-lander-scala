package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Normalized SGR-equivalent style identity (ignoring `Emphasis.Off` flags that emit no SGR code).
  */
final case class CellStyle(
    foreground: Option[Ink],
    background: Option[Ink],
    attributes: Set[Attribute]
):
  def isDefault: Boolean = foreground.isEmpty && background.isEmpty && attributes.isEmpty

  def toStyle: Style =
    Style(
      foreground = foreground,
      background = background,
      modifiers = attributes.iterator.map(_ -> Emphasis.On).toMap
    )

object CellStyle:
  val default: CellStyle = CellStyle(None, None, Set.empty)

  def of(style: Style): CellStyle =
    val attrs = Attribute.values.iterator.filter(style.attributes).toSet
    CellStyle(style.foreground, style.background, attrs)

/** Single display-column cell preserving 2-column wide Unicode lead + continuation pairing. */
enum CellEntry:
  case Glyph(cluster: Grapheme, style: Style)
  case Continuation(style: Style)

  def style: Style

/** Fixed-width row of display-column `CellEntry`s with guaranteed valid wide-cluster pairing. */
final class CellRow private (val cells: Vector[CellEntry]):
  def width: Columns = Columns(cells.size)

  /** Concatenated display text of all glyph cells in this row (display width equals `width`
    * columns).
    */
  def text: String =
    val sb = new StringBuilder(cells.size)
    var i = 0
    while i < cells.size do
      cells(i) match
        case CellEntry.Glyph(g, _) => sb.append(g.value)
        case CellEntry.Continuation(_) => ()
      i += 1
    sb.toString

  /** Reconstruct a styled `Line` with adjacent equivalent-style runs coalesced. */
  def toLine: Line =
    if cells.isEmpty then Line.plain("")
    else
      val runs = Vector.newBuilder[TextRun]
      var i = 0
      while i < cells.size do
        cells(i) match
          case CellEntry.Glyph(g, style) =>
            val eff = CellStyle.of(style)
            val clusters = Vector.newBuilder[Grapheme]
            clusters += g
            i += g.width.count.max(1)
            var same = true
            while i < cells.size && same do
              cells(i) match
                case CellEntry.Glyph(ng, nStyle) if CellStyle.of(nStyle) == eff =>
                  clusters += ng
                  i += ng.width.count.max(1)
                case CellEntry.Continuation(_) =>
                  i += 1
                case _ =>
                  same = false
            runs += TextRun(
              PrintableCells.fromClusters(clusters.result()),
              Tone.Normal,
              Some(style)
            )
          case CellEntry.Continuation(_) =>
            i += 1
      end while
      Line.fromRuns(runs.result())

  override def equals(other: Any): Boolean = other match
    case that: CellRow => cells == that.cells
    case _ => false

  override def hashCode(): Int = cells.hashCode()
  override def toString: String = s"CellRow(${cells.size} cols)"
end CellRow

object CellRow:
  private[app] val blankGrapheme: Grapheme = PrintableCells.spaces(Columns(1)).clusters.head
  val blankCell: CellEntry = CellEntry.Glyph(blankGrapheme, Style.default)

  def blank(width: Columns, defaultStyle: Style = Style.default): CellRow =
    val cell =
      if defaultStyle == Style.default then blankCell
      else CellEntry.Glyph(blankGrapheme, defaultStyle)
    new CellRow(Vector.fill(width.count)(cell))

  /** Materialize a resolved `Line` into exact `width` display-column cells, clipping any width-2
    * glyph that would overflow `width - 1` into a single styled space and padding any remaining
    * columns with `defaultStyle`.
    */
  def fromLine(line: Line, width: Columns, defaultStyle: Style = Style.default): CellRow =
    val cols = width.count
    if cols == 0 then new CellRow(Vector.empty)
    else
      val padCell =
        if defaultStyle == Style.default then blankCell
        else CellEntry.Glyph(blankGrapheme, defaultStyle)
      val out = Vector.newBuilder[CellEntry]
      var x = 0
      var sIdx = 0
      val spans = line.spans
      while sIdx < spans.size && x < cols do
        val span = spans(sIdx)
        val style = span.style
        val clusters = span.text.clusters
        var cIdx = 0
        while cIdx < clusters.size && x < cols do
          val g = clusters(cIdx)
          val w = g.width.count
          if w == 2 then
            if x + 2 <= cols then
              out += CellEntry.Glyph(g, style)
              out += CellEntry.Continuation(style)
              x += 2
            else
              // Width-2 cluster cannot fit at last column -> emit single styled space
              out += CellEntry.Glyph(blankGrapheme, style)
              x += 1
          else
            out += CellEntry.Glyph(g, style)
            x += 1
          cIdx += 1
        end while
        sIdx += 1
      end while
      while x < cols do
        out += padCell
        x += 1
      new CellRow(out.result())
    end if
  end fromLine

  private[app] def fromCells(cells: Vector[CellEntry]): CellRow = new CellRow(cells)
end CellRow

/** Whether the terminal driver should emit `\u001b[K` after resetting SGR at the end of a patch. */
enum TailErase:
  case KeepTail, ClearToEol

/** Minimal contiguous cell-level update on one row starting at `column`. */
final case class CellSpanPatch(
    row: Rows,
    column: Columns,
    spans: Vector[TextRun],
    tail: TailErase = TailErase.KeepTail
)

/** Cell-granularity damage plan emitted by `Snapshot.diffCells`. */
enum CellDamage:
  case Repaint(frame: Block)
  case Patches(patches: Vector[CellSpanPatch])

/** Pure cross-compiled cell-level frame differ and reference in-memory virtual screen applier. */
object CellDiff:
  private val coalesceGapCols: Int = 3

  private def cellEquivalent(a: CellEntry, b: CellEntry): Boolean = (a, b) match
    case (CellEntry.Glyph(ga, sa), CellEntry.Glyph(gb, sb)) =>
      ga == gb && CellStyle.of(sa) == CellStyle.of(sb)
    case (CellEntry.Continuation(sa), CellEntry.Continuation(sb)) =>
      CellStyle.of(sa) == CellStyle.of(sb)
    case _ => false

  private def isDefaultBlank(cell: CellEntry): Boolean = cell match
    case CellEntry.Glyph(g, st) => g.value == " " && CellStyle.of(st).isDefault
    case CellEntry.Continuation(_) => false

  /** Ordered half-open column range `[start, end)` with `start.count <= end.count`. */
  final private class ColRange private (val start: Columns, val end: Columns):
    def isEmpty: Boolean = start.count >= end.count
    def nonEmpty: Boolean = start.count < end.count

  private object ColRange:
    def apply(start: Columns, end: Columns): ColRange =
      if start.count <= end.count then new ColRange(start, end)
      else new ColRange(start, start)

  private def isWideLead(row: CellRow, col: Columns): Boolean =
    val c = col.count
    c < row.cells.size && (row.cells(c) match
      case CellEntry.Glyph(g, _) => g.width.count == 2
      case _ => false)

  private def isContinuation(row: CellRow, col: Columns): Boolean =
    val c = col.count
    c < row.cells.size && row.cells(c).isInstanceOf[CellEntry.Continuation]

  /** Expand `range` so neither boundary splits a 2-column glyph in `oldRow` or `newRow`. */
  private def alignToClusterBoundaries(
      oldRow: CellRow,
      newRow: CellRow,
      range: ColRange
  ): ColRange =
    val cols = newRow.cells.size
    var s = range.start.count.min(cols)
    var e = range.end.count.max(s).min(cols)
    var changed = true
    while changed do
      changed = false
      if s > 0 && (isContinuation(newRow, Columns(s)) || isContinuation(oldRow, Columns(s))) then
        s -= 1
        changed = true
      if e > s && e < cols &&
        (isContinuation(newRow, Columns(e)) || isContinuation(oldRow, Columns(e)))
      then
        e += 1
        changed = true
      if e > s && e - 1 < cols && e < cols &&
        (isWideLead(newRow, Columns(e - 1)) || isWideLead(oldRow, Columns(e - 1)))
      then
        // e - 1 is a width-2 lead, so its continuation is at e -> include e
        e += 1
        changed = true
    end while
    ColRange(Columns(s), Columns(e))
  end alignToClusterBoundaries

  private def encodeSlice(row: CellRow, range: ColRange): Vector[TextRun] =
    if range.isEmpty then Vector.empty
    else
      val endExcl = range.end.count.min(row.cells.size)
      val out = Vector.newBuilder[TextRun]
      var i = range.start.count
      while i < endExcl do
        row.cells(i) match
          case CellEntry.Glyph(g, style) =>
            val eff = CellStyle.of(style)
            val clusters = Vector.newBuilder[Grapheme]
            clusters += g
            i += g.width.count.max(1)
            var same = true
            while i < endExcl && same do
              row.cells(i) match
                case CellEntry.Glyph(ng, nStyle) if CellStyle.of(nStyle) == eff =>
                  clusters += ng
                  i += ng.width.count.max(1)
                case CellEntry.Continuation(_) =>
                  i += 1
                case _ =>
                  same = false
            out += TextRun(PrintableCells.fromClusters(clusters.result()), Tone.Normal, Some(style))
          case CellEntry.Continuation(_) =>
            i += 1
      end while
      out.result()

  private def diffRow(rowIdx: Rows, oldRow: CellRow, newRow: CellRow): Vector[CellSpanPatch] =
    val cols = newRow.cells.size
    if cols == 0 then Vector.empty
    else
      // Collect raw dirty ranges aligned to cluster boundaries
      val rawRanges = Vector.newBuilder[ColRange]
      var c = 0
      while c < cols do
        if !cellEquivalent(oldRow.cells(c), newRow.cells(c)) then
          val start = c
          c += 1
          while c < cols && !cellEquivalent(oldRow.cells(c), newRow.cells(c)) do c += 1
          rawRanges += alignToClusterBoundaries(
            oldRow,
            newRow,
            ColRange(Columns(start), Columns(c))
          )
        else c += 1
      val ranges = rawRanges.result()
      if ranges.isEmpty then Vector.empty
      else
        // Merge overlapping or closely separated (<= coalesceGapCols) ranges
        val merged = Vector.newBuilder[ColRange]
        var cur = ranges.head
        var i = 1
        while i < ranges.size do
          val next = ranges(i)
          if next.start.count <= cur.end.count + coalesceGapCols then
            cur = ColRange(cur.start, Columns(cur.end.count.max(next.end.count)))
          else
            merged += cur
            cur = next
          i += 1
        merged += cur
        val finalRanges = merged.result()

        // Find rightmost non-default-blank column in newRow for BCE-safe ClearToEol optimization
        var newContentEnd = cols
        while newContentEnd > 0 && isDefaultBlank(newRow.cells(newContentEnd - 1)) do
          newContentEnd -= 1

        val out = Vector.newBuilder[CellSpanPatch]
        var idx = 0
        while idx < finalRanges.size do
          val range = finalRanges(idx)
          val isLast = idx == finalRanges.size - 1
          if isLast && range.end.count == cols && newContentEnd < cols && (cols - newContentEnd) >= 3
          then
            // Emit non-blank prefix [s, newContentEnd) and ClearToEol for the default-blank tail
            val emitEnd = Columns(newContentEnd.max(range.start.count))
            val spans = encodeSlice(newRow, ColRange(range.start, emitEnd))
            out += CellSpanPatch(rowIdx, range.start, spans, TailErase.ClearToEol)
          else
            val spans = encodeSlice(newRow, range)
            out += CellSpanPatch(rowIdx, range.start, spans, TailErase.KeepTail)
          idx += 1
        out.result()
      end if
    end if
  end diffRow

  /** Compute minimal cell-granularity damage from `previous` to `current`. */
  def diff(previous: Option[Snapshot], current: Snapshot): CellDamage = previous match
    case Some(old) if old.size == current.size =>
      val width = current.size.columns
      val rowLimit =
        math.max(old.frame.lines.size, current.frame.lines.size).min(current.size.rows.count)
      val patches = Vector.newBuilder[CellSpanPatch]
      var r = 0
      while r < rowLimit do
        val oldLineOpt = old.frame.lines.lift(r)
        val newLineOpt = current.frame.lines.lift(r)
        if oldLineOpt != newLineOpt then
          val oldRow = oldLineOpt.fold(CellRow.blank(width))(CellRow.fromLine(_, width))
          val newRow = newLineOpt.fold(CellRow.blank(width))(CellRow.fromLine(_, width))
          patches ++= diffRow(Rows(r), oldRow, newRow)
        r += 1
      CellDamage.Patches(patches.result())
    case _ => CellDamage.Repaint(current.frame)

  /** Reference in-memory virtual screen grid proving patch-application equivalence in tests. */
  final class Grid private (val size: Viewport, val rows: Vector[CellRow]):
    def applyDamage(damage: CellDamage): Grid = applyDamage(damage, size)

    /** Apply cell damage with an explicit target viewport (preserving resizes on `Repaint`). */
    def applyDamage(damage: CellDamage, targetSize: Viewport): Grid = damage match
      case CellDamage.Repaint(frame) => Grid.fromSnapshot(Snapshot(targetSize, frame))
      case CellDamage.Patches(patches) =>
        val mutable = rows.map(_.cells.toArray).toArray
        val cols = size.columns.count
        patches.foreach { patch =>
          val r = patch.row.count
          if r >= 0 && r < mutable.length then
            val arr = mutable(r)
            var x = patch.column.count
            patch.spans.foreach { run =>
              val st = run.style
              run.text.clusters.foreach { g =>
                val w = g.width.count
                if w == 2 then
                  if x + 2 <= cols then
                    arr(x) = CellEntry.Glyph(g, st)
                    arr(x + 1) = CellEntry.Continuation(st)
                    x += 2
                  else if x < cols then
                    arr(x) = CellEntry.Glyph(CellRow.blankGrapheme, st)
                    x += 1
                else if x < cols then
                  arr(x) = CellEntry.Glyph(g, st)
                  x += 1
              }
            }
            patch.tail match
              case TailErase.ClearToEol =>
                var k = x
                while k < cols do
                  arr(k) = CellRow.blankCell
                  k += 1
              case TailErase.KeepTail => ()
          end if
        }
        new Grid(size, mutable.iterator.map(a => CellRow.fromCells(a.toVector)).toVector)

    def equivalentTo(other: Grid): Boolean =
      size == other.size &&
        rows.size == other.rows.size &&
        rows.zip(other.rows).forall { (a, b) =>
          a.cells.size == b.cells.size &&
          a.cells.zip(b.cells).forall((ca, cb) => cellEquivalent(ca, cb))
        }
  end Grid

  object Grid:
    def fromSnapshot(snapshot: Snapshot): Grid =
      val w = snapshot.size.columns
      val h = snapshot.size.rows.count
      val rows = Vector.tabulate(h) { r =>
        snapshot.frame.lines.lift(r).fold(CellRow.blank(w))(CellRow.fromLine(_, w))
      }
      new Grid(snapshot.size, rows)
end CellDiff
