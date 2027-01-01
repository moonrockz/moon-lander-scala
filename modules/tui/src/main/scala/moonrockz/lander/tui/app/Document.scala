package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Styled, indexed text. Sections can be diff hunks, log groups or any caller-selected rows. */
final case class Document private (
    lines: Vector[Line],
    sections: Vector[Rows],
    cursor: Rows,
    offset: Columns,
    query: String
):
  def current: Option[Line] = lines.lift(cursor.count)

  private lazy val needle = query.toLowerCase(java.util.Locale.ROOT)

  final private case class MatchSpan(start: Columns, width: Columns)

  private def locate(line: Line): Option[MatchSpan] =
    if needle.isEmpty then None
    else
      val clusters = line.spans.flatMap(_.text.clusters)
      if clusters.isEmpty then None
      else
        val fullText = line.text
        val lowered = fullText.toLowerCase(java.util.Locale.ROOT)
        val pos = lowered.indexOf(needle)
        if pos < 0 then None
        else
          val charToCluster = new Array[Int](lowered.length)
          if lowered.length == fullText.length then
            var c = 0
            var offset = 0
            while c < clusters.size do
              val len = clusters(c).value.length
              var k = 0
              while k < len do
                charToCluster(offset + k) = c
                k += 1
              offset += len
              c += 1
          else
            var c = 0
            var offset = 0
            while c < clusters.size && offset < lowered.length do
              val partLen = clusters(c).value.toLowerCase(java.util.Locale.ROOT).length
              var k = 0
              while k < partLen && offset + k < lowered.length do
                charToCluster(offset + k) = c
                k += 1
              offset += partLen
              c += 1
            while offset < lowered.length do
              charToCluster(offset) = clusters.size - 1
              offset += 1
          end if
          val startCluster = charToCluster(pos)
          val endCluster = charToCluster((pos + needle.length - 1).min(charToCluster.length - 1))
          val startCol = Columns(clusters.iterator.take(startCluster).map(_.width.count).sum)
          val matchCols =
            Columns(clusters.iterator.slice(startCluster, endCluster + 1).map(_.width.count).sum)
          Some(MatchSpan(startCol, matchCols))
        end if
      end if

  lazy val hasMatch: Boolean = query.nonEmpty && lines.exists(line => locate(line).isDefined)

  def select(row: Rows): Document =
    copy(cursor = Rows(row.count.min(lines.size - 1)), offset = Columns(0))

  /** Start at the first matching line. Empty input clears the search. */
  def find(text: String): Document =
    val next = copy(query = text, offset = Columns(0))
    if text.isEmpty then next else next.seek(lines.indices.iterator.map(Rows.apply))

  private def seek(indices: Iterator[Rows]): Document =
    indices
      .flatMap { i =>
        lines
          .lift(i.count)
          .flatMap(locate)
          .map(span => copy(cursor = i, offset = span.start))
      }
      .nextOption()
      .getOrElse(this)

  private def highlight(line: Line, theme: Theme): Line = locate(line) match
    case None => line
    case Some(MatchSpan(start, matchWidth)) =>
      val hit =
        line.drop(start).clip(matchWidth).resolve(theme).mapStyle(_.style.underline)
      line.clip(start) ++ hit ++ line.drop(Columns(start.count + matchWidth.count))

  private def pan(to: Columns, width: Columns): Document =
    val length = current.fold(0)(_.width.count)
    copy(offset = Columns(to.count.min(length - width.count)))

  private[app] def handle(key: Key, size: Viewport): Option[Document] =
    val row = cursor.count
    val width = Document.content(size.columns)
    val left = pan(offset, width).offset.count
    key match
      case Key.Up | Key.Text('k') => Some(select(Rows(row - 1)))
      case Key.Down | Key.Text('j') => Some(select(Rows(row + 1)))
      case Key.PageUp => Some(select(Rows(row - size.rows.count)))
      case Key.PageDown => Some(select(Rows(row + size.rows.count.min(lines.size - row))))
      case Key.Home | Key.Text('g') => Some(select(Rows(0)))
      case Key.End | Key.Text('G') => Some(select(Rows(lines.size - 1)))
      case Key.Left | Key.Text('h') => Some(pan(Columns(left - 1), width))
      case Key.Right | Key.Text('l') => Some(pan(Columns(left + 1), width))
      case Key.Text('[') => Some(sections.reverseIterator.find(_.count < row).fold(this)(select))
      case Key.Text(']') => Some(sections.find(_.count > row).fold(this)(select))
      case Key.Text('n') if query.nonEmpty && lines.nonEmpty =>
        Some(seek(((row + 1 until lines.size).iterator ++ (0 to row).iterator).map(Rows.apply)))
      case Key.Text('N') if query.nonEmpty && lines.nonEmpty =>
        Some(
          seek(
            ((0 until row).reverseIterator ++ (row until lines.size).reverseIterator)
              .map(Rows.apply)
          )
        )
      case _ => None
    end match
  end handle

  private[app] def draw(size: Viewport, focus: Focus, theme: Theme): Block =
    val width = Document.content(size.columns)
    val start = (cursor.count - size.rows.count / 2).min(lines.size - size.rows.count).max(0)
    val left = pan(offset, width).offset
    Block(lines.slice(start, start + size.rows.count).zipWithIndex.map { (line, i) =>
      val marker =
        if cursor.count != start + i then "  " else if focus == Focus.Active then "> " else "* "
      Line.plain(marker.take(size.columns.count - width.count), Tone.Active) ++ highlight(
        line,
        theme
      ).drop(left).clip(width)
    })
end Document

object Document:
  private def content(width: Columns): Columns =
    if width.count < 3 then width else Columns(width.count - 2)

  def apply(lines: Vector[Line], sections: Vector[Rows] = Vector.empty): Document =
    new Document(
      lines,
      sections.filter(_.count < lines.size).distinct.sortBy(_.count),
      Rows(0),
      Columns(0),
      ""
    )

  /** Presentation only. No parsing of paths, patch application or Git dependencies. */
  def patch(raw: Vector[String]): Document =
    val lines = raw.map { text =>
      val tone =
        if text.startsWith("@@") then Tone.Heading
        else if text.startsWith("diff ") || text.startsWith("--- ") || text.startsWith("+++ ") then
          Tone.Hint
        else if text.startsWith("+") then Tone.Success
        else if text.startsWith("-") then Tone.Failure
        else Tone.Normal
      Line.plain(text, tone)
    }
    Document(lines, raw.indices.collect { case i if raw(i).startsWith("@@") => Rows(i) }.toVector)
end Document
