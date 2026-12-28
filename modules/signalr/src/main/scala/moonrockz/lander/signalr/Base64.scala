package moonrockz.lander.signalr

import kyo.Chunk

/** Pure cross-platform RFC 4648 Base64 codec (standard alphabet with `=` padding). */
object Base64:
  private val Alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

  private val DecodeTable: Array[Int] =
    val table = Array.fill(128)(-1)
    var i = 0
    while i < 64 do
      table(Alphabet.charAt(i).toInt) = i
      i += 1
    table

  /** Encode immutable bytes into padded RFC 4648 Base64 text. */
  def encode(bytes: Chunk[Byte]): String =
    val len = bytes.length
    if len == 0 then ""
    else
      val out = new StringBuilder(((len + 2) / 3) * 4)
      var i = 0
      while i < len do
        val b0 = bytes(i) & 0xff
        val has1 = i + 1 < len
        val has2 = i + 2 < len
        val b1 = if has1 then bytes(i + 1) & 0xff else 0
        val b2 = if has2 then bytes(i + 2) & 0xff else 0
        val triple = (b0 << 16) | (b1 << 8) | b2
        out.append(Alphabet.charAt((triple >>> 18) & 0x3f))
        out.append(Alphabet.charAt((triple >>> 12) & 0x3f))
        out.append(if has1 then Alphabet.charAt((triple >>> 6) & 0x3f) else '=')
        out.append(if has2 then Alphabet.charAt(triple & 0x3f) else '=')
        i += 3
      out.toString
    end if
  end encode

  /** Encode bytes as unpadded base64url text (RFC 4648 section 5), safe in a URL query value. */
  def encodeUrl(bytes: Chunk[Byte]): String =
    val padded = encode(bytes)
    val sb = new StringBuilder(padded.length)
    var i = 0
    while i < padded.length do
      padded.charAt(i) match
        case '+' => sb.append('-')
        case '/' => sb.append('_')
        case '=' => ()
        case c => sb.append(c)
      i += 1
    sb.toString

  /** Strictly decode padded RFC 4648 Base64 text, rejecting invalid characters, bad padding, or
    * non-zero trailing pad bits.
    */
  def decode(text: String): Option[Chunk[Byte]] =
    val len = text.length
    if len == 0 then Some(Chunk.empty)
    else if (len % 4) != 0 then None
    else
      val pad =
        if text.charAt(len - 1) == '=' then if text.charAt(len - 2) == '=' then 2 else 1
        else 0
      val outLen = (len / 4) * 3 - pad
      val out = new Array[Byte](outLen)
      var i = 0
      var o = 0
      while i < len do
        val c0 = text.charAt(i)
        val c1 = text.charAt(i + 1)
        val c2 = text.charAt(i + 2)
        val c3 = text.charAt(i + 3)
        val isLast = i + 4 == len

        val v0 = decodeChar(c0)
        val v1 = decodeChar(c1)
        if v0 < 0 || v1 < 0 then return None

        if c2 == '=' then
          if !isLast || c3 != '=' then return None
          if (v1 & 0x0f) != 0 then return None
          out(o) = ((v0 << 2) | (v1 >>> 4)).toByte
          o += 1
        else
          val v2 = decodeChar(c2)
          if v2 < 0 then return None
          if c3 == '=' then
            if !isLast then return None
            if (v2 & 0x03) != 0 then return None
            out(o) = ((v0 << 2) | (v1 >>> 4)).toByte
            out(o + 1) = (((v1 & 0x0f) << 4) | (v2 >>> 2)).toByte
            o += 2
          else
            val v3 = decodeChar(c3)
            if v3 < 0 then return None
            out(o) = ((v0 << 2) | (v1 >>> 4)).toByte
            out(o + 1) = (((v1 & 0x0f) << 4) | (v2 >>> 2)).toByte
            out(o + 2) = (((v2 & 0x03) << 6) | v3).toByte
            o += 3
        end if
        i += 4
      end while
      Some(Chunk.from(out))
    end if
  end decode

  private def decodeChar(c: Char): Int =
    if c < 128 then DecodeTable(c.toInt) else -1
end Base64
