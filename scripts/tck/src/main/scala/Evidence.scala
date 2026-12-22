package moonrockz.tck

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.security.MessageDigest
import java.util.HexFormat
import kyo.{Json, Result, Schema}
import scala.jdk.CollectionConverters.*
import scala.util.Using

final case class Observation(id: String, scenario: String, outcome: String) derives Schema
final case class Execution(kitSha256: String, cases: List[Observation]) derives Schema
final case class Report(
    format: Int,
    kitRevision: String,
    kitSha256: String,
    implementation: String,
    target: String,
    runner: String,
    required: List[String],
    cases: List[Observation]
) derives Schema
final case class Lock(kitRevision: String, kitSha256: String, reportSha256: String) derives Schema

final case class Kit(sha256: String, required: List[String], declared: List[String])

object Kit:
  def sha256(bytes: Array[Byte]): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

  def read(directory: Path): Kit =
    val files = Using.resource(Files.list(directory))(
      _.iterator.asScala.toList.sortBy(_.getFileName.toString)
    )
    val digest = MessageDigest.getInstance("SHA-256")
    val tags = files.flatMap { file =>
      val name = file.getFileName.toString
      require(
        Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) &&
          (name == "required.txt" || name.matches("[a-z0-9_-]+[.]feature")),
        s"Unexpected kit entry $file"
      )
      val bytes = Files.readAllBytes(file)
      digest.update(name.getBytes(UTF_8))
      digest.update(0.toByte)
      digest.update(MessageDigest.getInstance("SHA-256").digest(bytes))
      if name == "required.txt" then Nil
      else new String(bytes, UTF_8).split("\\s+").filter(_.startsWith("@case.")).toList
    }
    Kit(
      HexFormat.of().formatHex(digest.digest()),
      Files.readAllLines(directory.resolve("required.txt")).asScala.toList,
      tags.sorted
    )
  end read
end Kit

final case class Invalid(reason: String)

object Audit:
  // Version 1 has only required fields. Kyo keeps the last duplicate member,
  // so a decoded record must account for every member in the original document.
  // Count separators outside strings, allowing arbitrary order and JSON escapes.
  private def members(json: String): Int =
    var quoted = false
    var escaped = false
    var total = 0
    json.foreach { c =>
      if escaped then escaped = false
      else if quoted && c == '\\' then escaped = true
      else if c == '"' then quoted = !quoted
      else if !quoted && c == ':' then total += 1
    }
    total

  def decode[A: Schema](data: String): Result[Invalid, A] =
    Json.decode[A](data).mapFailure(_ => Invalid("Invalid evidence JSON")).flatMap { value =>
      if members(data) == members(Json.encode(value)) then Result.succeed(value)
      else Result.fail(Invalid("Duplicate or unknown evidence fields"))
    }

  /** The suite identifies the portable inputs independently of the MoonBit runner. */
  def suiteRevision(lock: String, kit: Kit): Result[Invalid, String] =
    lock.split("\n", -1).toList match
      case List(revision, hash, "")
          if revision.matches("[0-9a-f]{40}") &&
            hash.matches("[0-9a-f]{64}") && hash == kit.sha256 =>
        Result.succeed(revision)
      case _ => Result.fail(Invalid("Invalid suite revision or kit digest"))

  // Fail closed if the source block changes shape. Other manifest sections may contain commits.
  def pin(manifest: String): Result[Invalid, String] =
    val source = manifest.linesIterator.takeWhile(_ != "capabilities:").toList
    source match
      case List(
            "format: 1",
            "source:",
            "  repository: https://github.com/moonrockz/moon-lander",
            s"  commit: $sha"
          ) if sha.matches("[a-f0-9]{40}") =>
        Result.succeed(sha)
      case _ => Result.fail(Invalid("Expected one pinned Moon-Lander source in openspec/port.yaml"))

  def verify(
      lock: Lock,
      kit: Kit,
      pin: String,
      bytes: Array[Byte],
      reviewed: List[String]
  ): Result[Invalid, Report] =
    if Kit.sha256(bytes) != lock.reportSha256 then
      Result.fail(Invalid("Reference report digest mismatch"))
    else if kit.sha256 != lock.kitSha256 then Result.fail(Invalid("Kit digest mismatch"))
    else if kit.required != reviewed then
      val missing = reviewed.diff(kit.required)
      val extra = kit.required.diff(reviewed)
      Result.fail(Invalid(s"Reviewed inventory mismatch. Missing $missing, unexpected $extra"))
    else if kit.required.isEmpty || kit.required != kit.required.distinct.sorted ||
      kit.declared != kit.required || !kit.required.forall(_.matches("@case[.][a-z0-9.-]+"))
    then Result.fail(Invalid("Expected exactly one feature tag per required case"))
    else
      decode[Report](new String(bytes, UTF_8)).flatMap { report =>
        if report.format != 1 || report.target != "moonbit-js" || report.runner != "MoonSpec" then
          Result.fail(Invalid("Unsupported reference format, target or runner"))
        else if report.implementation != pin || !lock.kitRevision.matches("[a-f0-9]{40}") ||
          report.kitRevision != lock.kitRevision || report.kitSha256 != kit.sha256
        then Result.fail(Invalid("Stale reference implementation or kit"))
        else if report.required != kit.required || report.cases.map(_.id).sorted != kit.required ||
          report.cases.exists(c => c.scenario.isBlank || c.outcome != "passed")
        then Result.fail(Invalid("MoonSpec must pass exactly the required cases"))
        else Result.succeed(report)
      }

  def compare(reference: Report, revision: String, run: Execution): Result[Invalid, Report] =
    val observed = run.cases.sortBy(_.id)
    if run.kitSha256 != reference.kitSha256 || observed != reference.cases.sortBy(_.id) then
      Result.fail(Invalid("Scala execution differs from the verified kit or MoonSpec outcomes"))
    else
      Result.succeed(
        reference.copy(
          implementation = revision,
          target = "scala-jvm",
          runner = "Cucumber-Scala",
          cases = observed
        )
      )
end Audit
