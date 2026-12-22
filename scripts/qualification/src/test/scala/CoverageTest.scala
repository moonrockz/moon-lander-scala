package moonrockz.qualification

import kyo.test.*
import kyo.test.prop.*

private object Examples:
  val revision = "a" * 40
  val row = Requirement(Identity("cap", "requirement"), "b" * 40, "c" * 64)
  val plans = Target.values.toList.map(t => Plan(row.id, t, Claim.Verified(List("case"))))
  val evidence = plans.map(p => Pass(revision, p.target.name, "case", "passed"))
  def assess(ps: List[Plan], observations: List[Pass]) =
    Coverage.assess(revision, List(row), ps, observations)

class CoverageTest extends Test[Any]:
  import Examples.*
  "R65 reject unsupported claims, empty exclusions and incomplete registers" in {
    val first = plans.head
    def invalid(c: Claim) = assess(first.copy(claim = c) :: plans.tail, evidence).isFailure
    assert(invalid(Claim.Excluded(" ")))
    assert(invalid(Claim.Verified(Nil)))
    assert(invalid(Claim.Partial(List("case"), Gap("incomplete", ""))))
    assert(assess(plans.tail, evidence).isFailure)
    assert(assess(first :: plans, evidence).isFailure)
    assert(assess(plans, evidence.tail).isFailure)
    List("skipped", "failed").foreach(s =>
      assert(assess(plans, evidence.head.copy(status = s) :: evidence.tail).isFailure)
    )
  }
  "R65 reviewed mappings distinguish page execution from document replay" in {
    val rows = Inventory.reviewed()
    val ps = Mappings.plans(rows)
    assert(ps.size == 214 * 6)
    assert(
      ps.exists(p =>
        p.target == Target.Native && (p.claim match
          case Claim.Partial(List(Mappings.replay), _) => true
          case _ => false)
      )
    )
    assert(Coverage.assess(revision, rows, ps, Nil).isFailure)
  }
end CoverageTest

class CoverageLaws extends PropertyTest[Any]:
  import Examples.*
  "order never changes a claim, duplicates and stale or misdirected observations fail" -
    forAll(Gen.int) { seed =>
      val random = new scala.util.Random(seed.toLong)
      val ps = random.shuffle(plans)
      val es = random.shuffle(evidence)
      val result = assess(ps, es)
      assert(result.isSuccess && result == assess(plans, evidence))
      assert(assess(ps, es.head :: es).isFailure)
      assert(assess(ps, es.head.copy(revision = "d" * 40) :: es.tail).isFailure)
      assert(assess(ps, es.head.copy(target = es.last.target) :: es.tail).isFailure)
    }

class EvidenceTest extends Test[Any]:
  "j2.compare R253 preserves the exact J1 subset after a full comparison" in {
    def ids(name: String) =
      java.nio.file.Files.readString(IO.root.resolve(name)).linesIterator.toList
    val required = ids("modules/acceptance/src/test/resources/features/tck/required.txt")
    val shared = Shared(Examples.revision, "scala-jvm", "b" * 40, required)
    val baseline = ids("conformance/j1.txt")
    assert(baseline.size == 33 && Evidence.j1Evidence(shared).required == baseline)
    for bad <- List(baseline, required.tail, required.tail :+ "@case.other", required ++ required)
    do assert(scala.util.Try(Evidence.j1Evidence(shared.copy(required = bad))).isFailure)
  }

  "R65 overlay passes require one observation per engine" in
    IO.temporary { dir =>
      val file = dir.resolve("overlay.json")
      val engines = Target.pages.map(_.name)
      for invalid <- List(engines.tail, engines.head :: engines, "unknown" :: engines.tail) do
        IO.write(file, kyo.Json.encode(invalid))
        assert(scala.util.Try(Evidence.overlayHits(file)).isFailure)
      IO.write(file, kyo.Json.encode(engines.reverse))
      assert(Evidence.overlayHits(file).toSet == engines.map(Hit(_, Mappings.overlay)).toSet)
    }

  "R65 a missing reference leaves local evidence and removes the stale combined report" in {
    import Examples.*
    IO.temporary { dir =>
      val local = Report(
        1,
        revision,
        Inventory.pin,
        Size(10, 8),
        evidence,
        assess(plans, evidence).getOrElse(fail("plan")),
        None
      )
      val output = dir.resolve("report.json")
      IO.write(output, "stale")
      assert(scala.util.Try(Evidence.publish(dir, local)(sys.error("missing reference"))).isFailure)
      assert(java.nio.file.Files.notExists(output))
      assert(
        java.nio.file.Files.readString(dir.resolve("local.json")).trim == kyo.Json.encode(local)
      )
    }
  }
end EvidenceTest
