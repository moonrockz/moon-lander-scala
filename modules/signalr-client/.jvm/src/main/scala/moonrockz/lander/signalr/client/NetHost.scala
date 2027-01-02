package moonrockz.lander.signalr.client

import java.security.SecureRandom
import kyo.*
import kyo.net.{NetPlatform, Transport}
import moonrockz.lander.signalr.client.wire.WireEntropy

/** What `KyoNetTransport` needs of its target, on the JVM. Scala Native has an object with the same
  * members in `moon-lander-signalr-client-net`.
  */
private[client] object NetHost:
  /** Class of the `kyo-net` transport of the NIO backend. A test pins this name. */
  val NioTransportClass = "kyo.net.internal.NioTransport"

  /** System property that forces a `kyo-net` backend. */
  val BackendProperty = "kyo.net.backend"

  /** Random source of the operating system. */
  object entropy extends WireEntropy:
    private val random = new SecureRandom()

    def bytes(count: Int): Chunk[Byte] < Sync =
      Sync.defer {
        val buffer = new Array[Byte](count)
        random.nextBytes(buffer)
        Chunk.from(buffer)
      }

  /** Negotiate runs on each backend here. Only the WebSocket needs the check. */
  def beforeNegotiate: Unit < (Sync & Abort[TransportFailure]) = ()

  /** The transport of `kyo-net`, or the reason why the WebSocket does not run on it. */
  def transport: Transport < (Sync & Abort[TransportFailure]) =
    Sync.defer(NetPlatform.transport).map { transport =>
      checkBackend(transport.getClass.getName, sys.props.get(BackendProperty)) match
        case Present(refused) => Abort.fail(refused)
        case Absent => transport
    }

  /** Refuse a `kyo-net` backend that the WebSocket is not proven on. The close of a connection
    * frees its descriptor at once on NIO and on `epoll`; on `io_uring` it does not.
    */
  def checkBackend(transportClass: String, forced: Option[String]): Maybe[TransportFailure] =
    val forcedName = forced.map(_.trim.toLowerCase(java.util.Locale.ROOT)).filter(_.nonEmpty)
    if transportClass == NioTransportClass then Absent
    else if forcedName.contains("nio") || forcedName.contains("epoll") then Absent
    else Present(KyoNetTransport.UnsupportedBackend)
end NetHost
