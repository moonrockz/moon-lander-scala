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
    tree: TreeTheme = TreeTheme.unicode
):
  def apply(tone: Tone): Style = tone match
    case Tone.Normal => normal
    case Tone.Heading => normal ++ heading
    case Tone.Active => normal ++ active
    case Tone.Success => normal ++ success
    case Tone.Failure => normal ++ failure
    case Tone.Hint => normal ++ hint
end Theme

object Theme:
  val dark: Theme = Theme()
