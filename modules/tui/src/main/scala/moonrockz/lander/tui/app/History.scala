package moonrockz.lander.tui.app

/** Maximum retained checkpoints (`1..512`) for `History[A]`. */
opaque type HistoryLimit = Int

object HistoryLimit:
  val default: HistoryLimit = 100
  val min: HistoryLimit = 1
  val max: HistoryLimit = 512

  def parse(value: Int): Option[HistoryLimit] =
    Option.when(value >= min && value <= max)(value)

  extension (limit: HistoryLimit) def value: Int = limit

/** Explicit deterministic edit grouping for undo coalescing (no wall-clock timers). */
enum EditGroup:
  case Typing, Deleting, Standalone

/** Immutable, bounded undo/redo stack with deterministic coalescing and cursor-preserving updates.
  */
final class History[A] private (
    private val past: Vector[A],
    val current: A,
    private val future: Vector[A],
    val limit: HistoryLimit,
    private val lastGroup: EditGroup
):
  def canUndo: Boolean = past.nonEmpty
  def canRedo: Boolean = future.nonEmpty
  def undoCount: Int = past.size
  def redoCount: Int = future.size

  /** Record a new state, clearing redo. Consecutive non-`Standalone` edits in the same `EditGroup`
    * coalesce in place while keeping the pre-group checkpoint in `past`. No-op if
    * `next == current`.
    */
  def record(next: A, group: EditGroup = EditGroup.Standalone): History[A] =
    if next == current then this
    else if group != EditGroup.Standalone && group == lastGroup && past.nonEmpty then
      new History(past, next, Vector.empty, limit, group)
    else
      val nextPast =
        if past.size < limit.value then past :+ current
        else past.drop(1) :+ current
      new History(nextPast, next, Vector.empty, limit, group)

  /** Update `current` (e.g. cursor/selection motion) without pushing a checkpoint or wiping redo,
    * breaking any active coalescing group so subsequent typing creates a new checkpoint.
    */
  def replaceCurrent(next: A): History[A] =
    if next == current && lastGroup == EditGroup.Standalone then this
    else new History(past, next, future, limit, EditGroup.Standalone)

  /** Break the active coalescing group so the next recorded edit creates a new undo checkpoint. */
  def breakGroup: History[A] =
    if lastGroup == EditGroup.Standalone then this
    else new History(past, current, future, limit, EditGroup.Standalone)

  /** Step backward one checkpoint, resetting coalescing state; idempotent when `past` is empty. */
  def undo: History[A] =
    if past.isEmpty then this
    else
      val nextFuture =
        if future.size < limit.value then future :+ current
        else future.drop(1) :+ current
      new History(past.dropRight(1), past.last, nextFuture, limit, EditGroup.Standalone)

  /** Step forward one checkpoint, resetting coalescing state; idempotent when `future` is empty. */
  def redo: History[A] =
    if future.isEmpty then this
    else
      val nextPast =
        if past.size < limit.value then past :+ current
        else past.drop(1) :+ current
      new History(nextPast, future.last, future.dropRight(1), limit, EditGroup.Standalone)

  override def equals(other: Any): Boolean = other match
    case that: History[?] =>
      past == that.past &&
      current == that.current &&
      future == that.future &&
      limit == that.limit &&
      lastGroup == that.lastGroup
    case _ => false

  override def hashCode(): Int =
    var h = past.hashCode()
    h = 31 * h + current.hashCode()
    h = 31 * h + future.hashCode()
    h = 31 * h + limit.hashCode()
    31 * h + lastGroup.hashCode()

  override def toString: String =
    s"History(undo=$undoCount, redo=$redoCount, limit=${limit.value})"
end History

object History:
  def initial[A](value: A, limit: HistoryLimit = HistoryLimit.default): History[A] =
    new History(Vector.empty, value, Vector.empty, limit, EditGroup.Standalone)
