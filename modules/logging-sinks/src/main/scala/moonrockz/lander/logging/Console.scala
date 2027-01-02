package moonrockz.lander.logging

import kyo.{Abort, Async, Result, <}

/** What the runtime knows about the terminal of a console stream. */
enum TerminalCapability derives CanEqual:
  /** The stream is a terminal that shows colors. */
  case ColorTerminal

  /** The stream is a terminal without colors. */
  case PlainTerminal

  /** The stream goes to a file or a pipe. */
  case Redirected

  /** The runtime cannot tell. */
  case Unknown

/** What the environment of the process says about colors. It counts only for `Color.Auto`. */
enum ColorHint derives CanEqual:
  /** Nothing in the environment is against colors. */
  case Permitted

  /** `NO_COLOR` has a value, or `TERM` is `dumb`. */
  case Refused

object ColorHint:
  /** The hint of an environment. An empty `NO_COLOR` counts as none. */
  def of(variable: String => Option[String]): ColorHint =
    if variable("NO_COLOR").exists(_.nonEmpty) || variable("TERM").contains("dumb") then Refused
    else Permitted

/** When the console writes ANSI styles. */
enum Color:
  /** Only when the stream is a terminal that shows colors and the environment is not against it. */
  case Auto

  /** Always, by explicit request. */
  case Always

  case Never

  /** True when a console with this mode writes styles. */
  def styles(terminal: TerminalCapability, hint: ColorHint): Boolean = this match
    case Always => true
    case Never => false
    case Auto => terminal == TerminalCapability.ColorTerminal && hint == ColorHint.Permitted

/** The console of a process, as the console destination sees it. */
trait ConsoleIo:
  /** What `stream` is now. On Windows this also asks a console to show ANSI styles. */
  def terminal(stream: Stream): TerminalCapability

  /** What the environment says about colors now. */
  def hint: ColorHint

  /** Write all of `text` to `stream` as UTF-8, and complete when the operating system has it. A
    * failure is an error text. No other write of this process through a `ConsoleIo` goes between
    * two parts of `text`.
    */
  def write(stream: Stream, text: String): Result[String, Unit] < Async

object ConsoleOutput:
  /** The session destination of a console on `io`. The theme is selected one time, here, from the
    * settings, the terminal of the stream and the environment.
    */
  def destination(settings: ConsoleSettings, io: ConsoleIo): Destination =
    val stream = settings.stream
    val theme = settings.color match
      case Color.Never => Theme.Plain
      case Color.Auto | Color.Always => settings.renderTheme(io.terminal(stream), io.hint)
    Destination(
      SinkTarget.Console(stream),
      record => Format.console(record, theme, settings.context),
      (_, text) =>
        io.write(stream, text).map {
          case Result.Success(_) => ()
          case Result.Failure(detail) =>
            Abort.fail(SinkFault(SinkOperation.Write, None, detail))
          case Result.Panic(error) => Abort.panic(error)
        },
      rules = settings.filter
    )
  end destination
end ConsoleOutput

/** The destinations of logging settings: the console first, then the files in their order. */
object LoggingOutputs:
  /** @param files
    *   gives a new file system port for each file set, because one port serves one writer
    */
  def of[P](
      settings: LoggingSettings[P],
      console: ConsoleIo,
      files: () => FileIo[P]
  ): Vector[Destination] =
    settings.console.map(ConsoleOutput.destination(_, console)).toVector ++
      settings.files.map(FileOutput.destination(_, files()))
