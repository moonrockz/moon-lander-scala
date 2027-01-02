package moonrockz.lander.hosting.logging

import moonrockz.lander.diagnostics.{Code, Diagnostic, Severity}
import moonrockz.lander.hosting.{Exit, HelpPage, UsageError, UsageProblem}
import moonrockz.lander.logging.Stream

/** What a program says about a run that ends before its command starts. */
object Preflight:
  /** What to write before a run ends. A text for people can never be taken for a record. */
  enum Notice:
    /** The answer to `--help` or `--version`. Nothing else goes to standard output. */
    case Answer(text: String)

    /** The problem as text for people. */
    case Problem(text: String)

    /** The problem as records, which become JSON Lines only in the moment that they are written. */
    case Records(records: Vector[Diagnostic])

    def stream: Stream = this match
      case Answer(_) => Stream.Stdout
      case Problem(_) | Records(_) => Stream.Stderr

    /** The complete output, with the end of its last line. */
    private[lander] def output: String = this match
      case Answer(text) => text + "\n"
      case Problem(text) => text + "\n"
      case Records(records) => records.map(DirectFormat.JsonLines.line).mkString
  end Notice

  /** What to write for `exit`, or nothing after a success. Only the answer to `--help` or
    * `--version` goes to standard output. With `DirectFormat.JsonLines` standard error has one
    * record in each line.
    */
  def notice(exit: Exit, format: DirectFormat): Option[Notice] =
    def problem(text: String, records: => Vector[Diagnostic]) =
      Some(
        format match
          case DirectFormat.Text => Notice.Problem(text)
          case DirectFormat.JsonLines => Notice.Records(records)
      )
    exit match
      case Exit.Success => None
      case Exit.Help(page) => Some(Notice.Answer(page.text))
      case Exit.Version(text) => Some(Notice.Answer(text))
      case Exit.Usage(UsageError(wrong, page)) =>
        problem(s"error: ${wrong.message}\n\n${page.text}", records(wrong, page))
      case Exit.ConfigurationFailed(error) =>
        problem(error.message, HostReports.configuration(error))
      case Exit.CommandFailed =>
        problem("Command failed", HostReports.fault(moonrockz.lander.hosting.Fault.Command()))
  end notice

  private val usageCode = Code.parse("command.usage").getOrElse(sys.error("invalid internal code"))
  private def records(problem: UsageProblem, page: HelpPage): Vector[Diagnostic] =
    def wrong(text: String) = Diagnostic(usageCode, Severity.Error, text)
    problem match
      case UsageProblem.Configuration(error) =>
        HostReports.configuration(error) :+ wrong(page.usage)
      case other => Vector(wrong(other.message))
end Preflight
