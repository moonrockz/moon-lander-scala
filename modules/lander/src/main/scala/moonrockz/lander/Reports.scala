package moonrockz.lander

import moonrockz.lander.config.*
import moonrockz.lander.diagnostics.*
import moonrockz.lander.hosting.logging.{DirectFormat, HostReports}
import moonrockz.lander.logging.Delivery

/** Public failures contain safe rule text and provenance, never source values or raw exceptions. */
object Reports:
  def diagnostic(code: String, message: String): Diagnostic =
    Diagnostic(
      Code.parse(code).getOrElse(sys.error("invalid internal diagnostic code")),
      Severity.Error,
      message
    )

  def configuration(error: ConfigError): Vector[Diagnostic] = HostReports.configuration(error)

  private[lander] def machine: Boolean = sys.env.get("MOON_LANDER_DIAGNOSTICS").contains("jsonl")
  private[lander] def format: DirectFormat =
    if machine then DirectFormat.JsonLines else DirectFormat.Text

  /** Write one report to standard error. Its records have the line end of JSON Lines on each
    * system.
    */
  private[lander] def report(text: String): Unit =
    if machine then
      System.err.write((text + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8))
      System.err.flush()
    else System.err.println(text)

  private def write(records: Vector[Diagnostic]): Unit = records.foreach { record =>
    System.err.write(format.line(record).getBytes(java.nio.charset.StandardCharsets.UTF_8))
    System.err.flush()
  }

  private[lander] def delivery(delivery: Delivery): Unit = write(HostReports.delivery(delivery))
end Reports
