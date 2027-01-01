package moonrockz.lander.hosting.logging

import kyo.{Abort, Async, Duration, Sync, Timeout, <}
import moonrockz.lander.diagnostics.{Canonical, Diagnostic}
import moonrockz.lander.logging.*

/** The form of the lines that a host writes to standard error itself, outside of its session. */
enum DirectFormat derives CanEqual:
  /** One line of text for people. */
  case Text

  /** One canonical JSON record. Standard error then has such records only. */
  case JsonLines

  private[lander] def line(record: Diagnostic): String = this match
    case Text => (record.message +: record.notes).mkString("", "\n  ", "\n")
    case JsonLines => Canonical.encode(record) + "\n"

/** The log session of a hosted run, before it opens: its destinations and limits, and the standard
  * error that the host uses when the session cannot show a report.
  *
  * With `DirectFormat.JsonLines` the value has no console destination on standard error, so no log
  * text can come between the records.
  */
final class HostLog private (
    private[logging] val destinations: Vector[Destination],
    private[logging] val rules: FilterRules,
    private[logging] val limits: Limits,
    private[logging] val observer: SinkFailure => Unit < Sync,
    console: ConsoleIo,
    format: DirectFormat
):
  /** Write `records` to standard error in one write, and wait for it no longer than
    * `HostLog.DirectLimit`. A standard error that is stalled or closed does not keep the process.
    */
  private[logging] def direct(records: Vector[Diagnostic]): Unit < Async =
    if records.isEmpty then ()
    else
      val text = records.map(format.line).mkString
      Abort
        .run[Timeout](
          Async.timeout(HostLog.DirectLimit)(console.write(Stream.Stderr, text).unit)
        )
        .unit
end HostLog

object HostLog:
  /** The time that one direct write can take. */
  val DirectLimit: Duration = Duration.fromUnits(1, Duration.Units.Seconds)

  private[logging] val stderr: SinkTarget = SinkTarget.Console(Stream.Stderr)

  def apply(
      destinations: Vector[Destination],
      console: ConsoleIo,
      format: DirectFormat = DirectFormat.Text,
      rules: FilterRules = FilterRules(),
      limits: Limits = Limits.standard,
      observer: SinkFailure => Unit < Sync = _ => ()
  ): HostLog =
    val shown = format match
      case DirectFormat.Text => destinations
      case DirectFormat.JsonLines => destinations.filterNot(_.target == stderr)
    new HostLog(shown, rules, limits, observer, console, format)

  /** The log of `settings` on the console and the file system of a target.
    *
    * @param files
    *   gives a new file system port for each file set, because one port serves one writer
    */
  def of[P](
      settings: LoggingSettings[P],
      console: ConsoleIo,
      files: () => FileIo[P],
      format: DirectFormat = DirectFormat.Text,
      observer: SinkFailure => Unit < Sync = _ => ()
  ): HostLog =
    apply(
      LoggingOutputs.of(settings, console, files),
      console,
      format,
      settings.rules,
      settings.limits,
      observer
    )
end HostLog
