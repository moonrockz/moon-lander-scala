package moonrockz.qualification

import java.nio.file.{Files, Path}
import java.nio.charset.StandardCharsets.UTF_8
import kyo.{Result, Schema}

final case class Identity(capability: String, title: String) derives Schema
final case class Requirement(id: Identity, blob: String, body: String) derives Schema

object Inventory:
  import IO.*
  val pin = "1b9e87dd62a36c3e6bf9245c921b497106ef0ee7"
  val totals = List(
    "configuration-core" -> 53,
    "configuration-binding" -> 17,
    "configuration-conventions" -> 46,
    "configuration-profiles" -> 21,
    "browser-configuration" -> 13,
    "logging" -> 22,
    "logging-configuration" -> 4,
    "logging-sinks" -> 27,
    "browser-console-logging" -> 6,
    "object-json-properties" -> 5
  )
  private val file = base.resolve("inventory.tsv")
  private val header = s"source\t$pin"
  private val fingerprint = "01b3b445173f8d6cf08bacc75dac1b6b0c2867ca291e0c884120984dea190ee3"

  enum Invalid:
    case Pin, Malformed, Duplicate, Drift, Missing

  def parse(text: String): Result[Invalid, List[Requirement]] =
    val lines = text.linesIterator.toList
    if lines.headOption != Some(header) then Result.fail(Invalid.Pin)
    else
      val rows = lines.tail.map(_.split("\t", -1).toList)
      val entries = rows.collect {
        case List(cap, title, blob, body)
            if title.nonEmpty && blob.matches("[a-f0-9]{40}") && body.matches("[a-f0-9]{64}") =>
          Requirement(Identity(cap, title), blob, body)
      }
      if entries.size != rows.size then Result.fail(Invalid.Malformed)
      else if entries.distinctBy(_.id).size != entries.size then Result.fail(Invalid.Duplicate)
      else if entries.groupMapReduce(_.id.capability)(_ => 1)(_ + _) != totals.toMap then
        Result.fail(Invalid.Missing)
      else if digest((lines.mkString("\n") + "\n").getBytes(UTF_8)) != fingerprint then
        Result.fail(Invalid.Drift)
      else Result.succeed(entries)
    end if
  end parse

  def reviewed(): List[Requirement] =
    val manifest = Files
      .readString(root.resolve("openspec/port.yaml"))
      .linesIterator
      .takeWhile(_ != "capabilities:")
      .toList
    require(
      manifest.filter(_.contains("commit:")) == List(s"  commit: $pin"),
      "Unreviewed port pin"
    )
    parse(Files.readString(file)) match
      case Result.Success(rows) => rows
      case Result.Failure(reason) => sys.error(s"Invalid inventory: $reason")
      case Result.Panic(e) => throw e

  def extract(cap: String, blob: String, text: String): List[Requirement] =
    val headings = "(?m)^### Requirement: (.+)$".r.findAllMatchIn(text).toList
    val rows = headings.zip(headings.drop(1).map(_.start) :+ text.length).map { (h, end) =>
      val title = h.group(1).trim
      require(title.nonEmpty && !title.contains('\t'), s"Invalid heading in $cap")
      Requirement(Identity(cap, title), blob, digest(text.substring(h.start, end).getBytes(UTF_8)))
    }
    require(
      rows.nonEmpty && rows.distinctBy(_.id).size == rows.size,
      s"Missing or duplicate heading in $cap"
    )
    rows

  def check(repo: Path): Unit =
    val expected = reviewed()
    val observed = totals.flatMap { (cap, count) =>
      val ref = s"$pin:openspec/specs/$cap/spec.md"
      val blob = capture("git", "-C", repo.toString, "rev-parse", "--verify", ref).trim
      val rows = extract(cap, blob, capture("git", "-C", repo.toString, "show", ref))
      require(rows.size == count, s"Unexpected source requirement count in $cap")
      rows
    }
    expected.zip(observed).foreach((e, a) => require(e == a, s"Source drift at ${e.id}"))
    println(s"Verified ${observed.size} requirements in ${totals.size} capabilities at $pin")
end Inventory
