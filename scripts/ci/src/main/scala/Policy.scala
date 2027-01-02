package moonrockz.ci

import kyo.Result

enum Slice:
  case Linux, Windows, Macos, Js, Native, WindowsNative, Tck, Browser, Signalr, SignalrMacos,
    SignalrWindows
  def name: String = this match
    case WindowsNative => "windows-native"
    case SignalrMacos => "signalr-macos"
    case SignalrWindows => "signalr-windows"
    case _ => toString.toLowerCase(java.util.Locale.ROOT)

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

  // Preserve ECMAScript trim for pasted dispatch input, including non-breaking spaces and BOM.
  private def trimToken(text: String): String =
    def space(c: Char): Boolean =
      Character.isSpaceChar(c) || (c >= '\t' && c <= '\r') || c == '\uFEFF'
    val first = text.indexWhere(c => !space(c))
    if first < 0 then "" else text.substring(first, text.lastIndexWhere(c => !space(c)) + 1)

  def select(event: String, labels: List[String], input: String): Result[CiError, Selection] =
    val tokens = event match
      case "workflow_dispatch" if trimToken(input).nonEmpty =>
        input.split(",", -1).toList.map(trimToken)
      case "pull_request" => labels.filter(_.startsWith("ci:")).map(_.drop(3))
      // Main links the native test programs from scratch and keeps them for later PRs. It also
      // runs the SignalR peers, so a change that no path rule saw cannot break them for long.
      case "push" => List("native", "signalr")
      // No path rule and no push selects these two: their machines are few, and a pull request
      // would wait for them. The nightly run finds what a pull request without their labels broke.
      case "schedule" => List("signalr-macos", "signalr-windows")
      case _ => Nil
    if event == "workflow_dispatch" && tokens.exists(t => t != "full" && !names.contains(t)) then
      Result.fail(CiError("Unknown CI slice. Choose " + (names :+ "full").mkString(", ")))
    else
      val requested = tokens.toSet + "linux"
      Result.succeed(Selection(slices.filter(s => requested("full") || requested(s.name)).toSet))
  end select

  def browserInput(path: String): Boolean =
    List(
      "browser-tests/",
      "modules/browser/",
      "modules/browser-example/",
      "modules/config/",
      "modules/logging/",
      "modules/logging-sinks/",
      "modules/core/",
      "modules/diagnostics/",
      "modules/config-tck/",
      "modules/logging-tck/",
      "project/",
      "scripts/ci/",
      ".github/actions/",
      ".github/workflows/",
      ".config/mise/"
    ).exists(path.startsWith) ||
      Set("build.sbt", "version.sbt", ".jvmopts", ".sbtopts")(path)

  /** A path whose change can break the wire compatibility of the SignalR modules: the modules, the
    * peer fixtures, and the task that runs them. The host module is one too: the signal runs of the
    * suite send a signal to a hub that a host runs, and read the exit code of that host.
    */
  def signalrInput(path: String): Boolean =
    // The pin check of the suite compares the Playwright of the browser tests with its own.
    List(
      "signalr-peers/",
      "modules/signalr",
      "modules/hubs/",
      "modules/hosting/",
      "mise-tasks/check/signalr"
    ).exists(path.startsWith) || path == "browser-tests/package.json" ||
      // The link settings of the Scala Native client.
      path == "project/OpenSsl.scala"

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
