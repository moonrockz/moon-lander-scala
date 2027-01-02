package moonrockz.lander.core

import kyo.Result

/** One code point of Unicode, from U+0000 to U+10FFFF. A surrogate with no partner is one too,
  * because a text can hold it.
  */
opaque type CodePoint = Int

object CodePoint:
  given CanEqual[CodePoint, CodePoint] = CanEqual.derived

  /** A number that is no code point. */
  final case class OutOfRange(value: Int) derives CanEqual:
    def message: String =
      s"Invalid code point $value: a code point is in the range 0 to ${Character.MAX_CODE_POINT}"

  def from(value: Int): Result[OutOfRange, CodePoint] =
    if Character.isValidCodePoint(value) then Result.succeed(value)
    else Result.fail(OutOfRange(value))

  /** The code points of `text` in their order. */
  def all(text: String): Iterator[CodePoint] =
    Iterator
      .iterate(0)(i => i + Character.charCount(text.codePointAt(i)))
      .takeWhile(_ < text.length)
      .map(text.codePointAt)

  extension (codePoint: CodePoint)
    def value: Int = codePoint

    /** The text with this code point only. */
    def text: String = new String(Character.toChars(codePoint))
end CodePoint
