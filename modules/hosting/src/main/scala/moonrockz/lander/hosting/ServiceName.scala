package moonrockz.lander.hosting

import kyo.Result
import moonrockz.lander.core.Quoted

/** The rule of a service name that a text breaks. */
enum ServiceNameRule derives CanEqual:
  case Empty
  case FirstNotLetter
  case CharNotAllowed(codePoint: Int)
  case Invisible(codePoint: Int)
  case TrailingDot
  case TooLong(bytes: Int)
  case DeviceName

/** A text that is not a service name, and the rule that it breaks. */
final case class ServiceNameError(input: String, rule: ServiceNameRule) derives CanEqual:
  def message: String =
    def quoted(codePoint: Int) = Quoted.text(new String(Character.toChars(codePoint)))
    val reason = rule match
      case ServiceNameRule.Empty => "the name is empty"
      case ServiceNameRule.FirstNotLetter => "the name must start with a letter"
      case ServiceNameRule.CharNotAllowed(codePoint) =>
        s"the character ${quoted(codePoint)} is not allowed; " +
          "use letters, combining marks, digits, '_', '-' and '.'"
      case ServiceNameRule.Invisible(codePoint) =>
        s"the character ${quoted(codePoint)} is not allowed; it is invisible"
      case ServiceNameRule.TrailingDot => "the name must not end with '.'"
      case ServiceNameRule.TooLong(bytes) =>
        s"the name is $bytes bytes in UTF-8; the limit is ${ServiceName.MaxBytes}"
      case ServiceNameRule.DeviceName => "the name is a Windows device name"
    s"Invalid service name ${Quoted.text(input)}: $reason"
  end message
end ServiceNameError

/** Why a plan refuses a service. */
enum RegistrationError derives CanEqual:
  case InvalidName(error: ServiceNameError)
  case Duplicate(existing: ServiceName, attempted: ServiceName)

  def message: String = this match
    case InvalidName(error) => error.message
    case Duplicate(existing, attempted) =>
      val taken = s"The host already has a service named ${Quoted.text(existing.value)}"
      if existing == attempted then taken
      else s"$taken; ${Quoted.text(attempted.value)} differs from it only in letter case"

/** Original spelling. Only the registration index uses the per-scalar case mapping. */
opaque type ServiceName = String
object ServiceName:
  given CanEqual[ServiceName, ServiceName] = CanEqual.derived

  /** The longest name in UTF-8 bytes. */
  val MaxBytes = 128

  extension (name: ServiceName) def value: String = name
  private def numbers(s: String) = s.split("[ \\n]").map(Integer.parseInt(_, 16))
  private lazy val starts = numbers(IdentifierData.start)
  private lazy val continues = numbers(IdentifierData.continuation)
  private lazy val mappings = IdentifierData.fold
    .split("[ \\n]")
    .iterator
    .map { entry =>
      val values = entry.split(":").map(Integer.parseInt(_, 16))
      values.head -> values.tail.iterator.map(n => new String(Character.toChars(n))).mkString
    }
    .toMap

  // Sorted half-open interval boundaries. An odd insertion point is inside a range.
  private def contains(bounds: Array[Int], cp: Int): Boolean =
    val i = java.util.Arrays.binarySearch(bounds, cp)
    val after = if i < 0 then -i - 1 else i + 1
    after % 2 == 1

  /** The code points of `text`. A surrogate with no partner is one too. */
  private def characters(text: String): Iterator[Int] =
    Iterator
      .iterate(0)(i => i + Character.charCount(text.codePointAt(i)))
      .takeWhile(_ < text.length)
      .map(text.codePointAt)

  private def invisible(c: Int) =
    c == 0x34f || c == 0x115f || c == 0x1160 || c == 0x17b4 || c == 0x17b5 ||
      (c >= 0x180b && c <= 0x180f) || c == 0x200c || c == 0x200d || c == 0x3164 ||
      (c >= 0xfe00 && c <= 0xfe0f) || c == 0xffa0 || (c >= 0xe0100 && c <= 0xe01ef)

  private def device(text: String): Boolean =
    val base = folded(text.takeWhile(_ != '.'))
    Set("con", "prn", "aux", "nul")(base) ||
    (base.length == 4 && (base.startsWith("com") || base.startsWith("lpt")) &&
      base.last >= '0' && base.last <= '9')

  private[hosting] def folded(name: ServiceName): String =
    val result = new StringBuilder
    characters(name).foreach { cp =>
      result.append(mappings.getOrElse(cp, new String(Character.toChars(cp))))
    }
    result.toString

  def parse(text: String): Result[ServiceNameError, ServiceName] =
    def refused(rule: ServiceNameRule) = Result.fail(ServiceNameError(text, rule))
    def brokenCharacter: Option[ServiceNameRule] =
      characters(text)
        .flatMap { cp =>
          if !(cp == '-' || cp == '.' || contains(continues, cp)) then
            Some(ServiceNameRule.CharNotAllowed(cp))
          else if invisible(cp) then Some(ServiceNameRule.Invisible(cp))
          else None
        }
        .nextOption()
    if text.isEmpty then refused(ServiceNameRule.Empty)
    else
      val first = text.codePointAt(0)
      if !contains(starts, first) || invisible(first) then refused(ServiceNameRule.FirstNotLetter)
      else
        brokenCharacter match
          case Some(rule) => refused(rule)
          case None =>
            val bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
            if text.endsWith(".") then refused(ServiceNameRule.TrailingDot)
            else if bytes > MaxBytes then refused(ServiceNameRule.TooLong(bytes))
            else if device(text) then refused(ServiceNameRule.DeviceName)
            else Result.succeed(text)
  end parse
end ServiceName

opaque type ExitCode = Int
object ExitCode:
  given CanEqual[ExitCode, ExitCode] = CanEqual.derived

  /** A number that no process can end with on each target. */
  final case class OutOfRange(code: Int) derives CanEqual:
    def message: String = s"Invalid exit code $code: an exit code is in the range 0 to 255"

  def from(code: Int): Result[OutOfRange, ExitCode] =
    if code >= 0 && code <= 255 then Result.succeed(code) else Result.fail(OutOfRange(code))
  extension (code: ExitCode) def value: Int = code
