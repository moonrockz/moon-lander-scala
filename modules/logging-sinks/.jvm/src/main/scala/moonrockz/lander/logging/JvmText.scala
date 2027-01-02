package moonrockz.lander.logging

import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.{ByteBuffer, CharBuffer}

private[logging] object JvmText:
  /** The UTF-8 bytes of `text`. Half of a surrogate pair is written as U+FFFD, which has three
    * bytes, so the file grows by the number of bytes that `ByteCount.ofText` counts.
    */
  def encode(text: String): ByteBuffer =
    UTF_8
      .newEncoder()
      .onMalformedInput(CodingErrorAction.REPLACE)
      .onUnmappableCharacter(CodingErrorAction.REPLACE)
      .replaceWith(Array(0xef.toByte, 0xbf.toByte, 0xbd.toByte))
      .encode(CharBuffer.wrap(text))
