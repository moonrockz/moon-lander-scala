package moonrockz.lander.signalr.net

import kyo.*
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/** Random source of the operating system. An error of it is a panic: a connection token or a
  * masking key that a reader can guess must not leave the process.
  */
private[signalr] object SystemEntropy:
  /** Most bytes that one call of `getentropy` gives. */
  private val OneCall = 256

  /** `count` random bytes, and none for a count below 1. */
  def bytes(count: Int): Chunk[Byte] < Sync =
    Sync.defer {
      val buffer = new Array[Byte](math.max(0, count))
      var filled = 0
      while filled < buffer.length do
        val part = math.min(OneCall, buffer.length - filled)
        if CEntropy.getentropy(buffer.at(filled), part.toCSize) != 0 then
          throw new IllegalStateException("The operating system gave no random bytes")
        filled += part
      Chunk.from(buffer)
    }
end SystemEntropy

/** `getentropy` of the C library: glibc 2.25, musl 1.1.20, macOS 10.12. */
@extern
private object CEntropy:
  def getentropy(buffer: Ptr[Byte], length: CSize): CInt = extern
