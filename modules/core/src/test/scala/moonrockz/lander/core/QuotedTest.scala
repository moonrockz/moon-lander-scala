package moonrockz.lander.core

import kyo.test.*

/** The escapes of the MoonBit core library at the version that the pinned source uses, read from
  * `builtin/show.mbt` (`String::escape`) and `builtin/char.mbt` (`Char::escape`).
  */
class QuotedTest extends Test[Any]:
  "Quoted text" - {
    "keeps printing characters and escapes the six named ones" in {
      assert(Quoted.text("") == "\"\"")
      assert(Quoted.text("plain \u00e9 \ud83d\ude00 '") == "\"plain \u00e9 \ud83d\ude00 '\"")
      assert(Quoted.text("\"\\\n\r\b\t") == "\"\\\"\\\\\\n\\r\\b\\t\"")
    }
    "writes two hexadecimal digits for the other characters below U+0020" in {
      assert(Quoted.text("\u0000\u001b\u001f") == "\"\\u{00}\\u{1b}\\u{1f}\"")
      assert(Quoted.text("\u007f\u0085") == "\"\u007f\u0085\"")
    }
  }

  "Quoted character" - {
    "keeps printing characters and escapes the six named ones" in {
      assert(Quoted.character('a') == "'a'")
      assert(Quoted.character(' ') == "' '")
      assert(Quoted.character('"') == "'\"'")
      assert(Quoted.character(0xe9) == "'\u00e9'")
      assert(Quoted.character(0x1f600) == "'\ud83d\ude00'")
      assert(Quoted.character('\'') == "'\\''")
      assert(Quoted.character('\\') == "'\\\\'")
      assert(
        Vector('\n', '\r', '\b', '\t').map(Quoted.character(_)) ==
          Vector("'\\n'", "'\\r'", "'\\b'", "'\\t'")
      )
    }
    "writes two, four or six hexadecimal digits for a character that does not print" in {
      assert(Quoted.character(0x00) == "'\\u{00}'")
      assert(Quoted.character(0x7f) == "'\\u{7f}'")
      assert(Quoted.character(0x9f) == "'\\u{9f}'")
      assert(Quoted.character(0xad) == "'\\u{ad}'")
      assert(Quoted.character(0x200b) == "'\\u{200b}'")
      assert(Quoted.character(0x2028) == "'\\u{2028}'")
      assert(Quoted.character(0xe000) == "'\\u{e000}'")
      assert(Quoted.character(0xd800) == "'\\u{d800}'")
      assert(Quoted.character(0xfdd0) == "'\\u{fdd0}'")
      assert(Quoted.character(0xffff) == "'\\u{ffff}'")
      assert(Quoted.character(0xe0001) == "'\\u{0e0001}'")
      assert(Quoted.character(0x10ffff) == "'\\u{10ffff}'")
    }
    "escapes the first and the last character of each range that does not print" in {
      val ranges = Vector(
        0x00 -> 0x07,
        0x0b -> 0x0c,
        0x0e -> 0x1f,
        0x7f -> 0x9f,
        0xad -> 0xad,
        0x600 -> 0x605,
        0x61c -> 0x61c,
        0x6dd -> 0x6dd,
        0x70f -> 0x70f,
        0x890 -> 0x891,
        0x8e2 -> 0x8e2,
        0x180e -> 0x180e,
        0x200b -> 0x200f,
        0x2028 -> 0x202e,
        0x2060 -> 0x2064,
        0x2066 -> 0x206f,
        0xd800 -> 0xdfff,
        0xe000 -> 0xf8ff,
        0xfdd0 -> 0xfdef,
        0xfeff -> 0xfeff,
        0xfff9 -> 0xfffb,
        0xfffe -> 0xffff,
        0x110bd -> 0x110bd,
        0x110cd -> 0x110cd,
        0x13430 -> 0x1343f,
        0x1bca0 -> 0x1bca3,
        0x1d173 -> 0x1d17a,
        0x1fffe -> 0x1ffff,
        0xe0001 -> 0xe0001,
        0xe0020 -> 0xe007f,
        0xefffe -> 0xfffff,
        0x100000 -> 0x10ffff
      )
      def escaped(codePoint: Int): String =
        val width = if codePoint > 0xffff then 6 else if codePoint > 0xff then 4 else 2
        val digits = codePoint.toHexString
        "'\\u{" + "0" * (width - digits.length) + digits + "}'"
      ranges.foreach { (first, last) =>
        assert(Quoted.character(first) == escaped(first), first.toHexString)
        assert(Quoted.character(last) == escaped(last), last.toHexString)
      }
    }
    "keeps the characters on each side of a range that does not print" in {
      val printing = Vector(0x20, 0x7e, 0xa0, 0xac, 0xae, 0x5ff, 0x606, 0x61b, 0x61d, 0x6dc, 0x6de,
        0x70e, 0x710, 0x88f, 0x892, 0x8e1, 0x8e3, 0x180d, 0x180f, 0x200a, 0x2010, 0x2027, 0x202f,
        0x205f, 0x2065, 0x2070, 0xd7ff, 0xf900, 0xfdcf, 0xfdf0, 0xfefe, 0xff00, 0xfff8, 0xfffc,
        0xfffd, 0x110bc, 0x110be, 0x110cc, 0x110ce, 0x1342f, 0x13440, 0x1bc9f, 0x1bca4, 0x1d172,
        0x1d17b, 0x1fffd, 0x20000, 0xe0000, 0xe0002, 0xe001f, 0xe0080, 0xefffd)
      printing.foreach { codePoint =>
        assert(
          Quoted.character(codePoint) == "'" + new String(Character.toChars(codePoint)) + "'",
          codePoint.toHexString
        )
      }
    }
    "escapes a number that is not a code point" in {
      assert(Quoted.character(0x110000) == "'\\u{110000}'")
      assert(Quoted.character(0x1000000) == "'\\u{01000000}'")
      assert(Quoted.character(-1) == "'\\u{ffffffff}'")
    }
  }
end QuotedTest
