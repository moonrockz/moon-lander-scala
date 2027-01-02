package moonrockz.lander.tui.app

import moonrockz.lander.tui.*

/** Whether a golden frame records display text alone or display text plus per-cell styles. */
enum GoldenMode:
  case PlainText, Styled

  def wireTag: String = this match
    case PlainText => "plain"
    case Styled => "styled"

/** Lowercase, cross-platform, Windows-safe golden baseline identifier (no separators, traversal,
  * uppercase collisions, leading/trailing dots, or Windows reserved device names).
  */
opaque type GoldenName = String

object GoldenName:
  val maxLength: Int = 128

  private val reservedWindowsStems: Set[String] = Set(
    "con",
    "prn",
    "aux",
    "nul",
    "com1",
    "com2",
    "com3",
    "com4",
    "com5",
    "com6",
    "com7",
    "com8",
    "com9",
    "lpt1",
    "lpt2",
    "lpt3",
    "lpt4",
    "lpt5",
    "lpt6",
    "lpt7",
    "lpt8",
    "lpt9"
  )

  private def isLowerAlphaNum(c: Char): Boolean =
    (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')

  private def isBodyChar(c: Char): Boolean =
    isLowerAlphaNum(c) || c == '.' || c == '_' || c == '-'

  def parse(raw: String): Option[GoldenName] =
    if raw.isEmpty || raw.length > maxLength then None
    else if !isLowerAlphaNum(raw.head) || !isLowerAlphaNum(raw.last) then None
    else if !raw.forall(isBodyChar) then None
    else if raw.contains("..") then None
    else
      val dot = raw.indexOf('.')
      val stem = if dot < 0 then raw else raw.substring(0, dot)
      Option.when(!reservedWindowsStems.contains(stem))(raw)

  given Ordering[GoldenName] = Ordering.String

  extension (name: GoldenName) def value: String = name
end GoldenName

/** Non-empty sanitized theme label stored in optional golden `theme:` header lines. */
opaque type ThemeTag = String

object ThemeTag:
  val maxLength: Int = 64

  private def isAlphaNum(c: Char): Boolean =
    (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')

  private def isBodyChar(c: Char): Boolean =
    isAlphaNum(c) || c == '.' || c == '_' || c == '-'

  def parse(raw: String): Option[ThemeTag] =
    Option.when(
      raw.nonEmpty && raw.length <= maxLength && isAlphaNum(raw.head) && raw.forall(isBodyChar)
    )(raw)

  given Ordering[ThemeTag] = Ordering.String

  extension (tag: ThemeTag) def value: String = tag
end ThemeTag

/** 1-based source file line number (`>= 1`), distinct from 0-based frame `Rows`. */
opaque type LineNumber = Int

object LineNumber:
  val first: LineNumber = 1

  def parse(value: Int): Option[LineNumber] =
    Option.when(value >= 1)(value)

  given Ordering[LineNumber] = Ordering.Int

  extension (line: LineNumber)
    def value: Int = line
    def advance(offset: Int): LineNumber =
      val sum = line.toLong + offset.toLong.max(0L)
      sum.min(Int.MaxValue.toLong).toInt

/** Non-negative UTF-16 character count (`>= 0`). */
opaque type CharCount = Int

object CharCount:
  val zero: CharCount = 0

  def parse(value: Int): Option[CharCount] =
    Option.when(value >= 0)(value)

  given Ordering[CharCount] = Ordering.Int

  extension (count: CharCount) def value: Int = count

/** Strictly positive golden wire character-length ceiling (`>= 1`), distinct from `CharCount`. */
opaque type GoldenCharLimit = Int

object GoldenCharLimit:
  def parse(value: Int): Option[GoldenCharLimit] =
    Option.when(value >= 1)(value)

  given Ordering[GoldenCharLimit] = Ordering.Int

  extension (limit: GoldenCharLimit) def value: Int = limit

/** Strictly positive golden style palette ceiling (`>= 1`). */
opaque type PaletteLimit = Int

object PaletteLimit:
  def parse(value: Int): Option[PaletteLimit] =
    Option.when(value >= 1)(value)

  given Ordering[PaletteLimit] = Ordering.Int

  extension (limit: PaletteLimit) def value: Int = limit

/** Non-negative accumulated RLE column sum (`>= 0L`). */
opaque type ColumnSum = Long

object ColumnSum:
  val zero: ColumnSum = 0L

  def parse(value: Long): Option[ColumnSum] =
    Option.when(value >= 0L)(value)

  given Ordering[ColumnSum] = Ordering.Long

  extension (sum: ColumnSum) def value: Long = sum

/** Canonical encoded `# moon-lander-tui-golden v1` LF wire text (never interchangeable with plain
  * display strings).
  */
opaque type GoldenDocument = String

object GoldenDocument:
  private[app] def fromEncoded(raw: String): GoldenDocument = raw

  extension (doc: GoldenDocument)
    /** Extract canonical UTF-8 LF wire text at a persistence or diagnostic boundary. */
    def raw: String = doc
    def lineCount: Int =
      if doc.isEmpty then 0
      else
        val trimmed = if doc.endsWith("\n") then doc.substring(0, doc.length - 1) else doc
        if trimmed.isEmpty then 0 else trimmed.count(_ == '\n') + 1

/** Sanitized expected display row carried inside `GoldenRowDiff` (unswappable with `ActualRow`). */
opaque type ExpectedRow = PrintableCells

object ExpectedRow:
  def fromCells(cells: PrintableCells): ExpectedRow = cells
  def sanitize(raw: String): ExpectedRow = PrintableCells.sanitize(raw)

  extension (row: ExpectedRow)
    def cells: PrintableCells = row
    def text: String = row.value

/** Sanitized actual display row carried inside `GoldenRowDiff` (unswappable with `ExpectedRow`). */
opaque type ActualRow = PrintableCells

object ActualRow:
  def fromCells(cells: PrintableCells): ActualRow = cells
  def sanitize(raw: String): ActualRow = PrintableCells.sanitize(raw)

  extension (row: ActualRow)
    def cells: PrintableCells = row
    def text: String = row.value

/** Typed encode, decode, and construction errors for canonical `# moon-lander-tui-golden v1`
  * artifacts.
  */
enum GoldenError:
  case EmptyInput
  case InputTooLarge(actual: CharCount, max: GoldenCharLimit)
  case InvalidHeader(line: LineNumber)
  case UnsupportedVersion(found: String)
  case InvalidViewport(detail: String)
  case ViewportLimitExceeded(size: Viewport)
  case InvalidMode(found: String)
  case InvalidThemeTag(found: String)
  case UnknownHeaderKey(key: String, line: LineNumber)
  case RowCountMismatch(expected: Rows, actual: Rows)
  case InvalidTextRow(row: Rows, detail: String)
  case RowWidthMismatch(row: Rows, expected: Columns, actual: Columns)
  case PaletteLimitExceeded(max: PaletteLimit)
  case InvalidStyleLegend(line: LineNumber, detail: String)
  case InvalidStyleRow(row: Rows, detail: String)
  case StyleWidthMismatch(row: Rows, expected: Columns, actual: ColumnSum)
  case WideStyleSplit(row: Rows, column: Columns)
  case UnexpectedTrailingContent(line: LineNumber)
end GoldenError

/** Normalized, invariant-checked golden frame storing exact display-column `CellRow`s. */
final class GoldenFrame private (
    val viewport: Viewport,
    val mode: GoldenMode,
    val rows: Vector[CellRow],
    val themeTag: Option[ThemeTag]
):
  override def equals(other: Any): Boolean = other match
    case that: GoldenFrame =>
      viewport == that.viewport &&
      mode == that.mode &&
      rows == that.rows &&
      themeTag == that.themeTag
    case _ => false

  override def hashCode(): Int =
    (viewport, mode, rows, themeTag).hashCode()

  override def toString: String =
    s"GoldenFrame(${viewport.columns.count}x${viewport.rows.count}, $mode, theme=${themeTag.map(_.value).getOrElse("-")})"
end GoldenFrame

object GoldenFrame:
  private def normalizeRow(row: CellRow, mode: GoldenMode): Either[Columns, CellRow] =
    val cells = row.cells
    val out = Vector.newBuilder[CellEntry]
    var i = 0
    while i < cells.size do
      cells(i) match
        case CellEntry.Glyph(g, st) =>
          val normStyle = mode match
            case GoldenMode.PlainText => Style.default
            case GoldenMode.Styled => CellStyle.of(st).toStyle
          if g.width.count == 2 then
            if i + 1 >= cells.size then return Left(Columns(i))
            cells(i + 1) match
              case CellEntry.Continuation(cst) =>
                if mode == GoldenMode.Styled && CellStyle.of(cst) != CellStyle.of(st) then
                  return Left(Columns(i))
                out += CellEntry.Glyph(g, normStyle)
                out += CellEntry.Continuation(normStyle)
                i += 2
              case _ =>
                return Left(Columns(i))
          else
            out += CellEntry.Glyph(g, normStyle)
            i += 1
        case CellEntry.Continuation(_) =>
          return Left(Columns(i))
    end while
    Right(CellRow.fromCells(out.result()))
  end normalizeRow

  /** Capture a `Snapshot` into a canonical `GoldenFrame` with normalized cell styles. */
  def capture(
      snapshot: Snapshot,
      mode: GoldenMode = GoldenMode.PlainText,
      themeTag: Option[ThemeTag] = None
  ): GoldenFrame =
    val cols = snapshot.size.columns
    val h = snapshot.size.rows.count
    val rows = Vector.tabulate(h) { r =>
      val raw = snapshot.frame.lines.lift(r).fold(CellRow.blank(cols))(CellRow.fromLine(_, cols))
      normalizeRow(raw, mode).getOrElse(CellRow.blank(cols))
    }
    new GoldenFrame(snapshot.size, mode, rows, themeTag)

  /** Construct a checked `GoldenFrame` from explicit `CellRow`s, rejecting geometry or wide-glyph
    * style mismatches.
    */
  def fromRows(
      viewport: Viewport,
      mode: GoldenMode,
      rows: Vector[CellRow],
      themeTag: Option[ThemeTag] = None
  ): Either[GoldenError, GoldenFrame] =
    if rows.size != viewport.rows.count then
      Left(GoldenError.RowCountMismatch(viewport.rows, Rows(rows.size)))
    else
      val normalized = Vector.newBuilder[CellRow]
      var r = 0
      while r < rows.size do
        val row = rows(r)
        if row.width != viewport.columns then
          return Left(GoldenError.RowWidthMismatch(Rows(r), viewport.columns, row.width))
        normalizeRow(row, mode) match
          case Left(col) => return Left(GoldenError.WideStyleSplit(Rows(r), col))
          case Right(nr) => normalized += nr
        r += 1
      Right(new GoldenFrame(viewport, mode, normalized.result(), themeTag))
  end fromRows
end GoldenFrame

/** Versioned, pure cross-platform UTF-8 LF codec for `# moon-lander-tui-golden v1`. */
object GoldenCodec:
  val headerPrefix: String = "# moon-lander-tui-golden "
  val currentVersion: String = "v1"
  val textMarker: String = "--- text ---"
  val stylesMarker: String = "--- styles ---"

  val maxInputChars: GoldenCharLimit = GoldenCharLimit.parse(2 * 1024 * 1024).get
  val maxColumns: Columns = Columns(512)
  val maxRows: Rows = Rows(512)
  val maxPaletteEntries: PaletteLimit = PaletteLimit.parse(4096).get

  private enum StyleSpecError:
    case EmptySpec
    case ConsecutiveSpaces
    case DefaultCombined
    case DuplicateForeground
    case DuplicateBackground
    case InvalidForeground(raw: String)
    case InvalidBackground(raw: String)
    case DuplicateAttribute(token: String)
    case UnknownToken(token: String)

    def describe: String = this match
      case EmptySpec => "empty style specification"
      case ConsecutiveSpaces => "consecutive spaces in style specification"
      case DefaultCombined => "'default' cannot be combined with other tokens"
      case DuplicateForeground => "duplicate fg token"
      case DuplicateBackground => "duplicate bg token"
      case InvalidForeground(raw) => s"invalid fg color '$raw'"
      case InvalidBackground(raw) => s"invalid bg color '$raw'"
      case DuplicateAttribute(tok) => s"duplicate attribute '$tok'"
      case UnknownToken(tok) => s"unknown style token '$tok'"
  end StyleSpecError

  private val namedInkEncode: Map[Ink, String] = Map(
    Ink.Black -> "black",
    Ink.Red -> "red",
    Ink.Green -> "green",
    Ink.Yellow -> "yellow",
    Ink.Blue -> "blue",
    Ink.Magenta -> "magenta",
    Ink.Cyan -> "cyan",
    Ink.White -> "white"
  )

  private val namedInkDecode: Map[String, Ink] = namedInkEncode.map(_.swap)

  private val attrEncode: Vector[(Attribute, String)] = Vector(
    Attribute.Bold -> "bold",
    Attribute.Dim -> "dim",
    Attribute.Italic -> "italic",
    Attribute.Underline -> "underline",
    Attribute.Reverse -> "reverse",
    Attribute.Strike -> "strike"
  )

  private val attrDecode: Map[String, Attribute] = attrEncode.map(_.swap).toMap

  private val hexDigits: String = "0123456789abcdef"

  private def encodeRgb(rgb: Rgb24): String =
    val r = rgb.red
    val g = rgb.green
    val b = rgb.blue
    val chars = Array(
      '#',
      hexDigits.charAt((r >> 4) & 0xf),
      hexDigits.charAt(r & 0xf),
      hexDigits.charAt((g >> 4) & 0xf),
      hexDigits.charAt(g & 0xf),
      hexDigits.charAt((b >> 4) & 0xf),
      hexDigits.charAt(b & 0xf)
    )
    new String(chars)

  private def encodeInk(ink: Ink): String = ink match
    case Ink.Rgb(rgb) => encodeRgb(rgb)
    case named => namedInkEncode.getOrElse(named, "white")

  private def decodeInk(token: String): Option[Ink] =
    if token.startsWith("#") then Rgb24.parse(token).toOption.map(Ink.Rgb.apply)
    else namedInkDecode.get(token)

  private[app] def encodeCellStyle(style: CellStyle): String =
    if style.isDefault then "default"
    else
      val parts = Vector.newBuilder[String]
      style.foreground.foreach(fg => parts += s"fg=${encodeInk(fg)}")
      style.background.foreach(bg => parts += s"bg=${encodeInk(bg)}")
      attrEncode.foreach { (attr, label) =>
        if style.attributes.contains(attr) then parts += label
      }
      parts.result().mkString(" ")

  private def decodeCellStyle(spec: String): Either[StyleSpecError, CellStyle] =
    val trimmed = spec.trim
    if trimmed.isEmpty then Left(StyleSpecError.EmptySpec)
    else if trimmed == "default" then Right(CellStyle.default)
    else
      val tokens = trimmed.split(" ", -1)
      var fg: Option[Ink] = None
      var bg: Option[Ink] = None
      val attrs = Set.newBuilder[Attribute]
      var seenAttrs = Set.empty[Attribute]
      var i = 0
      while i < tokens.length do
        val tok = tokens(i)
        if tok.isEmpty then return Left(StyleSpecError.ConsecutiveSpaces)
        else if tok == "default" then return Left(StyleSpecError.DefaultCombined)
        else if tok.startsWith("fg=") then
          if fg.isDefined then return Left(StyleSpecError.DuplicateForeground)
          decodeInk(tok.substring(3)) match
            case Some(ink) => fg = Some(ink)
            case None => return Left(StyleSpecError.InvalidForeground(tok.substring(3)))
        else if tok.startsWith("bg=") then
          if bg.isDefined then return Left(StyleSpecError.DuplicateBackground)
          decodeInk(tok.substring(3)) match
            case Some(ink) => bg = Some(ink)
            case None => return Left(StyleSpecError.InvalidBackground(tok.substring(3)))
        else
          attrDecode.get(tok) match
            case Some(attr) =>
              if seenAttrs.contains(attr) then return Left(StyleSpecError.DuplicateAttribute(tok))
              seenAttrs += attr
              attrs += attr
            case None => return Left(StyleSpecError.UnknownToken(tok))
        end if
        i += 1
      end while
      Right(CellStyle(fg, bg, attrs.result()))
    end if
  end decodeCellStyle

  private def parseNonNegInt(raw: String): Option[Int] =
    if raw.isEmpty || raw.length > 10 then None
    else
      var acc = 0L
      var i = 0
      while i < raw.length do
        val c = raw.charAt(i)
        if c < '0' || c > '9' then return None
        acc = acc * 10L + (c - '0')
        if acc > Int.MaxValue.toLong then return None
        i += 1
      Some(acc.toInt)

  private def parseNonNegLong(raw: String): Option[Long] =
    if raw.isEmpty || raw.length > 19 then None
    else
      var acc = 0L
      var i = 0
      while i < raw.length do
        val c = raw.charAt(i)
        if c < '0' || c > '9' then return None
        val digit = (c - '0').toLong
        if acc > (Long.MaxValue - digit) / 10L then return None
        acc = acc * 10L + digit
        i += 1
      Some(acc)

  /** Encode `frame` into deterministic UTF-8 LF `# moon-lander-tui-golden v1` text, enforcing
    * viewport (`512x512`), palette (`4096`), and character-size (`2 MiB`) limits so every returned
    * `GoldenDocument` round-trips losslessly through `decode`.
    */
  def encode(frame: GoldenFrame): Either[GoldenError, GoldenDocument] =
    if frame.viewport.columns.count > maxColumns.count || frame.viewport.rows.count > maxRows.count
    then Left(GoldenError.ViewportLimitExceeded(frame.viewport))
    else
      val sb = new StringBuilder
      sb.append(headerPrefix).append(currentVersion).append('\n')
      sb.append("viewport: ")
        .append(frame.viewport.columns.count)
        .append('x')
        .append(frame.viewport.rows.count)
        .append('\n')
      sb.append("mode: ").append(frame.mode.wireTag).append('\n')
      frame.themeTag.foreach(t => sb.append("theme: ").append(t.value).append('\n'))
      sb.append(textMarker).append('\n')
      frame.rows.foreach { row =>
        sb.append('|').append(row.text).append("|\n")
      }
      frame.mode match
        case GoldenMode.PlainText => ()
        case GoldenMode.Styled =>
          val paletteIndex = scala.collection.mutable.HashMap.empty[CellStyle, Int]
          val paletteOrder = Vector.newBuilder[CellStyle]
          def intern(st: CellStyle): Either[GoldenError, Int] =
            paletteIndex.get(st) match
              case Some(existing) => Right(existing)
              case None =>
                val id = paletteIndex.size
                if id >= maxPaletteEntries.value then
                  Left(GoldenError.PaletteLimitExceeded(maxPaletteEntries))
                else
                  paletteIndex.put(st, id)
                  paletteOrder += st
                  Right(id)
          val encodedRows = Vector.newBuilder[String]
          var rIdx = 0
          while rIdx < frame.rows.size do
            val cells = frame.rows(rIdx).cells
            if cells.isEmpty then encodedRows += s"r$rIdx:"
            else
              val runs = Vector.newBuilder[String]
              var i = 0
              while i < cells.size do
                val firstId = intern(CellStyle.of(cells(i).style)) match
                  case Left(err) => return Left(err)
                  case Right(id) => id
                var count = 1
                i += 1
                var cont = true
                while i < cells.size && cont do
                  val nextId = intern(CellStyle.of(cells(i).style)) match
                    case Left(err) => return Left(err)
                    case Right(id) => id
                  if nextId == firstId then
                    count += 1
                    i += 1
                  else cont = false
                runs += s"s$firstId*$count"
              end while
              encodedRows += s"r$rIdx: ${runs.result().mkString(" ")}"
            end if
            rIdx += 1
          end while
          sb.append(stylesMarker).append('\n')
          paletteOrder.result().zipWithIndex.foreach { (st, idx) =>
            sb.append('s').append(idx).append(": ").append(encodeCellStyle(st)).append('\n')
          }
          encodedRows.result().foreach(line => sb.append(line).append('\n'))
      end match
      val out = sb.toString
      if out.length > maxInputChars.value then
        Left(
          GoldenError.InputTooLarge(
            CharCount.parse(out.length).getOrElse(CharCount.zero),
            maxInputChars
          )
        )
      else Right(GoldenDocument.fromEncoded(out))
  end encode

  /** Decode a previously encoded `GoldenDocument`. */
  @scala.annotation.targetName("decodeDocument")
  def decode(doc: GoldenDocument): Either[GoldenError, GoldenFrame] =
    decode(doc.raw)

  /** Decode untrusted `# moon-lander-tui-golden v1` text (CRLF-tolerant) into a checked
    * `GoldenFrame`.
    */
  def decode(raw: String): Either[GoldenError, GoldenFrame] =
    if raw.isEmpty then Left(GoldenError.EmptyInput)
    else if raw.length > maxInputChars.value then
      Left(
        GoldenError.InputTooLarge(
          CharCount.parse(raw.length).getOrElse(CharCount.zero),
          maxInputChars
        )
      )
    else
      val lf = raw.replace("\r\n", "\n")
      val trimmedEnd = if lf.endsWith("\n") then lf.substring(0, lf.length - 1) else lf
      val lines = trimmedEnd.split("\n", -1).toVector
      if lines.isEmpty then Left(GoldenError.EmptyInput)
      else
        val first = lines(0)
        if !first.startsWith(headerPrefix) then Left(GoldenError.InvalidHeader(LineNumber.first))
        else
          val ver = first.substring(headerPrefix.length)
          if ver != currentVersion then Left(GoldenError.UnsupportedVersion(ver))
          else
            var viewportOpt: Option[Viewport] = None
            var modeOpt: Option[GoldenMode] = None
            var themeOpt: Option[ThemeTag] = None
            var idx = 1
            var foundTextMarker = false
            while idx < lines.size && !foundTextMarker do
              val line = lines(idx)
              val lineNo = LineNumber.first.advance(idx)
              if line == textMarker then foundTextMarker = true
              else
                val colon = line.indexOf(':')
                if colon <= 0 then return Left(GoldenError.InvalidHeader(lineNo))
                val key = line.substring(0, colon)
                val rawVal = line.substring(colon + 1)
                if !rawVal.startsWith(" ") then return Left(GoldenError.InvalidHeader(lineNo))
                val value = rawVal.substring(1)
                key match
                  case "viewport" =>
                    if viewportOpt.isDefined then
                      return Left(GoldenError.UnknownHeaderKey(key, lineNo))
                    val xPos = value.indexOf('x')
                    if xPos <= 0 || xPos >= value.length - 1 then
                      return Left(GoldenError.InvalidViewport(s"expected WxH, found '$value'"))
                    val wOpt = parseNonNegInt(value.substring(0, xPos))
                    val hOpt = parseNonNegInt(value.substring(xPos + 1))
                    (wOpt, hOpt) match
                      case (Some(w), Some(h)) =>
                        val vp = Viewport(Columns(w), Rows(h))
                        if w > maxColumns.count || h > maxRows.count then
                          return Left(GoldenError.ViewportLimitExceeded(vp))
                        viewportOpt = Some(vp)
                      case _ =>
                        return Left(GoldenError.InvalidViewport(s"invalid dimensions '$value'"))
                  case "mode" =>
                    if modeOpt.isDefined then return Left(GoldenError.UnknownHeaderKey(key, lineNo))
                    value match
                      case "plain" => modeOpt = Some(GoldenMode.PlainText)
                      case "styled" => modeOpt = Some(GoldenMode.Styled)
                      case other => return Left(GoldenError.InvalidMode(other))
                  case "theme" =>
                    if themeOpt.isDefined then
                      return Left(GoldenError.UnknownHeaderKey(key, lineNo))
                    ThemeTag.parse(value) match
                      case Some(tag) => themeOpt = Some(tag)
                      case None => return Left(GoldenError.InvalidThemeTag(value))
                  case other =>
                    return Left(GoldenError.UnknownHeaderKey(other, lineNo))
                end match
              end if
              idx += 1
            end while

            if !foundTextMarker then
              Left(GoldenError.InvalidHeader(LineNumber.first.advance((lines.size - 1).max(0))))
            else
              (viewportOpt, modeOpt) match
                case (Some(vp), Some(mode)) =>
                  decodeBody(lines.drop(idx), LineNumber.first.advance(idx), vp, mode, themeOpt)
                case _ =>
                  Left(GoldenError.InvalidHeader(LineNumber.first.advance((idx - 1).max(0))))
          end if
        end if
      end if
  end decode

  private def decodeBody(
      bodyLines: Vector[String],
      bodyStartLine: LineNumber,
      vp: Viewport,
      mode: GoldenMode,
      themeTag: Option[ThemeTag]
  ): Either[GoldenError, GoldenFrame] =
    val h = vp.rows.count
    val w = vp.columns.count

    mode match
      case GoldenMode.PlainText =>
        if bodyLines.size < h then
          return Left(GoldenError.RowCountMismatch(Rows(h), Rows(bodyLines.size)))
      case GoldenMode.Styled =>
        val marker = bodyLines.indexOf(stylesMarker)
        val textCount = if marker < 0 then bodyLines.size else marker
        if textCount != h then return Left(GoldenError.RowCountMismatch(Rows(h), Rows(textCount)))

    // Parse and validate every text row (including exact '|' delimiters in both modes)
    val parsedTextRows = Vector.newBuilder[PrintableCells]
    var r = 0
    while r < h do
      val rawLine = bodyLines(r)
      if rawLine.length < 2 || rawLine.head != '|' || rawLine.last != '|' then
        return Left(GoldenError.InvalidTextRow(Rows(r), "missing '|' frame delimiters"))
      val inner = rawLine.substring(1, rawLine.length - 1)
      val sanitized = PrintableCells.sanitize(inner)
      if sanitized.value != inner then
        return Left(
          GoldenError.InvalidTextRow(
            Rows(r),
            "contains disallowed control, escape, bidi, or surrogate characters"
          )
        )
      if sanitized.width != vp.columns then
        return Left(GoldenError.RowWidthMismatch(Rows(r), vp.columns, sanitized.width))
      parsedTextRows += sanitized
      r += 1
    end while
    val textRows = parsedTextRows.result()

    mode match
      case GoldenMode.PlainText =>
        val trailing = bodyLines.drop(h)
        if trailing.nonEmpty then
          if trailing.forall(l => l.length >= 2 && l.head == '|' && l.last == '|') then
            Left(GoldenError.RowCountMismatch(Rows(h), Rows(bodyLines.size)))
          else Left(GoldenError.UnexpectedTrailingContent(bodyStartLine.advance(h)))
        else
          val cellRows =
            textRows.map(
              buildRow(_, None, vp.columns, Rows(0)).getOrElse(CellRow.blank(vp.columns))
            )
          GoldenFrame.fromRows(vp, GoldenMode.PlainText, cellRows, themeTag)
      case GoldenMode.Styled =>
        if h >= bodyLines.size || bodyLines(h) != stylesMarker then
          return Left(
            GoldenError.InvalidStyleLegend(
              bodyStartLine.advance(h.min((bodyLines.size - 1).max(0))),
              s"expected '$stylesMarker'"
            )
          )
        var pos = h + 1
        val paletteBuf = Vector.newBuilder[CellStyle]
        var paletteCount = 0
        var readingPalette = true
        while pos < bodyLines.size && readingPalette do
          val line = bodyLines(pos)
          val lineNo = bodyStartLine.advance(pos)
          if line.startsWith("s") then
            val colon = line.indexOf(':')
            if colon <= 1 then
              return Left(GoldenError.InvalidStyleLegend(lineNo, "malformed palette entry"))
            val idStr = line.substring(1, colon)
            parseNonNegInt(idStr) match
              case Some(id) if id == paletteCount =>
                if paletteCount >= maxPaletteEntries.value then
                  return Left(GoldenError.PaletteLimitExceeded(maxPaletteEntries))
                val specRaw = line.substring(colon + 1)
                if !specRaw.startsWith(" ") then
                  return Left(GoldenError.InvalidStyleLegend(lineNo, "expected space after ':'"))
                decodeCellStyle(specRaw.substring(1)) match
                  case Left(err) =>
                    return Left(GoldenError.InvalidStyleLegend(lineNo, err.describe))
                  case Right(st) =>
                    paletteBuf += st
                    paletteCount += 1
                    pos += 1
              case _ =>
                return Left(
                  GoldenError.InvalidStyleLegend(lineNo, s"expected palette entry s$paletteCount")
                )
            end match
          else readingPalette = false
          end if
        end while
        val palette = paletteBuf.result()

        val builtRows = Vector.newBuilder[CellRow]
        var sr = 0
        while sr < h do
          if pos >= bodyLines.size then return Left(GoldenError.RowCountMismatch(Rows(h), Rows(sr)))
          val line = bodyLines(pos)
          val prefix = s"r$sr:"
          if !line.startsWith(prefix) then
            return Left(GoldenError.InvalidStyleRow(Rows(sr), s"expected prefix '$prefix'"))
          val rest = line.substring(prefix.length)
          val rowStyles = Vector.newBuilder[CellStyle]
          var colSum = 0L
          if w == 0 then
            if rest.nonEmpty then
              val sum = ColumnSum.parse(rest.length.toLong).getOrElse(ColumnSum.zero)
              return Left(GoldenError.StyleWidthMismatch(Rows(sr), Columns(0), sum))
          else
            if !rest.startsWith(" ") || rest.length <= 1 then
              return Left(GoldenError.InvalidStyleRow(Rows(sr), "expected style runs"))
            val tokens = rest.substring(1).split(" ", -1)
            var ti = 0
            while ti < tokens.length do
              val tok = tokens(ti)
              val star = tok.indexOf('*')
              if !tok.startsWith("s") || star <= 1 || star >= tok.length - 1 then
                return Left(GoldenError.InvalidStyleRow(Rows(sr), s"malformed run '$tok'"))
              val sidOpt = parseNonNegInt(tok.substring(1, star))
              val cntOpt = parseNonNegLong(tok.substring(star + 1))
              (sidOpt, cntOpt) match
                case (Some(sid), Some(cnt)) if sid < palette.size && cnt >= 1L =>
                  val nextSum =
                    if Long.MaxValue - colSum < cnt then Long.MaxValue else colSum + cnt
                  if nextSum > w.toLong then
                    val sum = ColumnSum.parse(nextSum).getOrElse(ColumnSum.zero)
                    return Left(GoldenError.StyleWidthMismatch(Rows(sr), vp.columns, sum))
                  val st = palette(sid)
                  var k = 0
                  val n = cnt.toInt
                  while k < n do
                    rowStyles += st
                    k += 1
                  colSum = nextSum
                case (Some(sid), _) if sid >= palette.size =>
                  return Left(GoldenError.InvalidStyleRow(Rows(sr), s"unknown style s$sid"))
                case _ =>
                  return Left(GoldenError.InvalidStyleRow(Rows(sr), s"invalid run '$tok'"))
              end match
              ti += 1
            end while
            if colSum != w.toLong then
              val sum = ColumnSum.parse(colSum).getOrElse(ColumnSum.zero)
              return Left(GoldenError.StyleWidthMismatch(Rows(sr), vp.columns, sum))
          end if
          buildRow(textRows(sr), Some(rowStyles.result()), vp.columns, Rows(sr)) match
            case Left(err) => return Left(err)
            case Right(cellRow) => builtRows += cellRow
          pos += 1
          sr += 1
        end while

        if pos < bodyLines.size then
          Left(GoldenError.UnexpectedTrailingContent(bodyStartLine.advance(pos)))
        else GoldenFrame.fromRows(vp, GoldenMode.Styled, builtRows.result(), themeTag)
    end match
  end decodeBody

  private def buildRow(
      text: PrintableCells,
      styled: Option[Vector[CellStyle]],
      width: Columns,
      rowIdx: Rows
  ): Either[GoldenError, CellRow] =
    val cells = Vector.newBuilder[CellEntry]
    var col = 0
    val clusters = text.clusters
    var i = 0
    while i < clusters.size do
      val g = clusters(i)
      val gw = g.width.count
      val st = styled match
        case None => Style.default
        case Some(colStyles) =>
          val leadStyle = colStyles(col)
          if gw == 2 && (col + 1 >= width.count || colStyles(col + 1) != leadStyle) then
            return Left(GoldenError.WideStyleSplit(rowIdx, Columns(col)))
          leadStyle.toStyle
      cells += CellEntry.Glyph(g, st)
      if gw == 2 then cells += CellEntry.Continuation(st)
      col += gw
      i += 1
    Right(CellRow.fromCells(cells.result()))
  end buildRow
end GoldenCodec

/** Single display-column style difference recorded by `Golden.compare`. */
final case class StyleCellDiff(column: Columns, expected: CellStyle, actual: CellStyle)

/** Per-row visual mismatch with sanitized, unswappable expected/actual rows, display-width-aligned
  * `firstDiffColumn`, and style deltas.
  */
final case class GoldenRowDiff(
    row: Rows,
    expected: ExpectedRow,
    actual: ActualRow,
    firstDiffColumn: Columns,
    styleDiffs: Vector[StyleCellDiff]
)

/** Structured outcome of comparing two `GoldenFrame`s. */
enum GoldenVerdict:
  case Match
  case ViewportMismatch(expected: Viewport, actual: Viewport)
  case ModeMismatch(expected: GoldenMode, actual: GoldenMode)
  case Diff(rows: Vector[GoldenRowDiff])

  def isMatch: Boolean = this == Match

  /** Render a human-readable, escape-free, display-width-aligned diagnostic diff safe for test
    * failures.
    */
  def render: String = this match
    case Match => "Golden match"
    case ViewportMismatch(exp, act) =>
      s"Golden viewport mismatch: expected ${exp.columns.count}x${exp.rows.count}, actual ${act.columns.count}x${act.rows.count}"
    case ModeMismatch(exp, act) =>
      s"Golden mode mismatch: expected ${exp.wireTag}, actual ${act.wireTag}"
    case Diff(rows) =>
      val blocks = rows.map { d =>
        val caret = " " * (7 + d.firstDiffColumn.count) + "^"
        val base = Vector(
          s"row ${d.row.count} (first diff col ${d.firstDiffColumn.count}):",
          s"  exp |${d.expected.text}|",
          s"  act |${d.actual.text}|",
          caret
        )
        if d.styleDiffs.isEmpty then base.mkString("\n")
        else
          val shown = d.styleDiffs.take(8).map { sd =>
            s"col ${sd.column.count}: [${GoldenCodec.encodeCellStyle(sd.expected)}] -> [${GoldenCodec.encodeCellStyle(sd.actual)}]"
          }
          val extra =
            if d.styleDiffs.size > 8 then Vector(s"... (+${d.styleDiffs.size - 8} more)")
            else Vector.empty
          (base :+ s"  style: ${(shown ++ extra).mkString("; ")}").mkString("\n")
      }
      (s"Golden diff (${rows.size} differing row(s)):" +: blocks).mkString("\n")
end GoldenVerdict

/** Pure cross-compiled golden frame comparison engine. */
object Golden:
  private def sameGlyph(a: CellEntry, b: CellEntry): Boolean = (a, b) match
    case (CellEntry.Glyph(ga, _), CellEntry.Glyph(gb, _)) => ga == gb
    case (CellEntry.Continuation(_), CellEntry.Continuation(_)) => true
    case _ => false

  def compare(expected: GoldenFrame, actual: GoldenFrame): GoldenVerdict =
    if expected.mode != actual.mode then GoldenVerdict.ModeMismatch(expected.mode, actual.mode)
    else if expected.viewport != actual.viewport then
      GoldenVerdict.ViewportMismatch(expected.viewport, actual.viewport)
    else
      val diffs = Vector.newBuilder[GoldenRowDiff]
      val h = expected.viewport.rows.count
      val w = expected.viewport.columns.count
      var r = 0
      while r < h do
        val expRow = expected.rows(r)
        val actRow = actual.rows(r)
        var firstDiff: Option[Columns] = None
        val styleDiffs = Vector.newBuilder[StyleCellDiff]
        var c = 0
        while c < w do
          val ec = expRow.cells(c)
          val ac = actRow.cells(c)
          val textDiffer = !sameGlyph(ec, ac)
          val eStyle = CellStyle.of(ec.style)
          val aStyle = CellStyle.of(ac.style)
          val styleDiffer = expected.mode == GoldenMode.Styled && eStyle != aStyle
          if textDiffer || styleDiffer then
            if firstDiff.isEmpty then firstDiff = Some(Columns(c))
            if styleDiffer then styleDiffs += StyleCellDiff(Columns(c), eStyle, aStyle)
          c += 1
        firstDiff.foreach { col =>
          diffs += GoldenRowDiff(
            Rows(r),
            ExpectedRow.sanitize(expRow.text),
            ActualRow.sanitize(actRow.text),
            col,
            styleDiffs.result()
          )
        }
        r += 1
      end while
      val result = diffs.result()
      if result.isEmpty then GoldenVerdict.Match else GoldenVerdict.Diff(result)
  end compare
end Golden
