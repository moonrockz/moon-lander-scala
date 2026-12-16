package moonrockz.tck

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import kyo.{Json, Result}
import kyo.test.*

class AuditTest extends Test[Any]:
  private val pin = "a" * 40
  private val revision = "b" * 40
  private val scalaHash = "c" * 40
  private val cases =
    List(Observation("@case.a", "First", "passed"), Observation("@case.b", "Second", "passed"))
  private val ids = cases.map(_.id)
  private val kit = Kit("d" * 64, ids, ids)
  private val report = Report(1, revision, kit.sha256, pin, "moonbit-js", "MoonSpec", ids, cases)

  private def verify(candidate: Report, files: Kit = kit) =
    val bytes = Json.encode(candidate).getBytes(UTF_8)
    Audit.verify(Lock(revision, kit.sha256, Kit.sha256(bytes)), files, pin, bytes)

  "accepts only the source repository and immutable implementation pin" in {
    val manifest = Files.readString(Path.of("openspec/port.yaml"))
    val hash = Audit.pin(manifest).getOrElse(fail("missing pin"))
    assert(Audit.pin(manifest.replace(hash, "main")).isFailure)
    assert(Audit.pin(manifest.replace("moonrockz/", "other/")).isFailure)
    assert(Audit.pin(manifest.replace("capabilities:", s"  commit: $pin\ncapabilities:")).isFailure)
  }
  "rejects stale identity even when the report checksum is updated" in {
    assert(verify(report) == Result.succeed(report))
    List(
      report.copy(format = 2),
      report.copy(kitRevision = pin),
      report.copy(implementation = revision),
      report.copy(kitSha256 = "0" * 64),
      report.copy(target = "moonbit-wasm"),
      report.copy(runner = "other"),
      report.copy(required = ids.tail)
    ).foreach(r => assert(verify(r).isFailure))
    assert(Audit.decode[Report]("{}").isFailure)
    assert(
      Audit
        .verify(Lock(revision, kit.sha256, "0" * 64), kit, pin, Json.encode(report).getBytes(UTF_8))
        .isFailure
    )
  }
  "rejects empty, removed, extra and duplicate inventory entries" in {
    List(Nil, ids.tail, ids :+ "@case.z", ids ++ ids).foreach { bad =>
      assert(verify(report, kit.copy(declared = bad)).isFailure)
      assert(verify(report, kit.copy(required = bad)).isFailure)
    }
    assert(
      verify(
        report.copy(required = Nil, cases = Nil),
        kit.copy(required = Nil, declared = Nil)
      ).isFailure
    )
  }
  "requires exactly one passed result per case in each implementation" in {
    val badRuns =
      List(Nil, cases.tail, cases ++ cases, cases :+ Observation("@case.z", "Extra", "passed")) ++
        List("skipped", "undefined", "failed", "pending").map(status =>
          cases.head.copy(outcome = status) :: cases.tail
        )
    badRuns.foreach { run =>
      assert(verify(report.copy(cases = run)).isFailure)
      assert(Audit.compare(report, scalaHash, Execution(kit.sha256, run)).isFailure)
    }
  }
  "matches scenario names and executed kit bytes independent of event order" in {
    val run = Execution(kit.sha256, cases.reverse)
    val expected =
      report.copy(implementation = scalaHash, target = "scala-jvm", runner = "Cucumber-Scala")
    assert(Audit.compare(report, scalaHash, run) == Result.succeed(expected))
    assert(Audit.compare(report, scalaHash, run.copy(kitSha256 = "0" * 64)).isFailure)
    assert(
      Audit
        .compare(report, scalaHash, run.copy(cases = cases.map(_.copy(scenario = "Other"))))
        .isFailure
    )
  }
  "rejects a changed winner under the same case ID and scenario name" in {
    val root = Files.createTempDirectory("kit")
    val inventory = root.resolve("required.txt")
    val feature = root.resolve("winner.feature")
    try
      val _ = Files.writeString(inventory, "@case.a\n")
      def write(winner: String): Kit =
        val _ = Files.writeString(
          feature,
          s"@tck\nFeature: Winner\n  @case.a\n  Scenario: First\n    Then $winner wins\n"
        )
        Kit.read(root)
      val before = write("Ada")
      val changed = write("Grace")
      assert(before.required == changed.required && before.declared == changed.declared)
      assert(before.sha256 != changed.sha256)
      val original =
        report.copy(kitSha256 = before.sha256, required = ids.take(1), cases = cases.take(1))
      val bytes = Json.encode(original).getBytes(UTF_8)
      val lock = Lock(revision, before.sha256, Kit.sha256(bytes))
      assert(Audit.verify(lock, before, pin, bytes).isSuccess)
      assert(Audit.verify(lock, changed, pin, bytes).isFailure)
    finally
      val _ = Files.deleteIfExists(feature)
      val _ = Files.deleteIfExists(inventory)
      Files.delete(root)
    end try
  }
end AuditTest
