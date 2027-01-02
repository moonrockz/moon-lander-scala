package moonrockz.lander.logging

import java.io.PrintStream
import kyo.{Async, Result, Sync, <}

/** The console of a program on the JVM. */
object JvmConsole:
  /** The console of the process: `System.out` and `System.err` at the time of each write. */
  val consoleIo: ConsoleIo = new JvmConsoleIo(() => System.out, () => System.err)

  /** As `consoleIo`, with the streams of a test. */
  private[lander] def consoleIo(out: PrintStream, err: PrintStream): ConsoleIo =
    new JvmConsoleIo(() => out, () => err)

final private class JvmConsoleIo(stdout: () => PrintStream, stderr: () => PrintStream)
    extends ConsoleIo:
  /** Java tells about a terminal for standard input and output together, and never for standard
    * error.
    */
  def terminal(stream: Stream): TerminalCapability = stream match
    case Stream.Stderr => TerminalCapability.Unknown
    case Stream.Stdout =>
      if Option(System.console()).exists(_.isTerminal) then TerminalCapability.ColorTerminal
      else TerminalCapability.Unknown

  def hint: ColorHint = ColorHint.of(sys.env.get)

  // `PrintStream` keeps the failure of a write and gives no reason. Its lock covers one write.
  def write(stream: Stream, text: String): Result[String, Unit] < Async = Sync.defer {
    val out = stream match
      case Stream.Stderr => stderr()
      case Stream.Stdout => stdout()
    val bytes = JvmText.encode(text)
    out.write(bytes.array, bytes.arrayOffset + bytes.position(), bytes.remaining())
    out.flush()
    if out.checkError() then Result.fail("the stream reports an error") else Result.succeed(())
  }
end JvmConsoleIo
