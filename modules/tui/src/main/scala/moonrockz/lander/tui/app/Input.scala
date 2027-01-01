package moonrockz.lander.tui.app

import moonrockz.lander.tui.*

/** Single-line draft. Navigation and deletion step by grapheme cluster; `caret` is in display
  * columns.
  */
final case class Input private (
    private val clusters: Vector[Grapheme],
    private val index: Int,
    caret: Columns
):
  def text: String = PrintableCells.fromClusters(clusters).value
  def isEmpty: Boolean = clusters.isEmpty
  def size: Int = clusters.size

  private def clusterWidth(g: Grapheme, mask: InputMask): Int = mask match
    case InputMask.Plain => g.width.count
    case InputMask.Masked => 1

  private def at(nextIndex: Int): Input =
    val clamped = nextIndex.max(0).min(clusters.size)
    val col = Columns(clusters.iterator.take(clamped).map(_.width.count).sum)
    Input(clusters, clamped, col)

  def edit(key: Key): Input =
    key match
      case Key.Left => at(index - 1)
      case Key.Right => at(index + 1)
      case Key.Chord(KeyChord(ChordKey.Left, ChordModifiers.Ctrl | ChordModifiers.Alt)) |
          Key.Chord(KeyChord(ChordKey.Alpha(Letter.B), ChordModifiers.Alt)) =>
        at(
          WordMotion
            .previousBoundary(clusters, ClusterOffset.parse(index).getOrElse(ClusterOffset.zero))
            .index
        )
      case Key.Chord(KeyChord(ChordKey.Right, ChordModifiers.Ctrl | ChordModifiers.Alt)) |
          Key.Chord(KeyChord(ChordKey.Alpha(Letter.F), ChordModifiers.Alt)) =>
        at(
          WordMotion
            .nextBoundary(clusters, ClusterOffset.parse(index).getOrElse(ClusterOffset.zero))
            .index
        )
      case Key.Home | Key.Ctrl(Control.A) => at(0)
      case Key.End | Key.Ctrl(Control.E) => at(clusters.size)
      case Key.Ctrl(Control.U) => Input(clusters.drop(index), 0, Columns(0))
      case Key.Ctrl(Control.K) => Input(clusters.take(index), index, caret)
      case Key.Ctrl(Control.W) | Key.Chord(KeyChord(ChordKey.Backspace, ChordModifiers.Alt)) =>
        val target =
          WordMotion
            .previousBoundary(clusters, ClusterOffset.parse(index).getOrElse(ClusterOffset.zero))
            .index
        val next = clusters.take(target) ++ clusters.drop(index)
        Input(next, target, Columns(next.iterator.take(target).map(_.width.count).sum))
      case Key.Chord(KeyChord(ChordKey.Alpha(Letter.D), ChordModifiers.Alt)) |
          Key.Chord(KeyChord(ChordKey.Delete, ChordModifiers.Ctrl)) =>
        val target =
          WordMotion
            .nextBoundary(clusters, ClusterOffset.parse(index).getOrElse(ClusterOffset.zero))
            .index
        val next = clusters.take(index) ++ clusters.drop(target)
        Input(next, index, caret)
      case Key.Backspace if index > 0 => at(index - 1).edit(Key.Delete)
      case Key.Delete if index < clusters.size =>
        Input(clusters.take(index) ++ clusters.drop(index + 1), index, caret)
      case Key.Text(c) if Unicode.isKeyChar(c) =>
        insertClusters(PrintableCells.sanitize(c.toString).clusters)
      case Key.Cluster(kc) =>
        insertClusters(Vector(kc.cluster))
      case _ => this
  end edit

  /** Insert sanitized single-line paste clusters at the caret without triggering shortcuts. */
  def paste(text: PasteText): Input =
    val inserted = text.singleLine.clusters
    if inserted.isEmpty then this else insertClusters(inserted)

  private def insertClusters(inserted: Vector[Grapheme]): Input =
    val next = clusters.take(index) ++ inserted ++ clusters.drop(index)
    val nextIdx = index + inserted.size
    val nextCol = Columns(caret.count + inserted.iterator.map(_.width.count).sum)
    Input(next, nextIdx, nextCol)

  private def computeWindow(width: Columns, focus: Focus, mask: InputMask): Input.Window =
    val totalW = width.count
    val indexOff = ClusterOffset.parse(index).getOrElse(ClusterOffset.zero)
    if totalW <= 0 then
      focus match
        case Focus.Active =>
          Input.Window.Active(
            Input.ClusterRange.emptyAt(indexOff),
            Input.ClusterRange.emptyAt(indexOff),
            Columns(0)
          )
        case Focus.Inactive => Input.Window.Inactive(Input.ClusterRange.emptyAt(ClusterOffset.zero))
    else if focus == Focus.Active then
      val beforeBudget = (totalW - 1).max(0)
      var startIdx = index
      var beforeW = 0
      var fits = true
      while startIdx > 0 && fits do
        val cw = clusterWidth(clusters(startIdx - 1), mask)
        if beforeW + cw <= beforeBudget then
          beforeW += cw
          startIdx -= 1
        else fits = false
      val afterBudget = (totalW - beforeW - 1).max(0)
      var endIdx = index
      var afterW = 0
      fits = true
      while endIdx < clusters.size && fits do
        val cw = clusterWidth(clusters(endIdx), mask)
        if afterW + cw <= afterBudget then
          afterW += cw
          endIdx += 1
        else fits = false
      val startOff = ClusterOffset.parse(startIdx).getOrElse(ClusterOffset.zero)
      val endOff = ClusterOffset.parse(endIdx).getOrElse(indexOff)
      val before =
        Input.ClusterRange
          .parse(startOff, indexOff, clusters)
          .getOrElse(Input.ClusterRange.emptyAt(indexOff))
      val after =
        Input.ClusterRange
          .parse(indexOff, endOff, clusters)
          .getOrElse(Input.ClusterRange.emptyAt(indexOff))
      Input.Window.Active(before, after, Columns(beforeW))
    else
      var endIdx = 0
      var usedW = 0
      var fits = true
      while endIdx < clusters.size && fits do
        val cw = clusterWidth(clusters(endIdx), mask)
        if usedW + cw <= totalW then
          usedW += cw
          endIdx += 1
        else fits = false
      val endOff = ClusterOffset.parse(endIdx).getOrElse(ClusterOffset.zero)
      val visible =
        Input.ClusterRange
          .parse(ClusterOffset.zero, endOff, clusters)
          .getOrElse(Input.ClusterRange.emptyAt(ClusterOffset.zero))
      Input.Window.Inactive(visible)
    end if
  end computeWindow

  /** Map a rendered local display column back to the corresponding cluster index using the exact
    * same windowing, masking and caret offset as `draw`.
    */
  def moveToColumn(
      column: Columns,
      width: Columns,
      priorFocus: Focus,
      mask: InputMask = InputMask.Plain
  ): Input =
    if clusters.isEmpty || width.count == 0 then this
    else
      val col = column.count
      computeWindow(width, priorFocus, mask) match
        case Input.Window.Active(before, after, caretCol) =>
          val caretC = caretCol.count
          if col == caretC then this
          else if col < caretC then
            var acc = 0
            var i = before.start.index
            while i < before.end.index && acc + clusterWidth(clusters(i), mask) <= col do
              acc += clusterWidth(clusters(i), mask)
              i += 1
            at(i)
          else
            val afterCol = col - caretC - 1
            var acc = 0
            var i = after.start.index
            while i < after.end.index && acc + clusterWidth(clusters(i), mask) <= afterCol do
              acc += clusterWidth(clusters(i), mask)
              i += 1
            at(i)
          end if
        case Input.Window.Inactive(visible) =>
          var acc = 0
          var i = visible.start.index
          while i < visible.end.index && acc + clusterWidth(clusters(i), mask) <= col do
            acc += clusterWidth(clusters(i), mask)
            i += 1
          at(i)
      end match
  end moveToColumn

  private def renderRange(range: Input.ClusterRange, mask: InputMask): String =
    if range.length == 0 then ""
    else
      mask match
        case InputMask.Plain =>
          PrintableCells.fromClusters(clusters.slice(range.start.index, range.end.index)).value
        case InputMask.Masked =>
          "•" * range.length

  private[app] def draw(width: Columns, theme: Theme): Line =
    draw(width, theme, Focus.Active, InputMask.Plain, "")

  private[app] def draw(
      width: Columns,
      theme: Theme,
      focus: Focus,
      mask: InputMask,
      placeholder: String
  ): Line =
    if width.count == 0 then Line.plain("")
    else if clusters.isEmpty then
      val hintText =
        if placeholder.isEmpty then Line.plain("")
        else Line.plain(placeholder, Tone.Hint)
      focus match
        case Focus.Active =>
          val caret = Line.styled("|", theme.roles.getOrElse(Role.Caret, Style.bold.reverse))
          (caret ++ hintText.clip(Columns((width.count - 1).max(0)))).clip(width)
        case Focus.Inactive =>
          hintText.clip(width)
    else
      computeWindow(width, focus, mask) match
        case Input.Window.Active(before, after, _) =>
          val beforeLine = Line.plain(renderRange(before, mask))
          val caret = Line.styled("|", theme.roles.getOrElse(Role.Caret, Style.bold.reverse))
          val afterLine = Line.plain(renderRange(after, mask))
          (beforeLine ++ caret ++ afterLine).clip(width)
        case Input.Window.Inactive(visible) =>
          Line.plain(renderRange(visible, mask)).clip(width)
  end draw
end Input

object Input:
  /** Checked half-open cluster slice `0 <= start <= end <= clusters.size` for `Input` rendering. */
  final class ClusterRange private (val start: ClusterOffset, val end: ClusterOffset):
    def length: Int = end.index - start.index

    override def equals(other: Any): Boolean = other match
      case that: ClusterRange => start == that.start && end == that.end
      case _ => false

    override def hashCode(): Int = 31 * start.hashCode() + end.hashCode()
    override def toString: String = s"ClusterRange(${start.index}..${end.index})"

  object ClusterRange:
    def emptyAt(offset: ClusterOffset): ClusterRange = new ClusterRange(offset, offset)

    def parse(
        start: ClusterOffset,
        end: ClusterOffset,
        clusters: Vector[Grapheme]
    ): Option[ClusterRange] =
      Option.when(start.index <= end.index && end.index <= clusters.size)(
        new ClusterRange(start, end)
      )

  private enum Window:
    case Active(before: ClusterRange, after: ClusterRange, caretCol: Columns)
    case Inactive(visible: ClusterRange)

  def apply(raw: String = ""): Input =
    val cells = PrintableCells.sanitize(raw)
    val items = cells.clusters
    new Input(items, items.size, cells.width)

  /** True for keys claimed by inline single-line editors (even when at start/end boundaries). */
  def isEditKey(key: Key): Boolean = key match
    case Key.Left | Key.Right | Key.Home | Key.End | Key.Backspace | Key.Delete => true
    case Key.Ctrl(Control.A | Control.E | Control.U | Control.K | Control.W) => true
    case Key.Chord(
          KeyChord(ChordKey.Left | ChordKey.Right, ChordModifiers.Ctrl | ChordModifiers.Alt)
        ) =>
      true
    case Key.Chord(KeyChord(ChordKey.Delete, ChordModifiers.Ctrl)) => true
    case Key.Chord(
          KeyChord(
            ChordKey.Backspace | ChordKey.Alpha(Letter.B | Letter.D | Letter.F),
            ChordModifiers.Alt
          )
        ) =>
      true
    case Key.Text(c) if Unicode.isKeyChar(c) => true
    case Key.Cluster(_) => true
    case _ => false
end Input
