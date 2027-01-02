package moonrockz.lander.hosting.logging

import moonrockz.lander.config.{ConfigError, DecodePath, KeyPath}
import moonrockz.lander.diagnostics.*
import moonrockz.lander.hosting.{Fault, PublicText}
import moonrockz.lander.logging.Delivery

/** What a host tells people about a run. The texts hold rules, names, places and each `PublicText`
  * of the program, and never a source value or the text of an exception.
  */
object HostReports:
  private object Codes:
    private def code(text: String): Code =
      Code.parse(text).getOrElse(sys.error("invalid internal diagnostic code"))
    val usage: Code = code("command.usage")
    val command: Code = code("command.failed")
    val timeout: Code = code("host.timeout")
    val hook: Code = code("host.hook")
    val worker: Code = code("host.worker")
    val signals: Code = code("host.signals")
    val observer: Code = code("host.observer")
    val source: Code = code("host.source")
    val validation: Code = code("config.validation")
    val decode: Code = code("config.decode")
    val control: Code = code("config.control")
    val cycle: Code = code("config.cycle")
    val limit: Code = code("config.limit")
    val load: Code = code("config.load")
    val delivery: Code = code("logging.delivery")
    val maintenance: Code = code("logging.maintenance")
  end Codes

  private def error(code: Code, message: String): Diagnostic =
    Diagnostic(code, Severity.Error, message)

  /** What failed, and then the text that the program gave for it. */
  private def because(what: String, text: Option[PublicText]): String =
    text.fold(what)(reason => s"$what: ${reason.value}")

  /** One fault of a run. A configuration fault can have more than one place. */
  def fault(fault: Fault): Vector[Diagnostic] = fault match
    case Fault.Configuration(problem) => configuration(problem)
    case Fault.Usage(text) =>
      Vector(error(Codes.usage, because("Invalid command usage", text)))
    case Fault.Timeout(limit) =>
      Vector(error(Codes.timeout, s"Shutdown timed out after ${limit.canonical}"))
    case Fault.Command(text) => Vector(error(Codes.command, because("Command failed", text)))
    case Fault.Hook(service, phase, text) =>
      Vector(error(Codes.hook, because(s"${service.value} $phase failed", text)))
    case Fault.Worker(worker, text) =>
      Vector(error(Codes.worker, because(s"${worker.value} failed", text)))
    case Fault.SignalOwnership =>
      Vector(error(Codes.signals, "Could not acquire signal handlers"))
    case Fault.Observer(event, text) =>
      Vector(error(Codes.observer, because(s"$event handler failed", text)))
    case Fault.Source => Vector(error(Codes.source, "Source handler failed"))

  private def field(key: KeyPath): Location =
    Location.logical("config", key.dotted.split("\\.").toVector).getOrElse(sys.error("invalid key"))

  private def decodeLocation(path: DecodePath): Option[Location] =
    path.toKeyPath.flatMap(k =>
      Location.logical("config", k.dotted.split("\\.").toVector).map(Some(_)).getOrElse(None)
    )

  def configuration(problem: ConfigError): Vector[Diagnostic] = problem match
    case ConfigError.Validation(first, rest) =>
      (first +: rest).map { issue =>
        error(Codes.validation, issue.rule).copy(
          primary = Some(field(issue.first.value)),
          notes = Vector(issue.first.origin.label),
          labels = issue.rest.map(at => Label(field(at.value), Some(at.origin.label)))
        )
      }
    case ConfigError.Decode(key, reason, sources) =>
      Vector(
        error(Codes.decode, reason.rule)
          .copy(primary = Some(field(key)), notes = sources.map(_.label))
      )
    case ConfigError.DecodeAt(path, reason, sources) =>
      val loc = decodeLocation(path)
      val pathNote = if loc.isEmpty then Vector(path.render) else Vector.empty
      Vector(
        error(Codes.decode, reason.rule)
          .copy(primary = loc, notes = pathNote ++ sources.map(_.label))
      )
    case ConfigError.Control(source, path, rule) =>
      Vector(
        error(Codes.control, rule).copy(
          primary =
            Location.logical("config", path.split("\\.").toVector).map(Some(_)).getOrElse(None),
          notes = Vector(source)
        )
      )
    case ConfigError.Cycle(source, _) =>
      Vector(error(Codes.cycle, "Profile cycle").copy(notes = Vector(source)))
    case ConfigError.Limit(source, path, _, _) =>
      Vector(
        error(Codes.limit, "Configuration limit exceeded").copy(notes = Vector(source, path))
      )
    case _ => Vector(error(Codes.load, problem.message))

  /** What a host tells about its log session: that the delivery failed, and that a destination has
    * a warning, such as a failed deletion of an old file. The notes name each sink and the step
    * that failed. The error texts stay in `delivery`, because they can hold values of the program.
    */
  def delivery(delivery: Delivery): Vector[Diagnostic] =
    def steps(failures: Vector[moonrockz.lander.logging.SinkFailure]) =
      failures.map(f => s"${f.target.name.value}: ${f.operation.text}")
    Option
      .when(!delivery.successful)(
        error(Codes.delivery, "Log delivery failed").copy(notes = steps(delivery.failures))
      )
      .toVector ++
      Option.when(delivery.warnings.nonEmpty)(
        Diagnostic(Codes.maintenance, Severity.Warning, "Log maintenance failed")
          .copy(notes = steps(delivery.warnings))
      )
end HostReports
