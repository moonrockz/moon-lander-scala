package moonrockz.lander.hosting

import kyo.{Scope, Sync, <}
import sun.misc.{Signal, SignalHandler}
import scala.util.control.NonFatal

/** The signals of this process, for a program that owns its process. */
object ProcessSignals:
  // The one lease that has the signals. The monitor of this object guards it and the hold of each
  // lease.
  private var owner = Option.empty[Lease]

  /** The signals of the JVM: SIGINT asks for a stop as `Interrupt` and SIGTERM as `Terminate`. On
    * Windows these are Ctrl-C and the close of the console. A second one ends the process at once
    * with its own status. The handlers from before come back with the end of the scope.
    *
    * The close of the console gives a stop no time on Windows: the system ends the process when the
    * JVM has taken the event. A measured host ended with `0xC000013A` before its stop completed
    * (PORTING.md J3.5).
    *
    * The JVM keeps SIGQUIT, and Ctrl-Break on Windows, for its thread dump, so no `Quit` comes from
    * here.
    *
    * The installation gives `false` while another run has the signals, when the process was started
    * with one of them ignored, and when the JVM refuses a handler, as with the option `-Xrs`.
    */
  val platform: Signals = new Adapter(Signal.handle)

  /** A signal that the JVM lets a program handle, with the kind that it always means. */
  private enum HandledSignal(name: String, val kind: SignalKind):
    case Interrupt extends HandledSignal("INT", SignalKind.Interrupt)
    case Terminate extends HandledSignal("TERM", SignalKind.Terminate)
    def toSignal: Signal = new Signal(name)

  /** The handlers that a lease replaced, the last one first. */
  private type Replaced = List[(Signal, SignalHandler)]

  final private class Lease(
      swap: (Signal, SignalHandler) => SignalHandler,
      receive: SignalKind => Unit < Sync
  ):
    private var hold: SignalHold[Replaced] = SignalHold.Listening(Nil)

    private def handle(kind: SignalKind): Unit = ProcessSignals.synchronized {
      import kyo.AllowUnsafe.embrace.danger
      val (next, action) = SignalHold.signal(hold)
      hold = next
      action match
        case SignalAction.RequestStop => Sync.Unsafe.evalOrThrow(receive(kind))
        case SignalAction.EndProcess => Runtime.getRuntime.halt(kind.haltStatus)
        case SignalAction.Ignore => ()
    }

    private def register(handled: HandledSignal): Boolean =
      val signal = handled.toSignal
      val old = swap(signal, _ => handle(handled.kind))
      hold = SignalHold.add(hold, (signal, old))
      // HotSpot can preserve an inherited SIG_IGN even though handle returned normally. The JVM
      // gives the one `SIG_IGN` object for it, so the test is one of identity. `equals` would run
      // code of the handler from before: the handler of a `KyoApp` is a proxy that takes each
      // call with an argument for its signal, and ends the program with 130.
      !(old eq SignalHandler.SIG_IGN)

    /** Take the signals, or give `false` when another lease has them or a handler is refused. */
    def acquire(): Boolean = ProcessSignals.synchronized {
      if owner.isDefined then false
      else
        owner = Some(this)
        try
          val acquired = HandledSignal.values.forall(register)
          if !acquired then close()
          acquired
        catch
          case NonFatal(_) =>
            close()
            false
    }

    def close(): Unit = ProcessSignals.synchronized {
      val replaced = SignalHold.held(hold).getOrElse(Nil)
      hold = SignalHold.Released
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
end ProcessSignals
