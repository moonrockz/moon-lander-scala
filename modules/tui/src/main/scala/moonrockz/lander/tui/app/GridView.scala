package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Compute one set of visible fields for the header and every data row. */
private object GridView:
  final private case class Slot(index: Columns, width: Columns)

  private def slots[A, K](model: Grid[A, K], available: Columns): Vector[Slot] =
    val active = model.column.count
    val widths = model.fields.map(_.width.count)
    val pinned = model.frozen.count.min(active)
    // Keep the leading frozen prefix whenever it leaves a readable active cell.
    val reserve = widths(active).min(6)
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
        if cells < 4 then (left, done)
        else (left - cells, done :+ Slot(Columns(i), Columns(cells)))
    }
    visible
  end slots

  def draw[A, K](model: Grid[A, K], size: Viewport, focus: Focus): Block =
    val width = size.columns.count
    val height = size.rows.count
    if width == 0 || height == 0 then return Block.empty
    val gutter = if width >= 5 then 1 else 0
    val visible = slots(model, Columns(width - gutter))
    val field = model.fields(model.column.count)
    val feedback = model.draft
      .filter(_ => height > 1)
      .map { draft =>
        draft.error match
          case Some(reason) => Line.plain("! " + reason, Tone.Failure)
          case None => Line.plain(s"Edit ${field.heading}   Enter save   Esc cancel", Tone.Hint)
      }
      .toVector
    val header = if height - feedback.size < 2 then Vector.empty
    else
      Vector(visible.foldLeft(Line.plain(" " * gutter)) { (line, slot) =>
        val prefix = model.sort match
          case Grid.Sort.Ascending(i) if i == slot.index => "^"
          case Grid.Sort.Descending(i) if i == slot.index => "v"
          case _ => " "
        val tone = if slot.index == model.column then Tone.Active else Tone.Heading
        val title = model.fields(slot.index.count).heading
        line ++ Line.plain(prefix + title, tone).pad(slot.width)
      })
    val capacity = height - header.size - feedback.size
    val index = model.currentIndex.fold(0)(_.count)
    val start = (index - capacity / 2).min(model.rows.size - capacity).max(0)
    val body = model.rows.slice(start, start + capacity).zipWithIndex.map { (row, i) =>
      val marker = if model.marked(model.key(row)) then "*" else " "
      visible.foldLeft(Line.plain(marker.take(gutter), Tone.Active)) { (line, slot) =>
        val active = start + i == index && model.column == slot.index
        val tone = if active then Tone.Active else Tone.Normal
        val cells = slot.width.count
        val inner = if cells < 3 then cells else cells - 2
        val value = model.draft match
          case Some(draft) if active =>
            if inner == 1 && draft.text.nonEmpty then draft.text.takeRight(1)
            else (draft.text + "_").takeRight(inner)
          case _ => model.fields(slot.index.count).value(row)
        val label = Line.plain(value, tone).pad(Columns(inner))
        if cells < 3 then line ++ label
        else
          val (open, close) = if !active then (" ", " ")
          else if focus == Focus.Active then ("[", "]")
          else ("(", ")")
          line ++ Line.plain(open, tone) ++ label ++ Line.plain(close, tone)
      }
    }
    val contents = if body.isEmpty then Vector(Line.plain("No rows", Tone.Hint)) else body
    Block(header ++ contents ++ feedback)
  end draw
end GridView
