package moonrockz.lander.tui

/** Decoration budget shared by reports, lists and grids. Field widths exclude decoration. */
final private[tui] class TableFrame(
    theme: Theme,
    size: Viewport,
    total: Rows,
    marker: Columns,
    minimum: Columns,
    minCell: Columns = Columns(1)
):
  private val table = theme.table
  private val width = size.columns.count
  private val height = size.rows.count
  private val digits = (total.count - 1).max(0).toString.length
  private val fields = minimum.count.max(1)
  private val content = fields * minCell.count
  private val gutter = if width >= marker.count + content then marker.count else 0
  private val room = width - gutter
  private val borders = table.borders.filter(_ => room >= content + fields + 1 && height >= 4)
  private val divide = borders.size
  private val hasIndex = table.showIndex == RowIndex.Visible &&
    room >= content + digits + divide * (fields + 2) + (if borders.isEmpty then 1 else 0)
  private val count = fields + (if hasIndex then 1 else 0)
  private val indexWidth = if hasIndex then digits else 0
  private val pad = table.padding.count.min(
    ((room - content - indexWidth - (count + 1) * divide) / (2 * count)).max(0)
  )
  private val indexGap = if hasIndex && borders.isEmpty && pad == 0 then 1 else 0

  /** Every field is charged one trailing divider, including the last. */
  val spacing: Columns = Columns(2 * pad + divide)
  private val gap =
    if marker.count == 0 && spacing.count == 0 && room - indexGap - indexWidth >= content + fields - 1
    then 1
    else 0
  val available: Columns = Columns(
    room - divide - indexWidth - indexGap - (fields - 1) * gap -
      (if hasIndex then spacing.count else 0)
  )

  private val heading = height >= 2
  private val rule = borders.isDefined && table.separators != Separators.None && height >= 5
  private val between = rule && table.separators == Separators.EveryRow
  private val bodyHeight = (height - 2 * divide - (if heading then 1 else 0) -
    (if rule then 1 else 0)).max(0)
  val capacity: Rows = Rows(if between then bodyHeight / 2 + bodyHeight % 2 else bodyHeight)

  def start(cursor: Rows): Rows =
    Rows((cursor.count - capacity.count / 2).min(total.count - capacity.count))

  /** Map a 0-based local row inside this rendered frame to a data-row index, if any. */
  def rowAt(localRow: Rows, cursor: Rows): Option[Rows] =
    val topRows = borders.size
    val headerRows = if heading || total.count == 0 then 1 else 0
    val first = start(cursor).count
    val visibleCount = (total.count - first).max(0).min(capacity.count)
    val separatorRows = if borders.isDefined && rule && visibleCount > 0 then 1 else 0
    val bodyTop = topRows + headerRows + separatorRows
    if localRow.count < bodyTop || localRow.count >= height || visibleCount == 0 then None
    else
      val offset = localRow.count - bodyTop
      if between then
        if (offset & 1) == 1 then None
        else
          val rel = offset / 2
          Option.when(rel < visibleCount)(Rows(first + rel))
      else Option.when(offset < visibleCount)(Rows(first + offset))
  end rowAt

  private val edge = theme.normal ++ table.borderStyle
  private val blank = " " * pad

  private def horizontal(widths: Vector[Columns], line: BorderRule): Line =
    val segments = if hasIndex then Columns(digits) +: widths else widths
    val left = Line.plain(" " * gutter) ++ Line.border(line.left, edge)
    segments.zipWithIndex.foldLeft(left) { case (out, (w, i)) =>
      val join = if i == segments.size - 1 then line.right else line.junction
      out ++ Line.border(line.horizontal, edge, Columns(w.count + 2 * pad)) ++ Line.border(
        join,
        edge
      )
    }

  private def row(
      prefix: String,
      index: Option[Rows],
      state: RowState,
      cells: Vector[Line]
  ): Line =
    val base = index match
      case None => theme(Tone.Heading) ++ table.header
      case Some(n) =>
        theme.normal ++ table.body ++
          (if n.count % 2 == 1 then table.alternateRow else Style.default)
    val highlight = state.overlay(theme) ++
      (if state.cursor.isDefined then table.selectedRow else Style.default)
    val divider = borders.fold(Line.plain(""))(b => Line.border(b.vertical, edge))
    val start = Line
      .plain(prefix, Tone.Active)
      .pad(Columns(gutter))
      .resolve(theme)
      .mapStyle(span => span.style ++ highlight) ++ divider
    def append(line: Line, cell: Line, style: Style): Line =
      line ++ Line.styled(blank, style) ++ cell ++ Line.styled(blank, style) ++ divider
    val numbered = if !hasIndex then start
    else
      val label = index.fold("#")(_.count.toString)
      val style = base ++ table.index ++ highlight
      append(start, Line.styled(" " * (digits - label.length) + label, style), style) ++
        Line.plain(" " * indexGap)
    cells.zipWithIndex.foldLeft(numbered) { case (out, (cell, i)) =>
      val styled = cell.mapStyle { span =>
        val emphasis = if span.tone == Tone.Active then theme.active else Style.default
        base ++ emphasis ++ span.explicitStyle ++ highlight
      }
      val before = if i == 0 || gap == 0 then out else out ++ Line.plain(" ")
      append(before, styled, base ++ highlight)
    }
  end row

  /** The body carries absolute row positions so scrolling preserves indices and stripes. */
  def render(
      widths: Vector[Columns],
      titles: => Vector[Line],
      rows: Vector[TableFrame.Row]
  ): View =
    val top = borders.map(b => horizontal(widths, b.top)).toVector
    val header =
      if heading || total.count == 0 then Vector(row("", None, RowState(None, Mark.Clear), titles))
      else Vector.empty
    val separator =
      borders.filter(_ => rule && rows.nonEmpty).map(b => horizontal(widths, b.header)).toVector
    val middle = borders.filter(_ => between).map(b => horizontal(widths, b.row)).toVector
    val body = rows.zipWithIndex.flatMap { (r, i) =>
      val before = if i == 0 then Vector.empty else middle
      before :+ row(r.marker, Some(r.index), r.state, r.cells)
    }
    val bottom = borders.map(b => horizontal(widths, b.bottom)).toVector
    View(top ++ header ++ separator ++ body ++ bottom).fit(size).resolve(theme)
  end render
end TableFrame

private[tui] object TableFrame:
  final case class Row(index: Rows, marker: String, state: RowState, cells: Vector[Line])
