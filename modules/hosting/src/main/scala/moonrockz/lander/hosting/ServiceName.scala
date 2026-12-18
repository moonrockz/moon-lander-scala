package moonrockz.lander.hosting

import kyo.Result

enum RegistrationError:
  case InvalidName
  case Duplicate(existing: ServiceName, attempted: ServiceName)

/** Original spelling. Only the registration index uses the per-scalar case mapping. */
opaque type ServiceName = String
object ServiceName:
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
    var i = 0
    while i < name.length do
      val cp = Character.codePointAt(name, i)
      result.append(mappings.getOrElse(cp, new String(Character.toChars(cp))))
      i += Character.charCount(cp)
    result.toString

  def parse(text: String): Result[RegistrationError, ServiceName] =
    var i = 0
    var bytes = 0
    while i < text.length && bytes <= 128 do
      val cp = Character.codePointAt(text, i)
      val allowed = if i == 0 then contains(starts, cp)
      else cp == '-' || cp == '.' || contains(continues, cp)
      if !allowed || invisible(cp) then return Result.fail(RegistrationError.InvalidName)
      bytes += (if cp < 128 then 1 else if cp < 2048 then 2 else if cp < 65536 then 3 else 4)
      i += Character.charCount(cp)
    if bytes == 0 || bytes > 128 || text.endsWith(".") || device(text) then
      Result.fail(RegistrationError.InvalidName)
    else Result.succeed(text)
end ServiceName

opaque type ExitCode = Int
object ExitCode:
  case object OutOfRange
  def from(code: Int): Result[OutOfRange.type, ExitCode] =
    if code >= 0 && code <= 255 then Result.succeed(code) else Result.fail(OutOfRange)
  extension (code: ExitCode) def value: Int = code
