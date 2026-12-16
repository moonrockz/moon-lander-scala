package moonrockz.lander.diagnostics

import kyo.Result

enum DiagnosticError:
  case InvalidCode, InvalidLocation, InvalidLimit, InvalidRule

opaque type Code = String
object Code:
  def parse(value: String): Result[DiagnosticError, Code] =
    if value.nonEmpty && value
        .split("[.-]", -1)
        .forall(s => s.nonEmpty && s.forall(c => c == '_' || (c <= 127 && c.isLetterOrDigit)))
    then Result.succeed(value)
    else Result.fail(DiagnosticError.InvalidCode)
  extension (code: Code)
    def value: String = code
    def matchesPrefix(prefix: Code): Boolean =
      code == prefix || code.startsWith(prefix + ".") || code.startsWith(prefix + "-")

enum Severity:
  case Hint, Info, Warning, Danger, Error
  def failing: Boolean = ordinal >= Danger.ordinal

final case class Location private (scheme: String, path: Vector[String])
object Location:
  def logical(scheme: String, path: Vector[String]): Result[DiagnosticError, Location] =
    if !scheme.matches("[A-Za-z][A-Za-z0-9_.+-]*") || path.isEmpty || path.exists(_.isEmpty) then
      Result.fail(DiagnosticError.InvalidLocation)
    else Result.succeed(new Location(scheme, path))

enum Style:
  case Primary, Secondary
final case class Label(location: Location, message: Option[String], style: Style = Style.Secondary)

enum SuppressionOrigin:
  case Inline, Config, Policy
final case class Suppression private (
    rule: String,
    private val prefix: Code,
    origin: SuppressionOrigin,
    reason: Option[String]
):
  def matches(code: Code): Boolean = code.matchesPrefix(prefix)
object Suppression:
  private def base(pattern: String) =
    Code.parse(if pattern.endsWith(".*") || pattern.endsWith("-*") then pattern.dropRight(2)
    else pattern)
  def parse(
      rule: String,
      origin: SuppressionOrigin,
      reason: Option[String] = None
  ): Result[DiagnosticError, Suppression] =
    base(rule)
      .map(code => new Suppression(rule, code, origin, reason))
      .mapFailure(_ => DiagnosticError.InvalidRule)

final case class Diagnostic(
    code: Code,
    severity: Severity,
    message: String,
    title: String = "",
    primary: Option[Location] = None,
    labels: Vector[Label] = Vector.empty,
    notes: Vector[String] = Vector.empty,
    help: Vector[String] = Vector.empty,
    examples: Vector[String] = Vector.empty,
    suppression: Option[Suppression] = None
):
  def suppress(rule: Suppression): Diagnostic =
    if severity != Severity.Error && rule.matches(code) then copy(suppression = Some(rule))
    else this
  def failing: Boolean = severity.failing && suppression.isEmpty
end Diagnostic

final case class DiagnosticBag private (
    limit: Option[Int],
    items: Vector[Diagnostic],
    droppedCount: Long,
    droppedErrors: Boolean
):
  def complete: Boolean = droppedCount == 0
  def hasErrors: Boolean = droppedErrors || items.exists(_.failing)
  def counts: Map[Severity, Int] =
    items.filter(_.suppression.isEmpty).groupMapReduce(_.severity)(_ => 1)(_ + _)
  def add(item: Diagnostic): DiagnosticBag =
    if limit.exists(_ <= items.size) then
      copy(droppedCount = droppedCount + 1, droppedErrors = droppedErrors || item.failing)
    else copy(items = items :+ item)

object DiagnosticBag:
  val empty: DiagnosticBag = new DiagnosticBag(None, Vector.empty, 0, false)
  def limited(max: Int): Result[DiagnosticError, DiagnosticBag] =
    if max > 0 then Result.succeed(empty.copy(limit = Some(max)))
    else Result.fail(DiagnosticError.InvalidLimit)

enum Block:
  case Heading(text: String)
  case Related(location: Location, message: Option[String])
  case Note(text: String)
  case Help(text: String)
  case Example(text: String)

object Render:
  private def escape(text: String) = text.flatMap {
    case c if c.isControl || c == '\u2028' || c == '\u2029' =>
      "\\u" + ("000" + c.toInt.toHexString).takeRight(4)
    case c => c.toString
  }
  def compact(d: Diagnostic): String =
    val prefix = d.primary.fold("")(p => p.scheme + ":" + p.path.mkString(".") + " ")
    val summary =
      if d.title.isEmpty || d.title == d.message then d.message else s"${d.title} — ${d.message}"
    escape(
      s"$prefix${d.severity} [${d.code.value}] $summary"
    )
  def blocks(d: Diagnostic, showSuppressed: Boolean = true): Vector[Block] =
    if d.suppression.isDefined && !showSuppressed then Vector.empty
    else
      Vector(Block.Heading(compact(d))) ++ d.labels.map(l =>
        Block.Related(l.location, l.message)
      ) ++
        d.notes.map(Block.Note.apply) ++ d.help.map(Block.Help.apply) ++ d.examples.map(
          Block.Example.apply
        )
end Render
