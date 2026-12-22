package moonrockz.lander.diagnostics

import kyo.Result
import moonrockz.lander.core.Ascii
import scala.util.boundary
import scala.util.boundary.break
import scala.util.control.NonFatal
import ujson.{Obj, Str, Arr, Value}

/** The canonical v1 subset for application diagnostics. No mutable JSON escapes the codec. */
object Canonical:
  final case class Invalid(field: String, rule: String)
  private def name(value: scala.reflect.Enum) = Ascii.lower(value.toString)
  private def location(l: Location) =
    Obj("kind" -> "logical", "scheme" -> l.scheme, "path" -> Arr.from(l.path.map(Str(_))))
  def encode(d: Diagnostic): String =
    val out = Obj("code" -> d.code.value, "severity" -> name(d.severity), "message" -> d.message)
    if d.title.nonEmpty then out("title") = d.title
    d.primary.foreach(p => out("primary") = location(p))
    if d.labels.nonEmpty then
      out("labels") = Arr.from(d.labels.map { l =>
        val value = Obj("style" -> name(l.style), "location" -> location(l.location))
        l.message.foreach(s => value("message") = s)
        value
      })
    def texts(key: String, values: Vector[String]): Unit =
      if values.nonEmpty then out(key) = Arr.from(values.map(Str(_)))
    texts("notes", d.notes)
    texts("help", d.help)
    texts("examples", d.examples)
    d.suppression.foreach { s =>
      val value = Obj("rule" -> s.rule, "origin" -> name(s.origin))
      s.reason.foreach(r => value("reason") = r)
      out("suppression") = value
    }
    out("schema_version") = 1
    ujson.write(out)
  end encode
  def lines(bag: DiagnosticBag): String = bag.items.map(d => encode(d) + "\n").mkString
  def decodeLines(text: String): Result[Invalid, Vector[Diagnostic]] =
    text.linesIterator.zipWithIndex
      .filter(_._1.trim.nonEmpty)
      .foldLeft(Result.succeed(Vector.empty[Diagnostic]): Result[Invalid, Vector[Diagnostic]]) {
        case (previous, (line, index)) =>
          previous.flatMap(ds =>
            decode(line)
              .map(ds :+ _)
              .mapFailure(e => e.copy(field = s"line ${index + 1}.${e.field}"))
          )
      }

  def decode(text: String): Result[Invalid, Diagnostic] = boundary:
    def bad(field: String, rule: String = "invalid value"): Nothing =
      break(Result.fail(Invalid(field, rule)))
    def fields(v: Value, at: String, allowed: String*): Map[String, Value] =
      val m = v.objOpt.getOrElse(bad(at, "expected object")).toMap
      m.keys.find(k => !allowed.contains(k)).foreach(k => bad(at + "." + k, "unsupported field"))
      m
    def string(v: Value, key: String): String = v.strOpt.getOrElse(bad(key, "expected string"))
    def required(m: Map[String, Value], key: String): String =
      string(m.getOrElse(key, bad(key, "missing")), key)
    def optional(m: Map[String, Value], key: String): Option[String] =
      m.get(key).map(string(_, key))
    def array(v: Value, key: String): Vector[Value] =
      v.arrOpt.getOrElse(bad(key, "expected array")).toVector
    def readLocation(v: Value): Location =
      val l = fields(v, "location", "kind", "scheme", "path")
      if required(l, "kind") != "logical" then bad("kind", "unsupported location")
      val path = array(l.getOrElse("path", bad("path")), "path").map(string(_, "path"))
      Location.logical(required(l, "scheme"), path).getOrElse(bad("location"))
    val value = try ujson.read(text)
    catch case NonFatal(_) => bad("$", "invalid JSON")
    val m = fields(
      value,
      "$",
      "schema_version",
      "code",
      "severity",
      "message",
      "title",
      "primary",
      "labels",
      "notes",
      "help",
      "examples",
      "suppression"
    )
    if !m.get("schema_version").contains(ujson.Num(1)) then bad("schema_version", "expected 1")
    val code = Code.parse(required(m, "code")).getOrElse(bad("code"))
    val severity =
      Severity.values.find(s => name(s) == required(m, "severity")).getOrElse(bad("severity"))
    def list(key: String) = m.get(key).map(array(_, key)).getOrElse(Vector.empty)
    def strings(key: String) = list(key).map(string(_, key))
    val labels = list("labels").map { obj =>
      val l = fields(obj, "labels", "location", "message", "style")
      val style = Style.values.find(s => name(s) == required(l, "style")).getOrElse(bad("style"))
      Label(readLocation(l.getOrElse("location", bad("location"))), optional(l, "message"), style)
    }
    val suppression = m.get("suppression").map { obj =>
      val s = fields(obj, "suppression", "rule", "origin", "reason")
      val origin = SuppressionOrigin.values
        .find(o => name(o) == required(s, "origin"))
        .getOrElse(bad("origin"))
      Suppression.parse(required(s, "rule"), origin, optional(s, "reason")).getOrElse(bad("rule"))
    }
    Result.succeed(
      Diagnostic(
        code,
        severity,
        required(m, "message"),
        optional(m, "title").getOrElse(""),
        m.get("primary").map(readLocation),
        labels,
        strings("notes"),
        strings("help"),
        strings("examples"),
        suppression
      )
    )
end Canonical
