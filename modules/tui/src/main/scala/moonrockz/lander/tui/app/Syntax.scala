package moonrockz.lander.tui.app

import java.nio.charset.StandardCharsets
import java.util.Locale
import moonrockz.lander.tui.*
import scala.collection.mutable.Builder
import scala.util.control.NonFatal
import scala.util.matching.Regex

/** Checked non-blank lowercase language identifier (e.g. `"scala"`, `"json"`, `"logfmt"`). */
opaque type LanguageId = String

object LanguageId:
  val scala: LanguageId = "scala"
  val json: LanguageId = "json"
  val toml: LanguageId = "toml"
  val markdown: LanguageId = "markdown"
  val diff: LanguageId = "diff"
  val logfmt: LanguageId = "logfmt"
  val gherkin: LanguageId = "gherkin"
  val plain: LanguageId = "plain"

  def parse(raw: String): Option[LanguageId] =
    if raw == null then None
    else
      val clean = PrintableCells.sanitize(raw).value.trim.toLowerCase(Locale.ROOT)
      Option.when(clean.nonEmpty)(clean)

  extension (id: LanguageId) def value: String = id
end LanguageId

/** Checked non-blank highlighting strategy identifier (e.g. `"lexical:scala"`). */
opaque type HighlighterId = String

object HighlighterId:
  def parse(raw: String): Option[HighlighterId] =
    if raw == null then None
    else
      val clean = PrintableCells.sanitize(raw).value.trim
      Option.when(clean.nonEmpty)(clean)

  extension (id: HighlighterId) def value: String = id

/** Checked non-blank Tree-sitter capture name (e.g. `"keyword.function"`, `"type.builtin"`). */
opaque type CaptureName = String

object CaptureName:
  def parse(raw: String): Option[CaptureName] =
    if raw == null then None
    else
      val clean = PrintableCells.sanitize(raw).value.trim.stripPrefix("@")
      Option.when(clean.nonEmpty)(clean)

  extension (name: CaptureName) def value: String = name

/** Non-negative zero-based UTF-8 byte offset within a line. */
opaque type Utf8ByteOffset = Int

object Utf8ByteOffset:
  val zero: Utf8ByteOffset = 0
  def parse(value: Int): Option[Utf8ByteOffset] = Option.when(value >= 0)(value)
  given Ordering[Utf8ByteOffset] = Ordering.Int
  extension (offset: Utf8ByteOffset) def value: Int = offset

/** Positive comment nesting depth (`>= 1`). */
opaque type NestDepth = Int

object NestDepth:
  val one: NestDepth = 1
  def parse(value: Int): Option[NestDepth] = Option.when(value >= 1)(value)
  extension (depth: NestDepth)
    def value: Int = depth
    def increment: NestDepth = if depth == Int.MaxValue then depth else depth + 1
    def decrement: Option[NestDepth] = Option.when(depth > 1)(depth - 1)

/** Zero-based `(line, utf8ByteOffset)` point matching Tree-sitter `TSPoint` coordinates. */
final case class Utf8Point(line: LineIndex, byteOffset: Utf8ByteOffset)

object Utf8Point:
  given Ordering[Utf8Point] with
    def compare(a: Utf8Point, b: Utf8Point): Int =
      val cmp = Integer.compare(a.line.index, b.line.index)
      if cmp != 0 then cmp else Integer.compare(a.byteOffset.value, b.byteOffset.value)

/** Checked ordered UTF-8 byte range (`start <= end` by construction). */
final class Utf8Range private (val start: Utf8Point, val end: Utf8Point):
  def isEmpty: Boolean = start == end
  def nonEmpty: Boolean = start != end

  override def equals(other: Any): Boolean = other match
    case that: Utf8Range => start == that.start && end == that.end
    case _ => false

  override def hashCode(): Int = 31 * start.hashCode() + end.hashCode()
  override def toString: String = s"Utf8Range($start..$end)"

object Utf8Range:
  def parse(start: Utf8Point, end: Utf8Point): Option[Utf8Range] =
    Option.when(Ordering[Utf8Point].lteq(start, end))(new Utf8Range(start, end))

/** Checked non-negative line count used to clamp `LineRange` bounds cleanly. */
opaque type LineCount = Int

object LineCount:
  val zero: LineCount = 0

  def parse(value: Int): Option[LineCount] = Option.when(value >= 0)(value)

  def of(lines: Vector[?]): LineCount = lines.size

  extension (count: LineCount) def value: Int = count

/** Checked half-open line range `[start, end)` with `start <= end` by construction. */
final class LineRange private (val start: LineIndex, val end: LineIndex):
  def isEmpty: Boolean = start == end
  def nonEmpty: Boolean = start != end
  def size: Int = end.index - start.index

  override def equals(other: Any): Boolean = other match
    case that: LineRange => start == that.start && end == that.end
    case _ => false

  override def hashCode(): Int = 31 * start.hashCode() + end.hashCode()
  override def toString: String = s"LineRange(${start.index}..${end.index})"

object LineRange:
  val empty: LineRange = new LineRange(LineIndex.zero, LineIndex.zero)

  def parse(start: LineIndex, end: LineIndex): Option[LineRange] =
    Option.when(start.index <= end.index)(new LineRange(start, end))

  def between(a: LineIndex, b: LineIndex): LineRange =
    if a.index <= b.index then new LineRange(a, b) else new LineRange(b, a)

  def clamp(start: LineIndex, end: LineIndex, totalLines: LineCount): LineRange =
    val maxL = totalLines.value
    val s = start.index.min(maxL)
    val e = end.index.max(s).min(maxL)
    new LineRange(
      LineIndex.parse(s).getOrElse(LineIndex.zero),
      LineIndex.parse(e).getOrElse(LineIndex.zero)
    )
end LineRange

/** Semantic syntax token categories shared across Lexical, Grammar, Semantic and Tree-sitter
  * highlighters.
  */
enum SyntaxToken:
  case Keyword, TypeName, Function, Variable, Constant
  case StringLit, NumberLit, Comment, Operator, Punctuation
  case Attribute, Property, Tag, Heading, Emphasis, Link
  case DiffAdd, DiffRemove, Error

/** Guaranteed non-empty cluster span (`start < end`) within one line. */
final class TokenSpan private (
    val start: ClusterOffset,
    val end: ClusterOffset,
    val token: SyntaxToken
):
  def length: Int = end.index - start.index

  def contains(offset: ClusterOffset): Boolean =
    offset.index >= start.index && offset.index < end.index

  override def equals(other: Any): Boolean = other match
    case that: TokenSpan => start == that.start && end == that.end && token == that.token
    case _ => false

  override def hashCode(): Int =
    31 * (31 * start.hashCode() + end.hashCode()) + token.hashCode()

  override def toString: String = s"TokenSpan(${start.index}..${end.index}, $token)"
end TokenSpan

object TokenSpan:
  def parse(start: ClusterOffset, end: ClusterOffset, token: SyntaxToken): Option[TokenSpan] =
    Option.when(start.index < end.index)(new TokenSpan(start, end, token))

/** Strictly sorted, non-overlapping, in-bounds token spans for one line. */
final class HighlightedLine private (val spans: Vector[TokenSpan]):
  def isEmpty: Boolean = spans.isEmpty
  def nonEmpty: Boolean = spans.nonEmpty

  /** Binary-search the `SyntaxToken` covering `offset`, if any (`O(log k)`). */
  def tokenAt(offset: ClusterOffset): Option[SyntaxToken] =
    var lo = 0
    var hi = spans.size - 1
    while lo <= hi do
      val mid = (lo + hi) >>> 1
      val sp = spans(mid)
      if offset.index < sp.start.index then hi = mid - 1
      else if offset.index >= sp.end.index then lo = mid + 1
      else return Some(sp.token)
    None

  override def equals(other: Any): Boolean = other match
    case that: HighlightedLine => spans == that.spans
    case _ => false

  override def hashCode(): Int = spans.hashCode()
  override def toString: String = s"HighlightedLine(${spans.size} spans)"
end HighlightedLine

object HighlightedLine:
  val empty: HighlightedLine = new HighlightedLine(Vector.empty)

  /** Clamp spans to `[0, lineLength)` and layer from broadest/outermost to narrowest/innermost so
    * nested inner captures (e.g. interpolation or escape inside a string) split outer spans cleanly
    * while preserving strict sortedness and non-overlap.
    */
  def fromSpans(spans: Vector[TokenSpan], lineLength: ClusterOffset): HighlightedLine =
    if spans.isEmpty || lineLength.index == 0 then empty
    else
      val maxCol = lineLength.index
      val clipped = spans.zipWithIndex.flatMap { (sp, order) =>
        val s = sp.start.index.min(maxCol)
        val e = sp.end.index.min(maxCol)
        if s < e then
          TokenSpan
            .parse(
              ClusterOffset.parse(s).getOrElse(ClusterOffset.zero),
              ClusterOffset.parse(e).getOrElse(ClusterOffset.zero),
              sp.token
            )
            .map(ts => (ts, order))
        else None
      }
      if clipped.isEmpty then empty
      else
        // Broadest/outermost first; for equal width, earlier start first, then arrival order so
        // later identical-range overlays win over earlier ones.
        val layered = clipped
          .sortWith { case ((a, oa), (b, ob)) =>
            val lenA = a.length
            val lenB = b.length
            if lenA != lenB then lenA > lenB
            else if a.start.index != b.start.index then a.start.index < b.start.index
            else oa < ob
          }
          .map(_._1)
        layered.foldLeft(empty)((acc, next) => overlaySpan(acc, next))
  end fromSpans

  /** Layer every span of `top` over `base`, splitting partially covered base spans cleanly. */
  def overlay(base: HighlightedLine, top: HighlightedLine): HighlightedLine =
    if top.isEmpty then base
    else if base.isEmpty then top
    else top.spans.foldLeft(base)((acc, sp) => overlaySpan(acc, sp))

  private def overlaySpan(base: HighlightedLine, top: TokenSpan): HighlightedLine =
    if base.isEmpty then new HighlightedLine(Vector(top))
    else
      val out = Vector.newBuilder[TokenSpan]
      var inserted = false
      val ts = top.start.index
      val te = top.end.index
      var i = 0
      while i < base.spans.size do
        val cur = base.spans(i)
        val cs = cur.start.index
        val ce = cur.end.index
        if ce <= ts then out += cur
        else if cs >= te then
          if !inserted then
            out += top
            inserted = true
          out += cur
        else
          // Overlaps [ts, te): keep left prefix if any
          if cs < ts then TokenSpan.parse(cur.start, top.start, cur.token).foreach(out += _)
          if !inserted then
            out += top
            inserted = true
          // Keep right suffix if any
          if ce > te then TokenSpan.parse(top.end, cur.end, cur.token).foreach(out += _)
        i += 1
      end while
      if !inserted then out += top
      new HighlightedLine(out.result())
  end overlaySpan
end HighlightedLine

/** Open-closed pluggable syntax highlighting strategy producing validated per-line token spans. */
trait SyntaxHighlighter:
  def id: HighlighterId
  def language: LanguageId

  /** Highlight `visible` lines, returning `None` only when an optional engine is unavailable or
    * closed (triggering `SyntaxHighlighter.withFallback`).
    */
  def highlightActive(
      lines: Vector[PrintableCells],
      visible: LineRange
  ): Option[Vector[HighlightedLine]]

  /** Highlight `visible` lines, degrading to empty spans if an optional engine is unavailable. */
  final def highlightRange(
      lines: Vector[PrintableCells],
      visible: LineRange
  ): Vector[HighlightedLine] =
    val clamped = LineRange.clamp(visible.start, visible.end, LineCount.of(lines))
    if clamped.isEmpty then Vector.empty
    else
      highlightActive(lines, clamped) match
        case Some(res) if res.size == clamped.size => res
        case Some(res) =>
          res.take(clamped.size).padTo(clamped.size, HighlightedLine.empty)
        case None => Vector.fill(clamped.size)(HighlightedLine.empty)

  /** Highlight every line in `lines`. */
  final def highlight(lines: Vector[PrintableCells]): Vector[HighlightedLine] =
    if lines.isEmpty then Vector.empty
    else
      val end = LineIndex.parse(lines.size).getOrElse(LineIndex.zero)
      highlightRange(lines, LineRange.between(LineIndex.zero, end))
end SyntaxHighlighter

object SyntaxHighlighter:
  /** Zero-cost plain pass-through highlighter. */
  val plain: SyntaxHighlighter = new SyntaxHighlighter:
    val id: HighlighterId = HighlighterId.parse("plain").get
    val language: LanguageId = LanguageId.plain
    def highlightActive(
        lines: Vector[PrintableCells],
        visible: LineRange
    ): Option[Vector[HighlightedLine]] =
      val clamped = LineRange.clamp(visible.start, visible.end, LineCount.of(lines))
      Some(Vector.fill(clamped.size)(HighlightedLine.empty))

  /** Layer `overlay` spans on top of `base` spans per visible line. */
  def compose(base: SyntaxHighlighter, overlay: SyntaxHighlighter): SyntaxHighlighter =
    new SyntaxHighlighter:
      val id: HighlighterId =
        HighlighterId.parse(s"${base.id.value}+${overlay.id.value}").getOrElse(base.id)
      val language: LanguageId = base.language
      def highlightActive(
          lines: Vector[PrintableCells],
          visible: LineRange
      ): Option[Vector[HighlightedLine]] =
        val clamped = LineRange.clamp(visible.start, visible.end, LineCount.of(lines))
        if clamped.isEmpty then Some(Vector.empty)
        else
          val baseLines = base.highlightRange(lines, clamped)
          val topLines = overlay.highlightRange(lines, clamped)
          Some(baseLines.zip(topLines).map((b, t) => HighlightedLine.overlay(b, t)))

  /** Use `primary` while active, falling back seamlessly to `fallback` when `primary` returns
    * `None` (for example after a Tree-sitter engine is closed or unavailable).
    */
  def withFallback(primary: SyntaxHighlighter, fallback: SyntaxHighlighter): SyntaxHighlighter =
    new SyntaxHighlighter:
      val id: HighlighterId = primary.id
      val language: LanguageId = primary.language
      def highlightActive(
          lines: Vector[PrintableCells],
          visible: LineRange
      ): Option[Vector[HighlightedLine]] =
        val clamped = LineRange.clamp(visible.start, visible.end, LineCount.of(lines))
        if clamped.isEmpty then Some(Vector.empty)
        else
          primary.highlightActive(lines, clamped).orElse(fallback.highlightActive(lines, clamped))
end SyntaxHighlighter

/** Hierarchical Tree-sitter capture-name mapper (e.g. `"keyword.function"` → `Keyword`). */
final class CaptureMapping private (private val table: Map[String, SyntaxToken]):
  def resolve(capture: CaptureName): Option[SyntaxToken] =
    @annotation.tailrec
    def loop(name: String): Option[SyntaxToken] =
      table.get(name) match
        case some @ Some(_) => some
        case None =>
          val dot = name.lastIndexOf('.')
          if dot <= 0 then None else loop(name.substring(0, dot))
    loop(capture.value.toLowerCase(Locale.ROOT))

  def updated(capture: CaptureName, token: SyntaxToken): CaptureMapping =
    new CaptureMapping(table.updated(capture.value.toLowerCase(Locale.ROOT), token))

  override def equals(other: Any): Boolean = other match
    case that: CaptureMapping => table == that.table
    case _ => false

  override def hashCode(): Int = table.hashCode()
  override def toString: String = s"CaptureMapping(${table.size} entries)"
end CaptureMapping

object CaptureMapping:
  val default: CaptureMapping = new CaptureMapping(
    Map(
      "keyword" -> SyntaxToken.Keyword,
      "conditional" -> SyntaxToken.Keyword,
      "repeat" -> SyntaxToken.Keyword,
      "include" -> SyntaxToken.Keyword,
      "exception" -> SyntaxToken.Keyword,
      "type" -> SyntaxToken.TypeName,
      "constructor" -> SyntaxToken.TypeName,
      "namespace" -> SyntaxToken.TypeName,
      "module" -> SyntaxToken.TypeName,
      "function" -> SyntaxToken.Function,
      "method" -> SyntaxToken.Function,
      "variable" -> SyntaxToken.Variable,
      "variable.builtin" -> SyntaxToken.Keyword,
      "variable.parameter" -> SyntaxToken.Variable,
      "constant" -> SyntaxToken.Constant,
      "boolean" -> SyntaxToken.Constant,
      "string" -> SyntaxToken.StringLit,
      "string.escape" -> SyntaxToken.Constant,
      "string.special" -> SyntaxToken.Constant,
      "character" -> SyntaxToken.StringLit,
      "number" -> SyntaxToken.NumberLit,
      "float" -> SyntaxToken.NumberLit,
      "comment" -> SyntaxToken.Comment,
      "operator" -> SyntaxToken.Operator,
      "punctuation" -> SyntaxToken.Punctuation,
      "attribute" -> SyntaxToken.Attribute,
      "annotation" -> SyntaxToken.Attribute,
      "property" -> SyntaxToken.Property,
      "field" -> SyntaxToken.Property,
      "tag" -> SyntaxToken.Tag,
      "markup.heading" -> SyntaxToken.Heading,
      "markup.italic" -> SyntaxToken.Emphasis,
      "markup.strong" -> SyntaxToken.Emphasis,
      "markup.link" -> SyntaxToken.Link,
      "diff.plus" -> SyntaxToken.DiffAdd,
      "diff.minus" -> SyntaxToken.DiffRemove,
      "error" -> SyntaxToken.Error
    )
  )
end CaptureMapping

/** Pure cross-compiled UTF-8 byte-range to grapheme `ClusterOffset` span mapper for Tree-sitter.
  * Clips multiline ranges strictly to `visible` BEFORE walking UTF-8 bytes so a 50,000-line comment
  * never allocates spans outside the viewport.
  */
object Utf8SpanMapper:
  private enum ClusterSnap:
    case Floor, Ceil

  /** Convert a UTF-8 byte offset within `line` to a whole grapheme `ClusterOffset`. Under
    * `ClusterSnap.Ceil`, a byte offset falling inside a multi-byte cluster advances past that
    * cluster; under `ClusterSnap.Floor`, it snaps to the cluster start.
    */
  private def byteToCluster(
      line: PrintableCells,
      targetByte: Utf8ByteOffset,
      snap: ClusterSnap
  ): ClusterOffset =
    val clusters = line.clusters
    val target = targetByte.value
    var bytes = 0
    var i = 0
    while i < clusters.size && bytes < target do
      val nextBytes = bytes + clusters(i).value.getBytes(StandardCharsets.UTF_8).length
      if nextBytes > target then
        val idx = snap match
          case ClusterSnap.Ceil => i + 1
          case ClusterSnap.Floor => i
        return ClusterOffset.parse(idx).getOrElse(ClusterOffset.zero)
      bytes = nextBytes
      i += 1
    ClusterOffset.parse(i).getOrElse(ClusterOffset.zero)
  end byteToCluster

  /** Map `range` into per-line `(LineIndex, TokenSpan)` entries clipped to `visible`. */
  def mapRange(
      lines: Vector[PrintableCells],
      visible: LineRange,
      range: Utf8Range,
      token: SyntaxToken
  ): Vector[(LineIndex, TokenSpan)] =
    val clampedVis = LineRange.clamp(visible.start, visible.end, LineCount.of(lines))
    if clampedVis.isEmpty || range.isEmpty then Vector.empty
    else
      val rStart = range.start.line.index
      val rEnd = range.end.line.index
      val visStart = clampedVis.start.index
      val visEndExcl = clampedVis.end.index
      // Exclusive end row if end byte offset is 0 on a later line
      val lastRowIncl =
        if rEnd > rStart && range.end.byteOffset.value == 0 then rEnd - 1
        else rEnd
      val fromRow = rStart.max(visStart)
      val toRow = lastRowIncl.min(visEndExcl - 1)
      if fromRow > toRow then Vector.empty
      else
        val out = Vector.newBuilder[(LineIndex, TokenSpan)]
        var r = fromRow
        while r <= toRow do
          val line = lines(r)
          val n = line.clusters.size
          if n > 0 then
            val startCol =
              if r == rStart then byteToCluster(line, range.start.byteOffset, ClusterSnap.Floor)
              else ClusterOffset.zero
            val endCol =
              if r == rEnd then byteToCluster(line, range.end.byteOffset, ClusterSnap.Ceil)
              else ClusterOffset.parse(n).getOrElse(ClusterOffset.zero)
            val lineIdx = LineIndex.parse(r).getOrElse(LineIndex.zero)
            TokenSpan.parse(startCol, endCol, token).foreach(sp => out += ((lineIdx, sp)))
          r += 1
        out.result()
      end if
    end if
  end mapRange
end Utf8SpanMapper

// ============================================================================
// Strategy 1: Pure Stateful Line-Scanning Lexical Highlighter
// ============================================================================

/** Fence delimiter kind for Markdown fenced code blocks. */
enum FenceKind:
  case Backtick, Tilde

/** Explicit cross-line state carried by `LexicalHighlighter`. */
enum LexState:
  case Normal
  case BlockComment(depth: NestDepth)
  case TripleString
  case FencedCode(fence: FenceKind)

/** Pure cross-compiled stateful lexical syntax highlighters (zero dependencies). */
object LexicalHighlighter:
  val maxLineClusters: Int = 4096

  val scala: SyntaxHighlighter = lineScanner(LanguageId.scala, scanScalaLine)
  val json: SyntaxHighlighter = lineScanner(LanguageId.json, scanJsonLine)
  val toml: SyntaxHighlighter = lineScanner(LanguageId.toml, scanTomlLine)
  val markdown: SyntaxHighlighter = lineScanner(LanguageId.markdown, scanMarkdownLine)
  val diff: SyntaxHighlighter = lineScanner(LanguageId.diff, scanDiffLine)
  val plain: SyntaxHighlighter = SyntaxHighlighter.plain

  private val scalaKeywords: Set[String] = Set(
    "abstract",
    "case",
    "catch",
    "class",
    "def",
    "derives",
    "do",
    "else",
    "end",
    "enum",
    "export",
    "extends",
    "extension",
    "final",
    "finally",
    "for",
    "given",
    "if",
    "implicit",
    "import",
    "infix",
    "inline",
    "lazy",
    "match",
    "new",
    "object",
    "opaque",
    "open",
    "override",
    "package",
    "private",
    "protected",
    "return",
    "sealed",
    "super",
    "then",
    "this",
    "throw",
    "trait",
    "transparent",
    "try",
    "type",
    "using",
    "val",
    "var",
    "while",
    "with",
    "yield"
  )

  private val scalaConstants: Set[String] = Set("true", "false", "null")

  private enum ScanMode:
    case StateOnly, EmitSpans

  final private class ClusterBounds private (val start: ClusterOffset, val end: ClusterOffset)
  private object ClusterBounds:
    def parse(start: Int, end: Int): Option[ClusterBounds] =
      if start >= 0 && start < end then
        for
          s <- ClusterOffset.parse(start)
          e <- ClusterOffset.parse(end)
        yield new ClusterBounds(s, e)
      else None

  private def lineScanner(
      lang: LanguageId,
      scan: (PrintableCells, LexState, ScanMode) => (HighlightedLine, LexState)
  ): SyntaxHighlighter =
    new SyntaxHighlighter:
      val id: HighlighterId = HighlighterId.parse(s"lexical:${lang.value}").get
      val language: LanguageId = lang
      def highlightActive(
          lines: Vector[PrintableCells],
          visible: LineRange
      ): Option[Vector[HighlightedLine]] =
        val clamped = LineRange.clamp(visible.start, visible.end, LineCount.of(lines))
        if clamped.isEmpty then Some(Vector.empty)
        else
          var state: LexState = LexState.Normal
          var i = 0
          // Advance cross-line lexical state through prefix lines without allocating TokenSpans
          while i < clamped.start.index do
            state = scan(lines(i), state, ScanMode.StateOnly)._2
            i += 1
          val out = Vector.newBuilder[HighlightedLine]
          while i < clamped.end.index do
            val (hl, nextState) = scan(lines(i), state, ScanMode.EmitSpans)
            out += hl
            state = nextState
            i += 1
          Some(out.result())
        end if
      end highlightActive

  private def emitSpan(
      out: Builder[TokenSpan, Vector[TokenSpan]],
      mode: ScanMode,
      bounds: Option[ClusterBounds],
      token: SyntaxToken
  ): Unit =
    if mode == ScanMode.EmitSpans then
      bounds.foreach { b =>
        TokenSpan.parse(b.start, b.end, token).foreach(out += _)
      }

  private def clusterChar(g: Grapheme): Char =
    if g.value.length == 1 then g.value.charAt(0) else '\u0000'

  private def isIdentStart(g: Grapheme): Boolean =
    if g.value.isEmpty then false
    else
      val cp = Character.codePointAt(g.value, 0)
      Character.isLetter(cp) || cp == '_' || cp == '$'

  private def isIdentPart(g: Grapheme): Boolean =
    if g.value.isEmpty then false
    else
      val cp = Character.codePointAt(g.value, 0)
      Character.isLetterOrDigit(cp) || cp == '_' || cp == '$'

  private def isDigit(c: Char): Boolean = c >= '0' && c <= '9'
  private def isHexDigit(c: Char): Boolean =
    isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')

  private def scanScalaLine(
      line: PrintableCells,
      initialState: LexState,
      mode: ScanMode
  ): (HighlightedLine, LexState) =
    val clusters = line.clusters
    val limit = clusters.size.min(maxLineClusters)
    val out = Vector.newBuilder[TokenSpan]
    var state = initialState
    var i = 0

    def charAt(idx: Int): Char = if idx < limit then clusterChar(clusters(idx)) else '\u0000'
    def record(start: Int, end: Int, token: SyntaxToken): Unit =
      emitSpan(out, mode, ClusterBounds.parse(start, end), token)

    while i < limit do
      state match
        case LexState.BlockComment(depth) =>
          val start = i
          var d: Option[NestDepth] = Some(depth)
          while i < limit && d.isDefined do
            val c = charAt(i)
            val next = charAt(i + 1)
            if c == '/' && next == '*' then
              d = d.map(_.increment)
              i += 2
            else if c == '*' && next == '/' then
              d = d.flatMap(_.decrement)
              i += 2
            else i += 1
          record(start, i, SyntaxToken.Comment)
          state = d.fold[LexState](LexState.Normal)(LexState.BlockComment.apply)

        case LexState.TripleString =>
          val start = i
          var closed = false
          while i < limit && !closed do
            if charAt(i) == '"' && charAt(i + 1) == '"' && charAt(i + 2) == '"' then
              // Consume trailing quotes in """"..." style Scala raw strings
              while i < limit && charAt(i) == '"' do i += 1
              closed = true
            else i += 1
          record(start, i, SyntaxToken.StringLit)
          if closed then state = LexState.Normal

        case _ =>
          val c = charAt(i)
          val next = charAt(i + 1)
          if c == '/' && next == '/' then
            record(i, limit, SyntaxToken.Comment)
            i = limit
          else if c == '/' && next == '*' then
            val start = i
            i += 2
            var d: Option[NestDepth] = Some(NestDepth.one)
            while i < limit && d.isDefined do
              val cc = charAt(i)
              val cn = charAt(i + 1)
              if cc == '/' && cn == '*' then
                d = d.map(_.increment)
                i += 2
              else if cc == '*' && cn == '/' then
                d = d.flatMap(_.decrement)
                i += 2
              else i += 1
            record(start, i, SyntaxToken.Comment)
            state = d.fold[LexState](LexState.Normal)(LexState.BlockComment.apply)
          else if c == '"' && next == '"' && charAt(i + 2) == '"' then
            val start = i
            i += 3
            var closed = false
            while i < limit && !closed do
              if charAt(i) == '"' && charAt(i + 1) == '"' && charAt(i + 2) == '"' then
                while i < limit && charAt(i) == '"' do i += 1
                closed = true
              else i += 1
            record(start, i, SyntaxToken.StringLit)
            if !closed then state = LexState.TripleString
          else if c == '"' then
            val start = i
            i += 1
            var closed = false
            while i < limit && !closed do
              val cc = charAt(i)
              if cc == '\\' && i + 1 < limit then i += 2
              else if cc == '"' then
                i += 1
                closed = true
              else i += 1
            record(start, i, SyntaxToken.StringLit)
          else if c == '\'' then
            // Distinguish char literal ('a', '\n', '\'') from Scala 3 quote ('{ / '[)
            if next == '{' || next == '[' then
              record(i, i + 2, SyntaxToken.Operator)
              i += 2
            else if next == '\\' && i + 3 < limit && charAt(i + 3) == '\'' then
              record(i, i + 4, SyntaxToken.StringLit)
              i += 4
            else if i + 2 < limit && next != '\'' && charAt(i + 2) == '\'' then
              record(i, i + 3, SyntaxToken.StringLit)
              i += 3
            else
              record(i, i + 1, SyntaxToken.Operator)
              i += 1
          else if c == '`' then
            val start = i
            i += 1
            while i < limit && charAt(i) != '`' do i += 1
            if i < limit then i += 1
            record(start, i, SyntaxToken.Variable)
          else if c == '@' && i + 1 < limit && isIdentStart(clusters(i + 1)) then
            val start = i
            i += 2
            while i < limit && isIdentPart(clusters(i)) do i += 1
            record(start, i, SyntaxToken.Attribute)
          else if isDigit(c) then
            val start = i
            if c == '0' && (next == 'x' || next == 'X') then
              i += 2
              while i < limit && (isHexDigit(charAt(i)) || charAt(i) == '_') do i += 1
            else
              i += 1
              while i < limit && (isDigit(charAt(i)) || charAt(i) == '_') do i += 1
              if i + 1 < limit && charAt(i) == '.' && isDigit(charAt(i + 1)) then
                i += 2
                while i < limit && (isDigit(charAt(i)) || charAt(i) == '_') do i += 1
              if i < limit && (charAt(i) == 'e' || charAt(i) == 'E') then
                i += 1
                if i < limit && (charAt(i) == '+' || charAt(i) == '-') then i += 1
                while i < limit && isDigit(charAt(i)) do i += 1
            if i < limit && "lLfFdD".indexOf(charAt(i).toInt) >= 0 then i += 1
            record(start, i, SyntaxToken.NumberLit)
          else if isIdentStart(clusters(i)) then
            val start = i
            i += 1
            while i < limit && isIdentPart(clusters(i)) do i += 1
            if mode == ScanMode.EmitSpans then
              val word = PrintableCells.fromClusters(clusters.slice(start, i)).value
              val tok =
                if scalaKeywords(word) then SyntaxToken.Keyword
                else if scalaConstants(word) then SyntaxToken.Constant
                else if word.nonEmpty && Character.isUpperCase(Character.codePointAt(word, 0)) then
                  SyntaxToken.TypeName
                else if i < limit && charAt(i) == '(' then SyntaxToken.Function
                else SyntaxToken.Variable
              if tok != SyntaxToken.Variable then record(start, i, tok)
          else if "()[]{},.;".indexOf(c.toInt) >= 0 then
            record(i, i + 1, SyntaxToken.Punctuation)
            i += 1
          else if "=<>!+-*/%&|^~?:".indexOf(c.toInt) >= 0 then
            val start = i
            i += 1
            while i < limit && "=<>!+-*/%&|^~?:".indexOf(charAt(i).toInt) >= 0 do i += 1
            record(start, i, SyntaxToken.Operator)
          else i += 1
          end if
      end match
    end while

    val hl = mode match
      case ScanMode.StateOnly => HighlightedLine.empty
      case ScanMode.EmitSpans =>
        HighlightedLine.fromSpans(
          out.result(),
          ClusterOffset.parse(clusters.size).getOrElse(ClusterOffset.zero)
        )
    (hl, state)
  end scanScalaLine

  private def scanJsonLine(
      line: PrintableCells,
      state: LexState,
      mode: ScanMode
  ): (HighlightedLine, LexState) =
    val _ = state
    if mode == ScanMode.StateOnly then (HighlightedLine.empty, LexState.Normal)
    else
      val clusters = line.clusters
      val limit = clusters.size.min(maxLineClusters)
      val out = Vector.newBuilder[TokenSpan]
      var i = 0
      def charAt(idx: Int): Char = if idx < limit then clusterChar(clusters(idx)) else '\u0000'
      def record(start: Int, end: Int, token: SyntaxToken): Unit =
        emitSpan(out, mode, ClusterBounds.parse(start, end), token)
      while i < limit do
        val c = charAt(i)
        if c == '"' then
          val start = i
          i += 1
          var closed = false
          while i < limit && !closed do
            val cc = charAt(i)
            if cc == '\\' && i + 1 < limit then i += 2
            else if cc == '"' then
              i += 1
              closed = true
            else i += 1
          var look = i
          while look < limit && charAt(look) == ' ' do look += 1
          val tok =
            if look < limit && charAt(look) == ':' then SyntaxToken.Property
            else SyntaxToken.StringLit
          record(start, i, tok)
        else if isDigit(c) || (c == '-' && i + 1 < limit && isDigit(charAt(i + 1))) then
          val start = i
          i += 1
          while i < limit && (isDigit(charAt(i)) || ".eE+-".indexOf(charAt(i).toInt) >= 0) do i += 1
          record(start, i, SyntaxToken.NumberLit)
        else if isIdentStart(clusters(i)) then
          val start = i
          i += 1
          while i < limit && isIdentPart(clusters(i)) do i += 1
          val word = PrintableCells.fromClusters(clusters.slice(start, i)).value
          if word == "true" || word == "false" || word == "null" then
            record(start, i, SyntaxToken.Constant)
          else record(start, i, SyntaxToken.Error)
        else if "{}[],:".indexOf(c.toInt) >= 0 then
          record(i, i + 1, SyntaxToken.Punctuation)
          i += 1
        else i += 1
        end if
      end while
      val hl = HighlightedLine.fromSpans(
        out.result(),
        ClusterOffset.parse(clusters.size).getOrElse(ClusterOffset.zero)
      )
      (hl, LexState.Normal)
    end if
  end scanJsonLine

  private def scanTomlLine(
      line: PrintableCells,
      state: LexState,
      mode: ScanMode
  ): (HighlightedLine, LexState) =
    val _ = state
    if mode == ScanMode.StateOnly then (HighlightedLine.empty, LexState.Normal)
    else
      val clusters = line.clusters
      val limit = clusters.size.min(maxLineClusters)
      val out = Vector.newBuilder[TokenSpan]
      var i = 0
      def charAt(idx: Int): Char = if idx < limit then clusterChar(clusters(idx)) else '\u0000'
      def record(start: Int, end: Int, token: SyntaxToken): Unit =
        emitSpan(out, mode, ClusterBounds.parse(start, end), token)
      while i < limit && charAt(i) == ' ' do i += 1
      if i < limit && charAt(i) == '#' then record(i, limit, SyntaxToken.Comment)
      else if i < limit && charAt(i) == '[' then
        val start = i
        while i < limit && charAt(i) != ']' && charAt(i) != '#' do i += 1
        if i < limit && charAt(i) == ']' then
          i += 1
          if i < limit && charAt(i) == ']' then i += 1
        record(start, i, SyntaxToken.TypeName)
        while i < limit && charAt(i) == ' ' do i += 1
        if i < limit && charAt(i) == '#' then record(i, limit, SyntaxToken.Comment)
      else
        // Optional key before '='
        val keyStart = i
        var eqIdx = -1
        var scan = i
        while scan < limit && eqIdx < 0 && charAt(scan) != '#' && charAt(scan) != '"' do
          if charAt(scan) == '=' then eqIdx = scan
          scan += 1
        if eqIdx > keyStart then
          var keyEnd = eqIdx
          while keyEnd > keyStart && charAt(keyEnd - 1) == ' ' do keyEnd -= 1
          record(keyStart, keyEnd, SyntaxToken.Property)
          record(eqIdx, eqIdx + 1, SyntaxToken.Operator)
          i = eqIdx + 1
        while i < limit do
          val c = charAt(i)
          if c == '#' then
            record(i, limit, SyntaxToken.Comment)
            i = limit
          else if c == '"' || c == '\'' then
            val quote = c
            val start = i
            i += 1
            var closed = false
            while i < limit && !closed do
              if quote == '"' && charAt(i) == '\\' && i + 1 < limit then i += 2
              else if charAt(i) == quote then
                i += 1
                closed = true
              else i += 1
            record(start, i, SyntaxToken.StringLit)
          else if isDigit(c) || (c == '-' && i + 1 < limit && isDigit(charAt(i + 1))) then
            val start = i
            i += 1
            while i < limit && (isDigit(charAt(i)) || "._:-TZ+-".indexOf(charAt(i).toInt) >= 0) do
              i += 1
            record(start, i, SyntaxToken.NumberLit)
          else if isIdentStart(clusters(i)) then
            val start = i
            i += 1
            while i < limit && isIdentPart(clusters(i)) do i += 1
            val word = PrintableCells.fromClusters(clusters.slice(start, i)).value
            if word == "true" || word == "false" then record(start, i, SyntaxToken.Constant)
          else if "[],{}".indexOf(c.toInt) >= 0 then
            record(i, i + 1, SyntaxToken.Punctuation)
            i += 1
          else i += 1
          end if
        end while
      end if
      val hl = HighlightedLine.fromSpans(
        out.result(),
        ClusterOffset.parse(clusters.size).getOrElse(ClusterOffset.zero)
      )
      (hl, LexState.Normal)
    end if
  end scanTomlLine

  private def scanMarkdownLine(
      line: PrintableCells,
      initialState: LexState,
      mode: ScanMode
  ): (HighlightedLine, LexState) =
    val clusters = line.clusters
    val limit = clusters.size.min(maxLineClusters)
    val raw = line.value
    val trimmed = raw.trim
    val out = Vector.newBuilder[TokenSpan]
    def record(start: Int, end: Int, token: SyntaxToken): Unit =
      emitSpan(out, mode, ClusterBounds.parse(start, end), token)
    initialState match
      case LexState.FencedCode(fence) =>
        val marker = if fence == FenceKind.Backtick then "```" else "~~~"
        record(0, limit, SyntaxToken.StringLit)
        val next = if trimmed.startsWith(marker) then LexState.Normal else initialState
        val hl = mode match
          case ScanMode.StateOnly => HighlightedLine.empty
          case ScanMode.EmitSpans =>
            HighlightedLine.fromSpans(
              out.result(),
              ClusterOffset.parse(clusters.size).getOrElse(ClusterOffset.zero)
            )
        (hl, next)
      case _ =>
        if trimmed.startsWith("```") then
          record(0, limit, SyntaxToken.Keyword)
          val hl = mode match
            case ScanMode.StateOnly => HighlightedLine.empty
            case ScanMode.EmitSpans =>
              HighlightedLine.fromSpans(
                out.result(),
                ClusterOffset.parse(clusters.size).getOrElse(ClusterOffset.zero)
              )
          (hl, LexState.FencedCode(FenceKind.Backtick))
        else if trimmed.startsWith("~~~") then
          record(0, limit, SyntaxToken.Keyword)
          val hl = mode match
            case ScanMode.StateOnly => HighlightedLine.empty
            case ScanMode.EmitSpans =>
              HighlightedLine.fromSpans(
                out.result(),
                ClusterOffset.parse(clusters.size).getOrElse(ClusterOffset.zero)
              )
          (hl, LexState.FencedCode(FenceKind.Tilde))
        else if mode == ScanMode.StateOnly then (HighlightedLine.empty, LexState.Normal)
        else
          if trimmed.startsWith("#") then record(0, limit, SyntaxToken.Heading)
          else if trimmed.startsWith(">") then record(0, limit, SyntaxToken.Comment)
          else
            var i = 0
            def charAt(idx: Int): Char =
              if idx < limit then clusterChar(clusters(idx)) else '\u0000'
            while i < limit do
              val c = charAt(i)
              if c == '`' then
                val start = i
                i += 1
                while i < limit && charAt(i) != '`' do i += 1
                if i < limit then i += 1
                record(start, i, SyntaxToken.StringLit)
              else if c == '[' then
                val start = i
                var closeBracket = i + 1
                while closeBracket < limit && charAt(closeBracket) != ']' do closeBracket += 1
                if closeBracket + 1 < limit && charAt(closeBracket + 1) == '(' then
                  var closeParen = closeBracket + 2
                  while closeParen < limit && charAt(closeParen) != ')' do closeParen += 1
                  if closeParen < limit then
                    record(start, closeParen + 1, SyntaxToken.Link)
                    i = closeParen + 1
                  else i += 1
                else i += 1
              else if c == '*' && i + 1 < limit && charAt(i + 1) == '*' then
                val start = i
                var endIdx = i + 2
                var found = false
                while endIdx + 1 < limit && !found do
                  if charAt(endIdx) == '*' && charAt(endIdx + 1) == '*' then found = true
                  else endIdx += 1
                if found then
                  record(start, endIdx + 2, SyntaxToken.Emphasis)
                  i = endIdx + 2
                else i += 2
              else i += 1
              end if
            end while
          end if
          val hl = HighlightedLine.fromSpans(
            out.result(),
            ClusterOffset.parse(clusters.size).getOrElse(ClusterOffset.zero)
          )
          (hl, LexState.Normal)
    end match
  end scanMarkdownLine

  private def scanDiffLine(
      line: PrintableCells,
      state: LexState,
      mode: ScanMode
  ): (HighlightedLine, LexState) =
    val _ = state
    if mode == ScanMode.StateOnly || line.clusters.isEmpty then
      (HighlightedLine.empty, LexState.Normal)
    else
      val raw = line.value
      val limit = line.clusters.size.min(maxLineClusters)
      val tokOpt =
        if raw.startsWith("+++") || raw.startsWith("---") then Some(SyntaxToken.Heading)
        else if raw.startsWith("@@") then Some(SyntaxToken.TypeName)
        else if raw.startsWith("+") then Some(SyntaxToken.DiffAdd)
        else if raw.startsWith("-") then Some(SyntaxToken.DiffRemove)
        else None
      val spans = tokOpt.toVector.flatMap { tok =>
        TokenSpan
          .parse(ClusterOffset.zero, ClusterOffset.parse(limit).getOrElse(ClusterOffset.zero), tok)
      }
      (
        HighlightedLine.fromSpans(
          spans,
          ClusterOffset.parse(line.clusters.size).getOrElse(ClusterOffset.zero)
        ),
        LexState.Normal
      )
    end if
  end scanDiffLine
end LexicalHighlighter

// ============================================================================
// Strategy 2: Declarative Pattern / Delimited Grammar Highlighter
// ============================================================================

/** Checked non-empty printable token for grammar delimiters, prefixes and keywords. */
final class NonEmptyToken private (val value: String):
  override def equals(other: Any): Boolean = other match
    case that: NonEmptyToken => value == that.value
    case _ => false

  override def hashCode(): Int = value.hashCode()
  override def toString: String = s"NonEmptyToken($value)"

object NonEmptyToken:
  def parse(raw: String): Option[NonEmptyToken] =
    if raw == null then None
    else
      val clean = PrintableCells.sanitize(raw).value
      Option.when(clean.nonEmpty)(new NonEmptyToken(clean))

/** Keyword matching case policy. */
enum CaseSensitivity:
  case Sensitive, Insensitive

/** Whether a delimited rule stays on one line or spans across lines. */
enum SpanScope:
  case SingleLine, Multiline

/** Typed error for invalid declarative grammar rules or regex syntax. */
enum GrammarError:
  case EmptyPattern
  case InvalidRegex(pattern: String, detail: String)

/** Pre-validated portable regular expression for `GrammarRule.Pattern`. */
final class CheckedRegex private (val pattern: String, private[app] val compiled: Regex):
  override def equals(other: Any): Boolean = other match
    case that: CheckedRegex => pattern == that.pattern
    case _ => false

  override def hashCode(): Int = pattern.hashCode()
  override def toString: String = s"CheckedRegex($pattern)"

object CheckedRegex:
  def parse(pattern: String): Either[GrammarError, CheckedRegex] =
    if pattern == null || pattern.isEmpty then Left(GrammarError.EmptyPattern)
    else
      try Right(new CheckedRegex(pattern, new Regex(pattern)))
      catch
        case NonFatal(e) =>
          Left(GrammarError.InvalidRegex(pattern, Option(e.getMessage).getOrElse("invalid regex")))

/** Declarative syntax rule for `GrammarHighlighter`. */
enum GrammarRule:
  case KeywordSet(
      words: Set[NonEmptyToken],
      token: SyntaxToken,
      caseSensitivity: CaseSensitivity = CaseSensitivity.Sensitive
  )
  case LinePrefix(prefix: NonEmptyToken, token: SyntaxToken)
  case Delimited(
      open: NonEmptyToken,
      close: NonEmptyToken,
      escape: Option[Char],
      scope: SpanScope,
      token: SyntaxToken
  )
  case Pattern(regex: CheckedRegex, token: SyntaxToken)
end GrammarRule

/** Pure data-driven syntax grammar usable across JVM, Scala.js, and Scala Native. */
final case class SyntaxGrammar(language: LanguageId, rules: Vector[GrammarRule])

/** Strategy 2: Declarative TextMate-inspired pattern & delimited grammar engine with anchored
  * prefix matching and bounded per-line scanning.
  */
object GrammarHighlighter:
  val maxLineChars: Int = 4096

  private object Rules:
    opaque type RuleIndex = Int
    def apply(idx: Int): RuleIndex = idx
    extension (r: RuleIndex) def index: Int = r
  private type RuleIndex = Rules.RuleIndex
  private val RuleIndex = Rules

  private enum GrammarState:
    case Normal
    case InDelimited(ruleIdx: RuleIndex)

  private def tok(raw: String): NonEmptyToken =
    NonEmptyToken.parse(raw).getOrElse(sys.error(s"invalid token: $raw"))

  private def regex(pat: String): CheckedRegex =
    CheckedRegex.parse(pat).fold(e => sys.error(s"invalid builtin regex: $e"), identity)

  /** Built-in structured Logfmt / telemetry log grammar (timestamps, levels, keys, strings,
    * numbers).
    */
  val logfmtGrammar: SyntaxGrammar = SyntaxGrammar(
    LanguageId.logfmt,
    Vector(
      GrammarRule.LinePrefix(tok("#"), SyntaxToken.Comment),
      GrammarRule
        .Delimited(tok("\""), tok("\""), Some('\\'), SpanScope.SingleLine, SyntaxToken.StringLit),
      GrammarRule.Pattern(
        regex("[0-9]{4}-[0-9]{2}-[0-9]{2}[T ][0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]+)?Z?"),
        SyntaxToken.Comment
      ),
      GrammarRule.Pattern(regex("[A-Za-z_][A-Za-z0-9_.-]*="), SyntaxToken.Property),
      GrammarRule.KeywordSet(
        Set(tok("ERROR"), tok("FATAL"), tok("FAIL")),
        SyntaxToken.Error,
        CaseSensitivity.Insensitive
      ),
      GrammarRule.KeywordSet(
        Set(tok("WARN"), tok("WARNING")),
        SyntaxToken.Attribute,
        CaseSensitivity.Insensitive
      ),
      GrammarRule.KeywordSet(
        Set(tok("INFO"), tok("OK"), tok("PASS")),
        SyntaxToken.DiffAdd,
        CaseSensitivity.Insensitive
      ),
      GrammarRule.KeywordSet(
        Set(tok("DEBUG"), tok("TRACE")),
        SyntaxToken.Comment,
        CaseSensitivity.Insensitive
      ),
      GrammarRule.Pattern(
        regex("-?[0-9]+(?:\\.[0-9]+)?(?:ms|us|ns|s|B|KB|MB)?"),
        SyntaxToken.NumberLit
      )
    )
  )

  /** Built-in Gherkin `.feature` grammar. */
  val gherkinGrammar: SyntaxGrammar = SyntaxGrammar(
    LanguageId.gherkin,
    Vector(
      GrammarRule.LinePrefix(tok("#"), SyntaxToken.Comment),
      GrammarRule
        .Delimited(tok("\"\"\""), tok("\"\"\""), None, SpanScope.Multiline, SyntaxToken.StringLit),
      GrammarRule
        .Delimited(tok("\""), tok("\""), Some('\\'), SpanScope.SingleLine, SyntaxToken.StringLit),
      GrammarRule.Pattern(regex("@[A-Za-z0-9_.-]+"), SyntaxToken.Attribute),
      GrammarRule.KeywordSet(
        Set(
          tok("Feature"),
          tok("Background"),
          tok("Scenario"),
          tok("Outline"),
          tok("Examples"),
          tok("Given"),
          tok("When"),
          tok("Then"),
          tok("And"),
          tok("But")
        ),
        SyntaxToken.Keyword
      ),
      GrammarRule.Pattern(regex("-?[0-9]+(?:\\.[0-9]+)?"), SyntaxToken.NumberLit)
    )
  )

  val logfmt: SyntaxHighlighter = fromGrammar(logfmtGrammar)
  val gherkin: SyntaxHighlighter = fromGrammar(gherkinGrammar)

  private enum ScanMode:
    case StateOnly, EmitSpans

  final private class CharBounds private (val start: Int, val end: Int)
  private object CharBounds:
    def parse(start: Int, end: Int): Option[CharBounds] =
      Option.when(start >= 0 && start < end)(new CharBounds(start, end))

  def fromGrammar(grammar: SyntaxGrammar): SyntaxHighlighter = new SyntaxHighlighter:
    val id: HighlighterId =
      HighlighterId
        .parse(s"grammar:${grammar.language.value}")
        .getOrElse(HighlighterId.parse("grammar").get)
    val language: LanguageId = grammar.language

    private val indexedRules = grammar.rules.zipWithIndex

    private def buildCharToCluster(line: PrintableCells, maxChars: Int): Array[Int] =
      val clusters = line.clusters
      val text = line.value
      val lim = text.length.min(maxChars)
      val map = new Array[Int](lim + 1)
      var charPos = 0
      var clIdx = 0
      while clIdx < clusters.size && charPos < lim do
        val clLen = clusters(clIdx).value.length
        var k = 0
        while k < clLen && charPos + k < lim do
          map(charPos + k) = clIdx
          k += 1
        charPos += clLen
        clIdx += 1
      map(lim) = clIdx.min(clusters.size)
      map
    end buildCharToCluster

    private def addCharSpan(
        out: Builder[TokenSpan, Vector[TokenSpan]],
        mode: ScanMode,
        c2c: Array[Int],
        bounds: Option[CharBounds],
        token: SyntaxToken
    ): Unit =
      if mode == ScanMode.EmitSpans then
        bounds.foreach { b =>
          if b.end < c2c.length then
            val cs = c2c(b.start)
            val rawEnd = c2c(b.end)
            // Ceiling-snap end past any partially covered multi-code-unit cluster (e.g. "Cafe\u0301")
            val ce =
              if b.end > 0 && b.end < c2c.length - 1 && rawEnd == c2c(b.end - 1) then rawEnd + 1
              else rawEnd
            if cs < ce then
              for
                s <- ClusterOffset.parse(cs)
                e <- ClusterOffset.parse(ce)
                sp <- TokenSpan.parse(s, e, token)
              do out += sp
        }

    private def isWordChar(c: Char): Boolean =
      Character.isLetterOrDigit(c) || c == '_'

    private def scanLine(
        line: PrintableCells,
        initialState: GrammarState,
        mode: ScanMode
    ): (HighlightedLine, GrammarState) =
      val text = line.value
      val limit = text.length.min(maxLineChars)
      val c2c = mode match
        case ScanMode.EmitSpans => buildCharToCluster(line, limit)
        case ScanMode.StateOnly => Array.emptyIntArray
      val out = Vector.newBuilder[TokenSpan]
      var state = initialState
      var pos = 0

      def scanDelimitedClose(
          ruleIdx: RuleIndex,
          close: NonEmptyToken,
          escape: Option[Char],
          scope: SpanScope,
          token: SyntaxToken,
          startPos: Int
      ): Unit =
        val closeText = close.value
        var closed = false
        while pos < limit && !closed do
          escape match
            case Some(esc) if text.charAt(pos) == esc && pos + 1 < limit => pos += 2
            case _ if text.startsWith(closeText, pos) =>
              pos += closeText.length
              closed = true
            case _ => pos += 1
        addCharSpan(out, mode, c2c, CharBounds.parse(startPos, pos), token)
        state =
          if closed || scope == SpanScope.SingleLine then GrammarState.Normal
          else GrammarState.InDelimited(ruleIdx)
      end scanDelimitedClose

      while pos < limit do
        state match
          case GrammarState.InDelimited(ruleIdx) =>
            grammar.rules.lift(ruleIdx.index) match
              case Some(GrammarRule.Delimited(_, close, esc, scope, token)) =>
                scanDelimitedClose(ruleIdx, close, esc, scope, token, pos)
              case _ =>
                state = GrammarState.Normal
                pos += 1
          case GrammarState.Normal =>
            var matched = false
            var rIdx = 0
            while rIdx < indexedRules.size && !matched do
              val (rule, idx) = indexedRules(rIdx)
              rule match
                case GrammarRule.LinePrefix(prefix, token) =>
                  if text.startsWith(prefix.value, pos) then
                    addCharSpan(out, mode, c2c, CharBounds.parse(pos, limit), token)
                    pos = limit
                    matched = true
                case GrammarRule.Delimited(open, close, esc, scope, token) =>
                  if text.startsWith(open.value, pos) then
                    val startPos = pos
                    pos += open.value.length
                    scanDelimitedClose(RuleIndex(idx), close, esc, scope, token, startPos)
                    matched = true
                case GrammarRule.KeywordSet(words, token, sensitivity) =>
                  val atBoundary = pos == 0 || !isWordChar(text.charAt(pos - 1))
                  if atBoundary && isWordChar(text.charAt(pos)) then
                    var end = pos + 1
                    while end < limit && isWordChar(text.charAt(end)) do end += 1
                    val word = text.substring(pos, end)
                    val hit = sensitivity match
                      case CaseSensitivity.Sensitive => words.exists(_.value == word)
                      case CaseSensitivity.Insensitive =>
                        words.exists(_.value.equalsIgnoreCase(word))
                    if hit then
                      addCharSpan(out, mode, c2c, CharBounds.parse(pos, end), token)
                      pos = end
                      matched = true
                case GrammarRule.Pattern(checked, token) =>
                  val slice = text.subSequence(pos, limit)
                  checked.compiled.findPrefixMatchOf(slice) match
                    case Some(m) if m.end > 0 =>
                      val endPos = pos + m.end
                      addCharSpan(out, mode, c2c, CharBounds.parse(pos, endPos), token)
                      pos = endPos
                      matched = true
                    case _ => ()
              end match
              rIdx += 1
            end while
            if !matched then pos += 1
      end while

      val hl = mode match
        case ScanMode.StateOnly => HighlightedLine.empty
        case ScanMode.EmitSpans =>
          HighlightedLine.fromSpans(
            out.result(),
            ClusterOffset.parse(line.clusters.size).getOrElse(ClusterOffset.zero)
          )
      (hl, state)
    end scanLine

    def highlightActive(
        lines: Vector[PrintableCells],
        visible: LineRange
    ): Option[Vector[HighlightedLine]] =
      val clamped = LineRange.clamp(visible.start, visible.end, LineCount.of(lines))
      if clamped.isEmpty then Some(Vector.empty)
      else
        var state: GrammarState = GrammarState.Normal
        var i = 0
        while i < clamped.start.index do
          state = scanLine(lines(i), state, ScanMode.StateOnly)._2
          i += 1
        val out = Vector.newBuilder[HighlightedLine]
        while i < clamped.end.index do
          val (hl, nextState) = scanLine(lines(i), state, ScanMode.EmitSpans)
          out += hl
          state = nextState
          i += 1
        Some(out.result())
    end highlightActive
  end fromGrammar
end GrammarHighlighter

// ============================================================================
// Strategy 3: Semantic Token Overlay Provider
// ============================================================================

/** Externally computed semantic token span for a specific line (e.g. from LSP or compiler pass). */
final case class SemanticSpan(line: LineIndex, span: TokenSpan)

/** Strategy 3: Pure external semantic token highlighter composable over Lexical, Grammar, or
  * Tree-sitter base highlighters via `SyntaxHighlighter.compose`.
  */
object SemanticHighlighter:
  def apply(lang: LanguageId, spans: Vector[SemanticSpan]): SyntaxHighlighter =
    val byLine: Map[LineIndex, Vector[TokenSpan]] =
      spans.groupBy(_.line).view.mapValues(_.map(_.span)).toMap
    new SyntaxHighlighter:
      val id: HighlighterId =
        HighlighterId
          .parse(s"semantic:${lang.value}")
          .getOrElse(HighlighterId.parse("semantic").get)
      val language: LanguageId = lang
      def highlightActive(
          lines: Vector[PrintableCells],
          visible: LineRange
      ): Option[Vector[HighlightedLine]] =
        val clamped = LineRange.clamp(visible.start, visible.end, LineCount.of(lines))
        if clamped.isEmpty then Some(Vector.empty)
        else
          val out = Vector.tabulate(clamped.size) { rel =>
            val idx = LineIndex.parse(clamped.start.index + rel).getOrElse(LineIndex.zero)
            byLine.get(idx) match
              case None => HighlightedLine.empty
              case Some(lineSpans) =>
                val len =
                  ClusterOffset.parse(lines(idx.index).clusters.size).getOrElse(ClusterOffset.zero)
                HighlightedLine.fromSpans(lineSpans, len)
          }
          Some(out)
      end highlightActive
    end new
  end apply
end SemanticHighlighter
