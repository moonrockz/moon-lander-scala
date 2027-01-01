package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

private object MenuView:
  final private case class Strip(line: Line, anchor: Columns):
    def above[M](body: View[M], size: Viewport): View[M] =
      if size.rows.count < 2 then body
      else View.column(View.canvas(_ => Block(Vector(line))).height(Rows(1)), body)

  /** Scroll the heading strip just enough to keep the active title in view. */
  private def strip[A](
      bar: MenuBar[A],
      active: Option[Columns],
      width: Columns,
      theme: Theme
  ): Strip =
    val plain = theme.style(Role.Menu)
    val parts = bar.groups.zipWithIndex.map { (group, i) =>
      if active.contains(Columns(i)) then
        Line.styled("[" + group.title + "]", theme.style(Role.MenuSelected, Tone.Active))
      else Line.styled(" " + group.title + " ", plain)
    }
    val index = active.fold(0)(_.count)
    val start = parts.take(index).map(_.width.count).sum
    val shift = Columns(start + parts(index).width.count.min(width.count) - width.count)
    val text = parts.reduce(_ ++ _).drop(shift).pad(width)
    Strip(text.mapStyle(span => plain ++ span.explicitStyle), Columns(start - shift.count))
  end strip

  def closed[A, M](bar: MenuBar[A], body: View[M]): View[M] =
    View.responsive(size =>
      View.themed(theme => strip(bar, None, size.columns, theme).above(body, size))
    )

  def open[A, M](
      id: Id,
      session: MenuBar.Open[A],
      move: MenuBar.Open[A] => M,
      invoke: A => M,
      dismiss: => M,
      body: View[M]
  ): View[M] = View.responsive { size =>
    View.themed { theme =>
      val header = strip(session.bar, Some(session.group), size.columns, theme)
      val top = Rows(if size.rows.count >= 2 then 1 else 0)
      val height = size.rows.count - top.count
      val menu = session.menu
      val framed = height >= 4 && size.columns.count >= 7
      val frame = if framed then 2 else 0
      val widest =
        menu.items.foldLeft(0)((n, item) =>
          n.max(PrintableCells.sanitize(item.caption).width.count)
        )
      val titleWidth = PrintableCells.sanitize(menu.title).width.count
      val width =
        Columns((widest.max(titleWidth).max(7) + 3 + frame).min(size.columns.count))
      val rows = Rows((menu.items.size.max(1) + frame).min(height))
      val normal = theme.roles.getOrElse(Role.MenuPopup, theme.style(Role.Menu))
      val local = theme.copy(normal = theme.normal ++ normal)
      val edge = local.style(Role.MenuSeparator)
      val entries = View.control(id)(key => session.handle(key, move, invoke, dismiss)) {
        (area, _) =>
          val count = area.rows.count
          val current = session.selected
          val start = (current.fold(0)(_.count) - count / 2).min(menu.items.size - count).max(0)
          if menu.items.isEmpty then
            val label = Line.plain("(empty)").pad(area.columns)
            Block(Vector(label.paint(local.style(Role.MenuDisabled, Tone.Hint))))
          else
            Block(menu.items.slice(start, start + count).zipWithIndex.map { (item, i) =>
              val selected = current.contains(Rows(start + i))
              item match
                case Menu.Item.Separator =>
                  Line.border(theme.borders.row.horizontal, edge, area.columns)
                case _ =>
                  val style = if selected then local.style(Role.MenuSelected, Tone.Active)
                  else if !item.selectable then local.style(Role.MenuDisabled, Tone.Hint)
                  else local.normal
                  val cue = if selected then ">" else " "
                  val gap = if area.columns.count >= 3 then " " else ""
                  Line.plain(cue + gap + item.caption).pad(area.columns).paint(style)
            })
          end if
      }
      val popup = if framed then
        entries
          .border(menu.title)
          .withTheme(local.updated(Role.Frame, edge).updated(Role.Title, edge))
      else entries
      header.above(body, size).overlayAt(popup, Viewport(width, rows), Some(header.anchor -> top))
    }
  }
end MenuView
