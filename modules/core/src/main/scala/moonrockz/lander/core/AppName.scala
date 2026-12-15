package moonrockz.lander.core

import kyo.Result

/** The rule of an application name that a text breaks. */
enum AppNameRule derives CanEqual:
  case Empty
  case FirstNotAsciiLetter
  case CharNotAllowed(char: Char)

/** Typed error returned when parsing an invalid application name. */
final case class AppNameError(text: String, rule: AppNameRule) derives CanEqual:
  def message: String =
    val reason = rule match
      case AppNameRule.Empty => "the name is empty"
      case AppNameRule.FirstNotAsciiLetter => "the name must start with an ASCII letter"
      case AppNameRule.CharNotAllowed(char) =>
        s"the character '${escapeChar(char)}' is not allowed; use ASCII letters, digits, '-' and '_'"
    s"Invalid application name \"$text\": $reason"

  private def escapeChar(c: Char): String =
    c match
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case '\\' => "\\\\"
      case '\'' => "\\'"
      case other => other.toString
end AppNameError

/** Validated, immutable application name.
  *
  * Starts with an ASCII letter and contains only ASCII letters, ASCII digits, `-`, and `_`.
  * Zero-allocation opaque wrapper over `String`.
  */
opaque type AppName = String

object AppName:
  given CanEqual[AppName, AppName] = CanEqual.derived

  /** Parse an application name, for example `acme` or `my-tool`. */
  def parse(text: String): Result[AppNameError, AppName] =
    if text.isEmpty then Result.fail(AppNameError(text, AppNameRule.Empty))
    else if !isAsciiLetter(text.charAt(0)) then
      Result.fail(AppNameError(text, AppNameRule.FirstNotAsciiLetter))
    else
      findInvalidChar(text, 1) match
        case Some(bad) => Result.fail(AppNameError(text, AppNameRule.CharNotAllowed(bad)))
        case None => Result.succeed(text)

  private def isAsciiLetter(c: Char): Boolean =
    (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')

  private def isNameChar(c: Char): Boolean =
    isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '-' || c == '_'

  @scala.annotation.tailrec
  private def findInvalidChar(text: String, index: Int): Option[Char] =
    if index >= text.length then None
    else
      val c = text.charAt(index)
      if isNameChar(c) then findInvalidChar(text, index + 1)
      else Some(c)

  extension (name: AppName)
    /** Canonical underlying text (always round-trips through `AppName.parse`). */
    def value: String = name

    /** Uppercase environment-variable prefix with `-` normalized to `_`. */
    def envPrefix: String = name.replace('-', '_').toUpperCase(java.util.Locale.ROOT)
end AppName
