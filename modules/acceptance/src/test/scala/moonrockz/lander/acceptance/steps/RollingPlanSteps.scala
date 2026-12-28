package moonrockz.lander.acceptance.steps

import io.cucumber.datatable.DataTable
import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Instant, Result}
import moonrockz.lander.logging.*
import scala.jdk.CollectionConverters.*

/** Steps of the J1.17 journey: an operator reads the plan for the next log file. The steps call the
  * pure rolling values of `moon-lander-logging` and open no file.
  */
final class RollingPlanSteps extends ScalaDsl with EN:
  private var stem = Option.empty[Result[RollingError.InvalidStem, Stem]]
  private var files = Option.empty[FileSet]
  private var listing = Vector.empty[ListedFile]
  private var plans = Vector.empty[String]
  private var doomed = Vector.empty[String]

  private def set: FileSet = files.getOrElse(sys.error("no file set"))
  private def bytes(count: Long): ByteCount =
    ByteCount.of(count).getOrElse(sys.error(s"not a byte count: $count"))
  private def limit(count: Long): FileByteLimit =
    FileByteLimit.bytes(count).getOrElse(sys.error(s"not a file byte limit: $count"))
  private def format(word: String): FileFormat = word match
    case "text" => FileFormat.Text
    case "jsonl" => FileFormat.JsonLines
    case other => sys.error(s"not a file format: $other")
  private def fileSet(text: String, word: String, policy: RollingPolicy): Unit =
    val parsed = Stem.parse(text).getOrElse(sys.error(s"not a stem: $text"))
    files = Some(FileSet(parsed, format(word), policy))
  private def owned(text: String): LogFileName =
    set.parseName(text).getOrElse(sys.error(s"not an owned name: $text"))
  private def column(table: DataTable): Vector[String] =
    table.asLists().asScala.toVector.map(_.get(0))

  private def show(plan: FilePlan): String = plan match
    case FilePlan.Append(name) => s"append ${name.value}"
    case FilePlan.Open(name, existing) => s"open ${name.value} at ${existing.value}"
    case FilePlan.Roll(name, existing) =>
      if existing.value > 0L then s"roll ${name.value} at ${existing.value}"
      else s"roll ${name.value}"

  When("I plan with the log file stem {string}") { (text: String) =>
    stem = Some(Stem.parse(text))
  }
  Then("the planned stem is {string}") { (text: String) =>
    assert(stem.map(_.map(_.value)) == Some(Result.succeed(text)), stem.toString)
  }
  Then("the planned stem fails with:") { (message: String) =>
    val found = stem.getOrElse(sys.error("no stem")) match
      case Result.Failure(error) => error.message
      case other => sys.error(s"expected a stem failure, got $other")
    assert(found == message.replace("\r\n", "\n"), found)
  }
  Given("a planned file set {string} in the {word} format that rolls by day and at {long} bytes") {
    (text: String, word: String, count: Long) =>
      fileSet(text, word, RollingPolicy.DailyAndSize(limit(count)))
  }
  Given("a planned file set {string} in the {word} format that rolls at {long} bytes") {
    (text: String, word: String, count: Long) =>
      fileSet(text, word, RollingPolicy.Size(limit(count)))
  }
  Given("a planned file set {string} in the {word} format that rolls by day") {
    (text: String, word: String) => fileSet(text, word, RollingPolicy.Daily)
  }
  Given("the listed log directory holds:") { (table: DataTable) =>
    listing = table.asMaps().asScala.toVector.map { row =>
      ListedFile(row.get("name"), bytes(row.get("bytes").toLong), row.get("kind") == "file")
    }
  }
  When("the rolling writer plans these records:") { (table: DataTable) =>
    val rows = table.asMaps().asScala.toVector
    val start = (RollingState(set), Vector.empty[String])
    val (_, texts) = rows.foldLeft(start) { case ((state, done), row) =>
      val now = Instant.fromJava(java.time.Instant.parse(row.get("time")))
      val record = bytes(row.get("bytes").toLong)
      // As an adapter does: it lists the directory only when the state asks for it.
      val entries = if state.needsListing(now) then listing else Vector.empty
      val plan = state.plan(now, record, entries).getOrElse(sys.error("no next file name"))
      val opened = plan match
        case FilePlan.Append(_) => state
        case FilePlan.Open(name, existing) => state.opened(name, existing)
        case FilePlan.Roll(name, existing) => state.opened(name, existing)
      (opened.wrote(record), done :+ show(plan))
    }
    plans = texts
  }
  Then("the rolling plans are:") { (table: DataTable) =>
    assert(plans == column(table), plans.toString)
  }
  Then("the planned file set owns these names:") { (table: DataTable) =>
    table.asMaps().asScala.foreach { row =>
      val name = owned(row.get("name"))
      assert(name.value == row.get("name"), name.value)
      assert(name.epochDay == Some(row.get("day").toLong), name.epochDay.toString)
      assert(name.sequence == row.get("sequence").toInt, name.sequence.toString)
    }
  }
  Then("the planned file set does not own these names:") { (table: DataTable) =>
    column(table).foreach(text => assert(set.parseName(text).isEmpty, text))
  }
  Then("the ownership marker of the planned file set is {string}") { (name: String) =>
    assert(set.markerName == name, set.markerName)
  }
  When("retention keeps the newest {int} files while {string} is active") {
    (count: Int, active: String) =>
      val kept = RetainedFileCount.count(count).getOrElse(sys.error(s"not a file count: $count"))
      doomed = set.retention(Retention.KeepNewest(kept), listing, owned(active)).map(_.value)
  }
  When("retention keeps all files while {string} is active") { (active: String) =>
    doomed = set.retention(Retention.KeepAll, listing, owned(active)).map(_.value)
  }
  Then("retention plans to delete:") { (table: DataTable) =>
    assert(doomed == column(table), doomed.toString)
  }
  Then("retention plans to delete nothing") { () =>
    assert(doomed.isEmpty, doomed.toString)
  }
end RollingPlanSteps
