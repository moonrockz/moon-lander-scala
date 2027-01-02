package moonrockz.lander.signalr.server

import kyo.*
import moonrockz.lander.signalr.net.SystemEntropy

/** Random source of the operating system, for connection IDs and connection tokens. */
object SecureEntropy extends Entropy:
  def bytes(count: Int): Chunk[Byte] < Sync = SystemEntropy.bytes(count)
