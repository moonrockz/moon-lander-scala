package moonrockz.lander.core

import kyo.Result

/** A rule of an absolute path. */
enum AbsolutePathRule derives CanEqual:
  /** The path is empty. */
  case Empty

  /** The path has no absolute root. */
  case NotAbsolute

  /** A UNC root needs both a server and a share. */
  case MissingUncServerOrShare

/** A text that cannot identify an absolute location. It holds the input and the broken rule. */
final case class AbsolutePathError(text: String, rule: AbsolutePathRule) derives CanEqual:
  /** Text for people, in the wording of `moonrockz/moon-lander`. The input is quoted and escaped.
    */
  def message: String =
    val reason = rule match
      case AbsolutePathRule.Empty => "the path is empty"
      case AbsolutePathRule.NotAbsolute => "the path must be absolute"
      case AbsolutePathRule.MissingUncServerOrShare => "a UNC root needs a server and a share"
    s"Invalid absolute path ${Quoted.text(text)}: $reason"

/** An absolute location: a text that starts at `/`, at a drive root such as `C:/`, or at a UNC
  * share root such as `//server/share`. A drive form and a text that starts with two `\` take `/`
  * separators. Every other text stays as written, so `/a/./b` keeps its `.` name. The type does not
  * say that the location exists.
  */
opaque type AbsolutePath = String

object AbsolutePath:
  /** The root for a host with no working directory. */
  val root: AbsolutePath = "/"

  private def asciiLetter(c: Char): Boolean = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')

  /** Parse at a path boundary. The rules are checked in this order: empty, not absolute, and a UNC
    * root with no server or no share.
    */
  def parse(text: String): Result[AbsolutePathError, AbsolutePath] =
    def invalid(rule: AbsolutePathRule) = Result.fail(AbsolutePathError(text, rule))
    if text.isEmpty then invalid(AbsolutePathRule.Empty)
    else
      val drive = text.length >= 3 && asciiLetter(text.charAt(0)) && text.charAt(1) == ':' &&
        (text.charAt(2) == '/' || text.charAt(2) == '\\')
      val backslashRoot = text.startsWith("\\\\")
      if !(text.startsWith("/") || backslashRoot || drive) then
        invalid(AbsolutePathRule.NotAbsolute)
      else
        val normalized = if drive || backslashRoot then text.replace('\\', '/') else text
        if normalized.startsWith("//") && !namesShare(normalized) then
          invalid(AbsolutePathRule.MissingUncServerOrShare)
        else Result.succeed(normalized)

  /** True when the text after `//` starts with a server name, `/` and a share name. */
  private def namesShare(normalized: String): Boolean =
    val parts = normalized.split("/", -1)
    parts.length >= 4 && parts(2).nonEmpty && parts(3).nonEmpty

  extension (path: AbsolutePath)
    /** The text of the path, with `/` separators for a drive or UNC form. */
    def value: String = path
end AbsolutePath
