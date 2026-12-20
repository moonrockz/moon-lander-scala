package moonrockz.lander.core

/** Locale-independent ASCII case folding that never loads `java.util.Locale` tables. */
object Ascii:
  def lower(text: String): String =
    val len = text.length
    var i = 0
    while i < len do
      val c = text.charAt(i)
      if c >= 'A' && c <= 'Z' then
        val buf = new Array[Char](len)
        text.getChars(0, i, buf, 0)
        buf(i) = (c + 32).toChar
        var j = i + 1
        while j < len do
          val ch = text.charAt(j)
          buf(j) = if ch >= 'A' && ch <= 'Z' then (ch + 32).toChar else ch
          j += 1
        return new String(buf)
      i += 1
    text
  end lower

  def upper(text: String): String =
    val len = text.length
    var i = 0
    while i < len do
      val c = text.charAt(i)
      if c >= 'a' && c <= 'z' then
        val buf = new Array[Char](len)
        text.getChars(0, i, buf, 0)
        buf(i) = (c - 32).toChar
        var j = i + 1
        while j < len do
          val ch = text.charAt(j)
          buf(j) = if ch >= 'a' && ch <= 'z' then (ch - 32).toChar else ch
          j += 1
        return new String(buf)
      i += 1
    text
  end upper
end Ascii

/** Locale-independent per-code-unit Unicode lowercasing using core `Character.toLowerCase` without
  * loading `java.util.Locale` CLDR data on Scala.js.
  */
object UnicodeCase:
  def lower(text: String): String =
    val len = text.length
    var i = 0
    while i < len do
      val c = text.charAt(i)
      val lc = Character.toLowerCase(c)
      if lc != c then
        val buf = new Array[Char](len)
        text.getChars(0, i, buf, 0)
        buf(i) = lc
        var j = i + 1
        while j < len do
          buf(j) = Character.toLowerCase(text.charAt(j))
          j += 1
        return new String(buf)
      i += 1
    text
  end lower
end UnicodeCase
