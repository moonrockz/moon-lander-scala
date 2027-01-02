package moonrockz.lander.signalr.client

import kyo.*
import kyo.net.Transport
import moonrockz.lander.signalr.client.wire.WireEntropy
import moonrockz.lander.signalr.net.{NetBackend, SystemEntropy}

/** What `KyoNetTransport` needs of its target, on Scala Native. The JVM has an object with the same
  * members.
  */
private[client] object NetHost:
  /** Random source of the operating system. */
  object entropy extends WireEntropy:
    def bytes(count: Int): Chunk[Byte] < Sync = SystemEntropy.bytes(count)

  /** Negotiate loads `kyo-net` through `kyo-http`, so the backend is settled before it. */
  def beforeNegotiate: Unit < (Sync & Abort[TransportFailure]) = transport.unit

  /** The transport of `kyo-net`, or the reason why this client does not run on it. */
  def transport: Transport < (Sync & Abort[TransportFailure]) =
    Abort.run[NetBackend.Refusal](NetBackend.transport).map {
      case Result.Success(transport) => transport
      case Result.Failure(_) => Abort.fail(KyoNetTransport.UnsupportedBackend)
      case Result.Panic(error) => Abort.panic(error)
    }
end NetHost
