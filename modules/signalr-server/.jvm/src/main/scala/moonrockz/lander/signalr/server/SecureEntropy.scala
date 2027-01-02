package moonrockz.lander.signalr.server

import kyo.*

/** Random source of the operating system, for connection IDs and connection tokens. */
object SecureEntropy extends Entropy:
  private val random = new java.security.SecureRandom()

  def bytes(count: Int): Chunk[Byte] < Sync =
    Sync.defer {
      val out = new Array[Byte](math.max(0, count))
      random.nextBytes(out)
      Chunk.from(out)
    }
