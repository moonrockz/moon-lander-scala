package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Compute one set of visible fields for the header and every data row. */
private object GridView:
  final private case class Slot(index: Columns, width: Columns)

  private def slots[A, K](model: Grid[A, K], available: Columns, spacing: Columns): Vector[Slot] =
    val active = model.column.count
    val widths =
      model.fields.map(f => (f.width.count.toLong + spacing.count).min(Int.MaxValue).toInt)
    val pinned = model.frozen.count.min(active)
    // Keep the leading frozen prefix whenever it leaves a readable active cell.
    val reserve = widths(active).min(6 + spacing.count)
    val (remaining, prefix) =
      widths.take(pinned).zipWithIndex.foldLeft((available.count, Vector.empty[Slot])) {
        case ((left, done), (width, i)) =>
          if i == done.size && width <= left - reserve then
            (left - width, done :+ Slot(Columns(i), Columns(width)))
          else (left, done)
      }
    val width = widths(active).min(remaining)
    val center = Vector(Slot(model.column, Columns(width)))
    val (space, window) = (active - 1 to pinned by -1).foldLeft((remaining - width, center)) {
      case ((left, done), i) =>
        if done.head.index.count == i + 1 && widths(i) <= left then
          (left - widths(i), Slot(Columns(i), Columns(widths(i))) +: done)
        else (left, done)
    }
    val (_, visible) = (active + 1 until widths.size).foldLeft((space, prefix ++ window)) {
      case ((left, done), i) =>
        val cells = widths(i).min(left)
        if cells < 4 + spacing.count then (left, done)
        else (left - cells, done :+ Slot(Columns(i), Columns(cells)))
    }
    visible.map(s => s.copy(width = Columns(s.width.count - spacing.count)))
  end slots

  def draw[A, K](model: Grid[A, K], size: Viewport, focus: Focus, theme: Theme): Block =
    val width = size.columns.count
    val height = size.rows.count
    if width == 0 || height == 0 then return Block.empty
    val field = model.fields(model.column.count)
    val feedback = model.draft
      .filter(_ => height > 1)
      .map { draft =>
        draft.error match
          case Some(reason) => Line.plain("! " + reason, Tone.Failure)
          case None => Line.plain(s"Edit ${field.heading}   Enter save   Esc cancel", Tone.Hint)
      }
      .toVector
    val area = size.copy(rows = Rows(height - feedback.size))
    val frame = new TableFrame(
      theme,
      area,
      Rows(model.rows.size),
      Columns(1),
      Columns(1),
      minCell = Columns(4)
    )
    val visible = slots(model, frame.available, frame.spacing)
    def header = visible.map { slot =>
      val prefix = model.sort match
        case Grid.Sort.Ascending(i) if i == slot.index => "^"
        case Grid.Sort.Descending(i) if i == slot.index => "v"
        case _ => " "
      val tone = if slot.index == model.column then Tone.Active else Tone.Heading
      val title = model.fields(slot.index.count).heading
      Line.plain(prefix + title, tone).pad(slot.width)
    }
    val index = model.currentIndex.getOrElse(Rows(0))
    val start = frame.start(index).count
    val body = model.rows.slice(start, start + frame.capacity.count).zipWithIndex.map { (row, i) =>
      val mark = if model.marked(model.key(row)) then Mark.Marked else Mark.Clear
      val marker = if mark == Mark.Marked then "*" else " "
      val selected = Rows(start + i) == index
      val cells = visible.map { slot =>
        val active = selected && model.column == slot.index
        val tone = if active then Tone.Active else Tone.Normal
        val width = slot.width.count
        val inner = if width < 3 then width else width - 2
        val column = model.fields(slot.index.count)
        val value = model.draft match
          case Some(draft) if active =>
            val sanitized = PrintableCells.sanitize(draft.text)
            if inner == 1 && sanitized.clusters.nonEmpty then
              val last = sanitized.clusters.last
              if last.width.count > 1 then "?" else last.value
            else PrintableCells.sanitize(draft.text + "_").takeRight(Columns(inner)).value
          case _ => column.value(row)
        val label = Line.plain(value, tone).pad(Columns(inner)).paint(column.appearance(row))
        if width < 3 then label
        else
          val (open, close) = if !active then (" ", " ")
          else if focus == Focus.Active then ("[", "]")
          else ("(", ")")
          Line.plain(open, tone) ++ label ++ Line.plain(close, tone)
      }
      TableFrame.Row(Rows(start + i), marker, RowState(Option.when(selected)(focus), mark), cells)
    }
    val contents = if body.isEmpty then Block.line("No rows", Tone.Hint)
    else frame.render(visible.map(_.width), header, body)
    contents ++ Block(feedback)
  end draw
end GridView
