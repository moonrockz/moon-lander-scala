package moonrockz.lander.logging

import java.nio.charset.StandardCharsets.UTF_8
import kyo.Result
import kyo.test.*
import kyo.test.prop.*
import scala.annotation.tailrec

/** Laws of the rolling values and the rolling plan. Each expected value comes from a model written
  * apart from the code under test: a pattern for a stem, a count of days for a date, and a list of
  * files with their sizes for the plan and for retention.
  */
class RollingLaws extends PropertyTest[Any]:
  import RollingLaws.*
  import RollingParityTest.{at, b, keep, limit, ownedName, planned, regular, stemRule}

  "R338 a stem parses exactly when a pattern written apart accepts it, and names its first broken rule" -
    forAll(Gen.list(pieceGen)) { pieces =>
      val text = pieces.mkString
      assert(stemRule(text) == brokenRule(text), text)
      // A parsed stem holds its text.
      Stem.parse(text) match
        case Result.Success(stem) => assert(stem.value == text)
        case _ => assert(brokenRule(text).isDefined)
    }

  "R338 the byte count of a text is the length of its UTF-8 encoding" -
    forAll(Gen.list(codePointGen)) { points =>
      val text = points.map(point => String.valueOf(Character.toChars(point))).mkString
      assert(ByteCount.ofText(text).value == text.getBytes(UTF_8).length.toLong, points.toString)
    }

  "R339 a file set owns each name of its scheme, a plan gives only owned names, and no other stem or format owns them" -
    forAll(setGen, dateGen, sequenceGen, setGen) { (set, date, sequence, other) =>
      val text = modelName(set, date, sequence)
      val day = Option.when(dated(set))(modelDay(date))
      val parsed = set.parseName(text).getOrElse(fail(s"$text is not owned by $set"))
      assert(parsed.value == text && parsed.sequence == sequence && parsed.epochDay == day, text)
      // The first name of the day is the name of the model with no number.
      val now = at(modelDay(date) * 86400000L + 51787024L)
      val first = planName(planned(RollingState(set).plan(now, b(1L), Nil)))
      assert(first.value == modelName(set, date, 0), first.value)
      assert(set.parseName(first.value) == Some(first))
      // A restart with the name in the directory, in a file with no room, gives the next name.
      val full = regular(text, Long.MaxValue)
      val next = planName(planned(RollingState(set).plan(now, b(1L), Vector(full))))
      val expected =
        if set.policy == RollingPolicy.Daily then text else modelName(set, date, sequence + 1)
      assert(next.value == expected, s"$text then ${next.value}")
      assert(set.parseName(next.value) == Some(next))
      // A set with another stem or format, or with the other naming scheme, does not own the name.
      val same = other.stem == set.stem && other.format == set.format && dated(other) == dated(set)
      assert(other.parseName(text).isDefined == same, s"$text in $other")
      assert(other.parseName(next.value).isDefined == same, s"${next.value} in $other")
    }

  "R340 each plan is the plan of a model directory, and names never go back in one run" -
    forAll(Gen.oneOf(0, 1, 2), Gen.oneOf(1L, 10L, 100L), Gen.list(stepGen)) {
      (kind, bytes, steps) =>
        val policy = kind match
          case 0 => RollingPolicy.Daily
          case 1 => RollingPolicy.Size(limit(bytes))
          case _ => RollingPolicy.DailyAndSize(limit(bytes))
        val set = FileSet(RollingParityTest.stem("acme"), FileFormat.Text, policy)
        val model = Model(dated = kind != 1, limit = Option.when(kind != 0)(bytes))
        val start = (model, RollingState(set), firstDay, Vector.empty[Written])
        val (_, _, _, written) = steps.foldLeft(start) { case ((files, state, day, done), step) =>
          val today = day + step.days
          val now = at(today * 86400000L + 1000L)
          val before = if step.restart then files.closed else files
          val current = if step.restart then RollingState(set) else state
          val (action, after) = before.write(today, step.size)
          // The adapter lists the directory only when the state asks for it.
          assert(current.needsListing(now) == action.listed, s"$steps at $step")
          val listing = if action.listed then before.listing else Vector.empty
          val plan = planned(current.plan(now, b(step.size), listing))
          assert(RollingParityTest.showPlan(plan) == action.text, s"$steps at $step")
          val next = RollingParityTest.applied(current, plan, step.size)
          assert(next.size.value == after.sizeOf(action.file), s"$steps at $step")
          (after, next, today, done :+ Written(planName(plan), step, today))
        }
        // A file holds more than one record with bytes only while the total stays in the limit. The
        // first record with bytes can be larger than the limit.
        written.groupBy(_.name).foreach { (file, records) =>
          val totals = records.map(_.step.size).filter(_ > 0L).scanLeft(0L)(_ + _).drop(2)
          model.limit.foreach(max => assert(totals.forall(_ <= max), s"$file in $steps"))
        }
        // In one run of a writer, from an open to the next restart, a name is never before the name
        // of the record before it. The day of a dated name is the later of the day of the name
        // before it and the day of the clock, so a clock that moves back gives no earlier day.
        written.zip(written.drop(1)).foreach { (earlier, later) =>
          if !later.step.restart then
            assert(order.lteq(earlier.name, later.name), s"${earlier.name} then ${later.name}")
            assert(
              later.name.epochDay == earlier.name.epochDay.map(day => Math.max(day, later.today)),
              s"${earlier.name} then ${later.name} at ${later.today}"
            )
        }
        // The first name of a run of a dated set has the day of the clock.
        written.headOption.foreach { first =>
          assert(first.name.epochDay == Option.when(kind != 1)(first.today))
        }
    }

  "R341 retention gives the oldest owned regular files beyond the kept count, and never the active file" -
    forAll(Gen.list(entryGen), Gen.oneOf(pool.indices.filter(pool(_).owned)*), countGen) {
      (entries, activeIndex, kept) =>
        val set = RollingParityTest.dailySet
        val active = ownedName(set, pool(activeIndex).text)
        val listing =
          entries.map((index, isRegular) => ListedFile(pool(index).text, b(1L), isRegular))
        // The model reads the pool: owned and regular entries with no repeat, without the active
        // file, by day and then by sequence number.
        val candidates = entries
          .collect {
            case (index, true) if pool(index).owned && index != activeIndex => pool(index)
          }
          .distinct
          .sortBy(entry => (entry.day, entry.sequence))
        val expected = candidates.take(Math.max(0, candidates.size - (kept - 1))).map(_.text)
        val found = set.retention(keep(kept), listing, active)
        assert(found.map(_.value) == expected.toVector, s"$entries active $activeIndex keep $kept")
        assert(!found.contains(active))
        assert(
          found.forall(file => listing.exists(entry => entry.regular && entry.name == file.value))
        )
        assert(found == found.sorted)
        assert(set.retention(Retention.KeepAll, listing, active).isEmpty)
    }
end RollingLaws

private object RollingLaws:
  val order: Ordering[LogFileName] = summon[Ordering[LogFileName]]

  def planName(plan: FilePlan): LogFileName = plan match
    case FilePlan.Append(name) => name
    case FilePlan.Open(name, _) => name
    case FilePlan.Roll(name, _) => name

  /** Pieces of a stem text: valid characters, device names, numeric ends and characters that a stem
    * cannot hold.
    */
  val pieceGen: Gen[String] = Gen.oneOf(
    "a",
    "Z",
    "acme",
    "0",
    "17",
    "_",
    "-",
    ".",
    " ",
    "\u00e9",
    "\ud83d\ude00",
    "con",
    "COM",
    "Lpt",
    "nul",
    "PRN",
    "aux",
    "a" * 30,
    ""
  )

  private val shape = "[A-Za-z][A-Za-z0-9_-]*"
  private val numericEnd = ".*[_-][0-9]+"
  private val device = "CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]"

  private def single(codePoint: Int): String = String.valueOf(Character.toChars(codePoint))

  /** The first rule that `text` breaks, read from patterns and a count of code points. */
  def brokenRule(text: String): Option[StemRule] =
    val points = Vector.unfold(0) { index =>
      Option.when(index < text.length) {
        val point = text.codePointAt(index)
        (point, index + Character.charCount(point))
      }
    }
    val upper = text.map(c => if c >= 'a' && c <= 'z' then (c - 32).toChar else c)
    if points.isEmpty then Some(StemRule.Empty)
    else if points.size > 64 then Some(StemRule.TooLong)
    else if !single(points.head).matches("[A-Za-z]") then Some(StemRule.NotLetterStart)
    else if !text.matches(shape) then
      points
        .find(point => !single(point).matches("[A-Za-z0-9_-]"))
        .map(StemRule.InvalidCharacter(_))
    else if text.matches(numericEnd) then Some(StemRule.NumericSuffix)
    else if upper.matches(device) then Some(StemRule.ReservedDeviceName)
    else None
  end brokenRule

  /** Code points of each UTF-8 length, with no surrogate. */
  val codePointGen: Gen[Int] =
    Gen.oneOf(0x0, 0x41, 0x7f, 0x80, 0xe9, 0x7ff, 0x800, 0x2713, 0xffff, 0x10000, 0x1f600, 0x10ffff)

  /** Stems where one is the start of another, or differs in letter case. */
  val stemGen: Gen[String] =
    Gen.oneOf("acme", "acmex", "acme-v", "acme_", "acme-", "Acme", "a", "ac", "acme2")

  val setGen: Gen[FileSet] =
    for
      stem <- stemGen
      format <- Gen.oneOf(FileFormat.Text, FileFormat.JsonLines)
      policy <- Gen.oneOf(
        RollingPolicy.Daily,
        RollingPolicy.Size(RollingParityTest.limit(10L)),
        RollingPolicy.DailyAndSize(RollingParityTest.limit(10L))
      )
    yield FileSet(RollingParityTest.stem(stem), format, policy)

  def dated(set: FileSet): Boolean = set.policy match
    case RollingPolicy.Size(_) => false
    case _ => true

  /** A valid date: a year, a month and a day that each month has, or the last day of February. */
  val dateGen: Gen[(Int, Int, Int)] =
    for
      year <- Gen.oneOf(1970, 1971, 1999, 2000, 2024, 2026, 2100, 9999)
      month <- Gen.oneOf(1 to 12*)
      day <- Gen.oneOf(1, 2, 15, 27, 28, 31)
    yield (year, month, Math.min(day, monthLength(year, month)))

  val sequenceGen: Gen[Int] = Gen.oneOf(0, 1, 9, 10, 99, 100, 999, 1000, 123456, 2147483646)

  private def leap(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

  private def monthLength(year: Int, month: Int): Int =
    Vector(31, if leap(year) then 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)(month - 1)

  /** The days from 1970-01-01 to a date, as a count of the years, months and days before it. */
  def modelDay(date: (Int, Int, Int)): Long =
    val (year, month, day) = date
    val years = (1970 until year).map(each => if leap(each) then 366L else 365L).sum
    val months = (1 until month).map(each => monthLength(year, each).toLong).sum
    years + months + day - 1

  private def digits(value: Int, width: Int): String =
    val text = value.toString
    "0" * (width - text.length) + text

  /** The name of the scheme: the stem, the date for a dated set, the number and the extension. */
  def modelName(set: FileSet, date: (Int, Int, Int), sequence: Int): String =
    val (year, month, day) = date
    val period =
      if dated(set) then "-" + digits(year, 4) + digits(month, 2) + digits(day, 2) else ""
    val number = if sequence == 0 then "" else "_" + digits(sequence, 3)
    val extension = if set.format == FileFormat.Text then "log" else "jsonl"
    set.stem.value + period + number + "." + extension

  /** One record of a run: its size, the days that the clock moves before it, and a restart of the
    * writer before it.
    */
  final case class Step(size: Long, days: Long, restart: Boolean)

  val stepGen: Gen[Step] =
    for
      size <- Gen.oneOf(0L, 1L, 5L, 9L, 10L, 11L, 50L, 100L, 101L)
      days <- Gen.oneOf(0L, 0L, 0L, 0L, 1L, 1L, 2L, -1L, -3L)
      restart <- Gen.frequency(5 -> Gen.const(false), 1 -> Gen.const(true))
    yield Step(size, days, restart)

  /** 2026-10-27, the day of the pinned tests. */
  val firstDay = 20753L

  /** The date digits of a day from 1970-01-01, found by a walk over the years and the months. */
  def dateText(day: Long): String =
    @tailrec def inYear(year: Int, rest: Long): (Int, Long) =
      val length = if leap(year) then 366L else 365L
      if rest < length then (year, rest) else inYear(year + 1, rest - length)
    @tailrec def inMonth(year: Int, month: Int, rest: Long): (Int, Long) =
      val length = monthLength(year, month).toLong
      if rest < length then (month, rest) else inMonth(year, month + 1, rest - length)
    val (year, ofYear) = inYear(1970, day)
    val (month, ofMonth) = inMonth(year, 1, ofYear)
    digits(year, 4) + digits(month, 2) + digits(ofMonth.toInt + 1, 2)

  /** One file of the model directory. */
  final case class Stored(day: Option[Long], sequence: Int, size: Long):
    def text: String =
      "acme" + day.fold("")(each => "-" + dateText(each)) +
        (if sequence == 0 then "" else "_" + digits(sequence, 3)) + ".log"

  /** What the model expects of one plan: its text, the file, and whether it read the listing. */
  final case class Action(text: String, file: Stored, listed: Boolean)

  /** A directory of files with their sizes, and the file that the writer has open. The model picks
    * a file by a search of the directory, and knows no sequence of plans.
    */
  final case class Model(
      dated: Boolean,
      limit: Option[Long],
      stored: Vector[Stored] = Vector.empty,
      open: Option[(Option[Long], Int)] = None
  ):
    def closed: Model = copy(open = None)

    def listing: Vector[ListedFile] =
      stored.map(file => ListedFile(file.text, RollingParityTest.b(file.size), true))

    def sizeOf(file: Stored): Long =
      stored.find(each => each.day == file.day && each.sequence == file.sequence).fold(0L)(_.size)

    private def fits(file: Stored, record: Long): Boolean =
      file.size == 0L || limit.forall(max => file.size + record <= max)

    /** Write a record of `record` bytes at the day `today`. */
    def write(today: Long, record: Long): (Action, Model) =
      val active = open.flatMap((day, sequence) =>
        stored.find(file => file.day == day && file.sequence == sequence)
      )
      // The writer stays in the day of its open file until a later day comes.
      val stays = active.exists(file => file.day.forall(_ >= today))
      val period = if !dated then None else if stays then active.flatMap(_.day) else Some(today)
      val newest =
        if stays then active
        else stored.filter(_.day == period).sortBy(_.sequence).lastOption
      val target = newest match
        case None => Stored(period, 0, 0L)
        case Some(file) if fits(file, record) => file
        case Some(file) => Stored(period, file.sequence + 1, 0L)
      val existing = sizeOf(target)
      val text =
        if active.contains(target) then s"append ${target.text}"
        else if active.isEmpty then s"open ${target.text} at $existing"
        else if existing > 0L then s"roll ${target.text} at $existing"
        else s"roll ${target.text}"
      val kept =
        stored.filterNot(file => file.day == target.day && file.sequence == target.sequence)
      val after = copy(
        stored = kept :+ target.copy(size = existing + record),
        open = Some((target.day, target.sequence))
      )
      (Action(text, target.copy(size = existing), !stays), after)
    end write
  end Model

  /** One record that the code planned: the name, the step and the day of the clock. */
  final case class Written(name: LogFileName, step: Step, today: Long)

  /** One name of a directory: its text, and for an owned name its day and its sequence number. */
  final case class Entry(text: String, owned: Boolean, day: Long = 0L, sequence: Int = 0)

  /** Names of the set `acme`, text format, daily policy, and names that it does not own. */
  val pool: Vector[Entry] =
    val ownedNames =
      for
        (date, day) <- Vector("20261025" -> 20751L, "20261026" -> 20752L, "20261027" -> 20753L)
        sequence <- Vector(0, 1, 2, 999, 1000)
      yield Entry(
        s"acme-$date" + (if sequence == 0 then "" else "_" + digits(sequence, 3)) + ".log",
        owned = true,
        day,
        sequence
      )
    ownedNames ++ Vector(
      "acme-old.log",
      "acme.log.lock",
      "acme.log",
      "acme_001.log",
      "acmex-20261027.log",
      "acme-20261027.jsonl",
      "acme-20261027_01.log",
      "acme-20261027.log.bak",
      "acme-20261032.log",
      "notes.txt"
    ).map(Entry(_, owned = false))
  end pool

  /** An entry of a listing: a name of the pool, and whether it is a regular file. */
  val entryGen: Gen[(Int, Boolean)] =
    for
      index <- Gen.oneOf(pool.indices*)
      regular <- Gen.frequency(4 -> Gen.const(true), 1 -> Gen.const(false))
    yield (index, regular)

  val countGen: Gen[Int] = Gen.oneOf(1, 2, 3, 5, 31)
end RollingLaws
