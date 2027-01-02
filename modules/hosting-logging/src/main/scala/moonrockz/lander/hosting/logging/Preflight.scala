package moonrockz.lander.hosting.logging

import moonrockz.lander.config.OverrideOption
import moonrockz.lander.core.AppName
import moonrockz.lander.diagnostics.{Code, Diagnostic, Severity}
import moonrockz.lander.hosting.Exit
import moonrockz.lander.logging.Stream

/** What a program says about a run that ends before its command starts. */
object Preflight:
  /** The usage line of a host.
    *
    * @param selectors
    *   true when the host reads `--environment` and the profile options
    * @param overrides
    *   the options of the application that set a configuration value
    */
  def usage(app: AppName, selectors: Boolean, overrides: Iterable[OverrideOption] = Nil): String =
    val more =
      if selectors then " [--environment NAME] [--profiles LIST ... | --no-profiles]" else ""
    val own = overrides.toVector.map(_.flag).sorted.map(flag => s" [$flag VALUE]").mkString
    s"Usage: ${app.value} [--config PATH | --config=PATH | -h | --help]$more$own"

  /** What to write before a run ends. A text for people can never be taken for a record. */
  enum Notice:
    /** The answer to `--help`, and the only notice for standard output. */
    case Help(usage: String)

    /** The problem as text for people. */
    case Problem(text: String)

    /** The problem as records, which become JSON Lines only in the moment that they are written. */
    case Records(records: Vector[Diagnostic])

    def stream: Stream = this match
      case Help(_) => Stream.Stdout
      case Problem(_) | Records(_) => Stream.Stderr

    /** The complete output, with the end of its last line. */
    private[lander] def output: String = this match
      case Help(usage) => usage + "\n"
      case Problem(text) => text + "\n"
      case Records(records) => records.map(DirectFormat.JsonLines.line).mkString
  end Notice

  /** What to write for `exit`, or nothing after a success. Only the text of `--help` goes to
    * standard output. With `DirectFormat.JsonLines` standard error has one record in each line.
    */
  def notice(exit: Exit, usage: String, format: DirectFormat): Option[Notice] =
    def problem(text: String, records: => Vector[Diagnostic]) =
      Some(
        format match
          case DirectFormat.Text => Notice.Problem(text)
          case DirectFormat.JsonLines => Notice.Records(records)
      )
    exit match
      case Exit.Success => None
      case Exit.Help => Some(Notice.Help(usage))
      case Exit.Usage => problem(usage, Vector(wrong(usage)))
      case Exit.InvalidOption(error) =>
        problem(s"${error.message}\n$usage", HostReports.configuration(error) :+ wrong(usage))
      case Exit.ConfigurationFailed(error) =>
        problem(error.message, HostReports.configuration(error))
      case Exit.CommandFailed =>
        problem("Command failed", HostReports.fault(moonrockz.lander.hosting.Fault.Command()))
  end notice

  private val usageCode = Code.parse("command.usage").getOrElse(sys.error("invalid internal code"))
  private def wrong(usage: String) = Diagnostic(usageCode, Severity.Error, usage)
end Preflight
