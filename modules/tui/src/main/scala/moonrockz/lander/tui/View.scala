package moonrockz.lander.tui

/** Dimensions from a device can be zero or negative during a resize. */
opaque type Columns = Int
object Columns:
  def apply(reported: Int): Columns = reported.max(0)
  extension (columns: Columns) def count: Int = columns

/** Available lines in the viewport. */
opaque type Rows = Int
object Rows:
  def apply(reported: Int): Rows = reported.max(0)
  extension (rows: Rows) def count: Int = rows

/** Usable dimensions after any space reserved by the driver. */
final case class Viewport(columns: Columns, rows: Rows)

/** Semantic emphasis independent of terminal color support. */
enum Tone:
  case Normal, Heading, Active, Success, Failure, Hint

/** A sanitized run of cells with one semantic style. */
final case class TextRun private[tui] (
    text: PrintableCells,
    tone: Tone,
    private val resolved: Option[Style] = None
):
  private[tui] def explicitStyle: Style = resolved.getOrElse(Style.default)
  private[tui] def resolvedStyle: Option[Style] = resolved
  def style: Style = resolved.getOrElse(Theme.dark(tone))
  private[tui] def styled(theme: Theme): TextRun =
    if resolved.isDefined then this else copy(resolved = Some(theme(tone)))

/** Each grapheme cluster occupies 1 or 2 display columns. Only plain constructs runs from
  * application strings.
  */
final case class Line private (spans: Vector[TextRun]):
  def text: String = spans.iterator.map(_.text.value).mkString
  def width: Columns = Columns(spans.iterator.map(_.text.width.count).sum)
  def tone: Tone = spans.headOption.fold(Tone.Normal)(_.tone)
  def ++(other: Line): Line = Line(spans ++ other.spans)
  private[tui] def resolve(theme: Theme): Line = Line(spans.map(_.styled(theme)))
  private[tui] def mapStyle(f: TextRun => Style): Line =
    Line(spans.map(span => TextRun(span.text, span.tone, Some(f(span)))))
  private[tui] def paint(style: Style): Line =
    Line(spans.map(span => TextRun(span.text, span.tone, Some(style))))

  def clip(columns: Columns): Line =
    val (kept, _) = spans.foldLeft((Vector.empty[TextRun], columns.count)) {
      case ((parts, left), part) =>
        if left == 0 then (parts, 0)
        else
          val partWidth = part.text.width.count
          if partWidth <= left then (parts :+ part, left - partWidth)
          else
            val sliced = part.text.take(Columns(left))
            val next = if sliced.value.isEmpty then parts else parts :+ part.copy(text = sliced)
            (next, 0)
    }
    Line(kept)

  private[tui] def drop(columns: Columns): Line =
    val (rest, _) = spans.foldLeft((Vector.empty[TextRun], columns.count)) {
      case ((parts, left), part) =>
        if left == 0 then (parts :+ part, 0)
        else
          val partWidth = part.text.width.count
          if left >= partWidth then (parts, left - partWidth)
          else (parts :+ part.copy(text = part.text.drop(Columns(left))), 0)
    }
    Line(rest)

  def pad(columns: Columns): Line =
    val clipped = clip(columns)
    val remaining = Columns(columns.count - clipped.width.count)
    if remaining.count == 0 then clipped
    else Line(clipped.spans :+ TextRun(PrintableCells.spaces(remaining), Tone.Normal))

  /** Fit the line within `columns`, applying an overflow marker when truncated. */
  def truncate(columns: Columns, overflow: Overflow = Overflow.Clip): Line =
    if width.count <= columns.count then this
    else
      overflow match
        case Overflow.Clip => clip(columns)
        case Overflow.Ellipsis(marker) =>
          val limit = columns.count
          val markerWidth = marker.width.count
          if limit == 0 then Line(Vector.empty)
          else if limit < markerWidth then clip(columns)
          else
            val prefix = clip(Columns(limit - markerWidth))
            val carrier = prefix.spans.reverseIterator
              .find(_.text.value.nonEmpty)
              .orElse(spans.find(_.text.value.nonEmpty))
              .orElse(spans.headOption)
            val markerTone = carrier.fold(Tone.Normal)(_.tone)
            val markerResolved = carrier.flatMap(_.resolvedStyle)
            Line(prefix.spans :+ TextRun(marker.cells, markerTone, markerResolved))

  /** Align a line inside `columns`, truncating according to `overflow` when wider. */
  def align(
      columns: Columns,
      alignment: Alignment,
      overflow: Overflow = Overflow.Clip
  ): Line =
    val fitted = truncate(columns, overflow)
    val gap = (columns.count - fitted.width.count).max(0)
    if gap == 0 then fitted
    else
      val left = alignment match
        case Alignment.Left => 0
        case Alignment.Right => gap
        case Alignment.Center => gap / 2
      val right = gap - left
      val leading =
        if left == 0 then Vector.empty
        else Vector(TextRun(PrintableCells.spaces(Columns(left)), Tone.Normal))
      val trailing =
        if right == 0 then Vector.empty
        else Vector(TextRun(PrintableCells.spaces(Columns(right)), Tone.Normal))
      Line(leading ++ fitted.spans ++ trailing)
  end align

  /** Wrap this styled line within `columns`, preserving span styles across line breaks. */
  def wrap(columns: Columns, mode: Wrap = Wrap.Word): Vector[Line] =
    Line.PositiveColumnsScope.PositiveColumns.from(columns) match
      case None => Vector.empty
      case Some(limit) =>
        if mode == Wrap.NoWrap then Vector(clip(columns))
        else Line.wrapStyled(spans, limit, mode)
end Line

object Line:
  def styled(raw: String, style: Style): Line = plain(raw).paint(style)
  private[tui] def fromRuns(spans: Vector[TextRun]): Line = Line(spans)
  private[tui] def border(glyph: BorderGlyph, style: Style, count: Columns = Columns(1)): Line =
    Line(Vector(TextRun(PrintableCells.border(glyph, count), Tone.Normal, Some(style))))
  def plain(raw: String, tone: Tone = Tone.Normal): Line =
    Line(Vector(TextRun(PrintableCells.sanitize(raw), tone)))

  private object PositiveColumnsScope:
    opaque type PositiveColumns = Int
    object PositiveColumns:
      def from(columns: Columns): Option[PositiveColumns] =
        if columns.count > 0 then Some(columns.count) else None
      extension (cols: PositiveColumns)
        def count: Int = cols
        def toColumns: Columns = Columns(cols)
  import PositiveColumnsScope.PositiveColumns

  final private case class StyledCell(
      grapheme: Grapheme,
      tone: Tone,
      resolved: Option[Style]
  ):
    def width: Columns = grapheme.width
    def isSpace: Boolean = grapheme.value == " "

  private val questionGrapheme: Grapheme = PrintableCells.sanitize("?").clusters.head

  private def buildLine(cells: Vector[StyledCell]): Line =
    if cells.isEmpty then Line.plain("")
    else
      val runs = Vector.newBuilder[TextRun]
      var i = 0
      while i < cells.size do
        val first = cells(i)
        var j = i + 1
        while j < cells.size &&
          cells(j).tone == first.tone &&
          cells(j).resolved == first.resolved
        do j += 1
        runs += TextRun(
          PrintableCells.fromClusters(cells.slice(i, j).map(_.grapheme)),
          first.tone,
          first.resolved
        )
        i = j
      Line(runs.result())

  private def wrapStyled(spans: Vector[TextRun], limit: PositiveColumns, mode: Wrap): Vector[Line] =
    val cells = spans.flatMap { span =>
      span.text.clusters.map(g => StyledCell(g, span.tone, span.resolvedStyle))
    }
    if cells.isEmpty then Vector(Line.plain(""))
    else
      mode match
        case Wrap.NoWrap => Vector(Line(spans).clip(limit.toColumns))
        case Wrap.Character => wrapCells(cells, limit)
        case Wrap.Word => wrapWords(cells, limit)

  private def wrapCells(cells: Vector[StyledCell], limit: PositiveColumns): Vector[Line] =
    val limitCount = limit.count
    val lines = Vector.newBuilder[Line]
    var current = Vector.newBuilder[StyledCell]
    var used = 0

    def flush(): Unit =
      val built = current.result()
      if built.nonEmpty then lines += buildLine(built)
      current = Vector.newBuilder[StyledCell]
      used = 0

    var i = 0
    while i < cells.size do
      val cell = cells(i)
      val w = cell.width.count
      if w > limitCount then
        if used > 0 then flush()
        lines += buildLine(Vector(cell.copy(grapheme = questionGrapheme)))
      else
        if used + w > limitCount then flush()
        current += cell
        used += w
      i += 1
    if used > 0 then flush()
    lines.result()
  end wrapCells

  private enum TokenKind:
    case Space, Word

  final private case class Token(kind: TokenKind, cells: Vector[StyledCell], width: Columns)

  private def tokenize(cells: Vector[StyledCell]): Vector[Token] =
    val out = Vector.newBuilder[Token]
    var i = 0
    while i < cells.size do
      val cell = cells(i)
      if cell.isSpace then
        var j = i + 1
        while j < cells.size && cells(j).isSpace do j += 1
        val slice = cells.slice(i, j)
        out += Token(TokenKind.Space, slice, Columns(slice.size))
        i = j
      else if cell.width.count > 1 then
        // Wide glyphs (e.g. CJK / emoji) are individually breakable in word wrap.
        out += Token(TokenKind.Word, Vector(cell), cell.width)
        i += 1
      else
        var j = i + 1
        while j < cells.size && !cells(j).isSpace && cells(j).width.count == 1 do j += 1
        val slice = cells.slice(i, j)
        out += Token(TokenKind.Word, slice, Columns(slice.size))
        i = j
      end if
    end while
    out.result()
  end tokenize

  private def wrapWords(cells: Vector[StyledCell], limit: PositiveColumns): Vector[Line] =
    val limitCount = limit.count
    val tokens = tokenize(cells)
    val lines = Vector.newBuilder[Line]
    var current = Vector.newBuilder[StyledCell]
    var used = 0
    var pendingSpace = Vector.empty[StyledCell]
    var pendingWidth = 0
    var emittedAnyLine = false

    def flush(): Unit =
      lines += buildLine(current.result())
      current = Vector.newBuilder[StyledCell]
      used = 0
      pendingSpace = Vector.empty
      pendingWidth = 0
      emittedAnyLine = true

    def appendCharWrapped(word: Vector[StyledCell]): Unit =
      var k = 0
      while k < word.size do
        val cell = word(k)
        val w = cell.width.count
        if w > limitCount then
          if used > 0 then flush()
          lines += buildLine(Vector(cell.copy(grapheme = questionGrapheme)))
          emittedAnyLine = true
        else
          if used + w > limitCount then flush()
          current += cell
          used += w
        k += 1

    var i = 0
    while i < tokens.size do
      val token = tokens(i)
      val tokenWidth = token.width.count
      token.kind match
        case TokenKind.Space =>
          if used == 0 && !emittedAnyLine then
            // Preserve leading indentation on the first line up to limit.
            var k = 0
            while k < token.cells.size && used < limitCount do
              current += token.cells(k)
              used += 1
              k += 1
          else if used > 0 then
            pendingSpace = pendingSpace ++ token.cells
            pendingWidth += tokenWidth
        case TokenKind.Word =>
          if used == 0 then
            if tokenWidth <= limitCount then
              current ++= token.cells
              used = tokenWidth
            else appendCharWrapped(token.cells)
          else if used + pendingWidth + tokenWidth <= limitCount then
            current ++= pendingSpace
            used += pendingWidth
            pendingSpace = Vector.empty
            pendingWidth = 0
            current ++= token.cells
            used += tokenWidth
          else
            flush()
            if tokenWidth <= limitCount then
              current ++= token.cells
              used = tokenWidth
            else appendCharWrapped(token.cells)
      end match
      i += 1
    end while

    if used > 0 || !emittedAnyLine then flush()
    lines.result()
  end wrapWords
end Line

/** Compose vertical sections with ++ before clipping to the viewport. */
final case class View(lines: Vector[Line]):
  def ++(other: View): View = View(lines ++ other.lines)
  def width: Columns = Columns(lines.iterator.map(_.width.count).maxOption.getOrElse(0))
  def height: Rows = Rows(lines.size)
  def size: Viewport = Viewport(width, height)
  private[tui] def resolve(theme: Theme): View =
    View(lines.map(line => line.resolve(theme)))
  def fit(size: Viewport): View =
    View(lines.take(size.rows.count).map(_.clip(size.columns)))
  def text: String = lines.map(_.text).mkString("\n")

object View:
  val empty: View = View(Vector.empty)
  def line(text: String, tone: Tone = Tone.Normal): View = View(Vector(Line.plain(text, tone)))

  /** Split `raw` on line breaks (`\r\n` or `\n`), sanitize each paragraph, and wrap to `width`. */
  def wrap(
      raw: String,
      width: Columns,
      mode: Wrap = Wrap.Word,
      tone: Tone = Tone.Normal
  ): View =
    if width.count == 0 then View.empty
    else
      val paragraphs = raw.replace("\r\n", "\n").split("\n", -1).toVector
      View(paragraphs.flatMap(p => Line.plain(p, tone).wrap(width, mode)))
end View

/** Applications supply labels and detail views. Status, focus and the viewport are shared. */
final case class ProgressView[A](title: String, label: A => String, details: A => View):
  private def badge(status: Status): Line = status match
    case Status.Queued => Line.plain("[queued]")
    case Status.Running(_) => Line.plain("[running]", Tone.Active)
    case Status.Done => Line.plain("[done]", Tone.Success)
    case Status.Failed(_) => Line.plain("[failed]", Tone.Failure)

  private def initial(status: Status): Char = status match
    case Status.Queued => 'q'
    case Status.Running(_) => 'r'
    case Status.Done => 'd'
    case Status.Failed(_) => 'f'

  private def note(status: Status): Option[String] = status match
    case Status.Running(activity) => Some(activity)
    case Status.Failed(reason) => Some(reason)
    case _ => None

  private def row(entry: Update[A]): Line =
    val state = badge(entry.status)
    val suffix = note(entry.status).fold("")(" - " + _)
    Line.plain(s"${state.text} ${label(entry.key)}$suffix", state.tone)

  /** All outcomes in insertion order without interaction hints or clipping. */
  def summary(board: Board[A]): View =
    View.line(title, Tone.Heading) ++ View(board.entries.map(row))

  /** Scroll the list to keep the selection visible, or show that item in detail. */
  def render(board: Board[A], size: Viewport): View =
    val entries = board.entries
    val height = size.rows.count
    val width = size.columns.count
    val focus = entries.indexOf(board.selected)
    val header =
      if height < 4 then View.empty
      else
        View.line(
          s"$title  |  ${entries.count(_.status.finished)}/${entries.size} complete",
          Tone.Heading
        )
    val hint =
      if height < 3 then View.empty
      else if width < 36 then View.line("q quit  j/k  Enter", Tone.Hint)
      else View.line("j/k move   Enter details   q quit", Tone.Hint)

    val space = height - header.lines.size - hint.lines.size
    val body = board.panel match
      case Panel.List =>
        val start = (focus - space / 2).min(entries.size - space).max(0)
        View(entries.drop(start).take(space).map { entry =>
          val marker = if entry == board.selected then ">" else " "
          if width < 15 then
            val state = badge(entry.status)
            Line.plain(s"$marker${initial(entry.status)} ${label(entry.key)}", state.tone)
          else
            val line = row(entry)
            Line.plain(s"$marker ${line.text}", line.tone)
        })
      case Panel.Details =>
        val entry = board.selected
        val current = badge(entry.status)
        val message = note(entry.status).fold(View.empty)(text => View.line(text, current.tone))
        View.line(label(entry.key), Tone.Heading) ++ View(Vector(current)) ++
          message ++ details(entry.key)
    (header ++ View(body.lines.take(space)) ++ hint).fit(size)
  end render

  /** Navigation is local to this control. The application chooses how to handle each message. */
  def widget[M](id: app.Id, board: Board[A])(navigate: Navigation => M): app.View[M] =
    import app.Key
    app.View.control(id) {
      case Key.Up | Key.Text('k') => Some(navigate(Navigation.Previous))
      case Key.Down | Key.Text('j') => Some(navigate(Navigation.Next))
      case Key.Enter => Some(navigate(Navigation.ToggleDetails))
      case _ => None
    }((size, _) => render(board, size))
end ProgressView

/** Messages accepted by the compatibility progress application. */
enum ProgressEvent[A]:
  case Report(update: Update[A])
  case Move(action: Navigation)
  case Quit()

object ProgressView:
  import app.{App, Action, Id, Key}

  /** Use the progress widget as a complete application or inside a larger screen. */
  def application[A](
      initial: Board[A],
      presentation: ProgressView[A]
  ): App[Board[A], ProgressEvent[A]] =
    App(
      initial,
      (board, event) =>
        event match
          case ProgressEvent.Report(update) => Action.Continue(board.update(update))
          case ProgressEvent.Move(action) => Action.Continue(board.navigate(action))
          case ProgressEvent.Quit() => Action.Exit(board)
      ,
      board => presentation.widget(Id("progress"), board)(action => ProgressEvent.Move[A](action)),
      _.finished,
      presentation.summary,
      (_, key) => Option.when(key == Key.Text('q'))(ProgressEvent.Quit())
    )
end ProgressView
