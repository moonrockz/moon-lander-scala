package moonrockz.lander.tui

/** Line wrapping policy for width-aware text layout. */
enum Wrap:
  case NoWrap, Word, Character

/** Checked truncation marker of 1 to 8 display columns. */
opaque type Ellipsis = PrintableCells

object Ellipsis:
  val unicode: Ellipsis = PrintableCells.sanitize("…")
  val ascii: Ellipsis = PrintableCells.sanitize("...")

  def parse(raw: String): Either[String, Ellipsis] =
    if raw == null || raw.isEmpty then Left("ellipsis cannot be empty")
    else
      val sanitized = PrintableCells.sanitize(raw)
      if sanitized.value != raw then Left("ellipsis must contain only safe printable text")
      else if sanitized.width.count < 1 || sanitized.width.count > 8 then
        Left("expected ellipsis width between 1 and 8 columns")
      else Right(sanitized)

  extension (marker: Ellipsis)
    def cells: PrintableCells = marker
    def value: String = PrintableCells.value(marker)
    def width: Columns = PrintableCells.width(marker)
end Ellipsis

/** Overflow policy when a single line exceeds its available display width. */
enum Overflow:
  case Clip
  case Ellipsis(marker: moonrockz.lander.tui.Ellipsis = moonrockz.lander.tui.Ellipsis.unicode)

/** A single self-contained sanitized grapheme cluster of width 1 or 2 columns. */
type Grapheme = PrintableCells.Grapheme

/** Printable, boundary-safe Unicode cells or checked single-column border glyphs. */
opaque type PrintableCells = String

object PrintableCells:
  /** Constructible only by `PrintableCells` so width and sanitization invariants cannot be forged.
    */
  final class Grapheme private[PrintableCells] (val value: String, val cellWidth: CellWidth):
    def width: Columns = cellWidth.columns
    override def equals(other: Any): Boolean = other match
      case that: Grapheme => value == that.value && cellWidth == that.cellWidth
      case _ => false
    override def hashCode(): Int = 31 * value.hashCode + cellWidth.hashCode
    override def toString: String = s"Grapheme($value, $cellWidth)"

  private def grapheme(value: String, cellWidth: CellWidth): Grapheme =
    new Grapheme(value, cellWidth)

  def sanitize(raw: String): PrintableCells =
    if raw == null || raw.isEmpty then ""
    else if Unicode.isAsciiPrintable(raw) then raw
    else Unicode.segmentAndSanitize(raw)(grapheme, identity).text

  private[tui] def border(glyph: BorderGlyph, width: Columns): PrintableCells =
    glyph.value.toString * width.count

  private[tui] def spaces(width: Columns): PrintableCells = " " * width.count

  private[tui] def fromClusters(items: Vector[Grapheme]): PrintableCells =
    items.iterator.map(_.value).mkString

  extension (cells: PrintableCells)
    def value: String = cells

    def clusters: Vector[Grapheme] =
      if cells.isEmpty then Vector.empty
      else Unicode.segmentAndSanitize(cells)(grapheme, identity).clusters

    def width: Columns =
      if cells.isEmpty then Columns(0)
      else if Unicode.isAsciiPrintable(cells) then Columns(cells.length)
      else Unicode.segmentAndSanitize(cells)(grapheme, identity).width

    def ++(other: PrintableCells): PrintableCells = cells + other

    private[tui] def take(columns: Columns): PrintableCells =
      val limit = columns.count
      if limit == 0 || cells.isEmpty then ""
      else if Unicode.isAsciiPrintable(cells) then cells.substring(0, limit.min(cells.length))
      else
        val items = clusters
        val sb = new StringBuilder(limit.min(cells.length))
        var used = 0
        var i = 0
        while i < items.size && used + items(i).width.count <= limit do
          val _ = sb.append(items(i).value)
          used += items(i).width.count
          i += 1
        sb.toString

    private[tui] def takeRight(columns: Columns): PrintableCells =
      val limit = columns.count
      if limit == 0 || cells.isEmpty then ""
      else if Unicode.isAsciiPrintable(cells) then cells.substring((cells.length - limit).max(0))
      else
        val items = clusters
        var used = 0
        var start = items.size
        while start > 0 && used + items(start - 1).width.count <= limit do
          start -= 1
          used += items(start).width.count
        items.iterator.drop(start).map(_.value).mkString

    private[tui] def drop(columns: Columns): PrintableCells =
      val skip = columns.count
      if skip == 0 || cells.isEmpty then cells
      else if Unicode.isAsciiPrintable(cells) then cells.substring(skip.min(cells.length))
      else
        val items = clusters
        var dropped = 0
        var i = 0
        var padSpace = false
        while i < items.size && dropped < skip do
          val w = items(i).width.count
          if dropped + w <= skip then
            dropped += w
            i += 1
          else
            // Odd boundary inside a wide cluster: emit one space for its exposed right half.
            dropped = skip
            padSpace = true
            i += 1
        val sb = new StringBuilder(cells.length)
        if padSpace then sb.append(' ')
        while i < items.size do
          val _ = sb.append(items(i).value)
          i += 1
        sb.toString
      end if
    end drop
  end extension
end PrintableCells
