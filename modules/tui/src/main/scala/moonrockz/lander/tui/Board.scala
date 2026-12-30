package moonrockz.lander.tui

/** Progress for one item. Activity and failure messages are free text. */
enum Status:
  case Queued, Done
  case Running(activity: String)
  case Failed(reason: String)

  def finished: Boolean = this match
    case Done | Failed(_) => true
    case Queued | Running(_) => false

/** A report keyed by an application value, independent of the current selection. */
final case class Update[A](key: A, status: Status)

/** Selection commands independent of the input device. */
enum Navigation:
  case Previous, Next, ToggleDetails

/** Which part of the board is visible. */
enum Panel:
  case List, Details

/** The focus is an entry, so it can never point outside the batch. Keys use value equality. */
final class Board[A] private (
    before: Vector[Update[A]],
    val selected: Update[A],
    after: Vector[Update[A]],
    val panel: Panel
):
  def entries: Vector[Update[A]] = (before :+ selected) ++ after
  def finished: Boolean = entries.forall(_.status.finished)

  /** Ignore unknown keys, requeues and late reports for a finished key. */
  def update(event: Update[A]): Board[A] =
    def step(entry: Update[A]): Update[A] =
      if entry.key == event.key && !entry.status.finished && event.status != Status.Queued then
        event
      else entry
    new Board(before.map(step), step(selected), after.map(step), panel)

  /** Focus a known key. A report for another item never moves this selection. */
  def select(key: A): Board[A] =
    val all = entries
    val index = all.indexWhere(_.key == key)
    if index < 0 then this
    else new Board(all.take(index), all(index), all.drop(index + 1), panel)

  /** Stop at either end, retaining the current panel when moving. */
  def navigate(action: Navigation): Board[A] = action match
    case Navigation.Previous if before.nonEmpty =>
      new Board(before.init, before.last, selected +: after, panel)
    case Navigation.Next if after.nonEmpty =>
      new Board(before :+ selected, after.head, after.tail, panel)
    case Navigation.ToggleDetails =>
      val next = panel match
        case Panel.List => Panel.Details
        case Panel.Details => Panel.List
      new Board(before, selected, after, next)
    case _ => this
end Board

object Board:
  /** Start queued, preserving the first occurrence of each key. */
  def start[A](first: A, rest: A*): Board[A] =
    val tail = rest.toVector.distinct.filterNot(_ == first).map(Update(_, Status.Queued))
    new Board(Vector.empty, Update(first, Status.Queued), tail, Panel.List)
