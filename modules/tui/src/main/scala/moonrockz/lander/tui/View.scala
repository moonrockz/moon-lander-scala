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
  def style: Style = resolved.getOrElse(Theme.dark(tone))
  private[tui] def styled(theme: Theme): TextRun =
    if resolved.isDefined then this else copy(resolved = Some(theme(tone)))

/** Each cell occupies one column. Only plain constructs runs from application strings. */
final case class Line private (spans: Vector[TextRun]):
  def text: String = spans.iterator.map(_.text.value).mkString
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
          (
            parts :+ part.copy(text = part.text.take(Columns(left))),
            (left - part.text.width.count).max(0)
          )
    }
    Line(kept)
  private[tui] def drop(columns: Columns): Line =
    val (rest, _) = spans.foldLeft((Vector.empty[TextRun], columns.count)) {
      case ((parts, left), part) =>
        if left >= part.text.width.count then (parts, left - part.text.width.count)
        else (parts :+ part.copy(text = part.text.drop(Columns(left))), 0)
    }
    Line(rest)
  def pad(columns: Columns): Line =
    val clipped = clip(columns)
    val remaining = Columns(columns.count - clipped.spans.iterator.map(_.text.width.count).sum)
    Line(clipped.spans :+ TextRun(PrintableCells.spaces(remaining), Tone.Normal))
end Line

object Line:
  def styled(raw: String, style: Style): Line = plain(raw).paint(style)
  private[tui] def border(glyph: BorderGlyph, style: Style, count: Columns = Columns(1)): Line =
    Line(Vector(TextRun(PrintableCells.border(glyph, count), Tone.Normal, Some(style))))
  def plain(raw: String, tone: Tone = Tone.Normal): Line =
    Line(Vector(TextRun(PrintableCells.sanitize(raw), tone)))

/** Compose vertical sections with ++ before clipping to the viewport. */
final case class View(lines: Vector[Line]):
  def ++(other: View): View = View(lines ++ other.lines)
  private[tui] def resolve(theme: Theme): View =
    View(lines.map(line => line.resolve(theme)))
  def fit(size: Viewport): View =
    View(lines.take(size.rows.count).map(_.clip(size.columns)))
  def text: String = lines.map(_.text).mkString("\n")

object View:
  val empty: View = View(Vector.empty)
  def line(text: String, tone: Tone = Tone.Normal): View = View(Vector(Line.plain(text, tone)))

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
