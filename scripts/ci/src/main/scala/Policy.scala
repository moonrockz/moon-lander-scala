package moonrockz.ci

import kyo.Result

enum Slice:
  case Linux, Windows, Macos, Js, Native, Tck
  def name: String = toString.toLowerCase(java.util.Locale.ROOT)

enum Decision:
  case Run, Cached, Skip
  def name: String = toString.toLowerCase(java.util.Locale.ROOT)

final case class CiError(message: String)
final case class Selection(slices: Set[Slice], suffix: Option[String] = None)
final case class Verdict(passed: List[String], failures: List[String])

object Policy:
  val slices = Slice.values.toList
  private val names = slices.map(_.name)
  val validations = List("scope", "lint", "docs")

  def select(event: String, labels: List[String], input: String): Result[CiError, Selection] =
    val tokens = event match
      case "workflow_dispatch" if input.strip.nonEmpty => input.split(",", -1).toList.map(_.strip)
      case "pull_request" => labels.filter(_.startsWith("ci:")).map(_.drop(3))
      case _ => Nil
    if event == "workflow_dispatch" && tokens.exists(t => t != "full" && !names.contains(t)) then
      Result.fail(CiError("Unknown CI slice. Choose " + (names :+ "full").mkString(", ")))
    else
      val requested = tokens.toSet + "linux"
      Result.succeed(Selection(slices.filter(s => requested("full") || requested(s.name)).toSet))

  def plan(selection: Selection, hits: Set[Slice]): Map[Slice, Decision] =
    slices.map { slice =>
      val decision =
        if !selection.slices(slice) then Decision.Skip
        else if selection.suffix.exists(_.nonEmpty) && hits(slice) then Decision.Cached
        else Decision.Run
      slice -> decision
    }.toMap

  def evaluate(
      states: Map[String, String],
      results: Map[String, String],
      reusable: Boolean
  ): Verdict =
    val errors =
      validations.filterNot(job => results.get(job).contains("success")).map(_ + " must succeed")
    val passed = List.newBuilder[String]
    val failures = List.newBuilder[String]
    failures ++= errors
    for name <- names do
      val state = states.getOrElse(name, "undefined")
      val result = results.getOrElse(name, "undefined")
      (state, result) match
        case ("run", "success") =>
          if reusable && results.get("scope").contains("success") then passed += name
        case ("skip", "skipped") => ()
        case ("cached", "skipped") if reusable => ()
        case _ => failures += s"$name: $result (scope: $state)"
    Verdict(passed.result(), failures.result())
  end evaluate
end Policy
