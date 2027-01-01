package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

private object MenuView:
  final private case class GroupSpan(index: MenuBar.GroupIndex, start: Columns, width: Columns)

  final private case class Strip(line: Line, anchor: Columns, spans: Vector[GroupSpan]):
    def groupRegions[M](onClick: MenuBar.GroupIndex => M): Vector[HitRegion[M]] =
      spans.map { span =>
        val rect = Rect(Point(span.start, Rows(0)), Viewport(span.width, Rows(1)))
        HitRegion(
          HitTarget.Anonymous,
          rect,
          rect,
          Point.zero,
          (ev, _, _, _) =>
            ev.action match
              case MouseAction.Press(MouseButton.Left) => Some(onClick(span.index))
              case _ => None
        )
      }

    def above[M](
        body: View[M],
        size: Viewport,
        regions: Vector[HitRegion[M]] = Vector.empty
    ): View[M] =
      if size.rows.count < 2 then body
      else
        val barView =
          if regions.isEmpty then View.canvas(_ => Block(Vector(line))).height(Rows(1))
          else View.hitRegions(_ => Block(Vector(line)), _ => regions).height(Rows(1))
        View.column(barView, body)
  end Strip

  /** Scroll the heading strip just enough to keep the active title in view and compute shared hit
    * spans.
    */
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
    val shift = Columns((start + parts(index).width.count.min(width.count) - width.count).max(0))
    val text = parts.reduce(_ ++ _).drop(shift).pad(width)
    val spans = Vector.newBuilder[GroupSpan]
    var cursor = 0
    parts.zipWithIndex.foreach { (part, i) =>
      val pw = part.width.count
      val visStart = (cursor - shift.count).max(0)
      val visEnd = (cursor + pw - shift.count).min(width.count)
      if visEnd > visStart then
        spans += GroupSpan(MenuBar.GroupIndex(i), Columns(visStart), Columns(visEnd - visStart))
      cursor += pw
    }
    Strip(
      text.mapStyle(span => plain ++ span.explicitStyle),
      Columns(start - shift.count),
      spans.result()
    )
  end strip

  def closed[A, M](
      bar: MenuBar[A],
      body: View[M],
      onOpen: Option[MenuBar.Open[A] => M] = None
  ): View[M] =
    closedContextual(_ => bar, body, onOpen)

  def closedContextual[A, M](
      barFor: Option[Id] => MenuBar[A],
      body: View[M],
      onOpen: Option[MenuBar.Open[A] => M] = None
  ): View[M] =
    View.responsive(size =>
      View.themed { theme =>
        if size.rows.count < 2 then body
        else
          val barView = View
            .contextualHitRegions[M](
              (area, drawing) =>
                Block(Vector(strip(barFor(drawing.pane), None, area.columns, theme).line)),
              (area, drawing) =>
                onOpen.fold(Vector.empty[HitRegion[M]]) { open =>
                  val activeBar = barFor(drawing.pane)
                  strip(activeBar, None, area.columns, theme)
                    .groupRegions(i => open(activeBar.openAt(i)))
                }
            )
            .height(Rows(1))
          View.column(barView, body)
      }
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
      def windowStart(areaRows: Rows): Rows =
        val current = session.selected
        Rows((current.fold(0)(_.count) - areaRows.count / 2).min(menu.items.size - areaRows.count))

      val entries = View.interactiveControl(id)(
        handle = key => session.handle(key, move, invoke, dismiss),
        onMouse = (area, ev, localPt, _, _) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) =>
              val start = windowStart(area.rows)
              session.invokeRow(Rows(start.count + localPt.row.count), move, invoke)
            case MouseAction.Wheel(WheelDirection.Up) =>
              session.handle(Key.Up, move, invoke, dismiss)
            case MouseAction.Wheel(WheelDirection.Down) =>
              session.handle(Key.Down, move, invoke, dismiss)
            case _ => None
      ) { (area, _) =>
        val count = area.rows.count
        val current = session.selected
        val start = windowStart(area.rows).count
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
      val stripRegions =
        if size.rows.count >= 2 then header.groupRegions(i => move(session.switchGroup(i)))
        else Vector.empty
      header
        .above(body, size)
        .overlayAt(
          popup,
          Viewport(width, rows),
          Some(header.anchor -> top),
          Some(dismiss),
          stripRegions
        )
    }
  }
end MenuView
