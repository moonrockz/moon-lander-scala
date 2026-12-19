package moonrockz.qualification

import kyo.{Result, Schema}

enum Target(val name: String):
  case JVM extends Target("jvm")
  case JS extends Target("node")
  case Native extends Target("native")
  case Chromium extends Target("chromium")
  case Firefox extends Target("firefox")
  case WebKit extends Target("webkit")

object Target:
  val portable = List(JVM, JS, Native)
  val pages = List(Chromium, Firefox, WebKit)

final case class Pass(revision: String, target: String, key: String, status: String) derives Schema
final case class Gap(remaining: String, next: String) derives Schema
enum Claim:
  case Verified(keys: List[String])
  case Partial(keys: List[String], gap: Gap)
  case Unverified(gap: Gap)
  case Excluded(reason: String)

final case class Plan(id: Identity, target: Target, claim: Claim)
final case class Assessment(
    target: String,
    status: String,
    keys: List[String],
    gap: Option[Gap],
    reason: Option[String]
) derives Schema
final case class Row(source: Requirement, targets: List[Assessment]) derives Schema
final case class Problem(at: String, reason: String)

object Coverage:
  def assess(
      revision: String,
      inventory: List[Requirement],
      plans: List[Plan],
      evidence: List[Pass]
  ): Result[Problem, List[Row]] =
    val bySlot = plans.groupBy(p => (p.id, p.target))
    val passes = evidence.groupBy(p => (p.target, p.key))
    val expected = for r <- inventory; t <- Target.values.toList yield (r.id, t)
    val ids = expected.toSet
    def problem(at: Any, reason: String) = Problem(at.toString, reason)
    def invalid(p: Plan): Option[Problem] =
      def bad(reason: String) = Some(problem((p.id, p.target), reason))
      def check(keys: List[String]) =
        if keys.isEmpty || keys.distinct.size != keys.size || keys.exists(_.isBlank) then
          bad("Missing or duplicate case key")
        else
          keys.collectFirst {
            case k
                if passes.getOrElse((p.target.name, k), Nil) != List(
                  Pass(revision, p.target.name, k, "passed")
                ) =>
              problem((p.id, p.target, k), "Expected exactly one fresh passing observation")
          }
      def gap(g: Gap) = Option.when(g.remaining.isBlank || g.next.isBlank)(
        problem((p.id, p.target), "Incomplete gap")
      )
      p.claim match
        case Claim.Verified(keys) => check(keys)
        case Claim.Partial(keys, g) => check(keys).orElse(gap(g))
        case Claim.Unverified(g) => gap(g)
        case Claim.Excluded(reason) =>
          if reason.isBlank then bad("Missing exclusion reason") else None
    end invalid
    val error =
      Option
        .when(!revision.matches("[0-9a-f]{40}") || ids.isEmpty || ids.size != expected.size)(
          problem(revision, "Invalid revision or inventory")
        )
        .orElse(expected.collectFirst {
          case slot if bySlot.getOrElse(slot, Nil).size != 1 =>
            problem(slot, "Missing or duplicate mapping")
        })
        .orElse(bySlot.keysIterator.find(!ids(_)).map(problem(_, "Unknown mapping")))
        .orElse(plans.iterator.flatMap(invalid).nextOption())
        .orElse(passes.collectFirst {
          case (key, rows) if rows.size != 1 => problem(key, "Duplicate observation")
        })
    error match
      case Some(e) => Result.fail(e)
      case None =>
        Result.succeed(inventory.map { r =>
          Row(
            r,
            Target.values.toList.map { t =>
              bySlot((r.id, t)).head.claim match
                case Claim.Verified(keys) => Assessment(t.name, "verified", keys, None, None)
                case Claim.Partial(keys, g) => Assessment(t.name, "partial", keys, Some(g), None)
                case Claim.Unverified(g) => Assessment(t.name, "unverified", Nil, Some(g), None)
                case Claim.Excluded(reason) =>
                  Assessment(t.name, "excluded", Nil, None, Some(reason))
            }
          )
        })
    end match
  end assess
end Coverage
