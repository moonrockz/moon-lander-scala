package moonrockz.lander

import moonrockz.lander.config.*
import moonrockz.lander.diagnostics.*

/** Public failures contain safe rule text and provenance, never source values or raw exceptions. */
object Reports:
  def diagnostic(code: String, message: String): Diagnostic =
    Diagnostic(
      Code.parse(code).getOrElse(sys.error("invalid internal diagnostic code")),
      Severity.Error,
      message
    )

  private def field(key: KeyPath): Location =
    Location.logical("config", key.dotted.split("\\.").toVector).getOrElse(sys.error("invalid key"))

  private def decodeLocation(path: DecodePath): Option[Location] =
    path.toKeyPath.flatMap(k =>
      Location.logical("config", k.dotted.split("\\.").toVector).map(Some(_)).getOrElse(None)
    )

  def configuration(error: ConfigError): Vector[Diagnostic] = error match
    case ConfigError.Validation(first, rest) =>
      (first +: rest).map { issue =>
        diagnostic("config.validation", issue.rule).copy(
          primary = Some(field(issue.first.value)),
          notes = Vector(issue.first.origin.label),
          labels = issue.rest.map(at => Label(field(at.value), Some(at.origin.label)))
        )
      }
    case ConfigError.Decode(key, reason, sources) =>
      Vector(
        diagnostic("config.decode", reason.rule)
          .copy(primary = Some(field(key)), notes = sources.map(_.label))
      )
    case ConfigError.DecodeAt(path, reason, sources) =>
      val loc = decodeLocation(path)
      val pathNote = if loc.isEmpty then Vector(path.render) else Vector.empty
      Vector(
        diagnostic("config.decode", reason.rule)
          .copy(primary = loc, notes = pathNote ++ sources.map(_.label))
      )
    case ConfigError.Control(source, path, rule) =>
      Vector(
        diagnostic("config.control", rule).copy(
          primary =
            Location.logical("config", path.split("\\.").toVector).map(Some(_)).getOrElse(None),
          notes = Vector(source)
        )
      )
    case ConfigError.Cycle(source, _) =>
      Vector(diagnostic("config.cycle", "Profile cycle").copy(notes = Vector(source)))
    case ConfigError.Limit(source, path, _, _) =>
      Vector(
        diagnostic("config.limit", "Configuration limit exceeded").copy(notes =
          Vector(source, path)
        )
      )
    case _ => Vector(diagnostic("config.load", error.message))

  private[lander] def machine: Boolean = sys.env.get("MOON_LANDER_DIAGNOSTICS").contains("jsonl")
  private[lander] def report(legacy: String, records: => Vector[Diagnostic]): Unit =
    if machine then
      records.foreach { d =>
        System.err.write(
          (Canonical.encode(d) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)
        )
        System.err.flush()
      }
    else System.err.println(legacy)
end Reports
