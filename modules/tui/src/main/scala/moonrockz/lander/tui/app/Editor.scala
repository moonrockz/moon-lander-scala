package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Non-negative zero-based line index inside a `TextBuffer`. */
opaque type LineIndex = Int

object LineIndex:
  val zero: LineIndex = 0
  def parse(value: Int): Option[LineIndex] = Option.when(value >= 0)(value)
  given Ordering[LineIndex] = Ordering.Int
  extension (line: LineIndex) def index: Int = line

/** Non-negative zero-based grapheme cluster index inside a line or fuzzy candidate. */
opaque type ClusterOffset = Int

object ClusterOffset:
  val zero: ClusterOffset = 0
  def parse(value: Int): Option[ClusterOffset] = Option.when(value >= 0)(value)
  given Ordering[ClusterOffset] = Ordering.Int
  extension (offset: ClusterOffset) def index: Int = offset

/** Zero-based `(line, cluster)` coordinate within a `TextBuffer`. */
final case class TextPos(line: LineIndex, column: ClusterOffset)

object TextPos:
  val origin: TextPos = TextPos(LineIndex.zero, ClusterOffset.zero)
  given Ordering[TextPos] with
    def compare(a: TextPos, b: TextPos): Int =
      val cmp = Integer.compare(a.line.index, b.line.index)
      if cmp != 0 then cmp else Integer.compare(a.column.index, b.column.index)

/** Ordered coordinate span where `start <= end` holds by construction. */
final class TextRange private (val start: TextPos, val end: TextPos):
  def isEmpty: Boolean = start == end
  def nonEmpty: Boolean = start != end

  override def equals(other: Any): Boolean = other match
    case that: TextRange => start == that.start && end == that.end
    case _ => false

  override def hashCode(): Int = 31 * start.hashCode() + end.hashCode()
  override def toString: String = s"TextRange($start..$end)"

object TextRange:
  def between(a: TextPos, b: TextPos): TextRange =
    if Ordering[TextPos].lteq(a, b) then new TextRange(a, b) else new TextRange(b, a)

/** Guaranteed non-empty directional selection (`anchor != focus`). Cannot be constructed empty. */
final class TextSelection private (val anchor: TextPos, val focus: TextPos):
  def range: TextRange = TextRange.between(anchor, focus)

  override def equals(other: Any): Boolean = other match
    case that: TextSelection => anchor == that.anchor && focus == that.focus
    case _ => false

  override def hashCode(): Int = 31 * anchor.hashCode() + focus.hashCode()
  override def toString: String = s"TextSelection($anchor -> $focus)"

object TextSelection:
  def between(anchor: TextPos, focus: TextPos): Option[TextSelection] =
    Option.when(anchor != focus)(new TextSelection(anchor, focus))

/** Single-owner cursor state: either a bare caret or a guaranteed non-empty selection. */
enum TextCursor:
  case Caret(pos: TextPos, preferredColumn: Columns)
  case Selecting(selection: TextSelection, preferredColumn: Columns)

  def focus: TextPos = this match
    case Caret(pos, _) => pos
    case Selecting(sel, _) => sel.focus

  def preferredColumn: Columns

  def selectionOption: Option[TextSelection] = this match
    case Caret(_, _) => None
    case Selecting(sel, _) => Some(sel)

object TextCursor:
  def select(anchor: TextPos, focus: TextPos, preferredColumn: Columns): TextCursor =
    TextSelection.between(anchor, focus) match
      case Some(sel) => TextCursor.Selecting(sel, preferredColumn)
      case None => TextCursor.Caret(focus, preferredColumn)

/** Whether a cursor motion clears or extends the selection. */
enum SelectionMode:
  case Clear, Extend

/** Shared supplementary-plane-safe Unicode word boundary classifier for `Input` and `TextBuffer`.
  */
private[app] object WordMotion:
  private enum CharClass:
    case Whitespace, Word, Symbol

  private def classify(g: Grapheme): CharClass =
    if g.value.isEmpty then CharClass.Whitespace
    else
      val cp = Character.codePointAt(g.value, 0)
      if Character.isWhitespace(cp) then CharClass.Whitespace
      else if Character.isLetterOrDigit(cp) || cp == '_' then CharClass.Word
      else CharClass.Symbol

  def isWhitespace(g: Grapheme): Boolean = classify(g) == CharClass.Whitespace

  def previousBoundary(clusters: Vector[Grapheme], at: ClusterOffset): ClusterOffset =
    var i = at.index.min(clusters.size)
    while i > 0 && classify(clusters(i - 1)) == CharClass.Whitespace do i -= 1
    if i > 0 then
      val cls = classify(clusters(i - 1))
      while i > 0 && classify(clusters(i - 1)) == cls do i -= 1
    ClusterOffset.parse(i).getOrElse(ClusterOffset.zero)

  def nextBoundary(clusters: Vector[Grapheme], at: ClusterOffset): ClusterOffset =
    val n = clusters.size
    var i = at.index.min(n)
    while i < n && classify(clusters(i)) == CharClass.Whitespace do i += 1
    if i < n then
      val cls = classify(clusters(i))
      while i < n && classify(clusters(i)) == cls do i += 1
    ClusterOffset.parse(i).getOrElse(ClusterOffset.zero)
end WordMotion

/** Pure grapheme-accurate multiline text buffer. Invariants: `lineCount >= 1`, all cursor positions
  * stay in bounds, and every cluster is sanitized via `PrintableCells`.
  */
final class TextBuffer private (
    private val rawLines: Vector[Vector[Grapheme]],
    val cursor: TextCursor
):
  def lineCount: Int = rawLines.size

  def lines: Vector[PrintableCells] = rawLines.map(PrintableCells.fromClusters)

  def text: String = lines.map(_.value).mkString("\n")

  def isEmpty: Boolean = rawLines.size == 1 && rawLines.head.isEmpty

  def caretPos: TextPos = cursor.focus

  def caretDisplayColumn: Columns = displayColumnOf(caretPos)

  /** Display width of the cluster under the caret (`1` or `2`, or `1` at end of line). */
  def caretClusterWidth: Columns =
    val line = rawLines(caretPos.line.index)
    val col = caretPos.column.index
    if col < line.size then line(col).width else Columns(1)

  /** Max display width across all lines (+1 for the end-of-line caret cell). */
  def maxDisplayWidth: Columns =
    val widest = rawLines.iterator.map(_.iterator.map(_.width.count).sum).maxOption.getOrElse(0)
    Columns(widest + 1)

  private[app] def lineClusters(line: LineIndex): Vector[Grapheme] =
    rawLines(line.index.min(rawLines.size - 1))

  private def displayColumnOf(pos: TextPos): Columns =
    val line = rawLines(pos.line.index)
    Columns(line.iterator.take(pos.column.index).map(_.width.count).sum)

  private def clusterAtColumn(lineIdx: LineIndex, targetCol: Columns): ClusterOffset =
    val line = rawLines(lineIdx.index.min(rawLines.size - 1))
    var acc = 0
    var i = 0
    while i < line.size && acc + line(i).width.count <= targetCol.count do
      acc += line(i).width.count
      i += 1
    ClusterOffset.parse(i).getOrElse(ClusterOffset.zero)

  private def clampPos(lineIdx: LineIndex, colIdx: ClusterOffset): TextPos =
    val l = lineIdx.index.min(rawLines.size - 1)
    val c = colIdx.index.min(rawLines(l).size)
    TextPos(
      LineIndex.parse(l).getOrElse(LineIndex.zero),
      ClusterOffset.parse(c).getOrElse(ClusterOffset.zero)
    )

  private def lastLineIndex: LineIndex =
    LineIndex.parse(rawLines.size - 1).getOrElse(LineIndex.zero)

  private def lineEndOffset(lineIdx: LineIndex): ClusterOffset =
    ClusterOffset
      .parse(rawLines(lineIdx.index.min(rawLines.size - 1)).size)
      .getOrElse(ClusterOffset.zero)

  private def moveTo(
      nextPos: TextPos,
      mode: SelectionMode,
      preferredCol: Option[Columns] = None
  ): TextBuffer =
    val pref = preferredCol.getOrElse(displayColumnOf(nextPos))
    val nextCursor = mode match
      case SelectionMode.Clear => TextCursor.Caret(nextPos, pref)
      case SelectionMode.Extend =>
        val anchor = cursor match
          case TextCursor.Caret(p, _) => p
          case TextCursor.Selecting(sel, _) => sel.anchor
        TextCursor.select(anchor, nextPos, pref)
    if nextCursor == cursor then this else new TextBuffer(rawLines, nextCursor)

  /** Extract the active selection as sanitized `ClipboardText`, or `None` if no selection exists.
    */
  def selectedText: Option[ClipboardText] = cursor.selectionOption.map { sel =>
    val r = sel.range
    if r.start.line == r.end.line then
      val slice = rawLines(r.start.line.index).slice(r.start.column.index, r.end.column.index)
      ClipboardText.fromRaw(PrintableCells.fromClusters(slice).value)
    else
      val out = Vector.newBuilder[String]
      val first = rawLines(r.start.line.index).drop(r.start.column.index)
      out += PrintableCells.fromClusters(first).value
      var l = r.start.line.index + 1
      while l < r.end.line.index do
        out += PrintableCells.fromClusters(rawLines(l)).value
        l += 1
      val last = rawLines(r.end.line.index).take(r.end.column.index)
      out += PrintableCells.fromClusters(last).value
      ClipboardText.fromRaw(out.result().mkString("\n"))
  }

  /** Delete the active selection if present, returning a caret at the selection start. */
  def deleteSelection: TextBuffer = cursor.selectionOption match
    case None => this
    case Some(sel) =>
      val r = sel.range
      val startL = r.start.line.index
      val endL = r.end.line.index
      val prefix = rawLines(startL).take(r.start.column.index)
      val suffix = rawLines(endL).drop(r.end.column.index)
      val merged = prefix ++ suffix
      val nextLines = rawLines.take(startL) ++ Vector(merged) ++ rawLines.drop(endL + 1)
      val pos = r.start
      val pref = Columns(prefix.iterator.map(_.width.count).sum)
      new TextBuffer(nextLines, TextCursor.Caret(pos, pref))

  /** Cut only the prefix of the active selection that fits within `ClipboardText.maxBytes`,
    * returning the updated buffer and copied payload so cutting and pasting never loses text even
    * when a selection exceeds 65,536 UTF-8 bytes.
    */
  def cutSelection: Option[(TextBuffer, ClipboardText)] = cursor.selectionOption.flatMap { sel =>
    val r = sel.range
    val startL = r.start.line.index
    val endL = r.end.line.index
    val copiedLines = Vector.newBuilder[PrintableCells]
    var usedBytes = 0
    var full = false
    var cutLine = startL
    var cutCol = r.start.column.index
    var l = startL
    while l <= endL && !full do
      if l > startL then
        if usedBytes + 1 <= ClipboardText.maxBytes then
          usedBytes += 1
          cutLine = l
          cutCol = 0
        else full = true
      if !full then
        val line = rawLines(l)
        val colStart = if l == startL then r.start.column.index else 0
        val colEnd = if l == endL then r.end.column.index else line.size
        val kept = Vector.newBuilder[Grapheme]
        var c = colStart
        while c < colEnd && !full do
          val g = line(c)
          val bLen = g.value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
          if usedBytes + bLen <= ClipboardText.maxBytes then
            kept += g
            usedBytes += bLen
            cutLine = l
            cutCol = c + 1
            c += 1
          else full = true
        copiedLines += PrintableCells.fromClusters(kept.result())
      end if
      l += 1
    end while
    if usedBytes == 0 then None
    else
      val clip = ClipboardText.fromRaw(copiedLines.result().map(_.value).mkString("\n"))
      if clip.isEmpty then None
      else
        val prefix = rawLines(startL).take(r.start.column.index)
        val suffix = rawLines(cutLine).drop(cutCol)
        val merged = prefix ++ suffix
        val nextLines = rawLines.take(startL) ++ Vector(merged) ++ rawLines.drop(cutLine + 1)
        val pref = Columns(prefix.iterator.map(_.width.count).sum)
        Some((new TextBuffer(nextLines, TextCursor.Caret(r.start, pref)), clip))
  }

  def insertClusters(inserted: Vector[Grapheme]): TextBuffer =
    if inserted.isEmpty then this
    else
      val base = deleteSelection
      val p = base.caretPos
      val line = base.rawLines(p.line.index)
      val nextLine = line.take(p.column.index) ++ inserted ++ line.drop(p.column.index)
      val nextLines = base.rawLines.updated(p.line.index, nextLine)
      val nextCol = ClusterOffset.parse(p.column.index + inserted.size).getOrElse(p.column)
      val nextPos = TextPos(p.line, nextCol)
      val pref = Columns(nextLine.iterator.take(nextCol.index).map(_.width.count).sum)
      new TextBuffer(nextLines, TextCursor.Caret(nextPos, pref))

  /** Insert sanitized multiline `PasteText`, replacing any active selection and preserving
    * newlines.
    */
  def insert(paste: PasteText): TextBuffer =
    if paste.lines.isEmpty || (paste.lines.size == 1 && paste.lines.head.value.isEmpty) then this
    else
      val base = deleteSelection
      val p = base.caretPos
      val line = base.rawLines(p.line.index)
      val prefix = line.take(p.column.index)
      val suffix = line.drop(p.column.index)
      val pasted = paste.lines.map(_.clusters)
      if pasted.size == 1 then base.insertClusters(pasted.head)
      else
        val first = prefix ++ pasted.head
        val middle = pasted.slice(1, pasted.size - 1)
        val lastClusters = pasted.last
        val last = lastClusters ++ suffix
        val nextLines =
          base.rawLines.take(p.line.index) ++ (first +: middle :+ last) ++ base.rawLines.drop(
            p.line.index + 1
          )
        val endLine =
          LineIndex.parse(p.line.index + pasted.size - 1).getOrElse(LineIndex.zero)
        val endCol = ClusterOffset.parse(lastClusters.size).getOrElse(ClusterOffset.zero)
        val endPos = TextPos(endLine, endCol)
        val pref = Columns(lastClusters.iterator.map(_.width.count).sum)
        new TextBuffer(nextLines, TextCursor.Caret(endPos, pref))
      end if
  end insert

  def insertNewline: TextBuffer =
    val base = deleteSelection
    val p = base.caretPos
    val line = base.rawLines(p.line.index)
    val left = line.take(p.column.index)
    val right = line.drop(p.column.index)
    val nextLines =
      base.rawLines.take(p.line.index) ++ Vector(left, right) ++ base.rawLines.drop(
        p.line.index + 1
      )
    val nextLine = LineIndex.parse(p.line.index + 1).getOrElse(LineIndex.zero)
    new TextBuffer(nextLines, TextCursor.Caret(TextPos(nextLine, ClusterOffset.zero), Columns(0)))

  def backspace: TextBuffer =
    if cursor.selectionOption.isDefined then deleteSelection
    else
      val p = caretPos
      if p.column.index > 0 then
        val line = rawLines(p.line.index)
        val nextLine = line.take(p.column.index - 1) ++ line.drop(p.column.index)
        val nextCol = ClusterOffset.parse(p.column.index - 1).getOrElse(ClusterOffset.zero)
        val nextPos = clampPos(p.line, nextCol)
        val pref = Columns(nextLine.iterator.take(nextPos.column.index).map(_.width.count).sum)
        new TextBuffer(rawLines.updated(p.line.index, nextLine), TextCursor.Caret(nextPos, pref))
      else if p.line.index > 0 then
        val prevIdx = p.line.index - 1
        val prev = rawLines(prevIdx)
        val cur = rawLines(p.line.index)
        val merged = prev ++ cur
        val nextLines = rawLines.take(prevIdx) ++ Vector(merged) ++ rawLines.drop(p.line.index + 1)
        val nextPos = TextPos(
          LineIndex.parse(prevIdx).getOrElse(LineIndex.zero),
          ClusterOffset.parse(prev.size).getOrElse(ClusterOffset.zero)
        )
        val pref = Columns(prev.iterator.map(_.width.count).sum)
        new TextBuffer(nextLines, TextCursor.Caret(nextPos, pref))
      else this
      end if

  def delete: TextBuffer =
    if cursor.selectionOption.isDefined then deleteSelection
    else
      val p = caretPos
      val line = rawLines(p.line.index)
      if p.column.index < line.size then
        val nextLine = line.take(p.column.index) ++ line.drop(p.column.index + 1)
        val pref = Columns(nextLine.iterator.take(p.column.index).map(_.width.count).sum)
        new TextBuffer(rawLines.updated(p.line.index, nextLine), TextCursor.Caret(p, pref))
      else if p.line.index + 1 < rawLines.size then
        val merged = line ++ rawLines(p.line.index + 1)
        val nextLines =
          rawLines.take(p.line.index) ++ Vector(merged) ++ rawLines.drop(p.line.index + 2)
        val pref = Columns(line.iterator.map(_.width.count).sum)
        new TextBuffer(nextLines, TextCursor.Caret(p, pref))
      else this

  def deleteWordBack: TextBuffer =
    if cursor.selectionOption.isDefined then deleteSelection
    else
      val p = caretPos
      if p.column.index == 0 then backspace
      else
        val line = rawLines(p.line.index)
        val target = WordMotion.previousBoundary(line, p.column)
        val nextLine = line.take(target.index) ++ line.drop(p.column.index)
        val nextPos = clampPos(p.line, target)
        val pref = Columns(nextLine.iterator.take(target.index).map(_.width.count).sum)
        new TextBuffer(rawLines.updated(p.line.index, nextLine), TextCursor.Caret(nextPos, pref))

  def deleteWordForward: TextBuffer =
    if cursor.selectionOption.isDefined then deleteSelection
    else
      val p = caretPos
      val line = rawLines(p.line.index)
      if p.column.index == line.size then delete
      else
        val target = WordMotion.nextBoundary(line, p.column)
        val nextLine = line.take(p.column.index) ++ line.drop(target.index)
        val pref = Columns(nextLine.iterator.take(p.column.index).map(_.width.count).sum)
        new TextBuffer(rawLines.updated(p.line.index, nextLine), TextCursor.Caret(p, pref))

  def killToLineEnd: TextBuffer =
    if cursor.selectionOption.isDefined then deleteSelection
    else
      val p = caretPos
      val line = rawLines(p.line.index)
      if p.column.index < line.size then
        val nextLine = line.take(p.column.index)
        val pref = Columns(nextLine.iterator.map(_.width.count).sum)
        new TextBuffer(rawLines.updated(p.line.index, nextLine), TextCursor.Caret(p, pref))
      else delete

  def killToLineStart: TextBuffer =
    if cursor.selectionOption.isDefined then deleteSelection
    else
      val p = caretPos
      if p.column.index == 0 then this
      else
        val line = rawLines(p.line.index)
        val nextLine = line.drop(p.column.index)
        val nextPos = TextPos(p.line, ClusterOffset.zero)
        new TextBuffer(
          rawLines.updated(p.line.index, nextLine),
          TextCursor.Caret(nextPos, Columns(0))
        )

  def moveLeft(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    if mode == SelectionMode.Clear && cursor.selectionOption.isDefined then
      val start = cursor.selectionOption.get.range.start
      moveTo(start, SelectionMode.Clear)
    else
      val p = caretPos
      if p.column.index > 0 then
        moveTo(
          clampPos(p.line, ClusterOffset.parse(p.column.index - 1).getOrElse(ClusterOffset.zero)),
          mode
        )
      else if p.line.index > 0 then
        val prevLine = LineIndex.parse(p.line.index - 1).getOrElse(LineIndex.zero)
        moveTo(clampPos(prevLine, lineEndOffset(prevLine)), mode)
      else this

  def moveRight(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    if mode == SelectionMode.Clear && cursor.selectionOption.isDefined then
      val end = cursor.selectionOption.get.range.end
      moveTo(end, SelectionMode.Clear)
    else
      val p = caretPos
      val line = rawLines(p.line.index)
      if p.column.index < line.size then
        moveTo(clampPos(p.line, ClusterOffset.parse(p.column.index + 1).getOrElse(p.column)), mode)
      else if p.line.index + 1 < rawLines.size then
        val nextLine = LineIndex.parse(p.line.index + 1).getOrElse(lastLineIndex)
        moveTo(clampPos(nextLine, ClusterOffset.zero), mode)
      else this

  def moveWordLeft(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    val p = caretPos
    if p.column.index > 0 then
      val target = WordMotion.previousBoundary(rawLines(p.line.index), p.column)
      moveTo(clampPos(p.line, target), mode)
    else if p.line.index > 0 then
      val prev = LineIndex.parse(p.line.index - 1).getOrElse(LineIndex.zero)
      moveTo(clampPos(prev, lineEndOffset(prev)), mode)
    else moveTo(p, mode)

  def moveWordRight(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    val p = caretPos
    val line = rawLines(p.line.index)
    if p.column.index < line.size then
      val target = WordMotion.nextBoundary(line, p.column)
      moveTo(clampPos(p.line, target), mode)
    else if p.line.index + 1 < rawLines.size then
      val nextLine = LineIndex.parse(p.line.index + 1).getOrElse(lastLineIndex)
      moveTo(clampPos(nextLine, ClusterOffset.zero), mode)
    else moveTo(p, mode)

  def moveUp(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    val p = caretPos
    val pref = cursor.preferredColumn
    if p.line.index == 0 then moveTo(TextPos.origin, mode)
    else
      val targetLine = LineIndex.parse(p.line.index - 1).getOrElse(LineIndex.zero)
      val col = clusterAtColumn(targetLine, pref)
      moveTo(TextPos(targetLine, col), mode, Some(pref))

  def moveDown(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    val p = caretPos
    val pref = cursor.preferredColumn
    if p.line.index + 1 >= rawLines.size then
      val last = lastLineIndex
      moveTo(clampPos(last, lineEndOffset(last)), mode)
    else
      val targetLine = LineIndex.parse(p.line.index + 1).getOrElse(lastLineIndex)
      val col = clusterAtColumn(targetLine, pref)
      moveTo(TextPos(targetLine, col), mode, Some(pref))

  def movePage(delta: RowDelta, mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    val p = caretPos
    val pref = cursor.preferredColumn
    val targetIdx = (p.line.index.toLong + delta.steps.toLong)
      .max(0L)
      .min((rawLines.size - 1).toLong)
      .toInt
    val targetLine = LineIndex.parse(targetIdx).getOrElse(LineIndex.zero)
    val col = clusterAtColumn(targetLine, pref)
    moveTo(TextPos(targetLine, col), mode, Some(pref))

  def moveLineStart(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    moveTo(TextPos(caretPos.line, ClusterOffset.zero), mode)

  def moveLineEnd(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    moveTo(clampPos(caretPos.line, lineEndOffset(caretPos.line)), mode)

  def moveDocStart(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    moveTo(TextPos.origin, mode)

  def moveDocEnd(mode: SelectionMode = SelectionMode.Clear): TextBuffer =
    val last = lastLineIndex
    moveTo(clampPos(last, lineEndOffset(last)), mode)

  def selectAll: TextBuffer =
    val last = lastLineIndex
    val endPos = clampPos(last, lineEndOffset(last))
    val pref = displayColumnOf(endPos)
    val nextCursor = TextCursor.select(TextPos.origin, endPos, pref)
    if nextCursor == cursor then this else new TextBuffer(rawLines, nextCursor)

  def moveToVisual(row: Rows, col: Columns, mode: SelectionMode): TextBuffer =
    val targetLine = LineIndex.parse(row.count.min(rawLines.size - 1)).getOrElse(LineIndex.zero)
    val targetCol = clusterAtColumn(targetLine, col)
    moveTo(TextPos(targetLine, targetCol), mode)

  override def equals(other: Any): Boolean = other match
    case that: TextBuffer => rawLines == that.rawLines && cursor == that.cursor
    case _ => false

  override def hashCode(): Int = 31 * rawLines.hashCode() + cursor.hashCode()
  override def toString: String = s"TextBuffer(${rawLines.size} lines, cursor=$cursor)"
end TextBuffer

object TextBuffer:
  val empty: TextBuffer =
    new TextBuffer(Vector(Vector.empty), TextCursor.Caret(TextPos.origin, Columns(0)))

  def fromText(raw: String): TextBuffer =
    if raw == null || raw.isEmpty then empty
    else
      val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
      val parts = normalized.split("\n", -1).toVector.map(s => PrintableCells.sanitize(s).clusters)
      val lines = if parts.isEmpty then Vector(Vector.empty) else parts
      val endLine = LineIndex.parse(lines.size - 1).getOrElse(LineIndex.zero)
      val endCol = ClusterOffset.parse(lines.last.size).getOrElse(ClusterOffset.zero)
      val pref = Columns(lines.last.iterator.map(_.width.count).sum)
      new TextBuffer(lines, TextCursor.Caret(TextPos(endLine, endCol), pref))

/** Whether `Kit.textArea` renders a left line-number gutter. */
enum LineNumbers:
  case Hidden, Shown

/** Whether `Key.Tab` traverses focus or inserts two spaces inside `Kit.textArea`. */
enum TabPolicy:
  case FocusTraversal, InsertSpaces

/** Whether the editor viewport automatically tracks the caret or holds a manual wheel offset. */
enum ViewportFollow:
  case FollowCaret, ManualScroll

/** Atomic event emitted by `Kit.textArea` so Cut delivers both new state and clipboard payload. */
enum EditorEvent:
  case Change(state: EditorState)
  case Copy(text: ClipboardText)
  case Cut(state: EditorState, text: ClipboardText)

/** Complete immutable state for `Kit.textArea` combining bounded history and viewport scrolling. */
final case class EditorState(
    history: History[TextBuffer],
    scroll: ScrollState = ScrollState(),
    follow: ViewportFollow = ViewportFollow.FollowCaret
):
  def buffer: TextBuffer = history.current
  def text: String = buffer.text
  def canUndo: Boolean = history.canUndo
  def canRedo: Boolean = history.canRedo
  def undoCount: Int = history.undoCount
  def redoCount: Int = history.redoCount

  def updateBuffer(next: TextBuffer, group: EditGroup = EditGroup.Standalone): EditorState =
    copy(history = history.record(next, group), follow = ViewportFollow.FollowCaret)

  def moveCursor(next: TextBuffer): EditorState =
    copy(history = history.replaceCurrent(next), follow = ViewportFollow.FollowCaret)

  def undo: EditorState =
    if !history.canUndo then this
    else copy(history = history.undo, follow = ViewportFollow.FollowCaret)

  def redo: EditorState =
    if !history.canRedo then this
    else copy(history = history.redo, follow = ViewportFollow.FollowCaret)

  def withManualScroll(next: ScrollState): EditorState =
    copy(scroll = next, follow = ViewportFollow.ManualScroll)

  def contentViewport: Viewport =
    Viewport(buffer.maxDisplayWidth, Rows(buffer.lineCount))

  def ensureCaretVisible(area: Viewport): ScrollState =
    ensureCaretVisibleFrom(scroll, area)

  private[app] def ensureCaretVisibleFrom(base: ScrollState, area: Viewport): ScrollState =
    if area.columns.count == 0 || area.rows.count == 0 then base
    else
      val content = contentViewport
      base
        .ensureVisible(Rows(buffer.caretPos.line.index), Rows(1), ScrollAxes.Both, content, area)
        .ensureVisibleColumn(
          buffer.caretDisplayColumn,
          buffer.caretClusterWidth,
          ScrollAxes.Both,
          content,
          area
        )

  def effectiveScroll(area: Viewport): ScrollState =
    follow match
      case ViewportFollow.FollowCaret => ensureCaretVisible(area)
      case ViewportFollow.ManualScroll =>
        scroll.clamp(ScrollAxes.Both, contentViewport, area)

  def handlePaste(paste: PasteText, area: Viewport): EditorState =
    val baseScroll = effectiveScroll(area)
    val nextBuf = buffer.insert(paste)
    if nextBuf == buffer then this
    else
      val next = updateBuffer(nextBuf, EditGroup.Standalone)
      next.copy(scroll = next.ensureCaretVisibleFrom(baseScroll, area))

  def handleKey(key: Key, area: Viewport, tabPolicy: TabPolicy): Option[EditorEvent] =
    val pageSteps = area.rows.count.max(1)
    val baseScroll = effectiveScroll(area)
    def finishMove(nextBuf: TextBuffer): Some[EditorEvent] =
      val next = moveCursor(nextBuf)
      Some(EditorEvent.Change(next.copy(scroll = next.ensureCaretVisibleFrom(baseScroll, area))))
    def finishEdit(nextBuf: TextBuffer, group: EditGroup): Some[EditorEvent] =
      val next = updateBuffer(nextBuf, group)
      Some(EditorEvent.Change(next.copy(scroll = next.ensureCaretVisibleFrom(baseScroll, area))))

    key match
      case Key.Ctrl(Control.Z) =>
        if !canUndo then Some(EditorEvent.Change(this))
        else
          val next = undo
          Some(
            EditorEvent.Change(next.copy(scroll = next.ensureCaretVisibleFrom(baseScroll, area)))
          )
      case Key.Ctrl(Control.Y) |
          Key.Chord(KeyChord(ChordKey.Alpha(Letter.Z), ChordModifiers.ShiftCtrl)) =>
        if !canRedo then Some(EditorEvent.Change(this))
        else
          val next = redo
          Some(
            EditorEvent.Change(next.copy(scroll = next.ensureCaretVisibleFrom(baseScroll, area)))
          )
      case Key.Chord(KeyChord(ChordKey.Alpha(Letter.C), ChordModifiers.Alt)) |
          Key.Chord(KeyChord(ChordKey.Alpha(Letter.C), ChordModifiers.ShiftCtrl)) =>
        buffer.selectedText match
          case Some(clip) if clip.nonEmpty => Some(EditorEvent.Copy(clip))
          case _ => Some(EditorEvent.Change(this))
      case Key.Ctrl(Control.X) =>
        buffer.cutSelection match
          case Some((nextBuf, clip)) =>
            val next = updateBuffer(nextBuf, EditGroup.Standalone)
            Some(
              EditorEvent.Cut(
                next.copy(scroll = next.ensureCaretVisibleFrom(baseScroll, area)),
                clip
              )
            )
          case None => Some(EditorEvent.Change(this))
      case Key.Ctrl(Control.A) => finishMove(buffer.selectAll)
      case Key.Left => finishMove(buffer.moveLeft(SelectionMode.Clear))
      case Key.Right => finishMove(buffer.moveRight(SelectionMode.Clear))
      case Key.Up => finishMove(buffer.moveUp(SelectionMode.Clear))
      case Key.Down => finishMove(buffer.moveDown(SelectionMode.Clear))
      case Key.Home => finishMove(buffer.moveLineStart(SelectionMode.Clear))
      case Key.End | Key.Ctrl(Control.E) => finishMove(buffer.moveLineEnd(SelectionMode.Clear))
      case Key.PageUp => finishMove(buffer.movePage(RowDelta(-pageSteps), SelectionMode.Clear))
      case Key.PageDown => finishMove(buffer.movePage(RowDelta(pageSteps), SelectionMode.Clear))
      case Key.Chord(KeyChord(ChordKey.Left, ChordModifiers.Shift)) =>
        finishMove(buffer.moveLeft(SelectionMode.Extend))
      case Key.Chord(KeyChord(ChordKey.Right, ChordModifiers.Shift)) =>
        finishMove(buffer.moveRight(SelectionMode.Extend))
      case Key.Chord(KeyChord(ChordKey.Up, ChordModifiers.Shift)) =>
        finishMove(buffer.moveUp(SelectionMode.Extend))
      case Key.Chord(KeyChord(ChordKey.Down, ChordModifiers.Shift)) =>
        finishMove(buffer.moveDown(SelectionMode.Extend))
      case Key.Chord(KeyChord(ChordKey.Home, ChordModifiers.Shift)) =>
        finishMove(buffer.moveLineStart(SelectionMode.Extend))
      case Key.Chord(KeyChord(ChordKey.End, ChordModifiers.Shift)) =>
        finishMove(buffer.moveLineEnd(SelectionMode.Extend))
      case Key.Chord(KeyChord(ChordKey.Home, ChordModifiers.Ctrl)) =>
        finishMove(buffer.moveDocStart(SelectionMode.Clear))
      case Key.Chord(KeyChord(ChordKey.End, ChordModifiers.Ctrl)) =>
        finishMove(buffer.moveDocEnd(SelectionMode.Clear))
      case Key.Chord(KeyChord(ChordKey.Left, ChordModifiers.Ctrl | ChordModifiers.Alt)) |
          Key.Chord(KeyChord(ChordKey.Alpha(Letter.B), ChordModifiers.Alt)) =>
        finishMove(buffer.moveWordLeft(SelectionMode.Clear))
      case Key.Chord(KeyChord(ChordKey.Right, ChordModifiers.Ctrl | ChordModifiers.Alt)) |
          Key.Chord(KeyChord(ChordKey.Alpha(Letter.F), ChordModifiers.Alt)) =>
        finishMove(buffer.moveWordRight(SelectionMode.Clear))
      case Key.Chord(KeyChord(ChordKey.Left, ChordModifiers.ShiftCtrl | ChordModifiers.ShiftAlt)) =>
        finishMove(buffer.moveWordLeft(SelectionMode.Extend))
      case Key.Chord(
            KeyChord(ChordKey.Right, ChordModifiers.ShiftCtrl | ChordModifiers.ShiftAlt)
          ) =>
        finishMove(buffer.moveWordRight(SelectionMode.Extend))
      case Key.Enter =>
        finishEdit(buffer.insertNewline, EditGroup.Standalone)
      case Key.Tab if tabPolicy == TabPolicy.InsertSpaces =>
        finishEdit(
          buffer.insertClusters(PrintableCells.sanitize("  ").clusters),
          EditGroup.Standalone
        )
      case Key.Backspace =>
        val grp =
          if buffer.cursor.selectionOption.isDefined then EditGroup.Standalone
          else EditGroup.Deleting
        finishEdit(buffer.backspace, grp)
      case Key.Delete =>
        val grp =
          if buffer.cursor.selectionOption.isDefined then EditGroup.Standalone
          else EditGroup.Deleting
        finishEdit(buffer.delete, grp)
      case Key.Ctrl(Control.W) | Key.Chord(KeyChord(ChordKey.Backspace, ChordModifiers.Alt)) =>
        finishEdit(buffer.deleteWordBack, EditGroup.Standalone)
      case Key.Chord(KeyChord(ChordKey.Alpha(Letter.D), ChordModifiers.Alt)) |
          Key.Chord(KeyChord(ChordKey.Delete, ChordModifiers.Ctrl)) =>
        finishEdit(buffer.deleteWordForward, EditGroup.Standalone)
      case Key.Ctrl(Control.K) =>
        finishEdit(buffer.killToLineEnd, EditGroup.Standalone)
      case Key.Ctrl(Control.U) =>
        finishEdit(buffer.killToLineStart, EditGroup.Standalone)
      case Key.Text(c) if Unicode.isKeyChar(c) =>
        val clusters = PrintableCells.sanitize(c.toString).clusters
        val grp =
          if buffer.cursor.selectionOption.isDefined || clusters.exists(WordMotion.isWhitespace)
          then EditGroup.Standalone
          else EditGroup.Typing
        finishEdit(buffer.insertClusters(clusters), grp)
      case Key.Cluster(kc) =>
        val grp =
          if buffer.cursor.selectionOption.isDefined || WordMotion.isWhitespace(kc.cluster) then
            EditGroup.Standalone
          else EditGroup.Typing
        finishEdit(buffer.insertClusters(Vector(kc.cluster)), grp)
      case _ => None
    end match
  end handleKey
end EditorState

object EditorState:
  def empty(limit: HistoryLimit = HistoryLimit.default): EditorState =
    EditorState(History.initial(TextBuffer.empty, limit))

  def fromText(raw: String, limit: HistoryLimit = HistoryLimit.default): EditorState =
    EditorState(History.initial(TextBuffer.fromText(raw), limit))

  /** True for keys claimed by `Kit.textArea` (including boundary presses so shortcuts never leak).
    */
  def isEditKey(key: Key, tabPolicy: TabPolicy = TabPolicy.FocusTraversal): Boolean = key match
    case Key.Left | Key.Right | Key.Up | Key.Down | Key.Home | Key.End | Key.PageUp | Key.PageDown |
        Key.Enter | Key.Backspace | Key.Delete =>
      true
    case Key.Tab => tabPolicy == TabPolicy.InsertSpaces
    case Key.Text(c) if Unicode.isKeyChar(c) => true
    case Key.Cluster(_) => true
    case Key.Ctrl(
          Control.A | Control.E | Control.K | Control.U | Control.W | Control.X | Control.Y |
          Control.Z
        ) =>
      true
    case Key.Chord(
          KeyChord(
            ChordKey.Left | ChordKey.Right | ChordKey.Up | ChordKey.Down | ChordKey.Home |
            ChordKey.End,
            ChordModifiers.Shift
          )
        ) =>
      true
    case Key.Chord(
          KeyChord(
            ChordKey.Left | ChordKey.Right,
            ChordModifiers.Ctrl | ChordModifiers.Alt | ChordModifiers.ShiftCtrl |
            ChordModifiers.ShiftAlt
          )
        ) =>
      true
    case Key.Chord(KeyChord(ChordKey.Home | ChordKey.End | ChordKey.Delete, ChordModifiers.Ctrl)) =>
      true
    case Key.Chord(
          KeyChord(
            ChordKey.Backspace | ChordKey.Alpha(Letter.B | Letter.C | Letter.D | Letter.F),
            ChordModifiers.Alt
          )
        ) =>
      true
    case Key.Chord(KeyChord(ChordKey.Alpha(Letter.C | Letter.Z), ChordModifiers.ShiftCtrl)) =>
      true
    case _ => false
end EditorState

private[app] object TextAreaView:
  def draw[M](
      id: Id,
      state: EditorState,
      placeholder: String,
      lineNumbers: LineNumbers,
      tabPolicy: TabPolicy,
      highlighter: Option[SyntaxHighlighter] = None
  )(onEvent: EditorEvent => M): View[M] =
    val cleanPlaceholder = PrintableCells.sanitize(placeholder).value
    val baseMeasure: (Viewport, Theme) => Viewport = (available, _) =>
      Viewport(
        available.columns,
        Rows(state.buffer.lineCount.max(3).min(available.rows.count))
      )

    def gutterWidthFor(totalCols: Columns): Columns = lineNumbers match
      case LineNumbers.Hidden => Columns(0)
      case LineNumbers.Shown =>
        val digits = state.buffer.lineCount.toString.length.max(2)
        val needed = digits + 2 // "<num> " + vertical border glyph
        if totalCols.count >= needed + 4 then Columns(needed) else Columns(0)

    def innerAreaFor(area: Viewport): (Columns, Viewport) =
      val gw = gutterWidthFor(area.columns)
      (gw, Viewport(Columns((area.columns.count - gw.count).max(0)), area.rows))

    new View[M](
      (area, theme) =>
        val (_, innerArea) = innerAreaFor(area)
        val effScroll = state.effectiveScroll(innerArea)
        val ctrl = View.interactiveControl(id)(
          handle = key => state.handleKey(key, innerArea, tabPolicy).map(onEvent),
          onPaste = paste => Some(onEvent(EditorEvent.Change(state.handlePaste(paste, innerArea)))),
          onMouse = (size, ev, localPt, _, _) =>
            val (gw, inner) = innerAreaFor(size)
            val currentScroll = state.effectiveScroll(inner)
            ev.action match
              case MouseAction.Press(MouseButton.Left) =>
                val targetRow = Rows(currentScroll.offset.y.count + localPt.row.count)
                val targetCol = Columns(
                  currentScroll.offset.x.count + (localPt.column.count - gw.count).max(0)
                )
                val nextBuf = state.buffer.moveToVisual(targetRow, targetCol, SelectionMode.Clear)
                val next = state.moveCursor(nextBuf)
                Some(
                  onEvent(
                    EditorEvent.Change(
                      next.copy(scroll = next.ensureCaretVisibleFrom(currentScroll, inner))
                    )
                  )
                )
              case MouseAction.Drag(MouseButton.Left) =>
                val targetRow = Rows(currentScroll.offset.y.count + localPt.row.count)
                val targetCol = Columns(
                  currentScroll.offset.x.count + (localPt.column.count - gw.count).max(0)
                )
                val nextBuf = state.buffer.moveToVisual(targetRow, targetCol, SelectionMode.Extend)
                val next = state.moveCursor(nextBuf)
                Some(
                  onEvent(
                    EditorEvent.Change(
                      next.copy(scroll = next.ensureCaretVisibleFrom(currentScroll, inner))
                    )
                  )
                )
              case MouseAction.Wheel(dir) =>
                currentScroll
                  .handleWheel(
                    dir,
                    ev.modifiers,
                    ScrollAxes.Both,
                    state.contentViewport,
                    inner
                  )
                  .filter(_ != currentScroll)
                  .map(scrolled => onEvent(EditorEvent.Change(state.withManualScroll(scrolled))))
              case _ => None
            end match
          ,
          capture = PointerCapture.Drag,
          measure = baseMeasure
        ) { (size, focus) =>
          val (gw, inner) = innerAreaFor(size)
          val rowsCount = inner.rows.count
          val colsCount = inner.columns.count
          if rowsCount == 0 || size.columns.count == 0 then Block.empty
          else
            val baseStyle =
              if theme.roles.contains(Role.Input) then theme.style(Role.Input) else theme.normal
            val localTheme = theme.copy(normal = baseStyle)
            val caretStyle = localTheme.roles.getOrElse(Role.Caret, Style.bold.reverse)
            val selStyle = localTheme.roles.getOrElse(Role.Cursor, Style.default.reverse)
            val gutterStyle = localTheme(Tone.Hint)
            val buf = state.buffer
            val caret = buf.caretPos
            val selRange = buf.cursor.selectionOption.map(_.range)
            val offY = effScroll.offset.y.count
            val offX = effScroll.offset.x.count
            val digits = (gw.count - 2).max(1)
            val visStart = LineIndex.parse(offY.min(buf.lineCount)).getOrElse(LineIndex.zero)
            val visEnd = LineIndex
              .parse((offY + rowsCount).min(buf.lineCount))
              .getOrElse(LineIndex.zero)
            val visibleRange = LineRange.between(visStart, visEnd)
            val highlightedVisible: Vector[HighlightedLine] =
              highlighter
                .filter(_ => visibleRange.nonEmpty && !buf.isEmpty)
                .map(_.highlightRange(buf.lines, visibleRange))
                .getOrElse(Vector.empty)

            def renderTextLine(lineIdx: LineIndex): Line =
              if buf.isEmpty && lineIdx.index == 0 && cleanPlaceholder.nonEmpty then
                if focus == Focus.Active then
                  val clusters = PrintableCells.sanitize(cleanPlaceholder).clusters
                  if clusters.isEmpty then
                    Line
                      .styled(" ", caretStyle)
                      .pad(inner.columns)
                      .clip(inner.columns)
                      .resolve(localTheme)
                  else
                    val head = Line.styled(clusters.head.value, caretStyle)
                    val tail = Line.styled(
                      PrintableCells.fromClusters(clusters.tail).value,
                      localTheme(Tone.Hint)
                    )
                    (head ++ tail).pad(inner.columns).clip(inner.columns).resolve(localTheme)
                else
                  Line
                    .plain(cleanPlaceholder, Tone.Hint)
                    .pad(inner.columns)
                    .clip(inner.columns)
                    .resolve(localTheme)
              else if lineIdx.index >= buf.lineCount then Line.styled(" " * colsCount, baseStyle)
              else
                val clusters = buf.lineClusters(lineIdx)
                val isCaretLine = focus == Focus.Active && caret.line == lineIdx
                val caretCol = caret.column.index
                val hlLine = highlightedVisible
                  .lift(lineIdx.index - visStart.index)
                  .getOrElse(HighlightedLine.empty)
                def inSelection(col: ClusterOffset): Boolean = selRange.exists { r =>
                  val sl = r.start.line.index
                  val el = r.end.line.index
                  val li = lineIdx.index
                  val cIdx = col.index
                  if li < sl || li > el then false
                  else if sl == el then cIdx >= r.start.column.index && cIdx < r.end.column.index
                  else if li == sl then cIdx >= r.start.column.index
                  else if li == el then cIdx < r.end.column.index
                  else true
                }

                // Render visible horizontal slice [offX, offX + colsCount) with exact cell overlay,
                // coalescing adjacent clusters with identical Style into one span.
                val spans = Vector.newBuilder[Line]
                val runText = new StringBuilder()
                var runStyle: Option[Style] = None
                def emitText(text: String, style: Style): Unit =
                  if text.nonEmpty then
                    runStyle match
                      case Some(cur) if cur == style =>
                        val _ = runText.append(text)
                      case Some(cur) =>
                        spans += Line.styled(runText.toString, cur)
                        runText.clear()
                        val _ = runText.append(text)
                        runStyle = Some(style)
                      case None =>
                        val _ = runText.append(text)
                        runStyle = Some(style)
                def flushRun(): Unit =
                  runStyle.foreach { cur =>
                    if runText.nonEmpty then spans += Line.styled(runText.toString, cur)
                    runText.clear()
                    runStyle = None
                  }

                var x = 0
                var emitted = 0
                var i = 0
                var spanIdx = 0
                val hlSpans = hlLine.spans
                while i < clusters.size && emitted < colsCount do
                  val g = clusters(i)
                  val w = g.width.count
                  val nextX = x + w
                  while spanIdx < hlSpans.size && hlSpans(spanIdx).end.index <= i do spanIdx += 1
                  if nextX > offX then
                    val colOff = ClusterOffset.parse(i).getOrElse(ClusterOffset.zero)
                    val style =
                      if isCaretLine && i == caretCol then caretStyle
                      else if inSelection(colOff) then selStyle
                      else if spanIdx < hlSpans.size && hlSpans(spanIdx).start.index <= i then
                        baseStyle ++ theme.syntaxStyle(hlSpans(spanIdx).token)
                      else baseStyle
                    if x < offX then
                      // Wide cluster straddles left viewport edge -> emit single space placeholder
                      val visW = (nextX - offX).min(colsCount - emitted)
                      if visW > 0 then
                        emitText(" " * visW, style)
                        emitted += visW
                    else if emitted + w <= colsCount then
                      emitText(g.value, style)
                      emitted += w
                    else
                      // Wide cluster straddles right edge -> pad remaining 1 col
                      val rem = colsCount - emitted
                      if rem > 0 then
                        emitText(" " * rem, style)
                        emitted += rem
                    end if
                  end if
                  x = nextX
                  i += 1
                end while
                flushRun()

                // End-of-line caret overlay cell if caret sits at clusters.size
                if isCaretLine && caretCol == clusters.size && x >= offX && emitted < colsCount
                then
                  if x > offX + emitted then
                    val gap = (x - (offX + emitted)).min(colsCount - emitted)
                    spans += Line.styled(" " * gap, baseStyle)
                    emitted += gap
                  if emitted < colsCount then
                    spans += Line.styled(" ", caretStyle)
                    emitted += 1

                if emitted < colsCount then
                  spans += Line.styled(" " * (colsCount - emitted), baseStyle)

                val parts = spans.result()
                if parts.isEmpty then Line.styled(" " * colsCount, baseStyle)
                else parts.reduce(_ ++ _).clip(inner.columns)
            end renderTextLine

            val rendered = Vector.tabulate(rowsCount) { r =>
              val lineIdx = LineIndex.parse(offY + r).getOrElse(LineIndex.zero)
              if gw.count == 0 then renderTextLine(lineIdx).clip(size.columns)
              else
                val gutter =
                  if lineIdx.index < buf.lineCount then
                    val numStr = (lineIdx.index + 1).toString
                    val padded = " " * (digits - numStr.length).max(0) + numStr
                    val activeRow = focus == Focus.Active && caret.line == lineIdx
                    val gStyle = if activeRow then localTheme(Tone.Active) else gutterStyle
                    Line.styled(s"$padded ", gStyle) ++ Line.border(theme.borders.vertical, gStyle)
                  else
                    Line.styled(" " * digits + " ", gutterStyle) ++
                      Line.border(theme.borders.vertical, gutterStyle)
                (gutter ++ renderTextLine(lineIdx)).clip(size.columns)
            }
            Block(rendered)
          end if
        }
        ctrl.layout(area, theme)
      ,
      LayoutSpec(),
      baseMeasure
    )
  end draw
end TextAreaView
