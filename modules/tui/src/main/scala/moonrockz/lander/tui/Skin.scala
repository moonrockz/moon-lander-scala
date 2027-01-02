package moonrockz.lander.tui

/** Roles are independent of the application data shown by a control. */
enum Role:
  case Panel, Frame, FocusFrame, Title, FocusTitle
  case Cursor, InactiveCursor, Marked, MarkedCursor, MarkedInactiveCursor
  case Dialog, DialogFrame, DialogTitle, DialogAction, Input, Caret
  case Hotkey, Caption, Menu, MenuSelected, Status
  case MenuPopup, MenuDisabled, MenuSeparator
  case ScrollbarTrack, ScrollbarThumb
  case Card, CardFrame, CardTitle, Badge, Divider, Popover, PopoverFrame, Toast, Match
  case SyntaxKeyword, SyntaxType, SyntaxFunction, SyntaxString, SyntaxNumber
  case SyntaxComment, SyntaxOperator, SyntaxAttribute, SyntaxConstant, SyntaxProperty, SyntaxError

enum Mark:
  case Clear, Marked

/** Selection and membership are independent. Covered panes keep their inactive cursor. */
final private[tui] case class RowState(cursor: Option[app.Focus], mark: Mark):
  import app.Focus.*
  def overlay(theme: Theme): Style =
    def role(r: Role) = theme.roles.getOrElse(r, Style.default)
    val selected = cursor match
      case Some(Active) => role(Role.Cursor)
      case Some(Inactive) => role(Role.InactiveCursor)
      case None => Style.default
    if mark == Mark.Clear then selected
    else
      val marked = selected ++ role(Role.Marked)
      cursor match
        case Some(Active) => marked ++ role(Role.MarkedCursor)
        case Some(Inactive) => marked ++ role(Role.MarkedInactiveCursor)
        case None => marked

  def prefix(width: Columns): String =
    val cue = cursor match
      case Some(Active) => ">"
      case Some(Inactive) => "*"
      case None => " "
    if width.count >= 3 then cue + (if mark == Mark.Marked then "+" else " ")
    else if mark == Mark.Clear then cue
    else
      cursor match
        case Some(Active) => "}"
        case Some(Inactive) => "#"
        case None => "+"
end RowState

private object SkinSettings:
  private def key(role: Role) =
    val name = role.toString
    name.head.toLower.toString + name.tail.flatMap(c =>
      if c.isUpper then "_" + c.toLower else c.toString
    )
  private val roles = Role.values.map(r => key(r) -> r).toMap
  private val colors =
    Vector(Ink.Black, Ink.Red, Ink.Green, Ink.Yellow, Ink.Blue, Ink.Magenta, Ink.Cyan, Ink.White)
  private def color(value: String): Either[String, Ink] =
    colors.find(_.toString.equalsIgnoreCase(value)).fold(Ink.hex(value))(Right(_))

  private def update(t: Theme, name: String, value: String): Either[String, Theme] =
    if name == "borders" then
      val frames = Map(
        "basic" -> TableBorders.basic,
        "light" -> TableBorders.lightFrame,
        "heavy" -> TableBorders.heavy,
        "rounded" -> TableBorders.rounded
      )
      frames.get(value).toRight("unknown frame").map(b => t.copy(borders = b))
    else
      val (part, rest) = name.span(_ != '.')
      def change(s: Style): Either[String, Style] = rest.drop(1) match
        case "foreground" => color(value).map(s.fg)
        case "background" => color(value).map(s.bg)
        case attr =>
          for
            a <- Attribute.values
              .find(_.toString.equalsIgnoreCase(attr))
              .toRight("unknown style attribute")
            emphasis <- value match
              case "true" => Right(Emphasis.On)
              case "false" => Right(Emphasis.Off)
              case _ => Left("expected true or false")
          yield s.set(a, emphasis)
      part match
        case "normal" => change(t.normal).map(s => t.copy(normal = s))
        case "active" => change(t.active).map(s => t.copy(active = s))
        case "heading" => change(t.heading).map(s => t.copy(heading = s))
        case "hint" => change(t.hint).map(s => t.copy(hint = s))
        case "success" => change(t.success).map(s => t.copy(success = s))
        case "failure" => change(t.failure).map(s => t.copy(failure = s))
        case _ =>
          roles.get(part).toRight("unknown skin role").flatMap { r =>
            change(t.roles.getOrElse(r, Style.default)).map(s => t.updated(r, s))
          }

  def decode(settings: Map[String, String], base: Theme): Either[String, Theme] =
    settings.toVector.sortBy(_._1).foldLeft[Either[String, Theme]](Right(base)) {
      case (result, (name, value)) =>
        result.flatMap(t => update(t, name, value).left.map(name + ": " + _))
    }
end SkinSettings
