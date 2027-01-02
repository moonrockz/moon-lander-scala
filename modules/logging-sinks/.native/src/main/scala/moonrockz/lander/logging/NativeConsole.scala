package moonrockz.lander.logging

import kyo.{Async, Result, Sync, <}
import scala.scalanative.unsafe.*

/** The console of the process, for Scala Native. */
object NativeConsole:
  /** The console of this process, through the standard streams of the operating system.
    *
    * A write goes past the buffer of `System.out` and `System.err`, and it waits for a reader that
    * is slow. A stream whose reader is gone gives a failed write, and no signal ends the process.
    */
  val consoleIo: ConsoleIo = NativeConsoleIo

/** The destinations of logging settings on Scala Native. */
object NativeLogging:
  /** The console and the files of `settings`, on this process. */
  def outputs(settings: LoggingSettings[LogDirectory]): Vector[Destination] =
    LoggingOutputs.of(settings, NativeConsole.consoleIo, () => NativeFiles.fileIo())

/** The functions of `moonrockz_lander_console.c`, which has the meaning of each result. */
@extern
private[logging] object ConsoleGlue:
  @name("moonrockz_lander_console_terminal")
  def terminal(stream: CInt): CInt = extern

  @blocking
  @name("moonrockz_lander_console_write")
  def write(stream: CInt, bytes: Ptr[Byte], length: CInt, written: Ptr[CInt]): CInt = extern

private object NativeConsoleIo extends ConsoleIo:
  private def number(stream: Stream): Int = stream match
    case Stream.Stdout => 1
    case Stream.Stderr => 2

  def terminal(stream: Stream): TerminalCapability = ConsoleGlue.terminal(number(stream)) match
    case 0 => TerminalCapability.Redirected
    case 1 => TerminalCapability.PlainTerminal
    case 2 => TerminalCapability.ColorTerminal
    case _ => TerminalCapability.Unknown

  def hint: ColorHint = ColorHint.of(sys.env.get)

  // One write at a time on each stream, so no other session writes between two parts of a text.
  private val stdout = new Object
  private val stderr = new Object

  def write(stream: Stream, text: String): Result[String, Unit] < Async = Sync.defer {
    val bytes = Utf8.encode(text)
    val gate = stream match
      case Stream.Stdout => stdout
      case Stream.Stderr => stderr
    if bytes.isEmpty then Result.succeed(())
    else
      gate.synchronized {
        val written = stackalloc[CInt]()
        val code = ConsoleGlue.write(number(stream), bytes.at(0), bytes.length, written)
        if code == 0 then Result.succeed(())
        else
          val reason = NativeCalls.error("write", code).text
          Result.fail(if !written > 0 then s"$reason (after ${!written} bytes)" else reason)
      }
  }
end NativeConsoleIo
