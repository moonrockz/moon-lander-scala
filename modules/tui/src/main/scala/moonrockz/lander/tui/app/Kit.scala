package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Controls emit application messages. Their selection and content belong to application state. */
object Kit:
  /** A passive, single-row menu strip. Opening it is an application command. */
  def menuBar[A, M](bar: MenuBar[A])(body: View[M]): View[M] =
    MenuView.closed(bar, body)

  /** An open menu takes focus until the caller handles the invoked command or dismissal. */
  def menuBar[A, M](id: Id, session: MenuBar.Open[A])(
      move: MenuBar.Open[A] => M,
      invoke: A => M,
      dismiss: => M
  )(body: View[M]): View[M] =
    MenuView.open(id, session, move, invoke, dismiss, body)

  /** Single-line modal draft with explicit commit and cancellation. */
  def input[M](id: Id, draft: Input)(edit: Input => M, submit: String => M, dismiss: M): View[M] =
    View
      .themed { theme =>
        View
          .control(id) {
            case Key.Enter => Some(submit(draft.text))
            case Key.Escape => Some(dismiss)
            case key =>
              val next = draft.edit(key)
              Option.when(next != draft)(edit(next))
          }((size, _) => Block(Vector(draft.draw(size.columns, theme))))
      }
      .decorated(Role.Input)
      .height(Rows(1))
      .modal

  /** Scroll a styled document without losing the selection when the panel shrinks. */
  def viewer[M](id: Id, doc: Document)(change: Document => M): View[M] =
    View.responsive { area =>
      View.themed { theme =>
        View.control(id)(key => doc.handle(key, area).map(change))((size, focus) =>
          doc.draw(size, focus, theme)
        )
      }
    }

  private enum ScrollBars:
    case None, Vertical, Horizontal, Both
    def vertical: Boolean = this == Vertical || this == Both
    def horizontal: Boolean = this == Horizontal || this == Both
    def withVertical: ScrollBars = if horizontal then Both else Vertical
    def withHorizontal: ScrollBars = if vertical then Both else Horizontal

  final private case class ScrollResolved(
      inner: Viewport,
      contentSize: Viewport,
      bars: ScrollBars
  )

  /** Scroll any composed display view along one or two axes with optional proportional scrollbars.
    */
  def scroll[M](
      id: Id,
      state: ScrollState,
      axes: ScrollAxes = ScrollAxes.Vertical,
      scrollbars: ScrollbarPolicy = ScrollbarPolicy.Auto
  )(content: View[Nothing])(onScroll: ScrollState => M): View[M] =
    def resolve(size: Viewport, theme: Theme): ScrollResolved =
      def measureAt(inner: Viewport): Viewport =
        val first = content.measure(inner, theme)
        if axes.allowsHorizontal && first.columns.count > inner.columns.count then
          val wide = first.columns
          val second = content.measure(Viewport(wide, inner.rows), theme)
          Viewport(Columns(wide.count.max(second.columns.count)), second.rows)
        else if axes.allowsVertical && !axes.allowsHorizontal then
          Viewport(inner.columns, first.rows)
        else first

      val canV = axes.allowsVertical && size.columns.count >= 2
      val canH = axes.allowsHorizontal && size.rows.count >= 2
      val withInitV =
        if scrollbars == ScrollbarPolicy.Always && canV then ScrollBars.Vertical
        else ScrollBars.None
      val initial =
        if scrollbars == ScrollbarPolicy.Always && canH then withInitV.withHorizontal
        else withInitV

      @scala.annotation.tailrec
      def loop(bars: ScrollBars, pass: Int): ScrollResolved =
        val innerW = Columns((size.columns.count - (if bars.vertical then 1 else 0)).max(0))
        val innerH = Rows((size.rows.count - (if bars.horizontal then 1 else 0)).max(0))
        val inner = Viewport(innerW, innerH)
        val measured = measureAt(inner)
        val afterV =
          if !bars.vertical && scrollbars == ScrollbarPolicy.Auto && canV &&
            measured.rows.count > innerH.count
          then bars.withVertical
          else bars
        val next =
          if !afterV.horizontal && scrollbars == ScrollbarPolicy.Auto && canH &&
            measured.columns.count > innerW.count
          then afterV.withHorizontal
          else afterV
        if next == bars || pass >= 3 then ScrollResolved(inner, measured, bars)
        else loop(next, pass + 1)
      end loop

      loop(initial, 1)
    end resolve

    View.responsive { area =>
      View.themed { theme =>
        val resolved = resolve(area, theme)
        View.control(id)(key =>
          state.handle(key, axes, resolved.contentSize, resolved.inner).map(onScroll)
        ) { (size, focus) =>
          if size.columns.count == 0 || size.rows.count == 0 then Block.empty
          else
            val inner = resolved.inner
            val contentSize = resolved.contentSize
            val layoutSize = Viewport(
              Columns(
                if axes.allowsHorizontal then contentSize.columns.count.max(inner.columns.count)
                else inner.columns.count
              ),
              Rows(
                if axes.allowsVertical then contentSize.rows.count.max(inner.rows.count)
                else inner.rows.count
              )
            )
            val rendered = content
              .layout(layoutSize, theme)
              .draw(Drawing(Vector.empty, Focus.Inactive))
              .lines
            val clamped = state.clamp(axes, contentSize, inner).offset
            val sbTheme = theme.scrollbar
            val trackStyle = theme.roles
              .get(Role.ScrollbarTrack)
              .fold(theme.normal ++ sbTheme.trackStyle)(theme.normal ++ _)
            val thumbStyle = theme.roles
              .get(Role.ScrollbarThumb)
              .fold(
                theme.normal ++ sbTheme.thumbStyle ++
                  (if focus == Focus.Active then theme.active else Style.default)
              )(theme.normal ++ _)
            val vMetrics =
              if resolved.bars.vertical then
                ScrollbarMetrics.vertical(inner.rows, contentSize, inner, clamped)
              else None
            val rows = Vector.tabulate(inner.rows.count) { r =>
              val line = rendered
                .lift(clamped.y.count + r)
                .getOrElse(Line.plain(""))
                .drop(clamped.x)
                .pad(inner.columns)
              vMetrics match
                case None => line
                case Some(m) =>
                  val active = r >= m.start.value && r < m.start.value + m.size.value
                  val cell =
                    if active then Line.border(sbTheme.thumbVertical, thumbStyle)
                    else Line.border(sbTheme.trackVertical, trackStyle)
                  line ++ cell
            }
            val bottom =
              if !resolved.bars.horizontal then Vector.empty
              else
                val hMetrics =
                  ScrollbarMetrics.horizontal(inner.columns, contentSize, inner, clamped)
                val before = hMetrics.fold(0)(_.start.value)
                val thumb = hMetrics.fold(inner.columns.count)(_.size.value)
                val after = (inner.columns.count - before - thumb).max(0)
                val hBar =
                  Line.border(sbTheme.trackHorizontal, trackStyle, Columns(before)) ++
                    Line.border(sbTheme.thumbHorizontal, thumbStyle, Columns(thumb)) ++
                    Line.border(sbTheme.trackHorizontal, trackStyle, Columns(after))
                val full =
                  if resolved.bars.vertical then hBar ++ Line.border(sbTheme.corner, trackStyle)
                  else hBar
                Vector(full)
            Block(rows ++ bottom)
        }
      }
    }
  end scroll

  def list[A, K, M](id: Id, model: Picker[A, K], mark: A => Mark = (_: A) => Mark.Clear)(
      draw: A => Line,
      change: Picker[A, K] => M,
      activate: A => M
  ): View[M] = View.responsive { area =>
    val row = model.cursor.count
    View.themed { theme =>
      View.control(id) { key =>
        def go(to: Rows) = model.current.map(_ => change(model.move(to)))
        key match
          case Key.Home | Key.Text('g') => go(Rows(0))
          case Key.End | Key.Text('G') => go(Rows(model.items.size - 1))
          case Key.PageUp => go(Rows(row - area.rows.count))
          case Key.PageDown => go(Rows(row + area.rows.count.min(model.items.size - row)))
          case Key.Up | Key.Text('k') => go(Rows(row - 1))
          case Key.Down | Key.Text('j') => go(Rows(row + 1))
          case Key.Enter => model.current.map(activate)
          case _ => None
      } { (size, focus) =>
        if model.items.isEmpty then Block.line("No matches", Tone.Hint)
        else
          val start = (row - size.rows.count / 2).min(model.items.size - size.rows.count).max(0)
          Block(model.items.slice(start, start + size.rows.count).zipWithIndex.map { (item, i) =>
            val cursor = Option.when(i + start == row)(focus)
            val state = RowState(cursor, mark(item))
            val tone = if cursor.isDefined then Tone.Active else Tone.Normal
            val line = Line.plain(state.prefix(size.columns), tone) ++ draw(item)
            val highlight = state.overlay(theme)
            if highlight == Style.default then line
            else
              line
                .pad(size.columns)
                .resolve(theme)
                .mapStyle(s => theme.normal ++ s.style ++ highlight)
          })
      }
    }
  }

  /** The active page owns its bindings. Use a stable control ID across pages to keep focus. */
  def tabs[A, M](id: Id, pages: Vector[A], selected: A)(
      label: A => String,
      change: A => M,
      body: A => View[M]
  ): View[M] =
    if pages.isEmpty then View.text("No pages", Tone.Hint)
    else
      val index = pages.indexOf(selected).max(0)
      val current = pages(index)
      val active = body(current)
      val page = new View[M]((area, theme) =>
        val child = active.layout(area, theme)
        if child.bindings.nonEmpty || child.routing != Routing.Normal || area.columns.count == 0 || area.rows.count == 0
        then child
        else child.copy(bindings = Vector(Binding(id, _ => None)))
      ).shortcuts(
        Shortcut(
          Key.Text('['),
          "previous tab",
          change(pages(Math.floorMod(index - 1, pages.size)))
        ),
        Shortcut(Key.Text(']'), "next tab", change(pages((index + 1) % pages.size)))
      )
      View.responsive { size =>
        if size.rows.count < 2 then page
        else
          val header = View
            .themed { theme =>
              View
                .canvas { area =>
                  val labels = pages.zipWithIndex.map { (item, i) =>
                    if i == index then
                      Line.styled(
                        "[" + label(item) + "]",
                        theme.style(Role.MenuSelected, Tone.Active)
                      )
                    else Line.styled(" " + label(item) + " ", theme.style(Role.Menu, Tone.Hint))
                  }
                  val before = labels.take(index).map(_.width.count).sum
                  val start = (before + labels(index).width.count - area.columns.count).min(before)
                  Block(Vector(labels.reduce(_ ++ _).drop(Columns(start))))
                }
            }
            .decorated(Role.Menu)
            .height(Rows(1))
          View.column(header, page)
      }

  /** Render the same shortcut declarations passed to View.shortcuts. */
  def hints(keys: Shortcut[?]*): View[Nothing] =
    View
      .themed(theme => View.canvas(size => Block(Vector(Shortcut.row(keys, theme, size.columns)))))
      .height(Rows(1))

  def button[M](id: Id, label: String, onPress: M): View[M] =
    View
      .control(id) {
        case Key.Enter | Key.Text(' ') => Some(onPress)
        case _ => None
      } { (_, focus) =>
        if focus == Focus.Active then Block.line(s"> [ $label ]", Tone.Active)
        else Block.line(s"  [ $label ]")
      }
      .height(Rows(1))

  /** A fixed-width field, or share remaining space with other flexible fields. */
  type Column[A] = Table.Column[A]
  val Column: Table.Column.type = Table.Column

  def table[A, M](id: Id, items: Vector[A], selected: A, columns: Vector[Column[A]])(
      select: A => M,
      activate: A => M
  ): View[M] = table(id, Table(items, columns), selected)(select, activate)

  /** A missing selection defaults to the first row. */
  def table[A, M](id: Id, report: Table[A], selected: A)(
      select: A => M,
      activate: A => M
  ): View[M] = View.themed { theme =>
    val cursor = Rows(report.rows.indexOf(selected))
    View.control(id)(key => navigate(report.rows, cursor, key, select, activate)) { (size, focus) =>
      report.draw(size, theme, Some(cursor -> focus))
    }
  }

  /** Emit a new model on interaction and activate the current row with Enter. An editor owns the
    * routing scope until submission or cancellation.
    */
  def grid[A, K, M](id: Id, model: Grid[A, K])(
      change: Grid[A, K] => M,
      activate: A => M
  ): View[M] =
    val control = View.themed { theme =>
      View.control(id)(key => model.handle(key, change, activate)) { (size, focus) =>
        GridView.draw(model, size, focus, theme)
      }
    }
    if model.draft.isDefined then control.modal else control

  /** A node can have children even when none are currently expanded. */
  type Node[+A] = Tree[A]
  val Node: Tree.type = Tree

  /** Move through visible branches with up/down. Left collapses and right expands. */
  def tree[A, M](id: Id, roots: Vector[Node[A]], expanded: Set[A], selected: A)(
      label: A => String,
      select: A => M,
      toggle: A => M
  ): View[M] =
    styledTree(id, roots, expanded, selected)(a => Tree.Label(label(a)), select, toggle)

  /** Use distinct values for independently selectable occurrences, even with identical labels. */
  def styledTree[A, M](id: Id, roots: Vector[Tree[A]], expanded: Set[A], selected: A)(
      describe: A => Tree.Label,
      select: A => M,
      toggle: A => M
  ): View[M] =
    val visible = Tree.walk(roots, expanded).toVector
    val values = visible.map(_.node.value)
    val cursor = Rows(values.indexOf(selected))
    View.themed { theme =>
      View.control(id) { key =>
        visible.lift(cursor.count).flatMap { row =>
          val node = row.node
          key match
            case Key.Left | Key.Right =>
              Option.when(node.children.nonEmpty && (key == Key.Left) == expanded(node.value))(
                toggle(node.value)
              )
            case Key.Enter if node.children.nonEmpty => Some(toggle(node.value))
            case _ => navigate(values, cursor, key, select, select)
        }
      } { (size, focus) =>
        val marker = Columns(if size.columns.count >= 3 then 2 else 0)
        val flags = size.columns.count >= 5
        val width = Columns(size.columns.count - marker.count - (if flags then 2 else 0))
        Block(window(visible, cursor, size.rows, focus, marker) { (row, tone) =>
          val flag = if !flags then ""
          else if row.node.children.isEmpty then "  "
          else if expanded(row.node.value) then "- "
          else "+ "
          Line.plain(flag, tone) ++ row.draw(describe(row.node.value), width, theme, tone)
        })
      }
    }
  end styledTree

  /** A determinate progress bar for a batch. The count and bar use the same outcomes. */
  def progress(statuses: Vector[Status]): View[Nothing] = View
    .canvas { size =>
      val count = statuses.count(_.finished)
      val caption = s"$count/${statuses.size} complete"
      val width = (size.columns.count - caption.length - 3).max(0)
      val filled = (count.toLong * width / statuses.size.max(1)).toInt
      val bar = if width == 0 then "" else " [" + "#" * filled + "-" * (width - filled) + "]"
      val tone = if statuses.exists { case Status.Failed(_) => true; case _ => false } then
        Tone.Failure
      else if count == statuses.size then Tone.Success
      else Tone.Active
      Block.line(caption + bar, tone)
    }
    .height(Rows(1))

  /** Offset zero follows the tail. Up scrolls back, Down returns toward the latest entry. */
  def log[M](id: Id, entries: Vector[Line], offset: Rows)(scroll: Rows => M): View[M] =
    View.responsive { size =>
      val max = (entries.size - size.rows.count).max(0)
      val back = offset.count.min(max)
      View.control(id) {
        case Key.Up | Key.Text('k') => Some(scroll(Rows((back + 1).min(max))))
        case Key.Down | Key.Text('j') => Some(scroll(Rows(back - 1)))
        case _ => None
      } { (_, focus) =>
        val end = entries.size - back
        val visible = entries.slice((end - size.rows.count).max(0), end)
        val prefix = if focus == Focus.Active then "| " else "  "
        Block(visible.map(Line.plain(prefix, Tone.Active) ++ _))
      }
    }

  /** An isolated confirmation with explicit accept and dismiss messages. */
  def dialog[M](id: Id, title: String, question: Block, accept: M, dismiss: M): View[M] =
    View
      .themed { theme =>
        View
          .control(id) {
            case Key.Enter => Some(accept)
            case Key.Escape => Some(dismiss)
            case _ => None
          }((_, _) =>
            question ++ Block(
              Vector(
                Line.styled("Enter confirm   Esc cancel", theme.style(Role.DialogAction, Tone.Hint))
              )
            )
          )
      }
      .dialogFrame(title)
      .modal

  final case class Command[+M](label: String, message: M)

  /** The query and current command together define the palette cursor. */
  final case class Search(query: String = "", choice: Rows = Rows(0))

  /** Case-insensitive substring search. Printable keys edit the query, including app shortcuts. */
  def palette[M](id: Id, commands: Vector[Command[M]], search: Search)(
      edit: Search => M,
      dismiss: M
  ): View[M] =
    def lower(value: String) = value.toLowerCase(java.util.Locale.ROOT)
    val matches = commands.filter(c => lower(c.label).contains(lower(search.query)))
    val cursor = Rows(search.choice.count.min(matches.size - 1))
    View
      .control(id) {
        case Key.Escape => Some(dismiss)
        case Key.Text(c) if Unicode.isKeyChar(c) => Some(edit(Search(search.query + c)))
        case Key.Backspace =>
          val kept = PrintableCells.sanitize(search.query).clusters.dropRight(1)
          Some(edit(Search(PrintableCells.fromClusters(kept).value)))
        case key =>
          navigate(
            matches.indices.toVector,
            cursor,
            key,
            i => edit(search.copy(choice = Rows(i))),
            i => matches(i).message
          )
      } { (size, focus) =>
        val shown =
          PrintableCells.sanitize(search.query).takeRight(Columns((size.columns.count - 2).max(0)))
        val prompt = Block.line("/ " + shown.value, Tone.Heading)
        val options = if matches.isEmpty then Block.line("No matches", Tone.Hint)
        else
          Block(
            window(matches, cursor, Rows(size.rows.count - 1), focus)((cmd, tone) =>
              Line.plain(cmd.label, tone)
            )
          )
        if size.rows.count == 1 then options else prompt ++ options
      }
      .border("Commands")
      .modal
  end palette

  private def navigate[A, M](
      items: Vector[A],
      cursor: Rows,
      key: Key,
      select: A => M,
      activate: A => M
  ): Option[M] =
    key match
      case Key.Up | Key.Text('k') => items.lift(cursor.count - 1).map(select)
      case Key.Down | Key.Text('j') => items.lift(cursor.count + 1).map(select)
      case Key.Enter => items.lift(cursor.count).map(activate)
      case _ => None

  private def window[A](
      items: Vector[A],
      cursor: Rows,
      height: Rows,
      focus: Focus,
      markerWidth: Columns = Columns(2)
  )(
      draw: (A, Tone) => Line
  ): Vector[Line] =
    val start = (cursor.count - height.count / 2).min(items.size - height.count).max(0)
    items.drop(start).take(height.count).zipWithIndex.map { (item, index) =>
      val selected = index + start == cursor.count
      val marker = if !selected then "  " else if focus == Focus.Active then "> " else "* "
      val tone = if selected then Tone.Active else Tone.Normal
      Line.plain(marker.take(markerWidth.count), tone) ++ draw(item, tone)
    }
  end window
end Kit
