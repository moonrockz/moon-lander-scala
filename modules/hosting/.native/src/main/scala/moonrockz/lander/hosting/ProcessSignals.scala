package moonrockz.lander.hosting

import kyo.{Scope, Sync, <}
import scala.scalanative.unsafe.*

/** The signals of this process, for a program that owns its process. */
object ProcessSignals:
  /** The signals of a Scala Native program on Linux and macOS: SIGINT asks for a stop as
    * `Interrupt`, SIGTERM as `Terminate` and SIGQUIT as `Quit`. A second one ends the process at
    * once with its own status, also while the program runs code that never yields. The actions from
    * before come back with the end of the scope.
    *
    * The installation gives `false` while another run has the signals, and on a platform with no
    * POSIX signals, such as Windows.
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

  /** One hold on the signals. The C source has its state, because a signal handler may touch
    * nothing of Scala. The thread of the lease waits there for the first signal, or for the
    * release.
    */
  final private class Lease(number: Int, waiting: Thread):
    def close(): Unit =
      SignalGlue.restore(number)
      // The thread ends before the signals are free, so it takes no message of the next lease.
      waiting.join()
      SignalGlue.free(number)

  private object Lease:
    def acquire(receive: SignalKind => Unit < Sync): Option[Lease] =
      val number = SignalGlue.install()
      Option.when(number >= 0) {
        val waiting = new Thread(() =>
          kind(SignalGlue.await(number)).foreach { first =>
            import kyo.AllowUnsafe.embrace.danger
            Sync.Unsafe.evalOrThrow(receive(first))
          }
        )
        waiting.setDaemon(true)
        waiting.start()
        new Lease(number, waiting)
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
