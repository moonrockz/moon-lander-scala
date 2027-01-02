package moonrockz.lander.tui

/** Palette entries and checked 24-bit colors, independent of host output policy. */
enum Ink:
  case Black, Red, Green, Yellow, Blue, Magenta, Cyan, White
  case Rgb(value: Rgb24)

object Ink:
  def hex(input: String): Either[String, Ink] = Rgb24.parse(input).map(Rgb.apply)

opaque type Rgb24 = Int
object Rgb24:
  def parse(input: String): Either[String, Rgb24] =
    if input.length == 7 && input.head == '#' &&
      input.tail.forall("0123456789abcdefABCDEF".contains(_))
    then Right(Integer.parseInt(input.tail, 16))
    else Left("expected #RRGGBB")
  extension (rgb: Rgb24)
    def red: Int = rgb >> 16
    def green: Int = (rgb >> 8) & 255
    def blue: Int = rgb & 255

enum Emphasis:
  case On, Off

enum Attribute:
  case Bold, Dim, Italic, Underline, Reverse, Strike

/** Semantic severity shared by badges, alert banners and toast notifications. */
enum Severity(val tone: Tone, val tag: String):
  case Info extends Severity(Tone.Heading, "INFO")
  case Success extends Severity(Tone.Success, "OK")
  case Warning extends Severity(Tone.Active, "WARN")
  case Error extends Severity(Tone.Failure, "ERR")

/** Overlay colors independently and combine emphasis. */
final case class Style(
    foreground: Option[Ink] = None,
    background: Option[Ink] = None,
    modifiers: Map[Attribute, Emphasis] = Map.empty
):
  def attributes: Set[Attribute] = modifiers.collect { case (k, Emphasis.On) => k }.toSet
  def set(attribute: Attribute, value: Emphasis): Style =
    copy(modifiers = modifiers.updated(attribute, value))
  def fg(color: Ink): Style = copy(foreground = Some(color))
  def bg(color: Ink): Style = copy(background = Some(color))
  def bold: Style = set(Attribute.Bold, Emphasis.On)
  def dim: Style = set(Attribute.Dim, Emphasis.On)
  def italic: Style = set(Attribute.Italic, Emphasis.On)
  def underline: Style = set(Attribute.Underline, Emphasis.On)
  def reverse: Style = set(Attribute.Reverse, Emphasis.On)
  def strike: Style = set(Attribute.Strike, Emphasis.On)
  def ++(over: Style): Style = Style(
    over.foreground.orElse(foreground),
    over.background.orElse(background),
    modifiers ++ over.modifiers
  )
end Style

object Style:
  val default: Style = Style()
  val bold: Style = default.bold
  val dim: Style = default.dim
  def fg(color: Ink): Style = default.fg(color)
  def bg(color: Ink): Style = default.bg(color)

/** Semantic defaults for all controls in a subtree. */
final case class Theme(
    normal: Style = Style.default,
    heading: Style = Style.bold.fg(Ink.Cyan),
    active: Style = Style.fg(Ink.Yellow),
    success: Style = Style.fg(Ink.Green),
    failure: Style = Style.bold.fg(Ink.Red),
    hint: Style = Style.dim,
    table: TableTheme = TableTheme.minimal,
    tree: TreeTheme = TreeTheme.unicode,
    roles: Map[Role, Style] = Map.empty,
    borders: TableBorders = TableBorders.basic,
    scrollbar: ScrollbarTheme = ScrollbarTheme.unicode
):
  def updated(role: Role, style: Style): Theme = copy(roles = roles.updated(role, style))

  /** Role colors are overlays. Use the fallback only if the role has no definition. */
  def style(role: Role, fallback: Tone = Tone.Normal): Style =
    roles.get(role).fold(apply(fallback))(normal ++ _)

  def apply(tone: Tone): Style = tone match
    case Tone.Normal => normal
    case Tone.Heading => normal ++ heading
    case Tone.Active => normal ++ active
    case Tone.Success => normal ++ success
    case Tone.Failure => normal ++ failure
    case Tone.Hint => normal ++ hint

  /** Foreground/attribute overlay for a syntax token, preserving the editor's surface background.
    */
  def syntaxStyle(token: app.SyntaxToken): Style =
    import Ink.*
    import Role.*
    import app.SyntaxToken as ST
    def overlay(role: Role, fallback: Style): Style =
      roles.getOrElse(role, fallback)
    token match
      case ST.Keyword | ST.Heading => overlay(SyntaxKeyword, Style.fg(Magenta).bold)
      case ST.TypeName | ST.Tag => overlay(SyntaxType, Style.fg(Cyan))
      case ST.Function | ST.Link => overlay(SyntaxFunction, Style.fg(Blue).bold)
      case ST.StringLit | ST.Emphasis => overlay(SyntaxString, Style.fg(Green))
      case ST.NumberLit => overlay(SyntaxNumber, Style.fg(Yellow))
      case ST.Comment => overlay(SyntaxComment, Style.dim)
      case ST.Operator => overlay(SyntaxOperator, Style.fg(Cyan))
      case ST.Attribute => overlay(SyntaxAttribute, Style.fg(Yellow))
      case ST.Constant => overlay(SyntaxConstant, Style.fg(Yellow).bold)
      case ST.Property => overlay(SyntaxProperty, Style.fg(Cyan))
      case ST.Error => overlay(SyntaxError, Style.fg(Red).bold.underline)
      case ST.DiffAdd => success.copy(background = None)
      case ST.DiffRemove => failure.copy(background = None)
      case ST.Punctuation => hint.copy(background = None)
      case ST.Variable => Style.default
    end match
  end syntaxStyle
end Theme

object Theme:
  val dark: Theme = Theme()

  /** A two-pane palette. All colors and glyphs are ordinary theme values. */
  val midnight: Theme =
    import Ink.*
    import Role.*
    val paper = Style.fg(Black).bg(White)
    val bar = Style.fg(Black).bg(Cyan)
    val plain = Style.fg(White).bg(Blue)
    Theme(
      normal = plain,
      hint = Style.fg(White),
      heading = Style.fg(White).bold,
      active = Style.fg(White).bold,
      borders = TableBorders.lightFrame,
      roles = Map(
        Panel -> plain,
        Frame -> Style.fg(White),
        FocusFrame -> Style.fg(Cyan).bold,
        Title -> plain,
        FocusTitle -> bar,
        Cursor -> bar,
        InactiveCursor -> plain.underline,
        Marked -> Style.fg(Yellow).bold,
        MarkedCursor -> Style.fg(Black).bg(Yellow).bold,
        MarkedInactiveCursor -> Style.fg(Yellow).underline.bold,
        Dialog -> paper,
        DialogTitle -> paper.fg(Blue).bold,
        DialogFrame -> paper,
        DialogAction -> bar,
        Input -> bar,
        Caret -> Style.fg(White).bg(Black),
        Menu -> bar,
        MenuPopup -> bar,
        MenuDisabled -> bar.dim,
        MenuSeparator -> bar,
        MenuSelected -> Style.fg(White).bg(Black),
        Status -> Style.fg(White).bg(Black),
        Hotkey -> Style.fg(White).bg(Black),
        Caption -> bar,
        ScrollbarTrack -> Style.fg(White).bg(Blue).dim,
        ScrollbarThumb -> Style.fg(Cyan).bg(Blue).bold,
        Card -> plain,
        CardFrame -> Style.fg(Cyan),
        CardTitle -> Style.fg(White).bg(Blue).bold,
        Badge -> Style.bg(Black).bold,
        Divider -> Style.fg(Cyan).dim,
        Popover -> paper,
        PopoverFrame -> paper.fg(Blue),
        Toast -> Style.fg(White).bg(Black),
        Match -> Style.bold.underline,
        SyntaxKeyword -> Style.fg(Blue).bold,
        SyntaxType -> Style.fg(Magenta).bold,
        SyntaxFunction -> Style.fg(Blue).underline,
        SyntaxString -> Style.fg(Black).underline,
        SyntaxNumber -> Style.fg(Red).bold,
        SyntaxComment -> Style.fg(White),
        SyntaxOperator -> Style.fg(Blue),
        SyntaxAttribute -> Style.fg(Magenta),
        SyntaxConstant -> Style.fg(Red),
        SyntaxProperty -> Style.fg(Black).bold,
        SyntaxError -> Style.fg(Red).bold.underline
      )
    )
  end midnight

  /** Decode settings relative to a caller-supplied theme. No file system access. */
  def fromSettings(settings: Map[String, String], base: Theme = dark): Either[String, Theme] =
    SkinSettings.decode(settings, base)
end Theme
