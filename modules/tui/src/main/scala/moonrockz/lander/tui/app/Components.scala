package moonrockz.lander.tui.app

import moonrockz.lander.tui.*

/** Checked state for `Kit.checkbox`. */
enum CheckState:
  case Unchecked, Checked
  def toggle: CheckState = if this == Checked then Unchecked else Checked
  def isChecked: Boolean = this == Checked

/** On/Off state for `Kit.toggle`. */
enum ToggleState:
  case Off, On
  def toggle: ToggleState = if this == On then Off else On
  def isOn: Boolean = this == On

/** Axis orientation for `Kit.radioGroup`. */
enum Orientation:
  case Vertical, Horizontal

/** Display masking mode for single-line form fields. */
enum InputMask:
  case Plain, Masked

/** Non-negative count of selectable items for `SelectState` and `MultiSelectState`. */
opaque type OptionCount = Int

object OptionCount:
  val zero: OptionCount = 0

  def parse(value: Int): Option[OptionCount] = Option.when(value >= 0)(value)

  def of(options: Vector[?]): OptionCount = options.size

  extension (c: OptionCount)
    def count: Int = c
    def isEmpty: Boolean = c == 0
    def nonEmpty: Boolean = c > 0

/** Single-owner lifecycle for `Kit.select`: closed holds only the chosen value; open holds the
  * active candidate row while preserving the committed value on cancellation.
  */
enum SelectState[+A]:
  case Closed(selected: A)
  case Open(selected: A, highlighted: Rows)

  def selected: A
  def isOpen: Boolean = this match
    case Open(_, _) => true
    case Closed(_) => false

  /** Open the dropdown at the currently selected option; stays `Closed` when `options` is empty. */
  def open[B >: A](options: Vector[B]): SelectState[B] =
    if options.isEmpty then Closed(selected)
    else
      val idx = options.indexOf(selected)
      Open(selected, Rows(if idx >= 0 then idx else 0))

  /** Move the open highlight by `delta`, clamped within `[0, optionCount - 1]` without overflow. */
  def move(delta: RowDelta, optionCount: OptionCount): SelectState[A] = this match
    case Closed(_) => this
    case Open(sel, hi) =>
      if optionCount.isEmpty then Closed(sel)
      else
        val last = (optionCount.count - 1).toLong
        val clamped = hi.count.toLong.min(last)
        val next = (clamped + delta.steps.toLong).max(0L).min(last).toInt
        Open(sel, Rows(next))

  /** Set the open highlight to `index`, clamped within `[0, optionCount - 1]`. */
  def highlight(index: Rows, optionCount: OptionCount): SelectState[A] = this match
    case Closed(_) => this
    case Open(sel, _) =>
      if optionCount.isEmpty then Closed(sel)
      else Open(sel, Rows(index.count.min(optionCount.count - 1)))

  /** Commit the currently highlighted option into `Closed`. */
  def commit[B >: A](options: Vector[B]): SelectState[B] = this match
    case Closed(_) => this
    case Open(sel, hi) =>
      if options.isEmpty then Closed(sel)
      else Closed(options(hi.count.min(options.size - 1)))

  /** Close the dropdown while keeping the previously committed value. */
  def cancel: SelectState[A] = Closed(selected)
end SelectState

/** Immutable cursor and membership state for `Kit.multiSelect`. */
final case class MultiSelectState[A](
    cursor: Rows = Rows(0),
    selected: Set[A] = Set.empty[A]
):
  def move(to: Rows, optionCount: OptionCount): MultiSelectState[A] =
    if optionCount.isEmpty then copy(cursor = Rows(0))
    else copy(cursor = Rows(to.count.min(optionCount.count - 1)))

  /** Move cursor to `row` and toggle `options(row)` atomically. */
  def toggleAt(row: Rows, options: Vector[A]): MultiSelectState[A] =
    if options.isEmpty then copy(cursor = Rows(0))
    else
      val idx = row.count.min(options.size - 1)
      val item = options(idx)
      val next = if selected(item) then selected - item else selected + item
      MultiSelectState(Rows(idx), next)

  def toggleCurrent(options: Vector[A]): MultiSelectState[A] =
    toggleAt(cursor, options)
end MultiSelectState

/** Non-blank sanitized field label used in form validation summaries. */
opaque type FieldLabel = String

object FieldLabel:
  def parse(raw: String): Option[FieldLabel] =
    val clean = PrintableCells.sanitize(raw).value.trim
    Option.when(clean.nonEmpty)(clean)

  extension (label: FieldLabel) def value: String = label

/** Non-blank sanitized validation failure description. */
opaque type IssueMessage = String

object IssueMessage:
  def parse(raw: String): Option[IssueMessage] =
    val clean = PrintableCells.sanitize(raw).value.trim
    Option.when(clean.nonEmpty)(clean)

  extension (msg: IssueMessage) def value: String = msg

/** Mutually exclusive auxiliary note below a `Kit.field` control. */
enum FieldNote:
  case None
  case Hint(text: String)
  case Error(text: String)

/** A form validation error optionally linked to the full runtime `Id` of the target field. */
final case class ValidationIssue(field: Option[Id], label: FieldLabel, message: IssueMessage)

object ValidationIssue:
  def parse(field: Option[Id], label: String, message: String): Option[ValidationIssue] =
    for
      lbl <- FieldLabel.parse(label)
      msg <- IssueMessage.parse(message)
    yield ValidationIssue(field, lbl, msg)

/** Uniform-width Unicode glyph sets for deterministic `Kit.spinner` rendering. */
enum SpinnerStyle(val frames: Vector[String]):
  case Dots extends SpinnerStyle(Vector("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"))
  case Line extends SpinnerStyle(Vector("-", "\\", "|", "/"))
  case Arc extends SpinnerStyle(Vector("◜", "◠", "◝", "◞", "◡", "◟"))
  case Pulse extends SpinnerStyle(Vector("○", "◎", "●", "◎"))

/** Non-negative monotonic animation tick for deterministic spinners. */
opaque type SpinnerFrame = Int

object SpinnerFrame:
  val zero: SpinnerFrame = 0
  def parse(step: Int): Option[SpinnerFrame] = Option.when(step >= 0)(step)

  extension (frame: SpinnerFrame)
    def step: Int = frame
    def next: SpinnerFrame = if frame == Int.MaxValue then 0 else frame + 1
    def glyph(style: SpinnerStyle): String =
      style.frames(Math.floorMod(frame, style.frames.size))

/** Monotonic identifier for a toast notification within a `ToastStack`. */
opaque type ToastId = Long

object ToastId:
  private[app] def apply(value: Long): ToastId = value
  def parse(value: Long): Option[ToastId] = Option.when(value >= 1L)(value)
  extension (id: ToastId) def value: Long = id

/** Strictly positive logical tick count (`>= 1`) for expiring toasts. */
opaque type PositiveTicks = Int

object PositiveTicks:
  val one: PositiveTicks = 1
  val defaultToast: PositiveTicks = 8

  def parse(value: Int): Option[PositiveTicks] = Option.when(value >= 1)(value)

  extension (ticks: PositiveTicks)
    def value: Int = ticks
    def decrement: Option[PositiveTicks] = Option.when(ticks > 1)(ticks - 1)

/** Maximum simultaneously visible toasts (`1..8`) in a `ToastStack`. */
opaque type ToastLimit = Int

object ToastLimit:
  val default: ToastLimit = 3
  val min: ToastLimit = 1
  val max: ToastLimit = 8

  def parse(value: Int): Option[ToastLimit] = Option.when(value >= 1 && value <= 8)(value)

  extension (limit: ToastLimit) def value: Int = limit

/** Toast expiration policy: either a strictly positive remaining tick count or sticky. */
enum ToastLifetime:
  case Expires(remaining: PositiveTicks)
  case Sticky

object ToastLifetime:
  val default: ToastLifetime = Expires(PositiveTicks.defaultToast)
  def ticks(count: Int): Option[ToastLifetime] = PositiveTicks.parse(count).map(Expires.apply)

/** A single transient or sticky notification rendered by `View.withToasts`. */
final case class Toast(
    id: ToastId,
    severity: Severity,
    title: String,
    detail: String = "",
    lifetime: ToastLifetime = ToastLifetime.default
)

/** Viewport corner where `View.withToasts` stacks visible notifications. */
enum ToastCorner:
  case TopRight, TopLeft, BottomRight, BottomLeft

/** Bounded immutable toast notification queue with monotonic IDs and `Sticky`-preserving eviction.
  */
final class ToastStack private (
    val items: Vector[Toast],
    val maxVisible: ToastLimit,
    private val nextSeq: Long
):
  def isEmpty: Boolean = items.isEmpty
  def nonEmpty: Boolean = items.nonEmpty
  def size: Int = items.size

  /** Newest `maxVisible` toasts ordered oldest-to-newest. */
  def visible: Vector[Toast] = items.takeRight(maxVisible.value)

  /** True when at least one toast has a ticking `Expires` lifetime. */
  def hasExpiring: Boolean = items.exists { t =>
    t.lifetime match
      case ToastLifetime.Expires(_) => true
      case ToastLifetime.Sticky => false
  }

  /** Append a new toast with a monotonic `ToastId`. At capacity (`maxRetained = 16`), evicts the
    * oldest expiring toast first so `Sticky` toasts survive floods of transient notifications.
    */
  def push(
      severity: Severity,
      title: String,
      detail: String = "",
      lifetime: ToastLifetime = ToastLifetime.default
  ): (ToastStack, ToastId) =
    val id = ToastId(nextSeq)
    val toast = Toast(id, severity, title, detail, lifetime)
    val base =
      if items.size < ToastStack.maxRetained then items
      else
        val evictIdx = items.indexWhere { t =>
          t.lifetime match
            case ToastLifetime.Expires(_) => true
            case ToastLifetime.Sticky => false
        }
        val dropAt = if evictIdx >= 0 then evictIdx else 0
        items.take(dropAt) ++ items.drop(dropAt + 1)
    (new ToastStack(base :+ toast, maxVisible, nextSeq + 1L), id)
  end push

  /** Remove a specific toast by ID. */
  def dismiss(id: ToastId): ToastStack =
    val next = items.filterNot(_.id == id)
    if next.size == items.size then this else new ToastStack(next, maxVisible, nextSeq)

  /** Advance every expiring toast by one tick, evicting entries whose remaining ticks reach zero.
    */
  def tick: ToastStack =
    val next = items.flatMap { toast =>
      toast.lifetime match
        case ToastLifetime.Sticky => Some(toast)
        case ToastLifetime.Expires(rem) =>
          rem.decrement.map(left => toast.copy(lifetime = ToastLifetime.Expires(left)))
    }
    if next == items then this else new ToastStack(next, maxVisible, nextSeq)

  /** Clear all toasts while preserving monotonic `ToastId` allocation. */
  def clear: ToastStack =
    if items.isEmpty then this else new ToastStack(Vector.empty, maxVisible, nextSeq)

  override def equals(other: Any): Boolean = other match
    case that: ToastStack =>
      items == that.items && maxVisible == that.maxVisible && nextSeq == that.nextSeq
    case _ => false

  override def hashCode(): Int =
    31 * (31 * items.hashCode() + maxVisible.hashCode()) + nextSeq.hashCode()

  override def toString: String = s"ToastStack(${items.size} items, maxVisible=${maxVisible.value})"
end ToastStack

object ToastStack:
  val maxRetained: Int = 16

  def empty(maxVisible: ToastLimit = ToastLimit.default): ToastStack =
    new ToastStack(Vector.empty, maxVisible, 1L)

/** Preferred placement edge for an anchored popover relative to its anchor rectangle. */
enum Placement:
  case BelowStart, BelowEnd, AboveStart, AboveEnd, RightStart, LeftStart

/** Non-negative cell separation between an anchor and its popover (distinct from Columns/Rows). */
opaque type PopoverGap = Int

object PopoverGap:
  val zero: PopoverGap = 0
  val one: PopoverGap = 1

  def parse(cells: Int): Option[PopoverGap] = Option.when(cells >= 0)(cells)

  extension (gap: PopoverGap) def cells: Int = gap

/** Pure overflow-safe geometry solver placing anchored popovers inside viewport bounds. */
object PopoverGeometry:
  def place(
      anchor: Rect,
      desired: Viewport,
      viewport: Viewport,
      preferred: Placement = Placement.BelowStart,
      gap: PopoverGap = PopoverGap.zero
  ): Rect =
    val vw = viewport.columns.count.toLong
    val vh = viewport.rows.count.toLong
    val w = desired.columns.count.toLong.min(vw)
    val h = desired.rows.count.toLong.min(vh)
    if w <= 0L || h <= 0L then Rect.empty
    else
      val g = gap.cells.toLong
      val ax = anchor.x.count.toLong
      val ay = anchor.y.count.toLong
      val ar = ax + anchor.width.count.toLong
      val ab = ay + anchor.height.count.toLong
      val spaceBelow = (vh - ab - g).max(0L)
      val spaceAbove = (ay - g).max(0L)
      val spaceRight = (vw - ar - g).max(0L)
      val spaceLeft = (ax - g).max(0L)
      val (rawX, rawY) = preferred match
        case Placement.BelowStart =>
          val y = if spaceBelow >= h || spaceBelow >= spaceAbove then ab + g else ay - g - h
          (ax, y)
        case Placement.BelowEnd =>
          val y = if spaceBelow >= h || spaceBelow >= spaceAbove then ab + g else ay - g - h
          (ar - w, y)
        case Placement.AboveStart =>
          val y = if spaceAbove >= h || spaceAbove >= spaceBelow then ay - g - h else ab + g
          (ax, y)
        case Placement.AboveEnd =>
          val y = if spaceAbove >= h || spaceAbove >= spaceBelow then ay - g - h else ab + g
          (ar - w, y)
        case Placement.RightStart =>
          val x = if spaceRight >= w || spaceRight >= spaceLeft then ar + g else ax - g - w
          (x, ay)
        case Placement.LeftStart =>
          val x = if spaceLeft >= w || spaceLeft >= spaceRight then ax - g - w else ar + g
          (x, ay)
      val x = rawX.max(0L).min(vw - w).toInt
      val y = rawY.max(0L).min(vh - h).toInt
      Rect(Point(Columns(x), Rows(y)), Viewport(Columns(w.toInt), Rows(h.toInt)))
    end if
  end place
end PopoverGeometry
