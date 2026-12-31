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

  /** The event that Node.js has for each kind on this platform. */
  private def events(windows: Boolean): List[(String, SignalKind)] =
    if windows then
      List(
        "SIGINT" -> SignalKind.Interrupt,
        "SIGHUP" -> SignalKind.Terminate,
        "SIGBREAK" -> SignalKind.Quit
      )
    else
      List(
        "SIGINT" -> SignalKind.Interrupt,
        "SIGTERM" -> SignalKind.Terminate,
        "SIGQUIT" -> SignalKind.Quit
      )

  private type Listener = js.Function0[Unit]
  private type Listeners = List[(String, Listener)]

  final private class Lease(process: js.Dynamic, receive: SignalKind => Unit < Sync):
    private var hold: SignalHold[Listeners] = SignalHold.Listening(Nil)

    private def handle(kind: SignalKind): Unit =
      import kyo.AllowUnsafe.embrace.danger
      val (next, action) = SignalHold.signal(hold)
      hold = next
      action match
        case SignalAction.RequestStop => Sync.Unsafe.evalOrThrow(receive(kind))
        case SignalAction.EndProcess =>
          val _ = process.exit(kind.status)
        case SignalAction.Ignore => ()

    private def register(name: String, kind: SignalKind): Unit =
      val listener: Listener = () => handle(kind)
      val _ = process.on(name, listener)
      hold = hold match
        case SignalHold.Listening(added) => SignalHold.Listening((name, listener) :: added)
        // No listener runs before `acquire` ends.
        case later => later

    /** Take the signals, or give `false` when another lease has them or Node.js refuses one. */
    def acquire(): Boolean =
      if owner.isDefined then false
      else
        owner = Some(this)
        try
          events("" + process.platform == "win32").foreach(register)
          true
        catch
          case NonFatal(_) =>
            close()
            false

    def close(): Unit =
      val added = SignalHold.held(hold).getOrElse(Nil)
      hold = SignalHold.Released
      try
        added.foreach { (name, listener) =>
          val _ = process.off(name, listener)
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
