package moonrockz.lander.hosting.logging

import moonrockz.lander.config.OverrideOption
import moonrockz.lander.core.AppName
import moonrockz.lander.diagnostics.{Canonical, Code, Diagnostic, Severity}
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

  /** One text for one stream. Its last line has no line end. */
  final case class Notice(stream: Stream, text: String)

  /** What to write for `exit`, or nothing after a success. Only the text of `--help` goes to
    * standard output. With `DirectFormat.JsonLines` standard error has one record in each line.
    */
  def notice(exit: Exit, usage: String, format: DirectFormat): Option[Notice] =
    def problem(text: String, records: => Vector[Diagnostic]) =
      Some(
        Notice(
          Stream.Stderr,
          format match
            case DirectFormat.Text => text
            case DirectFormat.JsonLines => records.map(Canonical.encode).mkString("\n")
        )
      )
    exit match
      case Exit.Success => None
      case Exit.Help => Some(Notice(Stream.Stdout, usage))
      case Exit.Usage => problem(usage, Vector(wrong(usage)))
      case Exit.InvalidOption(error) =>
        problem(s"${error.message}\n$usage", HostReports.configuration(error) :+ wrong(usage))
      case Exit.ConfigurationFailed(error) =>
        problem(error.message, HostReports.configuration(error))
      case Exit.CommandFailed =>
        problem("Command failed", HostReports.fault(moonrockz.lander.hosting.Fault.Command))
  end notice

  private val usageCode = Code.parse("command.usage").getOrElse(sys.error("invalid internal code"))
  private def wrong(usage: String) = Diagnostic(usageCode, Severity.Error, usage)
end Preflight
