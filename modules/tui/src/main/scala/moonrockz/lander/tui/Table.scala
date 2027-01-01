package moonrockz.lander.tui

enum Alignment:
  case Left, Center, Right

/** A reusable report. Projection and styling both see domain values. */
final case class Table[A](
    rows: Vector[A],
    columns: Vector[Table.Column[A]],
    theme: Option[TableTheme] = None
):
  def withTheme(value: TableTheme): Table[A] = copy(theme = Some(value))

  /** Size flexible columns to content, then shrink them to the assigned viewport. */
  def render(size: Viewport, palette: Theme = Theme.dark): View =
    draw(size, palette, None)

  private[tui] def rowAt(
      size: Viewport,
      palette: Theme,
      localRow: Rows,
      cursor: Rows
  ): Option[Rows] =
    if size.columns.count == 0 || size.rows.count == 0 || columns.isEmpty then None
    else
      val effective = theme.fold(palette)(t => palette.copy(table = t))
      val frame = new TableFrame(
        effective,
        size,
        Rows(rows.size),
        Columns(2),
        Columns(columns.size)
      )
      frame.rowAt(localRow, cursor)

  private[tui] def draw(
      size: Viewport,
      palette: Theme,
      selection: Option[(Rows, app.Focus)]
  ): View =
    if size.columns.count == 0 || size.rows.count == 0 || columns.isEmpty then return View.empty
    val effective = theme.fold(palette)(t => palette.copy(table = t))
    val frame = new TableFrame(
      effective,
      size,
      Rows(rows.size),
      Columns(if selection.isDefined then 2 else 0),
      Columns(columns.size)
    )
    val start = selection.fold(0)(s => frame.start(s._1).count)
    val visible = rows.slice(start, start + frame.capacity.count)
    val room = Columns(frame.available.count - columns.size * frame.spacing.count)
    val widths = Table.widths(columns, room, if selection.isEmpty then Some(rows) else None)
    def cell(text: String, field: Table.Column[A], width: Columns, tone: Tone): Line =
      Line.plain(text, tone).align(width, field.alignment)
    val fields = columns.zip(widths)
    val body = visible.zipWithIndex.map { (item, i) =>
      val index = Rows(start + i)
      val selected = selection.exists(_._1 == index)
      val marker =
        if !selected then "" else if selection.exists(_._2 == app.Focus.Active) then "> " else "* "
      val tone = if selected then Tone.Active else Tone.Normal
      TableFrame.Row(
        index,
        marker,
        RowState(selection.collect { case (at, focus) if at == index => focus }, Mark.Clear),
        fields.map { (field, width) =>
          cell(field.value(item), field, width, tone).paint(field.appearance(item))
        }
      )
    }
    frame.render(
      widths,
      fields.map((field, w) => cell(field.heading, field, w, Tone.Heading)),
      body
    )
  end draw
end Table

object Table:
  final case class Column[A](
      heading: String,
      value: A => String,
      width: Option[Columns] = None,
      alignment: Alignment = Alignment.Left,
      appearance: A => Style = (_: A) => Style.default
  ):
    def style(f: A => Style): Column[A] = copy(appearance = f)
    def align(to: Alignment): Column[A] = copy(alignment = to)

  final class Projection[A, B] private[tui] (heading: String, read: A => B, show: B => String):
    def style(f: B => Style): Column[A] =
      Column[A](heading, a => show(read(a))).style(a => f(read(a)))

  def column[A, B](heading: String, read: A => B)(show: B => String): Projection[A, B] =
    new Projection(heading, read, show)

  private def widths[A](
      columns: Vector[Column[A]],
      room: Columns,
      measure: Option[Vector[A]]
  ): Vector[Columns] =
    val desired = columns.map { field =>
      field.width.orElse(
        measure.map(items =>
          Columns(
            items.foldLeft(PrintableCells.sanitize(field.heading).width.count.max(1))((n, a) =>
              n.max(PrintableCells.sanitize(field.value(a)).width.count)
            )
          )
        )
      )
    }
    val flexible = desired.count(_.isEmpty).max(1)
    val free = desired.flatten.foldLeft(room.count)((n, w) => (n - w.count).max(0))
    val (_, _, result) =
      desired.zipWithIndex.foldLeft((room.count, free % flexible, Vector.empty[Columns])) {
        case ((left, extra, done), (fixed, i)) =>
          val bonus = if fixed.isEmpty && extra > 0 then 1 else 0
          val wanted = fixed.fold(free / flexible + bonus)(_.count)
          val limit = (left - (columns.size - i - 1)).max(1).min(left)
          val width = wanted.max(1).min(limit)
          (left - width, extra - bonus, done :+ Columns(width))
      }
    result
  end widths
end Table
