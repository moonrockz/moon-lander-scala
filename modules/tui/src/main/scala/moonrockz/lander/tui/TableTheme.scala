package moonrockz.lander.tui

/** Only printable ASCII or one box-drawing character can enter a rule. */
opaque type BorderGlyph = Char
object BorderGlyph:
  def parse(c: Char): Either[String, BorderGlyph] =
    if (c >= ' ' && c <= '~') || (c >= '─' && c <= '╿') then Right(c)
    else Left("expected printable ASCII or a box-drawing character")
  extension (glyph: BorderGlyph) def value: Char = glyph

final case class BorderRule(
    left: BorderGlyph,
    horizontal: BorderGlyph,
    junction: BorderGlyph,
    right: BorderGlyph
)

final case class TableBorders(
    top: BorderRule,
    header: BorderRule,
    row: BorderRule,
    bottom: BorderRule,
    vertical: BorderGlyph
)

object TableBorders:
  private def glyph(c: Char): BorderGlyph = BorderGlyph.parse(c).fold(sys.error, identity)
  private def rule(left: Char, across: Char, join: Char, right: Char): BorderRule =
    BorderRule(glyph(left), glyph(across), glyph(join), glyph(right))
  private val ascii = rule('+', '-', '+', '+')
  val basic: TableBorders = TableBorders(ascii, ascii, ascii, ascii, glyph('|'))
  private val light = rule('├', '─', '┼', '┤')
  val lightFrame: TableBorders =
    TableBorders(rule('┌', '─', '┬', '┐'), light, light, rule('└', '─', '┴', '┘'), glyph('│'))
  val rounded: TableBorders = TableBorders(
    rule('╭', '─', '┬', '╮'),
    light,
    light,
    rule('╰', '─', '┴', '╯'),
    glyph('│')
  )
  private val thick = rule('┣', '━', '╋', '┫')
  val heavy: TableBorders = TableBorders(
    rule('┏', '━', '┳', '┓'),
    thick,
    thick,
    rule('┗', '━', '┻', '┛'),
    glyph('┃')
  )
end TableBorders

enum Separators:
  case None, HeaderOnly, EveryRow

enum RowIndex:
  case Hidden, Visible

opaque type CellPadding = Int
object CellPadding:
  val none: CellPadding = 0
  val single: CellPadding = 1
  def horizontal(count: Int): Either[String, CellPadding] =
    Either.cond(count >= 0 && count <= 8, count, "expected padding between 0 and 8")
  extension (padding: CellPadding) def count: Int = padding

/** A preset is an ordinary value. An absent frame also omits horizontal rules. */
final case class TableTheme(
    borders: Option[TableBorders] = None,
    padding: CellPadding = CellPadding.none,
    separators: Separators = Separators.HeaderOnly,
    showIndex: RowIndex = RowIndex.Hidden,
    borderStyle: Style = Style.dim,
    header: Style = Style.default,
    index: Style = Style.dim,
    body: Style = Style.default,
    alternateRow: Style = Style.default,
    selectedRow: Style = Style.default
)

object TableTheme:
  val minimal: TableTheme = TableTheme()
  val basic: TableTheme = TableTheme(Some(TableBorders.basic), CellPadding.single)
  val compact: TableTheme = basic.copy(padding = CellPadding.none)
  val rounded: TableTheme =
    basic.copy(borders = Some(TableBorders.rounded), showIndex = RowIndex.Visible)
  val heavy: TableTheme = rounded.copy(borders = Some(TableBorders.heavy))
  val presets: Map[String, TableTheme] =
    Map(
      "minimal" -> minimal,
      "basic" -> basic,
      "compact" -> compact,
      "rounded" -> rounded,
      "heavy" -> heavy
    )

  /** Keys are relative to the table section, e.g. header.foreground. */
  def fromSettings(
      settings: Map[String, String],
      registry: Map[String, TableTheme] = presets
  ): Either[String, TableTheme] =
    val initial = settings
      .get("preset")
      .fold[Either[String, TableTheme]](Right(minimal))(name =>
        registry.get(name).toRight("preset: unknown table preset")
      )
    (settings - "preset").toVector.sortBy(_._1).foldLeft(initial) { case (result, (key, value)) =>
      result.flatMap(t => overrideSetting(t, key, value).left.map(key + ": " + _))
    }

  private def flag(value: String): Either[String, Boolean] = value match
    case "true" => Right(true)
    case "false" => Right(false)
    case _ => Left("expected true or false")

  private def overrideSetting(
      t: TableTheme,
      key: String,
      value: String
  ): Either[String, TableTheme] =
    key match
      case "padding" =>
        value.toIntOption
          .toRight("expected an integer")
          .flatMap(CellPadding.horizontal)
          .map(p => t.copy(padding = p))
      case "show_index" =>
        flag(value).map(b => t.copy(showIndex = if b then RowIndex.Visible else RowIndex.Hidden))
      case "separators" =>
        value match
          case "none" => Right(t.copy(separators = Separators.None))
          case "header" => Right(t.copy(separators = Separators.HeaderOnly))
          case "every" => Right(t.copy(separators = Separators.EveryRow))
          case _ => Left("expected none, header or every")
      case _ =>
        val (role, suffix) = key.span(_ != '.')
        def change(s: Style) = suffix.drop(1) match
          case "foreground" => Ink.hex(value).map(s.fg)
          case "background" => Ink.hex(value).map(s.bg)
          case name =>
            Attribute.values
              .find(_.toString.equalsIgnoreCase(name))
              .toRight("unknown style attribute")
              .flatMap { attribute =>
                flag(value)
                  .map(enabled => s.set(attribute, if enabled then Emphasis.On else Emphasis.Off))
              }
        role match
          case "header" => change(t.header).map(s => t.copy(header = s))
          case "border" => change(t.borderStyle).map(s => t.copy(borderStyle = s))
          case "index" => change(t.index).map(s => t.copy(index = s))
          case "body" => change(t.body).map(s => t.copy(body = s))
          case "alternate_row" => change(t.alternateRow).map(s => t.copy(alternateRow = s))
          case "selected_row" => change(t.selectedRow).map(s => t.copy(selectedRow = s))
          case _ => Left("unknown table setting")
end TableTheme
