package moonrockz.lander.logging

import kyo.{Async, Promise, Result, Sync, <}
import scala.scalajs.js
import scala.util.control.NonFatal

/** The console of Node.js or Bun, for Scala.js. */
object NodeConsole:
  /** The console of this process, through `process.stdout` and `process.stderr`.
    *
    * A write completes with the callback of the stream. In a runtime that has no process streams,
    * for example a browser, each write fails with `unavailable` and the terminal is unknown.
    */
  val consoleIo: ConsoleIo = new NodeConsoleIo(
    if js.typeOf(js.Dynamic.global.process) == "undefined" then js.undefined
    else js.Dynamic.global.process
  )

  /** As `consoleIo`, for the given value in place of `process`. */
  private[logging] def consoleIo(process: js.Any): ConsoleIo = new NodeConsoleIo(process)

  /** The error text of a write in a runtime that has no process streams. */
  val unavailable: String = "the console is not available: this runtime has no process streams"
end NodeConsole

/** The destinations of logging settings on Node.js. */
object NodeLogging:
  /** The console and the files of `settings`, on this process. */
  def outputs(settings: LoggingSettings[LogDirectory]): Vector[Destination] =
    LoggingOutputs.of(settings, NodeConsole.consoleIo, () => NodeFiles.fileIo())

final private class NodeConsoleIo(process: js.Any) extends ConsoleIo:
  import NodeConsoleIo.*

  private lazy val stdout: Option[js.Dynamic] = open("stdout")
  private lazy val stderr: Option[js.Dynamic] = open("stderr")

  private def member(name: String): Option[js.Dynamic] =
    present(process).map(_.selectDynamic(name)).flatMap(present)

  /** The stream `name`. A failed write also comes as an `error` event, and Node.js ends a process
    * that does not listen to it. The callback of the write reports the failure.
    */
  private def open(name: String): Option[js.Dynamic] =
    member(name).map { found =>
      val ignore: js.Function1[js.Any, Unit] = _ => ()
      val _ = found.on("error", ignore)
      found
    }

  private def of(stream: Stream): Option[js.Dynamic] = stream match
    case Stream.Stdout => stdout
    case Stream.Stderr => stderr

  /** `hasColors` also reads `NO_COLOR`, `FORCE_COLOR` and `TERM`. */
  def terminal(stream: Stream): TerminalCapability = of(stream) match
    case None => TerminalCapability.Unknown
    case Some(found) =>
      val tty: js.Any = found.isTTY
      if js.isUndefined(tty) || tty == (false: js.Any) then TerminalCapability.Redirected
      else if tty != (true: js.Any) || js.typeOf(found.hasColors) != "function" then
        TerminalCapability.Unknown
      else if found.hasColors().asInstanceOf[Boolean] then TerminalCapability.ColorTerminal
      else TerminalCapability.PlainTerminal

  def hint: ColorHint = ColorHint.of { name =>
    val value: js.Any = member("env").fold(js.undefined: js.Any)(_.selectDynamic(name))
    Option.when(js.typeOf(value) == "string")("" + value)
  }

  // Node.js queues the writes of a stream in their order, each one whole.
  def write(stream: Stream, text: String): Result[String, Unit] < Async = of(stream) match
    case None => Result.fail(NodeConsole.unavailable)
    case Some(found) =>
      Promise.init[Result[String, Unit], Any].map { written =>
        Sync
          .defer {
            val done: js.Function1[js.Any, Unit] = error =>
              import kyo.AllowUnsafe.embrace.danger
              val result: Result[String, Unit] =
                if present(error).isEmpty then Result.succeed(()) else Result.fail(shown(error))
              written.unsafe.completeDiscard(Result.succeed(result))
            try
              val _ = found.write(text, "utf8", done)
            catch
              case js.JavaScriptException(error) => done(error.asInstanceOf[js.Any])
              case NonFatal(error) => done(error.toString)
          }
          .andThen(written.get)
      }
end NodeConsoleIo

private object NodeConsoleIo:
  /** `value`, or none for `undefined` and `null`. */
  def present(value: js.Any): Option[js.Dynamic] =
    Option.when(!js.isUndefined(value) && (value.asInstanceOf[AnyRef] ne null))(
      value.asInstanceOf[js.Dynamic]
    )

  def shown(error: js.Any): String =
    val text = "" + error
    if text.isEmpty then "unknown error" else text
