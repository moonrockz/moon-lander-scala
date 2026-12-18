package moonrockz.lander

import kyo.{Scope, Sync, <}
import moonrockz.lander.hosting.{SignalKind, Signals}
import sun.misc.{Signal, SignalHandler}
import scala.util.control.NonFatal

/** Process-wide ownership is confined to the standalone Linux worker. */
private[lander] object WorkerSignals:
  private var owned = false
  private val supported = sys.props.get("os.name").contains("Linux")
  val platform: Signals = if supported then new Adapter(Signal.handle) else Signals.none

  final private[lander] class Adapter(swap: (Signal, SignalHandler) => SignalHandler)
      extends Signals:
    final private class Lease(receive: SignalKind => Unit < Sync):
      private var previous = List.empty[(Signal, SignalHandler)]
      private var active = true
      private var stopping = false

      private def handle(kind: SignalKind): Unit = WorkerSignals.synchronized {
        import kyo.AllowUnsafe.embrace.danger
        if active then
          if stopping then Runtime.getRuntime.halt(kind.status)
          else
            stopping = true
            Sync.Unsafe.evalOrThrow(receive(kind))
      }

      private def register(name: String, kind: SignalKind): Boolean =
        val signal = new Signal(name)
        val old = swap(signal, _ => handle(kind))
        previous = (signal, old) :: previous
        // HotSpot can preserve an inherited SIG_IGN even though handle returned normally.
        old != SignalHandler.SIG_IGN

      def acquire(): Boolean = WorkerSignals.synchronized {
        if owned then false
        else
          owned = true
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
        active = false
        try
          previous.foreach { (signal, old) =>
            val _ = swap(signal, old)
          }
        finally owned = false
      }
    end Lease

    def install(receive: SignalKind => Unit < Sync): Boolean < (Sync & Scope) =
      Scope
        .acquireRelease(Sync.defer {
          val lease = new Lease(receive)
          Option.when(lease.acquire())(lease)
        })(lease => Sync.defer(lease.foreach(_.close())))
        .map(_.isDefined)
  end Adapter
end WorkerSignals
