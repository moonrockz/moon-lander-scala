package moonrockz.lander.core

/** Quoted text for error messages.
  *
  * The escapes are those of `String::escape` and `Char::escape` in the MoonBit core library that
  * `moonrockz/moon-lander` uses, so a message has the same text in both implementations.
  */
private[lander] object Quoted:
  private val hex = "0123456789abcdef"

  private def hexByte(out: StringBuilder, value: Int): Unit =
    val _ = out.append(hex.charAt((value >> 4) & 0xf)).append(hex.charAt(value & 0xf))

  /** `value` in double quotes: `\"`, `\\`, `\n`, `\r`, `\b`, `\t`, and `\u{hh}` for every other
    * character below U+0020. Other characters stay.
    */
  def text(value: String): String =
    val out = new StringBuilder(value.length + 2)
    out.append('"')
    var i = 0
    while i < value.length do
      value.charAt(i) match
        case '"' => out.append("\\\"")
        case '\\' => out.append("\\\\")
        case '\n' => out.append("\\n")
        case '\r' => out.append("\\r")
        case '\b' => out.append("\\b")
        case '\t' => out.append("\\t")
        case c if c < ' ' =>
          out.append("\\u{")
          hexByte(out, c.toInt)
          out.append('}')
        case c => out.append(c)
      i += 1
    out.append('"').toString
  end text

  /** The character `codePoint` in single quotes: `\'`, `\\`, `\n`, `\r`, `\b`, `\t`, and `\u{h}`
    * with two, four or six hexadecimal digits for a character that does not print. Other characters
    * stay. A number that is not a Unicode code point is escaped with six or eight digits.
    */
  def character(codePoint: Int): String =
    val out = new StringBuilder(8)
    out.append('\'')
    if codePoint == 0x27 || codePoint == 0x5c then out.append('\\').append(codePoint.toChar)
    else if codePoint == 0x0a then out.append("\\n")
    else if codePoint == 0x0d then out.append("\\r")
    else if codePoint == 0x08 then out.append("\\b")
    else if codePoint == 0x09 then out.append("\\t")
    else if prints(codePoint) then out.appendAll(Character.toChars(codePoint))
    else
      out.append("\\u{")
      val wide = codePoint < 0 || codePoint > 0xffffff
      if wide then hexByte(out, codePoint >> 24)
      if wide || codePoint > 0xffff then hexByte(out, codePoint >> 16)
      if wide || codePoint > 0xff then hexByte(out, codePoint >> 8)
      hexByte(out, codePoint)
      out.append('}')
    out.append('\'').toString
  end character

  private def within(c: Int, low: Int, high: Int): Boolean = c >= low && c <= high

  /** False for control, private use, format, surrogate, separator and noncharacter code points. */
  private def prints(c: Int): Boolean =
    val control = c <= 0x1f || within(c, 0x7f, 0x9f)
    val privateUse =
      within(c, 0xe000, 0xf8ff) || within(c, 0xf0000, 0xffffd) || within(c, 0x100000, 0x10fffd)
    val format =
      c == 0xad || within(c, 0x600, 0x605) || c == 0x61c || c == 0x6dd || c == 0x70f ||
        within(c, 0x890, 0x891) || c == 0x8e2 || c == 0x180e || within(c, 0x200b, 0x200f) ||
        within(c, 0x202a, 0x202e) || within(c, 0x2060, 0x2064) || within(c, 0x2066, 0x206f) ||
        c == 0xfeff || within(c, 0xfff9, 0xfffb) || c == 0x110bd || c == 0x110cd ||
        within(c, 0x13430, 0x1343f) || within(c, 0x1bca0, 0x1bca3) ||
        within(c, 0x1d173, 0x1d17a) || c == 0xe0001 || within(c, 0xe0020, 0xe007f)
    val surrogate = within(c, 0xd800, 0xdfff)
    val separator = c == 0x2028 || c == 0x2029
    val noncharacter = within(c, 0xfdd0, 0xfdef) || (c & 0xfffe) == 0xfffe
    val outside = c < 0 || c > 0x10ffff
    !(control || privateUse || format || surrogate || separator || noncharacter || outside)
  end prints
end Quoted
