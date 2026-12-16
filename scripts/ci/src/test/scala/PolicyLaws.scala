package moonrockz.ci

import kyo.test.*
import kyo.test.prop.*

private object Cases:
  val slices = Gen.list(Gen.oneOf(Slice.values*))
  val names = Gen.list(Gen.oneOf((Policy.slices.map(_.name) :+ "full")*))
  val selections = for
    requested <- slices
    key <- Gen.oneOf(None, Some("7-" + "0" * 64))
    hits <- slices
  yield (Selection(requested.toSet, key), hits.toSet)

class SelectionLaws extends PropertyTest[Any]:
  "selection is additive and unaffected by duplicate or reordered inputs" -
    forAll(Cases.names) { tokens =>
      val names = tokens.toList
      def select(xs: List[String]) =
        val pr = Policy.select("pull_request", xs.map("ci:" + _), "")
        assert(pr == Policy.select("workflow_dispatch", Nil, xs.mkString(",")))
        pr.getOrElse(sys.error("Valid selection rejected")).slices
      val chosen = select(names)
      assert(chosen(Slice.Linux))
      assert(select(names.reverse ++ names) == chosen)
      assert(chosen.subsetOf(select("native" :: names)))
      assert(select("full" :: names) == Slice.values.toSet)
    }

class ReuseLaws extends PropertyTest[Any]:
  "hits preserve exactly the selected coverage" -
    forAll(Cases.selections) { case (selection, hits) =>
      val plan = Policy.plan(selection, hits)
      val covered = plan.filter(_._2 != Decision.Skip).keySet
      val cached = plan.filter(_._2 == Decision.Cached).keySet
      assert(plan.keySet == Slice.values.toSet)
      assert(covered == selection.slices)
      assert(cached == (if selection.suffix.nonEmpty then hits.intersect(covered)
                        else Set.empty[Slice]))
    }

class GateLaws extends PropertyTest[Any]:
  "missing evidence fails the gate while preserving successful siblings" -
    forAll(Cases.selections) { case (selection, hits) =>
      val reuse = selection.suffix.nonEmpty
      val plan = Policy.plan(selection, hits)
      val states = plan.map((s, d) => s.name -> d.name)
      val jobs =
        plan.map((s, d) => s.name -> (if d == Decision.Run then "success" else "skipped")) ++
          List("lint", "docs", "scope").map(_ -> "success")
      val passed = Policy.slices.filter(s => reuse && plan(s) == Decision.Run).map(_.name)
      assert(Policy.evaluate(states, jobs, reuse) == Verdict(passed, Nil))
      jobs.keys.foreach { key =>
        val missing = Policy.evaluate(states, jobs - key, reuse)
        assert(missing.failures.nonEmpty)
        assert(missing.passed == (if key == "scope" then Nil else passed.filterNot(_ == key)))
      }
      states.keys.foreach { key =>
        assert(Policy.evaluate(states - key, jobs, reuse).failures.nonEmpty)
      }
      if states.values.exists(_ == "cached") then
        assert(Policy.evaluate(states, jobs, false).failures.nonEmpty)
    }
end GateLaws
