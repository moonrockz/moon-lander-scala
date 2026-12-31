package moonrockz.lander.hosting

import kyo.{Scope, Sync, <}
import scala.scalajs.js
import scala.util.control.NonFatal

/** The signals of this process, for a program that owns its process. */
object ProcessSignals:
  // The one lease that has the signals. JavaScript has one thread, so nothing guards it.
  private var owner = Option.empty[Lease]

  /** The signals of Node.js and Bun. On Linux and macOS, SIGINT asks for a stop as `Interrupt`,
    * SIGTERM as `Terminate` and SIGQUIT as `Quit`. On Windows, Ctrl-C (SIGINT) is `Interrupt`, the
    * close of the console (SIGHUP) is `Terminate` and Ctrl-Break (SIGBREAK) is `Quit`. A second one
    * ends the process at once with its own status. The listeners go with the end of the scope, and
    * listeners of the program stay as they are.
    *
    * A listener runs only when the JavaScript stack is empty, so a loop that never yields sees no
    * signal.
    *
    * The installation gives `false` while another run has the signals, and in a runtime with no
    * process, such as a browser.
    */
  val platform: Signals = new Adapter(() =>
    if js.typeOf(js.Dynamic.global.process) == "undefined" then js.undefined
    else js.Dynamic.global.process
  )

  /** An event of Node.js for a signal, with the kind that it always means. */
  private enum SignalEvent(val name: String, val kind: SignalKind):
    case Interrupt extends SignalEvent("SIGINT", SignalKind.Interrupt)
    case Terminate extends SignalEvent("SIGTERM", SignalKind.Terminate)
    case Quit extends SignalEvent("SIGQUIT", SignalKind.Quit)
    case ConsoleClose extends SignalEvent("SIGHUP", SignalKind.Terminate)
    case ConsoleBreak extends SignalEvent("SIGBREAK", SignalKind.Quit)

  private object SignalEvent:
    /** The events that the platform of `process` has, one for each kind. */
    def of(process: js.Dynamic): List[SignalEvent] =
      if "" + process.platform == "win32" then List(Interrupt, ConsoleClose, ConsoleBreak)
      else List(Interrupt, Terminate, Quit)

  private type Listener = js.Function0[Unit]
  private type Listeners = List[(SignalEvent, Listener)]

  final private class Lease(process: js.Dynamic, receive: SignalKind => Unit < Sync):
    // The hold has each listener before Node.js gets the first one. `process.on` calls the
    // `newListener` callbacks of the program at once, and one of them can send a signal.
    private val listeners: Listeners =
      SignalEvent.of(process).map(event => (event, () => handle(event.kind)))
    private var hold: SignalHold[Listeners] = SignalHold.Listening(listeners)

    private def handle(kind: SignalKind): Unit =
      import kyo.AllowUnsafe.embrace.danger
      val (next, action) = SignalHold.signal(hold)
      hold = next
      action match
        case SignalAction.RequestStop => Sync.Unsafe.evalOrThrow(receive(kind))
        case SignalAction.EndProcess =>
          val _ = process.exit(kind.haltStatus)
        case SignalAction.Ignore => ()

    /** Take the signals, or give `false` when another lease has them or Node.js refuses one. */
    def acquire(): Boolean =
      if owner.isDefined then false
      else
        owner = Some(this)
        try
          listeners.foreach { (event, listener) =>
            val _ = process.on(event.name, listener)
          }
          true
        catch
          case NonFatal(_) =>
            close()
            false

    def close(): Unit =
      val added = SignalHold.held(hold).getOrElse(Nil)
      hold = SignalHold.Released
      try
        // Node.js ignores the removal of a listener that it never got.
        added.foreach { (event, listener) =>
          val _ = process.off(event.name, listener)
        }
      finally if owner.contains(this) then owner = None
  end Lease

  /** The signals of the process that `found` gives, which a test replaces. */
  final private[hosting] class Adapter(found: () => js.Any) extends Signals:
    private def process: Option[js.Dynamic] =
      val value = found()
      Option
        .when(js.typeOf(value) == "object" && (value.asInstanceOf[AnyRef] ne null))(
          value.asInstanceOf[js.Dynamic]
        )
        .filter(p => js.typeOf(p.on) == "function" && js.typeOf(p.off) == "function")

    def install(receive: SignalKind => Unit < Sync): Boolean < (Sync & Scope) =
      Scope
        .acquireRelease(Sync.defer {
          process.map(new Lease(_, receive)).filter(_.acquire())
        })(lease => Sync.defer(lease.foreach(_.close())))
        .map(_.isDefined)
  end Adapter
end ProcessSignals
