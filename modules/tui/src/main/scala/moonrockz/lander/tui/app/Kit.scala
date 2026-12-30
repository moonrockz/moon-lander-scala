package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Controls emit application messages. Their selection and content belong to application state. */
object Kit:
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
  final case class Column[A](heading: String, value: A => String, width: Option[Columns] = None)

  /** The focused row stays in the visible window. A missing selection defaults to the first row. */
  def table[A, M](id: Id, items: Vector[A], selected: A, columns: Vector[Column[A]])(
      select: A => M,
      activate: A => M
  ): View[M] =
    def cells(item: Option[A], tone: Tone, size: Viewport): Line =
      val fields = columns.map { field =>
        val text = View.text(item.fold(field.heading)(field.value), tone)
        field.width.fold(text)(text.width)
      }
      View.row(fields*).layout(size).draw(None).lines.headOption.getOrElse(Line.plain(""))
    val cursor = Rows(items.indexOf(selected))
    View.control(id)(key => navigate(items, cursor, key, select, activate)) { (size, focus) =>
      val width = Viewport(Columns(size.columns.count - 2), Rows(1))
      val heading = if size.rows.count < 2 then Vector.empty
      else Vector(Line.plain("  ") ++ cells(None, Tone.Heading, width))
      val body = window(items, cursor, Rows(size.rows.count - heading.size), focus) { (item, tone) =>
        cells(Some(item), tone, width)
      }
      Block(heading ++ body)
    }
  end table

  /** Emit a new model on interaction and activate the current row with Enter. An editor owns the
    * routing scope until submission or cancellation.
    */
  def grid[A, K, M](id: Id, model: Grid[A, K])(
      change: Grid[A, K] => M,
      activate: A => M
  ): View[M] =
    val control = View.control(id)(key => model.handle(key, change, activate)) { (size, focus) =>
      GridView.draw(model, size, focus)
    }
    if model.draft.isDefined then control.modal else control

  /** A node can have children even when none are currently expanded. */
  final case class Node[+A](value: A, children: Vector[Node[A]] = Vector.empty)

  /** Move through visible branches with up/down. Left collapses and right expands. */
  def tree[A, M](id: Id, roots: Vector[Node[A]], expanded: Set[A], selected: A)(
      label: A => String,
      select: A => M,
      toggle: A => M
  ): View[M] =
    def flatten(nodes: Vector[Node[A]], indent: Columns): Vector[(Node[A], Columns)] =
      nodes.flatMap { node =>
        val nested = if expanded(node.value) then flatten(node.children, Columns(indent.count + 2))
        else Vector.empty
        (node, indent) +: nested
      }
    val visible = flatten(roots, Columns(0))
    val cursor = Rows(visible.indexWhere(_._1.value == selected))
    View.control(id) { key =>
      visible.lift(cursor.count).flatMap { (node, _) =>
        key match
          case Key.Left | Key.Right =>
            Option.when(node.children.nonEmpty && (key == Key.Left) == expanded(node.value))(
              toggle(node.value)
            )
          case Key.Enter if node.children.nonEmpty => Some(toggle(node.value))
          case _ => navigate(visible.map(_._1.value), cursor, key, select, select)
      }
    } { (size, focus) =>
      Block(window(visible, cursor, size.rows, focus) { case ((node, indent), tone) =>
        val flag =
          if node.children.isEmpty then "  " else if expanded(node.value) then "- " else "+ "
        Line.plain(" " * indent.count + flag + label(node.value), tone)
      })
    }
  end tree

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
      .control(id) {
        case Key.Enter => Some(accept)
        case Key.Escape => Some(dismiss)
        case _ => None
      }((_, _) => question ++ Block.line("Enter confirm   Esc cancel", Tone.Hint))
      .border(title)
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
        case Key.Text(c) if c >= ' ' && c <= '~' => Some(edit(Search(search.query + c)))
        case Key.Backspace => Some(edit(Search(search.query.dropRight(1))))
        case key =>
          navigate(
            matches.indices.toVector,
            cursor,
            key,
            i => edit(search.copy(choice = Rows(i))),
            i => matches(i).message
          )
      } { (size, focus) =>
        val prompt =
          Block.line("/ " + search.query.takeRight((size.columns.count - 2).max(0)), Tone.Heading)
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

  private def window[A](items: Vector[A], cursor: Rows, height: Rows, focus: Focus)(
      draw: (A, Tone) => Line
  ): Vector[Line] =
    val start = (cursor.count - height.count / 2).min(items.size - height.count).max(0)
    items.drop(start).take(height.count).zipWithIndex.map { (item, index) =>
      val selected = index + start == cursor.count
      val marker = if !selected then "  " else if focus == Focus.Active then "> " else "* "
      val tone = if selected then Tone.Active else Tone.Normal
      Line.plain(marker, tone) ++ draw(item, tone)
    }
end Kit
