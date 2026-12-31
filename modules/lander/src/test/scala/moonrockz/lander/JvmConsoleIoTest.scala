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

  def captured(use: ConsoleIo => Unit < (Async & Scope)): Captured < (Async & Scope) =
    for
      out <- file(".out")
      err <- file(".err")
      streams = List(out, err).map(path => new PrintStream(new FileOutputStream(path.toFile)))
      _ <- use(JvmLogging.consoleIo(streams(0), streams(1)))
    yield
      streams.foreach(_.close())
      Captured(Files.readString(out, UTF_8), Files.readString(err, UTF_8))

  // The adapter gets a stream whose file is closed, because Java has no pipe without a reader.
  def unread[A](use: ConsoleIo => A < (Async & Scope)): A < (Async & Scope) =
    file(".err").map { path =>
      val closed = new FileOutputStream(path.toFile)
      closed.close()
      use(JvmLogging.consoleIo(java.lang.System.out, new PrintStream(closed)))
    }
end JvmConsoleIoTest
