package moonrockz.lander.hosting

import kyo.{Scope, Sync, <}
import scala.scalanative.unsafe.*

/** The signals of this process, for a program that owns its process. */
object ProcessSignals:
  /** The signals of a Scala Native program. On Linux and macOS, SIGINT asks for a stop as
    * `Interrupt`, SIGTERM as `Terminate` and SIGQUIT as `Quit`. On Windows, Ctrl+C, the close of the
    * console and Ctrl+Break do the same. A second one ends the process at once with its own status,
    * also while the program runs code that never yields. The actions from before come back with the
    * end of the scope.
    *
    * After the close of its console, Windows gives a process no other event, and ends it after its
    * own time limit, which is five seconds by default.
    *
    * The installation gives `false` while another run has the signals.
    */
  val platform: Signals = new Signals:
    def install(receive: SignalKind => Unit < Sync): Boolean < (Sync & Scope) =
      Scope
        .acquireRelease(Sync.defer(Lease.acquire(receive)))(lease =>
          Sync.defer(lease.foreach(_.close()))
        )
        .map(_.isDefined)

  /** A number of `moonrockz_lander_signals.c`. Any other number is no signal. */
  private[hosting] def kind(code: Int): Option[SignalKind] =
    code match
      case 1 => Some(SignalKind.Interrupt)
      case 2 => Some(SignalKind.Terminate)
      case 3 => Some(SignalKind.Quit)
      case _ => None

  /** The proof that this program has the signals. Only a successful installation makes one. */
  final private class LeaseId private (number: CInt):
    /** Wait for the first signal, or for `restore`, which gives `None`. */
    def await(): Option[SignalKind] = kind(SignalGlue.await(number))
    def restore(): Unit = SignalGlue.restore(number)
    def free(): Unit = SignalGlue.free(number)

  private object LeaseId:
    def install(): Option[LeaseId] =
      val number = SignalGlue.install()
      Option.when(number >= 0)(new LeaseId(number))

  /** One hold on the signals. The C source has its state, because a signal handler may touch
    * nothing of Scala. The thread of the lease waits there for the first signal, or for the
    * release.
    */
  final private class Lease(id: LeaseId, waiting: Thread):
    def close(): Unit =
      id.restore()
      // The thread ends before the signals are free, so it takes no message of the next lease.
      waiting.join()
      id.free()

  private object Lease:
    def acquire(receive: SignalKind => Unit < Sync): Option[Lease] =
      LeaseId.install().map { id =>
        val waiting = new Thread(() =>
          id.await().foreach { first =>
            import kyo.AllowUnsafe.embrace.danger
            Sync.Unsafe.evalOrThrow(receive(first))
          }
        )
        waiting.setDaemon(true)
        waiting.start()
        new Lease(id, waiting)
      }
end ProcessSignals

/** The functions of `moonrockz_lander_signals.c`. */
@extern
private[hosting] object SignalGlue:
  /** Take the signals: the number of the lease, or -1 when it cannot have them. */
  @name("moonrockz_lander_signals_install")
  def install(): CInt = extern

  /** Wait for the first signal of the lease: its kind, or 0 after `restore`. */
  @blocking
  @name("moonrockz_lander_signals_await")
  def await(lease: CInt): CInt = extern

  /** Put the actions from before back, and wake the thread that waits. */
  @name("moonrockz_lander_signals_restore")
  def restore(lease: CInt): Unit = extern

  /** Let the next lease take the signals. */
  @name("moonrockz_lander_signals_free")
  def free(lease: CInt): Unit = extern
end SignalGlue
