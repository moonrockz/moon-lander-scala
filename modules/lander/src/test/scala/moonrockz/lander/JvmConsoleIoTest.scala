package moonrockz.lander

import java.io.{FileOutputStream, PrintStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import kyo.*
import moonrockz.lander.logging.ConsoleIo
import moonrockz.lander.logging.tck.{Captured, ConsoleIoContract}

/** The console scenarios of the TCK on the JVM adapter. Its two streams lead to files. */
class JvmConsoleIoTest extends ConsoleIoContract:
  private def file(name: String): Path < (Async & Scope) =
    Scope.acquireRelease(Sync.defer(Files.createTempFile("lander-console-", name)))(made =>
      Sync.defer { val _ = Files.deleteIfExists(made) }
    )

  private def stream(path: Path): PrintStream < (Async & Scope) =
    Scope.acquireRelease(Sync.defer(new PrintStream(new FileOutputStream(path.toFile))))(open =>
      Sync.defer(open.close())
    )

  def captured(use: ConsoleIo => Unit < (Async & Scope)): Captured < (Async & Scope) =
    for
      out <- file(".out")
      err <- file(".err")
      // The streams close before the test reads the files and before their scope deletes them.
      _ <- Scope.run {
        for
          first <- stream(out)
          second <- stream(err)
          _ <- use(JvmLogging.consoleIo(first, second))
        yield ()
      }
    yield Captured(Files.readString(out, UTF_8), Files.readString(err, UTF_8))

  // The adapter gets a stream whose file is closed, because Java has no pipe without a reader.
  def unread[A](use: ConsoleIo => A < (Async & Scope)): A < (Async & Scope) =
    file(".err").map { path =>
      val closed = new FileOutputStream(path.toFile)
      closed.close()
      use(JvmLogging.consoleIo(java.lang.System.out, new PrintStream(closed)))
    }

  "a run that fails closes both streams" in
    ConsoleIoContract
      .afterFailure(this)
      .map(writes => assert(writes.size == 2 && writes.forall(_.isFailure), writes.toString))
end JvmConsoleIoTest
