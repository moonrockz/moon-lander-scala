package moonrockz.lander.signalr.net

import java.io.IOException
import java.nio.file.{Files, Path}
import kyo.*
import kyo.net.{NetBackendUnavailableException, NetPlatform, Transport}
import scala.jdk.CollectionConverters.*
import scala.scalanative.meta.LinktimeInfo
import scala.scalanative.unsafe.*

/** The transport of `kyo-net` that the SignalR client and the SignalR server run on, on Scala
  * Native. `kyo-net` has one transport for a process, so both take it here.
  *
  * They run on Linux, on `epoll`. `kyo-net` prefers `io_uring` on a machine that has it, and there
  * the close of a connection keeps its descriptor while the peer does not read.
  *
  * macOS is refused. The published `kyo-net` 1.0.0-RC7 opens no connection there, because it holds
  * stubs in the place of its `kqueue` bindings ([[https://github.com/getkyo/kyo/issues/2283 Kyo
  * issue 2283]]).
  */
private[signalr] object NetBackend:
  /** Why `kyo-net` gives no transport that a SignalR program runs on. */
  enum Refusal derives CanEqual:
    /** The system is not Linux. */
    case OtherSystem

    /** The program named a backend that is not `epoll`. */
    case OtherName

    /** No name decides, and this machine makes `kyo-net` take `io_uring`. */
    case RingChosen

    /** `kyo-net` cannot run on `epoll` here. */
    case NoBackend

  /** The name that forces a backend: a system property, or the variable `KYO_NET_BACKEND`. */
  private val BackendName = "kyo.net.backend"

  /** The smallest queue depth of an `io_uring` that `kyo-net` asks for. A machine that refuses it
    * refuses each deeper one.
    */
  private val RingDepth = 256

  /** Whether `kyo-net` can run on `io_uring` in this process. */
  enum Ring derives CanEqual:
    case Ready, Missing

  /** The name of a backend as `kyo-net` takes it: it compares the text as it is. `Unknown` is a
    * name that `kyo-net` does not know: it then chooses as if the program named none. It holds no
    * text, so a name that `kyo-net` knows cannot pass as an unknown one.
    */
  enum NamedBackend derives CanEqual:
    case Unnamed, Epoll, IoUring, Kqueue, Unknown

  object NamedBackend:
    def of(text: String): NamedBackend = text match
      case "" => Unnamed
      case "epoll" => Epoll
      case "io_uring" => IoUring
      case "kqueue" => Kqueue
      case _ => Unknown

  /** Which name decides. `kyo-net` reads it one time, when it loads, and a later change of the
    * property has no effect.
    */
  private enum Deciding derives CanEqual:
    /** `kyo-net` did not load yet and will read this name. */
    case Open(chosen: NamedBackend)

    /** `kyo-net` read this name. */
    case Settled(read: NamedBackend)

    def backend: NamedBackend = this match
      case Open(chosen) => chosen
      case Settled(read) => read

  private object Deciding:
    def now(): Deciding =
      Flag.get(BackendName).collect { case flag: StaticFlag[?] => flag.value.toString } match
        case Some(read) => Settled(NamedBackend.of(read))
        case None => Open(NamedBackend.of(Flag(BackendName, "")))

  /** The transport of `kyo-net`, or the reason why a SignalR program does not run on it. */
  def transport: Transport < (Sync & Abort[Refusal]) =
    if LinktimeInfo.isLinux then
      for
        _ <- Sync.defer(chooseEpoll())
        // A refused name must not load `kyo-net`: its choice stays for the whole process.
        _ <- accepted
        built <- build
        // Another fiber can have loaded `kyo-net` before the choice above.
        _ <- accepted
      yield built
    else Abort.fail(Refusal.OtherSystem)

  /** The reason why a SignalR program does not run where this name decides. */
  def judge(backend: NamedBackend, ring: => Ring): Maybe[Refusal] = backend match
    case NamedBackend.Epoll => Absent
    case NamedBackend.IoUring | NamedBackend.Kqueue => Present(Refusal.OtherName)
    // `kyo-net` takes the best backend that it finds.
    case NamedBackend.Unnamed | NamedBackend.Unknown =>
      ring match
        case Ring.Missing => Absent
        case Ring.Ready => Present(Refusal.RingChosen)

  /** The C function that `kyo-net` asks for its own choice says it. It says no as well when the
    * process reached a limit, for example by the rings that it holds. So where `kyo-net` already
    * runs, a ring that the process holds decides too.
    */
  private def ringFor(deciding: Deciding): Ring =
    if KyoNetShim.kyo_uring_probe_available(RingDepth) != 0 then Ring.Ready
    else
      deciding match
        case Deciding.Settled(_) if holdsRing() => Ring.Ready
        case _ => Ring.Missing

  /** Whether this process holds an `io_uring`. No, where the system does not say it. */
  private def holdsRing(): Boolean =
    try
      val entries = Files.list(Path.of("/proc/self/fd"))
      try
        entries.iterator.asScala.exists { entry =>
          // The descriptor of this listing is closed when its turn comes.
          try Files.readSymbolicLink(entry).toString.contains("io_uring")
          catch case _: IOException => false
        }
      finally entries.close()
    catch case _: IOException => false

  private def chooseEpoll(): Unit = Deciding.now() match
    case Deciding.Open(NamedBackend.Unnamed) =>
      val _ = java.lang.System.setProperty(BackendName, "epoll")
    case _ => ()

  private def accepted: Unit < (Sync & Abort[Refusal]) =
    Sync
      .defer {
        val deciding = Deciding.now()
        judge(deciding.backend, ringFor(deciding))
      }
      .map {
        case Present(refused) => Abort.fail(refused)
        case Absent => ()
      }

  private def build: Transport < (Sync & Abort[Refusal]) =
    Abort
      .run[NetBackendUnavailableException](
        Abort.catching[NetBackendUnavailableException](Sync.defer(NetPlatform.transport))
      )
      .map {
        case Result.Success(transport) => transport
        case Result.Failure(_) => Abort.fail(Refusal.NoBackend)
        case Result.Panic(error) => Abort.panic(error)
      }
end NetBackend

/** A function of the C sources of `kyo-net`. It is not a public API of Kyo: a version without it
  * fails the link of a program.
  */
@extern
private object KyoNetShim:
  def kyo_uring_probe_available(depth: CInt): CInt = extern
