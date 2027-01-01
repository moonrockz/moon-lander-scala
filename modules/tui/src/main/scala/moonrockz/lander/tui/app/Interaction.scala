package moonrockz.lander.tui.app

import moonrockz.lander.tui.*

/** All 26 ASCII letters for canonical keyboard chords (includes C, D, H, I, J, M). */
enum Letter:
  case A, B, C, D, E, F, G, H, I, J, K, L, M, N, O, P, Q, R, S, T, U, V, W, X, Y, Z
  def upper: Char = ('A' + ordinal).toChar
  def lower: Char = ('a' + ordinal).toChar

object Letter:
  def fromChar(ch: Char): Option[Letter] =
    if ch >= 'A' && ch <= 'Z' then Some(Letter.fromOrdinal(ch - 'A'))
    else if ch >= 'a' && ch <= 'z' then Some(Letter.fromOrdinal(ch - 'a'))
    else None

/** Non-letter printable BMP character eligible for modifier chords (e.g. Shift+Space, Alt+/). */
opaque type KeySymbol = Char

object KeySymbol:
  def parse(ch: Char): Option[KeySymbol] =
    if Unicode.isKeyChar(ch) && !((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) then
      Some(ch)
    else None

  extension (symbol: KeySymbol) def value: Char = symbol

/** The 7 non-empty combinations of Shift, Alt and Ctrl (bijection with xterm CSI modifier 2..8). */
enum ChordModifiers:
  case Shift, Alt, Ctrl, ShiftAlt, ShiftCtrl, AltCtrl, ShiftAltCtrl

  def shift: Boolean =
    this == Shift || this == ShiftAlt || this == ShiftCtrl || this == ShiftAltCtrl

  def alt: Boolean =
    this == Alt || this == ShiftAlt || this == AltCtrl || this == ShiftAltCtrl

  def ctrl: Boolean =
    this == Ctrl || this == ShiftCtrl || this == AltCtrl || this == ShiftAltCtrl

  def label: String =
    val parts = Vector.newBuilder[String]
    if ctrl then parts += "Ctrl"
    if alt then parts += "Alt"
    if shift then parts += "Shift"
    parts.result().mkString("+")
end ChordModifiers

object ChordModifiers:
  /** Checked SGR 1006 button/modifier code (`0..127`, never both wheel and motion bits set). */
  private[tui] object Sgr:
    opaque type Code = Int
    object Code:
      def parse(raw: Int): Option[Code] =
        if raw >= 0 && raw < 128 && !((raw & 64) != 0 && (raw & 32) != 0) then Some(raw)
        else None
      extension (code: Code) def value: Int = code

  private[tui] type SgrCode = Sgr.Code
  private[tui] val SgrCode: Sgr.Code.type = Sgr.Code

  def fromXterm(parameter: Int): Option[ChordModifiers] = parameter match
    case 2 => Some(Shift)
    case 3 => Some(Alt)
    case 4 => Some(ShiftAlt)
    case 5 => Some(Ctrl)
    case 6 => Some(ShiftCtrl)
    case 7 => Some(AltCtrl)
    case 8 => Some(ShiftAltCtrl)
    case _ => None

  /** Decode SGR 1006 modifier bits: bit 2 (4) = Shift, bit 3 (8) = Alt, bit 4 (16) = Ctrl. */
  private[tui] def fromSgr(code: SgrCode): Option[ChordModifiers] =
    val cb = code.value
    val shift = (cb & 4) != 0
    val alt = (cb & 8) != 0
    val ctrl = (cb & 16) != 0
    (shift, alt, ctrl) match
      case (false, false, false) => None
      case (true, false, false) => Some(Shift)
      case (false, true, false) => Some(Alt)
      case (true, true, false) => Some(ShiftAlt)
      case (false, false, true) => Some(Ctrl)
      case (true, false, true) => Some(ShiftCtrl)
      case (false, true, true) => Some(AltCtrl)
      case (true, true, true) => Some(ShiftAltCtrl)
end ChordModifiers

/** Base keys eligible to carry `ChordModifiers` (never Interrupt, Eof, BackTab, Ctrl or Chord). */
enum ChordKey:
  case Up, Down, Left, Right, Home, End, PageUp, PageDown, Insert, Delete
  case Tab, Enter, Escape, Backspace
  case F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12
  case Alpha(letter: Letter)
  case Symbol(symbol: KeySymbol)

  def label: String = this match
    case Escape => "Esc"
    case Alpha(l) => l.upper.toString
    case Symbol(s) if s.value == ' ' => "Space"
    case Symbol(s) => s.value.toString
    case other => other.toString

object ChordKey:
  def fromChar(ch: Char): Option[ChordKey] =
    Letter.fromChar(ch).map(Alpha.apply).orElse(KeySymbol.parse(ch).map(Symbol.apply))

/** Canonical modified key. Constructible only via `Key.chord` so redundant forms cannot exist. */
final class KeyChord private[app] (val key: ChordKey, val modifiers: ChordModifiers):
  def label: String = s"${modifiers.label}+${key.label}"

  override def equals(other: Any): Boolean = other match
    case that: KeyChord => key == that.key && modifiers == that.modifiers
    case _ => false

  override def hashCode(): Int = 31 * key.hashCode() + modifiers.hashCode()
  override def toString: String = s"KeyChord($modifiers, $key)"

object KeyChord:
  def unapply(chord: KeyChord): (ChordKey, ChordModifiers) = (chord.key, chord.modifiers)

/** Validated non-BMP or multi-codepoint cluster that cannot duplicate a BMP `Key.Text(Char)`. */
final class KeyCluster private[app] (val cluster: Grapheme):
  def value: String = cluster.value
  def width: Columns = cluster.width

  override def equals(other: Any): Boolean = other match
    case that: KeyCluster => cluster == that.cluster
    case _ => false

  override def hashCode(): Int = cluster.hashCode()
  override def toString: String = s"KeyCluster($value)"

object KeyCluster:
  def parse(raw: String): Option[KeyCluster] =
    if raw == null || raw.isEmpty then None
    else
      val cells = PrintableCells.sanitize(raw)
      if cells.value == raw && cells.clusters.size == 1 &&
        !(raw.length == 1 && Unicode.isKeyChar(raw.head))
      then Some(new KeyCluster(cells.clusters.head))
      else None

  def unapply(kc: KeyCluster): Some[Grapheme] = Some(kc.cluster)

/** Sanitized text pasted in one atomic event. Every line holds only safe `PrintableCells`. */
final class PasteText private (val lines: Vector[PrintableCells]):
  def text: String = lines.map(_.value).mkString("\n")

  /** Collapse non-empty sanitized lines with single spaces so trailing newlines add no space. */
  def singleLine: PrintableCells =
    val nonEmpty = lines.iterator.map(_.value).filter(_.nonEmpty).toVector
    if nonEmpty.isEmpty then PrintableCells.sanitize("")
    else PrintableCells.sanitize(nonEmpty.mkString(" "))

  def isEmpty: Boolean = lines.forall(_.value.isEmpty)

  override def equals(other: Any): Boolean = other match
    case that: PasteText => lines == that.lines
    case _ => false

  override def hashCode(): Int = lines.hashCode()
  override def toString: String = s"PasteText(${lines.size} lines)"
end PasteText

object PasteText:
  val empty: PasteText = new PasteText(Vector.empty)

  def fromRaw(raw: String): PasteText =
    if raw == null || raw.isEmpty then empty
    else
      val normalized = raw.replace("\r\n", "\n").replace('\r', '\n').replace('\t', ' ')
      val parts = normalized.split("\n", -1).toVector.map(PrintableCells.sanitize)
      new PasteText(parts)

/** Zero-based cell coordinates inside a viewport. */
final case class Point(column: Columns, row: Rows)

object Point:
  val zero: Point = Point(Columns(0), Rows(0))

/** Non-negative cell rectangle inside a viewport. */
final case class Rect(origin: Point, size: Viewport):
  def x: Columns = origin.column
  def y: Rows = origin.row
  def width: Columns = size.columns
  def height: Rows = size.rows
  def right: Columns = Columns((x.count.toLong + width.count.toLong).min(Int.MaxValue.toLong).toInt)
  def bottom: Rows = Rows((y.count.toLong + height.count.toLong).min(Int.MaxValue.toLong).toInt)
  def isEmpty: Boolean = width.count == 0 || height.count == 0

  def contains(point: Point): Boolean =
    !isEmpty &&
      point.column.count >= x.count &&
      point.column.count.toLong < x.count.toLong + width.count.toLong &&
      point.row.count >= y.count &&
      point.row.count.toLong < y.count.toLong + height.count.toLong

  def translate(dx: Columns, dy: Rows): Rect =
    Rect(
      Point(
        Columns((x.count.toLong + dx.count.toLong).min(Int.MaxValue.toLong).toInt),
        Rows((y.count.toLong + dy.count.toLong).min(Int.MaxValue.toLong).toInt)
      ),
      size
    )

  def intersect(other: Rect): Rect =
    val x0 = x.count.max(other.x.count)
    val y0 = y.count.max(other.y.count)
    val x1 =
      (x.count.toLong + width.count.toLong).min(other.x.count.toLong + other.width.count.toLong)
    val y1 =
      (y.count.toLong + height.count.toLong).min(other.y.count.toLong + other.height.count.toLong)
    val w = (x1 - x0.toLong).max(0L).min(Int.MaxValue.toLong).toInt
    val h = (y1 - y0.toLong).max(0L).min(Int.MaxValue.toLong).toInt
    Rect(Point(Columns(x0), Rows(y0)), Viewport(Columns(w), Rows(h)))
end Rect

object Rect:
  val empty: Rect = Rect(Point.zero, Viewport(Columns(0), Rows(0)))
  def atOrigin(size: Viewport): Rect = Rect(Point.zero, size)

/** Mouse buttons reported by pointer press, release and drag actions. */
enum MouseButton:
  case Left, Middle, Right

/** Scroll-wheel direction reported by pointer wheel actions. */
enum WheelDirection:
  case Up, Down, Left, Right

/** Pointer action carried by a `MouseEvent`. */
enum MouseAction:
  case Press(button: MouseButton)
  case Release(button: MouseButton)
  case Drag(button: MouseButton)
  case Move
  case Wheel(direction: WheelDirection)

/** Pointer event in zero-based viewport cell coordinates with optional modifier chord. */
final case class MouseEvent(
    action: MouseAction,
    position: Point,
    modifiers: Option[ChordModifiers] = None
)

private[app] enum PressFocus:
  case Focus, Preserve

private[app] enum PointerCapture:
  case None, Drag

/** Target ownership for a hit region: anonymous regions cannot focus or capture drags. */
private[app] enum HitTarget:
  case Anonymous
  case Control(
      id: Id,
      pressFocus: PressFocus = PressFocus.Focus,
      capture: PointerCapture = PointerCapture.None
  )

  def idOption: Option[Id] = this match
    case Anonymous => None
    case Control(id, _, _) => Some(id)

  def scope(prefix: Id): HitTarget = this match
    case Anonymous => Anonymous
    case Control(id, pf, cap) => Control(prefix / id, pf, cap)
end HitTarget

private[app] enum PointerState:
  case Idle
  case Hovering(position: Point)
  case Dragging(button: MouseButton, position: Point, target: Id)

  def positionOption: Option[Point] = this match
    case Idle => None
    case Hovering(pos) => Some(pos)
    case Dragging(_, pos, _) => Some(pos)

  def resolve(validTargets: Set[Id]): PointerState = this match
    case Dragging(_, pos, target) if !validTargets(target) => Hovering(pos)
    case other => other
