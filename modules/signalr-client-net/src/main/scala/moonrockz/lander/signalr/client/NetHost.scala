package moonrockz.lander.signalr.client

import kyo.*
import kyo.net.{NetBackendUnavailableException, NetPlatform, Transport}
import moonrockz.lander.signalr.client.wire.WireEntropy
import scala.scalanative.meta.LinktimeInfo
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/** What `KyoNetTransport` needs of its target, on Scala Native. The JVM has an object with the same
  * members.
  *
  * Linux runs on `epoll` and macOS on `kqueue`. `kyo-net` prefers `io_uring` on a Linux machine
  * that has it, and there the close of a connection keeps its descriptor while the peer does not
  * read.
  */
private[client] object NetHost:
  /** The name that forces a backend: a system property, or the variable `KYO_NET_BACKEND`. */
  private val BackendName = "kyo.net.backend"

  /** Most bytes that one call of `getentropy` gives. */
  private val EntropyCall = 256

  /** The smallest queue depth of an `io_uring` that `kyo-net` asks for. A machine that refuses it
    * refuses each deeper one, so a wrong answer can only be `Ready`.
    */
  private val RingDepth = 256

  /** Whether `kyo-net` can run on `io_uring` in this process. */
  enum Ring derives CanEqual:
    case Ready, Missing

  /** Random source of the operating system. An error of it is a panic: a masking key that a reader
    * can guess must not leave the client.
    */
  object entropy extends WireEntropy:
    def bytes(count: Int): Chunk[Byte] < Sync =
      Sync.defer {
        val buffer = new Array[Byte](count)
        var filled = 0
        while filled < count do
          val part = math.min(EntropyCall, count - filled)
          if SystemEntropy.getentropy(buffer.at(filled), part.toCSize) != 0 then
            throw new IllegalStateException("The operating system gave no random bytes")
          filled += part
        Chunk.from(buffer)
      }

  /** Negotiate loads `kyo-net` through `kyo-http`, so the backend is settled before it. */
  def beforeNegotiate: Unit < (Sync & Abort[TransportFailure]) = transport.unit

  /** The transport of `kyo-net`, or the reason why this client does not run on it. */
  def transport: Transport < (Sync & Abort[TransportFailure]) =
    if LinktimeInfo.isMac then build
    else if LinktimeInfo.isLinux then
      for
        _ <- Sync.defer(chooseEpoll())
        // A refused name must not load `kyo-net`: its choice stays for the whole process.
        _ <- accepted(loadedName.getOrElse(chosenName))
        built <- build
        // Another fiber can have loaded `kyo-net` before the choice above.
        _ <- accepted(loadedName.getOrElse(chosenName))
      yield built
    else Abort.fail(KyoNetTransport.UnsupportedBackend)

  /** The reason why this client does not run where `kyo-net` read this name. */
  def judge(name: String, ring: => Ring): Maybe[TransportFailure] = name match
    case "epoll" => Absent
    case "io_uring" | "kqueue" => Present(KyoNetTransport.UnsupportedBackend)
    // No name, or one that `kyo-net` does not know. It then takes the best backend that it finds.
    case _ =>
      ring match
        case Ring.Missing => Absent
        case Ring.Ready => Present(KyoNetTransport.UnsupportedBackend)

  /** The answer of the C function that `kyo-net` asks for its own choice. It does not change while
    * the process runs, and `kyo-net` keeps its first answer too.
    */
  lazy val ring: Ring =
    if KyoNetShim.kyo_uring_probe_available(RingDepth) != 0 then Ring.Ready else Ring.Missing

  /** The name that `kyo-net` read when it loaded, and `None` before that. */
  private def loadedName: Option[String] =
    Flag.get(BackendName).collect { case flag: StaticFlag[?] => flag.value.toString }

  /** The name that the program chose, and an empty one when it chose none. */
  private def chosenName: String = Flag(BackendName, "")

  private def chooseEpoll(): Unit =
    if loadedName.isEmpty && chosenName.isEmpty then
      val _ = java.lang.System.setProperty(BackendName, "epoll")

  private def accepted(name: => String): Unit < (Sync & Abort[TransportFailure]) =
    Sync.defer(judge(name, ring)).map {
      case Present(refused) => Abort.fail(refused)
      case Absent => ()
    }

  private def build: Transport < (Sync & Abort[TransportFailure]) =
    Abort
      .run[NetBackendUnavailableException](
        Abort.catching[NetBackendUnavailableException](Sync.defer(NetPlatform.transport))
      )
      .map {
        case Result.Success(transport) => transport
        case Result.Failure(_) => Abort.fail(KyoNetTransport.UnsupportedBackend)
        case Result.Panic(error) => Abort.panic(error)
      }
end NetHost

/** `getentropy` of the C library: glibc 2.25, musl 1.1.20, macOS 10.12. */
@extern
private object SystemEntropy:
  def getentropy(buffer: Ptr[Byte], length: CSize): CInt = extern

/** A function of the C sources of `kyo-net`. It is not a public API of Kyo: a version without it
  * fails the link of a program.
  */
@extern
private object KyoNetShim:
  def kyo_uring_probe_available(depth: CInt): CInt = extern
