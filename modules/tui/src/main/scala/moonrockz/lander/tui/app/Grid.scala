package moonrockz.lander.tui.app

import moonrockz.lander.tui.{Columns, PrintableCells, Rows, Style, Unicode}

/** Immutable data grid. Row keys survive sorting and data refreshes. */
final case class Grid[A, K] private (
    rows: Vector[A],
    private[app] val key: A => K,
    fields: Vector[Grid.Field[A]],
    column: Columns,
    frozen: Columns,
    marked: Set[K],
    sort: Grid.Sort,
    private val cursor: Grid.Cursor[K]
):
  import Grid.*

  private[app] lazy val currentIndex: Option[Rows] =
    cursor.id.map(k => Rows(rows.indexWhere(a => key(a) == k)))
  def current: Option[A] = currentIndex.flatMap(i => rows.lift(i.count))
  def draft: Option[Draft] = cursor match
    case Cursor.Editing(_, value) => Some(value)
    case _ => None

  /** Pin this many leading fields when space permits. */
  def freeze(count: Columns): Grid[A, K] = copy(frozen = Columns(count.count.min(fields.size)))

  /** First occurrence of each key wins. Removing the edited key cancels its draft. */
  def replace(items: Vector[A]): Grid[A, K] =
    val next = ordered(items.distinctBy(key), sort)
    val keys = next.iterator.map(key).toSet
    val focus = if cursor.id.exists(keys) then cursor
    else next.headOption.fold[Cursor[K]](Cursor.Empty)(a => Cursor.Browsing(key(a)))
    copy(rows = next, marked = marked.intersect(keys), cursor = focus)

  private def ordered(items: Vector[A], order: Sort): Vector[A] = order match
    case Sort.Original => items
    case Sort.Ascending(index) => items.sorted(using fields(index.count).ordering)
    case Sort.Descending(index) => items.sorted(using fields(index.count).ordering.reverse)

  private def field = fields(column.count)

  private def resize(width: Columns) =
    copy(fields = fields.updated(column.count, field.sized(width)))

  private def toggleSort =
    val next = sort match
      case Sort.Ascending(index) if index == column => Sort.Descending(column)
      case _ => Sort.Ascending(column)
    copy(rows = ordered(rows, next), sort = next)

  private def edit(id: K, value: Draft, input: Key): Grid[A, K] =
    def typing(text: String) = copy(cursor = Cursor.Editing(id, Draft(text, None)))
    def rejected(reason: String) =
      copy(cursor = Cursor.Editing(id, value.copy(error = Some(reason))))
    input match
      case Key.Escape => copy(cursor = Cursor.Browsing(id))
      case Key.Backspace =>
        val kept = PrintableCells.sanitize(value.text).clusters.dropRight(1)
        typing(PrintableCells.fromClusters(kept).value)
      case Key.Text(c) if Unicode.isKeyChar(c) => typing(value.text + c)
      case Key.Cluster(kc) => typing(value.text + kc.value)
      case Key.Enter =>
        val result = for
          row <- current
          write <- field.writer
        yield write(row, value.text)
        result match
          case Some(Right(next)) if key(next) == id =>
            val updated = rows.map(row => if key(row) == id then next else row)
            copy(rows = ordered(updated, sort), cursor = Cursor.Browsing(id))
          case Some(Left(reason)) => rejected(reason)
          case _ => rejected("Cannot change the row key")
      case _ => this
    end match
  end edit

  private[app] def paste[M](text: PasteText, change: Grid[A, K] => M): Option[M] =
    cursor match
      case Cursor.Editing(id, value) =>
        val inserted = text.singleLine.value
        if inserted.isEmpty then None
        else Some(change(copy(cursor = Cursor.Editing(id, Draft(value.text + inserted, None)))))
      case _ => None

  private[app] def handle[M](input: Key, change: Grid[A, K] => M, activate: A => M): Option[M] =
    cursor match
      case Cursor.Editing(id, value) => Some(change(edit(id, value, input)))
      case Cursor.Empty => None
      case Cursor.Browsing(id) =>
        def move(next: Rows => Option[A]) =
          currentIndex.flatMap(next).map(row => change(copy(cursor = Cursor.Browsing(key(row)))))
        def shift(index: Columns) = change(copy(column = index))
        input match
          case Key.Up | Key.Text('k') => move(i => rows.lift(i.count - 1))
          case Key.Down | Key.Text('j') => move(i => rows.lift(i.count + 1))
          case Key.Left | Key.Text('h') if column.count > 0 =>
            Some(shift(Columns(column.count - 1)))
          case Key.Right | Key.Text('l') if column.count + 1 < fields.size =>
            Some(shift(Columns(column.count + 1)))
          case Key.Text(' ') =>
            Some(change(copy(marked = if marked(id) then marked - id else marked + id)))
          case Key.Text('s') => Some(change(toggleSort))
          case Key.Text('+') =>
            Some(change(resize(Columns(field.width.count.min(Int.MaxValue - 1) + 1))))
          case Key.Text('-') => Some(change(resize(Columns(field.width.count - 1))))
          case Key.Text('e') if field.writer.isDefined =>
            current.map(row =>
              change(copy(cursor = Cursor.Editing(id, Draft(field.value(row), None))))
            )
          case Key.Enter => current.map(activate)
          case _ => None
        end match
end Grid

object Grid:
  enum Sort:
    case Original
    case Ascending(field: Columns)
    case Descending(field: Columns)

  final case class Draft(text: String, error: Option[String])

  private enum Cursor[+K]:
    case Empty
    case Browsing(key: K)
    case Editing(key: K, draft: Draft)
    def id: Option[K] = this match
      case Empty => None
      case Browsing(key) => Some(key)
      case Editing(key, _) => Some(key)

  /** Width includes two cells for the active cell brackets. Text sorts lexically by default. */
  final case class Field[A] private (
      heading: String,
      value: A => String,
      width: Columns,
      private[app] val appearance: A => Style,
      private[app] val ordering: Ordering[A],
      private[app] val writer: Option[(A, String) => Either[String, A]]
  ):
    def style(f: A => Style): Field[A] = copy(appearance = f)
    def sortBy[B: Ordering](read: A => B): Field[A] = copy(ordering = Ordering.by(read))
    def editable(write: (A, String) => Either[String, A]): Field[A] = copy(writer = Some(write))
    private[app] def sized(size: Columns): Field[A] = copy(width = Columns(size.count.max(4)))

  object Field:
    def apply[A](heading: String, value: A => String, width: Columns): Field[A] =
      new Field(
        heading,
        value,
        Columns(width.count.max(4)),
        _ => Style.default,
        Ordering.by(value),
        None
      )

  def apply[A, K](items: Vector[A], key: A => K)(first: Field[A], rest: Field[A]*): Grid[A, K] =
    new Grid(
      Vector.empty,
      key,
      first +: rest.toVector,
      Columns(0),
      Columns(0),
      Set.empty,
      Sort.Original,
      Cursor.Empty
    ).replace(items)
end Grid
