package moonrockz.lander.logging.tck

import kyo.*
import moonrockz.lander.logging.*
import scala.scalanative.meta.LinktimeInfo
import scala.scalanative.unsafe.*

/** The functions of `moonrockz_lander_console_test.c`, which has the meaning of each result. */
@extern
private object ConsoleTestGlue:
  @name("moonrockz_lander_console_test_redirect")
  def redirect(stream: CInt, path: CString): CInt = extern
  @name("moonrockz_lander_console_test_restore")
  def restore(stream: CInt, saved: CInt): Unit = extern
  @name("moonrockz_lander_console_test_signal")
  def signal(): CInt = extern
  @blocking
  @name("moonrockz_lander_console_test_worker")
  def worker(): CInt = extern
  @blocking
  @name("moonrockz_lander_console_test_terminal")
  def terminal(): CInt = extern
  @blocking
  @name("moonrockz_lander_console_test_slow")
  def slow(): CInt = extern
end ConsoleTestGlue

/** The console scenarios of the TCK on the Scala Native adapter, on the standard streams of the
  * test process, and the rules that only this adapter has.
  */
class NativeConsoleIoTest extends ConsoleIoContract with NativeRealFiles:
  private def redirected(stream: Int, path: String): Unit < (Async & Scope) =
    Scope
      .acquireRelease(Sync.defer {
        val saved = Zone.acquire(implicit zone => ConsoleTestGlue.redirect(stream, toCString(path)))
        if saved < 0 then sys.error(s"stream $stream cannot be redirected")
        saved
      })(saved => Sync.defer(ConsoleTestGlue.restore(stream, saved)))
      .unit

  def captured(use: ConsoleIo => Unit < (Async & Scope)): Captured < (Async & Scope) =
    emptyDirectory.map { directory =>
      Scope
        .run(
          redirected(1, s"${directory.value}/out")
            .andThen(redirected(2, s"${directory.value}/err"))
            .andThen(use(NativeConsole.consoleIo))
        )
        .andThen(
          for
            out <- read(directory, "out")
            err <- read(directory, "err")
          yield Captured(out.getOrElse("no file"), err.getOrElse("no file"))
        )
    }

  def unread[A](use: ConsoleIo => A < (Async & Scope)): A < (Async & Scope) =
    Scope.run(redirected(2, "").andThen(use(NativeConsole.consoleIo)))

  "R608 a write to a pipe without a reader leaves no signal and changes no action" in
    Scope
      .run(unread(_.write(moonrockz.lander.logging.Stream.Stderr, "text")))
      .map(result => assert(result.isFailure && ConsoleTestGlue.signal() == 1))

  if !LinktimeInfo.isWindows then
    "R608 a worker writing to a closed pipe preserves the signal and pipe settings" in
      assert(ConsoleTestGlue.worker() == 0)

  "R608 a real terminal shows colors and each character" in
    assert(ConsoleTestGlue.terminal() == 0)

  "R608 a stream that cannot take all bytes at once gets the rest later" in
    assert(ConsoleTestGlue.slow() == 0)
end NativeConsoleIoTest
