package moonrockz.ci

import kyo.{Json, Result, Schema, Structure}
import kyo.Structure.Value

/** Actions exposes nested JSON as strings. Decode each layer only at its boundary. */
object Wire:
  final case class Repo(full_name: Option[String]) derives Schema
  final case class Revision(sha: Option[String], repo: Option[Repo]) derives Schema
  final case class Pull(base: Option[Revision], head: Option[Revision]) derives Schema
  final case class Event(number: Double, pull_request: Pull) derives Schema
  final case class Push(before: Option[String]) derives Schema
  final case class Label(name: String) derives Schema
  final case class Labels(labels: List[Label]) derives Schema
  final case class Step(outputs: Option[Map[String, Structure.Value]]) derives Schema
  final case class Job(result: Option[String], outputs: Option[Map[String, String]]) derives Schema
  final case class Plan(
      linux: String,
      windows: String,
      macos: String,
      js: String,
      native: String,
      tck: String,
      browser: String,
      signalr: String
  ) derives Schema

  def decode[A: Schema](input: String): Result[CiError, A] =
    Json.decode[A](input).mapFailure(_ => CiError("Invalid CI JSON"))

  def pull(input: String): Result[CiError, Event] =
    decode[Event](input).flatMap { event =>
      // Match JSON.parse followed by Number.isSafeInteger, including rounded numeric literals.
      val n = event.number
      if n > 0 && n <= 9007199254740991L && n.isWhole then Result.succeed(event)
      else Result.fail(CiError("Missing pull request metadata"))
    }

  def labels(input: String): Result[CiError, List[String]] =
    decode[Labels](input).map(_.labels.map(_.name))

  def plan(input: String): Result[CiError, String] =
    decode[Map[String, Step]](input).flatMap { steps =>
      def output(step: String, key: String) =
        steps.get(step).flatMap(_.outputs).flatMap(_.get(key)).collect { case Value.Str(text) =>
          text
        }
      val suffix = output("select", "suffix").filter(_.nonEmpty)
      decode[List[String]](output("select", "selected").getOrElse("")).map { selected =>
        val selection =
          Selection(Policy.slices.filter(s => selected.contains(s.name)).toSet, suffix)
        val hits = Policy.slices.filter(s => output(s.name, "cache-hit").contains("true")).toSet
        val decisions = Policy.plan(selection, hits)
        def state(s: Slice) = decisions(s).name
        import Slice.*
        Json.encode(
          Plan(
            state(Linux),
            state(Windows),
            state(Macos),
            state(Js),
            state(Native),
            state(Tck),
            state(Browser),
            state(Signalr)
          )
        )
      }
    }

  def evaluate(input: String): Result[CiError, Verdict] =
    decode[Map[String, Job]](input).flatMap { jobs =>
      val outputs = jobs.get("scope").flatMap(_.outputs).getOrElse(Map.empty)
      val reusable = outputs.get("suffix").exists(_.nonEmpty)
      decode[Map[String, String]](outputs.get("plan").filter(_.nonEmpty).getOrElse("{}")).map {
        states =>
          Policy.evaluate(states, jobs.flatMap((name, job) => job.result.map(name -> _)), reusable)
      }
    }
end Wire
