package moonrockz.lander

import kyo.{Scope, Sync, <}
import moonrockz.lander.hosting.{SignalKind, Signals}
import sun.misc.{Signal, SignalHandler}
import scala.util.control.NonFatal

/** Process-wide ownership is confined to the standalone Linux worker. */
private[lander] object WorkerSignals:
  /** The one lease that has the signals of this process. The monitor of this object guards it and
    * the stage of each lease.
    */
  private var owner = Option.empty[Lease]
  private val supported = sys.props.get("os.name").contains("Linux")
  val platform: Signals = if supported then new Adapter(Signal.handle) else Signals.none

  /** The handlers that a lease replaced, the last one first. */
  private type Replaced = List[(Signal, SignalHandler)]

  /** The life of a lease. It only goes forward. */
  private enum Stage:
    /** The next signal asks for a stop. */
    case Listening(replaced: Replaced)

    /** A stop was asked for, and the next signal ends the process at once. */
    case Stopping(replaced: Replaced)

    /** The handlers from before are back. A signal that comes late does nothing. */
    case Released

  final private class Lease(
      swap: (Signal, SignalHandler) => SignalHandler,
      receive: SignalKind => Unit < Sync
  ):
    private var stage: Stage = Stage.Listening(Nil)

    private def handle(kind: SignalKind): Unit = WorkerSignals.synchronized {
      import kyo.AllowUnsafe.embrace.danger
      stage match
        case Stage.Listening(replaced) =>
          stage = Stage.Stopping(replaced)
          Sync.Unsafe.evalOrThrow(receive(kind))
        case Stage.Stopping(_) => Runtime.getRuntime.halt(kind.status)
        case Stage.Released => ()
    }

    private def register(name: String, kind: SignalKind): Boolean =
      val signal = new Signal(name)
      val old = swap(signal, _ => handle(kind))
      stage = stage match
        case Stage.Listening(replaced) => Stage.Listening((signal, old) :: replaced)
        // `acquire` holds the monitor, so no signal is handled and no close runs before it ends.
        case later => later
      // HotSpot can preserve an inherited SIG_IGN even though handle returned normally.
      old != SignalHandler.SIG_IGN

    /** Take the signals, or give `false` when another lease has them or a handler is refused. */
    def acquire(): Boolean = WorkerSignals.synchronized {
      if owner.isDefined then false
      else
        owner = Some(this)
        try
          val acquired =
            register("INT", SignalKind.Interrupt) && register("TERM", SignalKind.Terminate)
          if !acquired then close()
          acquired
        catch
          case NonFatal(_) =>
            close()
            false
    }

    def close(): Unit = WorkerSignals.synchronized {
      val replaced = stage match
        case Stage.Listening(replaced) => replaced
        case Stage.Stopping(replaced) => replaced
        case Stage.Released => Nil
      stage = Stage.Released
      try
        replaced.foreach { (signal, old) =>
          val _ = swap(signal, old)
        }
      finally if owner.contains(this) then owner = None
    }
  end Lease

  final private[lander] class Adapter(swap: (Signal, SignalHandler) => SignalHandler)
      extends Signals:
    def install(receive: SignalKind => Unit < Sync): Boolean < (Sync & Scope) =
      Scope
        .acquireRelease(Sync.defer {
          val lease = new Lease(swap, receive)
          Option.when(lease.acquire())(lease)
        })(lease => Sync.defer(lease.foreach(_.close())))
        .map(_.isDefined)
end WorkerSignals
