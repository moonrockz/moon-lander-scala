package moonrockz.lander.logging

import kyo.{Instant, Result}
import moonrockz.lander.core.{Ascii, Quoted}
import scala.annotation.tailrec

/** The rule of a file stem that an input breaks. */
enum StemRule:
  /** The text is empty. */
  case Empty

  /** The text has more than 64 characters. */
  case TooLong

  /** The first character is not an ASCII letter. */
  case NotLetterStart

  /** The character with this Unicode code point is not an ASCII letter, an ASCII digit, `_` or `-`.
    */
  case InvalidCharacter(codePoint: Int)

  /** The text ends with `_` or `-` and one or more digits, for example `acme_001` or
    * `acme-20261027`. A file name of a shorter stem has that form, so two file sets could own the
    * same file.
    */
  case NumericSuffix

  /** The text is a Windows device name (`CON`, `PRN`, `AUX`, `NUL`, `COM0` to `COM9` or `LPT0` to
    * `LPT9`) in any letter case.
    */
  case ReservedDeviceName
end StemRule

/** A rolling input that breaks a rule, or a file set that has no next file name. */
enum RollingError:
  /** The stem `input` breaks the rule `rule`. */
  case InvalidStem(input: String, rule: StemRule)

  /** The file byte limit `bytes` is zero or less. */
  case NotPositiveByteLimit(bytes: Long)

  /** The retained file count `count` is zero or less. */
  case NotPositiveFileCount(count: Int)

  /** The byte count `bytes` is less than zero. */
  case NegativeByteCount(bytes: Long)

  /** The file `last` has the largest sequence number, so the period has no next file name. The file
    * set does not use a name again.
    */
  case SequenceExhausted(last: String)

  /** Text for people that describes the fault. */
  def message: String = this match
    case InvalidStem(input, rule) =>
      val reason = rule match
        case StemRule.Empty => "the text is empty"
        case StemRule.TooLong =>
          s"the text must have at most ${RollingRules.MaxStemLength} characters"
        case StemRule.NotLetterStart => "the first character must be an ASCII letter"
        case StemRule.InvalidCharacter(codePoint) =>
          s"the character ${Quoted.text(RollingRules.character(codePoint))} is not an ASCII letter, an ASCII digit, _ or -"
        case StemRule.NumericSuffix =>
          "the text must not end with _ or - and digits, because the file names of another stem have that form"
        case StemRule.ReservedDeviceName => "the text is a reserved Windows device name"
      s"Invalid log file stem ${Quoted.text(input)}: $reason"
    case NotPositiveByteLimit(bytes) =>
      s"Invalid file byte limit $bytes: the value must be greater than zero"
    case NotPositiveFileCount(count) =>
      s"Invalid retained file count $count: the value must be greater than zero"
    case NegativeByteCount(bytes) =>
      s"Invalid byte count $bytes: the value must not be less than zero"
    case SequenceExhausted(last) =>
      s"No file name after ${Quoted.text(last)}: the sequence number is at its largest value"
end RollingError

/** The rules that more than one rolling type reads. */
private object RollingRules:
  /** The order of two texts in the MoonBit core library: the shorter text first, and texts of one
    * length by their UTF-16 code units.
    */
  val shortlex: Ordering[String] = Ordering.by[String, Int](_.length).orElse(Ordering.String)

  /** The largest number of characters in a stem. */
  val MaxStemLength = 64

  /** The largest sequence number of a file in one period. */
  val MaxSequence = Int.MaxValue

  /** The first and the last UTC day of a dated file name: 1970-01-01 and 9999-12-31. */
  val FirstDay = 0L
  val LastDay = 2932896L

  def asciiLetter(c: Int): Boolean = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')

  def asciiDigit(c: Int): Boolean = c >= '0' && c <= '9'

  /** The text of one code point, or no text for a number that is not a code point. */
  def character(codePoint: Int): String =
    if Character.isValidCodePoint(codePoint) then String.valueOf(Character.toChars(codePoint))
    else ""

  /** True when `upper`, in upper case, is a Windows device name. */
  def deviceName(upper: String): Boolean = upper match
    case "CON" | "PRN" | "AUX" | "NUL" => true
    case _ =>
      upper.length == 4 && asciiDigit(upper.charAt(3)) &&
      (upper.startsWith("COM") || upper.startsWith("LPT"))

  /** The text of a sequence number in a name: nothing for 0, else `_` and at least three digits. */
  def sequenceText(sequence: Int): String =
    if sequence == 0 then ""
    else if sequence < 10 then s"_00$sequence"
    else if sequence < 100 then s"_0$sequence"
    else s"_$sequence"

  /** The value of the ASCII digits of `text` from `start` to before `end`. At most ten digits. */
  def digitsValue(text: String, start: Int, end: Int): Long =
    (start until end).foldLeft(0L)((value, index) => value * 10L + (text.charAt(index) - '0'))

  /** The UTC day of `now` for a file name. A time before 1970-01-01 has the first day, and a time
    * after 9999-12-31 has the last day, so each day has a date of eight digits.
    */
  def day(now: Instant): Long = Math.max(FirstDay, Math.min(LastDay, UtcFormat.epochDay(now)))
end RollingRules

/** The first part of each file name of a file set, for example `acme` in `acme-20261027.log`. It
  * has 1 to 64 characters: an ASCII letter, then ASCII letters, ASCII digits, `_` and `-`. It does
  * not end with `_` or `-` and digits, and it is not a Windows device name. So the file names are
  * valid on each OS, and two stems never make the same file name.
  */
opaque type Stem = String

object Stem:
  import RollingRules.*

  /** Parse a file stem. The checks are in the order of the cases of `StemRule`. A character is a
    * Unicode code point.
    */
  def parse(text: String): Result[RollingError.InvalidStem, Stem] =
    broken(text) match
      case Some(rule) => Result.fail(new RollingError.InvalidStem(text, rule))
      case None => Result.succeed(text)

  private def broken(text: String): Option[StemRule] =
    val length = text.codePointCount(0, text.length)
    if length == 0 then Some(StemRule.Empty)
    else if length > MaxStemLength then Some(StemRule.TooLong)
    else if !asciiLetter(text.codePointAt(0)) then Some(StemRule.NotLetterStart)
    else
      invalid(text, 0) match
        case Some(codePoint) => Some(StemRule.InvalidCharacter(codePoint))
        case None =>
          // Each character is ASCII from here, and the first one is a letter.
          val digitsStart = text.lastIndexWhere(c => !asciiDigit(c)) + 1
          val before = text.charAt(digitsStart - 1)
          if digitsStart < text.length && (before == '_' || before == '-') then
            Some(StemRule.NumericSuffix)
          else if deviceName(Ascii.upper(text)) then Some(StemRule.ReservedDeviceName)
          else None
  end broken

  /** The first code point from `index` that a stem cannot hold. */
  @tailrec private def invalid(text: String, index: Int): Option[Int] =
    if index >= text.length then None
    else
      val codePoint = text.codePointAt(index)
      if asciiLetter(codePoint) || asciiDigit(codePoint) || codePoint == '_' || codePoint == '-'
      then invalid(text, index + Character.charCount(codePoint))
      else Some(codePoint)

  /** Stems sort by length and then by code units, as upstream texts do. */
  given Ordering[Stem] = RollingRules.shortlex

  extension (stem: Stem)
    /** The stem text. */
    def value: String = stem
end Stem

/** A count of bytes: a file size or the encoded size of a record. It is zero or more. */
opaque type ByteCount = Long

object ByteCount:
  /** No bytes. */
  val zero: ByteCount = 0L

  /** Make a byte count, for example a file size from the file system. */
  def of(bytes: Long): Result[RollingError.NegativeByteCount, ByteCount] =
    if bytes >= 0L then Result.succeed(bytes)
    else Result.fail(new RollingError.NegativeByteCount(bytes))

  /** The count of UTF-8 bytes of `text`, for example a rendered record with its LF. A character
    * outside the Basic Multilingual Plane has four bytes. Half of a surrogate pair counts as three
    * bytes, as upstream `utf8_length` counts it. A JVM encoder writes one byte for it, so a writer
    * must not send such a text through this count and a platform encoder at the same time.
    */
  def ofText(text: String): ByteCount =
    @tailrec def count(index: Int, bytes: Long): Long =
      if index >= text.length then bytes
      else
        val codePoint = text.codePointAt(index)
        val width =
          if codePoint < 0x80 then 1L
          else if codePoint < 0x800 then 2L
          else if codePoint < 0x10000 then 3L
          else 4L
        count(index + Character.charCount(codePoint), bytes + width)
    count(0, 0L)

  /** Byte counts sort by their numbers. */
  given Ordering[ByteCount] = Ordering.Long

  extension (count: ByteCount)
    /** The count as a number. */
    def value: Long = count

    /** The sum of two counts. A sum above the largest `Long` is the largest `Long`. */
    private[logging] def plus(other: ByteCount): ByteCount =
      val sum = count + other
      if sum < 0L then Long.MaxValue else sum
end ByteCount

/** The size at which a file rolls: a positive number of bytes. */
opaque type FileByteLimit = Long

object FileByteLimit:
  /** The default limit: 10 MiB (10 485 760 bytes). */
  val default: FileByteLimit = 10L * 1024L * 1024L

  /** Make a limit of `bytes` bytes. The value must be greater than zero. */
  def bytes(bytes: Long): Result[RollingError.NotPositiveByteLimit, FileByteLimit] =
    if bytes > 0L then Result.succeed(bytes)
    else Result.fail(new RollingError.NotPositiveByteLimit(bytes))

  /** Limits sort by their numbers. */
  given Ordering[FileByteLimit] = Ordering.Long

  extension (limit: FileByteLimit)
    /** The limit in bytes, greater than zero. */
    def value: Long = limit
end FileByteLimit

/** The number of newest files that retention keeps, including the active file: a positive count. */
opaque type RetainedFileCount = Int

object RetainedFileCount:
  /** The default count: 31 files. */
  val default: RetainedFileCount = 31

  /** Make a count of `count` files. The value must be greater than zero. */
  def count(count: Int): Result[RollingError.NotPositiveFileCount, RetainedFileCount] =
    if count > 0 then Result.succeed(count)
    else Result.fail(new RollingError.NotPositiveFileCount(count))

  /** Counts sort by their numbers. */
  given Ordering[RetainedFileCount] = Ordering.Int

  extension (count: RetainedFileCount)
    /** The count, greater than zero. */
    def value: Int = count
end RetainedFileCount

/** When a file set starts a new file. Periods are UTC days. */
enum RollingPolicy:
  /** A new file for each UTC day, of any size. */
  case Daily

  /** A new file when the next record would make the file larger than the limit. The UTC day has no
    * effect.
    */
  case Size(limit: FileByteLimit)

  /** A new file for each UTC day, and in a day also at the size limit. */
  case DailyAndSize(limit: FileByteLimit)

  /** True when the file names have a UTC date. */
  private[logging] def dated: Boolean = this match
    case Daily | DailyAndSize(_) => true
    case Size(_) => false

  /** The size limit of the policy, or none for `Daily`. */
  private[logging] def byteLimit: Option[FileByteLimit] = this match
    case Daily => None
    case Size(limit) => Some(limit)
    case DailyAndSize(limit) => Some(limit)
end RollingPolicy

object RollingPolicy:
  /** The default policy: a new file for each UTC day and at 10 MiB. */
  val default: RollingPolicy = DailyAndSize(FileByteLimit.default)

/** Which old files of a file set stay after a roll. */
enum Retention:
  /** Keep this number of the newest files, including the active file. */
  case KeepNewest(count: RetainedFileCount)

  /** Keep all files. */
  case KeepAll

object Retention:
  /** The default retention: the newest 31 files, including the active file. */
  val default: Retention = KeepNewest(RetainedFileCount.default)

/** The format of the records in the files of a file set. */
enum FileFormat(val extension: String):
  /** Readable text, from `Format.text`. The files end with `.log`. */
  case Text extends FileFormat("log")

  /** JSON Lines, from `Format.json`. The files end with `.jsonl`. */
  case JsonLines extends FileFormat("jsonl")

object FileFormat:
  /** The default format: readable text. */
  val default: FileFormat = Text

/** The name of one file that a file set owns: an optional UTC day and a sequence number, where 0 is
  * the name with no number. Only a file set makes a name. Names of one file set sort by day and
  * then by sequence number.
  *
  * @param epochDay
  *   the UTC day of the name as days after 1970-01-01, or none for a name with no date
  * @param sequence
  *   the sequence number in the period: 0 for the name with no number, then 1 for `_001` and so on
  * @param value
  *   the file name, for example `acme-20261027_001.log`
  */
final case class LogFileName private (epochDay: Option[Long], sequence: Int, value: String):
  override def toString: String = value

object LogFileName:
  import RollingRules.*

  /** Names sort by day and then by sequence number. Names of two file sets with the same day and
    * number sort by their texts, shorter first, as upstream orders them.
    */
  given Ordering[LogFileName] =
    Ordering
      .by[LogFileName, (Option[Long], Int)](name => (name.epochDay, name.sequence))
      .orElse(Ordering.by[LogFileName, String](_.value)(using shortlex))

  /** The name of `set` in the day `epochDay` with `sequence`. */
  private def of(set: FileSet, epochDay: Option[Long], sequence: Int): LogFileName =
    val date = epochDay.fold("")(day => "-" + UtcFormat.compactDate(day))
    LogFileName(
      epochDay,
      sequence,
      s"${set.stem.value}$date${sequenceText(sequence)}.${set.format.extension}"
    )

  /** The first name of `set` in the period of `now`: with its UTC date for a daily policy. */
  private[logging] def first(set: FileSet, now: Instant): LogFileName =
    of(set, Option.when(set.policy.dated)(day(now)), 0)

  /** The name of `set` after `name` in its period. */
  private[logging] def after(
      set: FileSet,
      name: LogFileName
  ): Result[RollingError.SequenceExhausted, LogFileName] =
    if name.sequence < MaxSequence then Result.succeed(of(set, name.epochDay, name.sequence + 1))
    else Result.fail(new RollingError.SequenceExhausted(name.value))

  /** The day of eight date digits `YYYYMMDD` of `text` from `start`, or none when they are not a
    * date from 1970-01-01 to 9999-12-31.
    */
  private def dayOf(text: String, start: Int): Option[Long] =
    val year = digitsValue(text, start, start + 4)
    val month = digitsValue(text, start + 4, start + 6).toInt
    val date = digitsValue(text, start + 6, start + 8).toInt
    Option.when(
      year >= 1970L && month >= 1 && month <= 12 && date >= 1 &&
        date <= UtcFormat.daysInMonth(year, month)
    )(UtcFormat.daysFromCivil(year, month, date))

  /** The owned name `text` of `set`, or none when `text` does not have the complete form. */
  private[logging] def parse(set: FileSet, text: String): Option[LogFileName] =
    val stem = set.stem.value
    val afterStem = stem.length
    if text.length <= afterStem || !text.startsWith(stem) then None
    else
      val dated = set.policy.dated
      val afterDate = if dated then afterStem + 9 else afterStem
      val period =
        if !dated then Some(Option.empty[Long])
        else if afterDate <= text.length && text.charAt(afterStem) == '-' &&
          (afterStem + 1 until afterDate).forall(index => asciiDigit(text.charAt(index)))
        then dayOf(text, afterStem + 1).map(Some(_))
        else None
      period.flatMap { epochDay =>
        val numbered = afterDate < text.length && text.charAt(afterDate) == '_'
        val digitsStart = if numbered then afterDate + 1 else afterDate
        val digitsEnd =
          if numbered then
            val stop = text.indexWhere(c => !asciiDigit(c), digitsStart)
            if stop < 0 then text.length else stop
          else afterDate
        val digits = digitsEnd - digitsStart
        val sequence =
          if !numbered then Some(0)
          else if digits < 3 || digits > 10 then None
          else
            val value = digitsValue(text, digitsStart, digitsEnd)
            // One text form for each number: `_001`, not `_0001` and not `_000`.
            Option.when(
              value >= 1L && value <= MaxSequence.toLong &&
                sequenceText(value.toInt) == text.substring(afterDate, digitsEnd)
            )(value.toInt)
        sequence.collect {
          case number if text.substring(digitsEnd) == "." + set.format.extension =>
            LogFileName(epochDay, number, text)
        }
      }
    end if
  end parse
end LogFileName

/** One entry of a log directory, as the host adapter found it. The adapter gives the entries; this
  * file does no I/O.
  *
  * @param name
  *   the entry name, with no directory part
  * @param size
  *   the size. Only the size of a regular file has an effect.
  * @param regular
  *   true for a regular file. False for a directory, a symbolic link and each other kind of entry:
  *   the plan never appends to them and retention never deletes them.
  */
final case class ListedFile(name: String, size: ByteCount, regular: Boolean)

/** The files of one stem and one format in a log directory, with one rolling policy. A file set
  * owns only the names of its complete naming scheme. For the stem `acme`:
  *
  * | Policy                    | First file          | Next files                                       |
  * |:--------------------------|:--------------------|:-------------------------------------------------|
  * | `Daily` or `DailyAndSize` | `acme-20261027.log` | `acme-20261027_001.log`, `acme-20261027_002.log` |
  * | `Size`                    | `acme.log`          | `acme_001.log`, `acme_002.log`                   |
  *
  * `JsonLines` uses `.jsonl` in place of `.log`. A sequence number has at least three digits, and
  * has more digits after 999 (`_1000`).
  */
final case class FileSet(
    stem: Stem,
    format: FileFormat = FileFormat.default,
    policy: RollingPolicy = RollingPolicy.default
):
  /** The name of the ownership marker of the file set, for example `acme.log.lock`. It does not
    * have the form of an owned file name, so retention never deletes it. The same stem and format
    * with a different policy has the same marker, so one directory cannot mix policies for one file
    * set.
    */
  def markerName: String = s"${stem.value}.${format.extension}.lock"

  /** The owned name `text`, or none when `text` does not have the complete form of a name of this
    * file set. The check is exact: the stem with the same letter case, a real date for a daily
    * policy, a sequence number in its one text form (`_001`, not `_01`, `_0001` or `_000`) and the
    * extension of the format. So `acme-old.log`, `acme-20261027.log.bak`, `acmex.log`, the names of
    * another stem or format and the marker are not owned.
    */
  def parseName(text: String): Option[LogFileName] = LogFileName.parse(this, text)

  /** The name of this file set after `name` in its period: the same UTC day and the next sequence
    * number, for example `acme-20261027_001.log` after `acme-20261027.log`. It fails with
    * `SequenceExhausted` after the largest sequence number. A writer opens this name when it does
    * not continue the file `name`.
    */
  def after(name: LogFileName): Result[RollingError.SequenceExhausted, LogFileName] =
    LogFileName.after(this, name)

  /** The owned files to delete under `retention`, after `active` opened. Only regular entries of
    * `listing` whose names have the complete owned form count, so directories, links, the marker
    * and other names stay. The active file is never in the result. `KeepNewest(n)` keeps the active
    * file and the newest `n - 1` other owned files, by UTC day and then by sequence number, not by
    * modification time. The result is oldest first. `KeepAll` deletes nothing.
    */
  def retention(
      retention: Retention,
      listing: Seq[ListedFile],
      active: LogFileName
  ): Vector[LogFileName] = retention match
    case Retention.KeepAll => Vector.empty
    case Retention.KeepNewest(count) =>
      val owned = listing.toVector
        .filter(_.regular)
        .flatMap(file => parseName(file.name))
        .filter(_ != active)
        .distinct
        .sorted
      owned.take(Math.max(0, owned.length - (count.value - 1)))

  /** True when a file with `size` bytes can take a record of `recordBytes` bytes: the file is
    * empty, the policy has no size limit, or the record fits in the limit. An exact fit is allowed.
    */
  private[logging] def hasRoom(size: ByteCount, recordBytes: ByteCount): Boolean =
    policy.byteLimit.forall(limit =>
      size.value == 0L || recordBytes.value <= limit.value - size.value
    )

  /** The file to open for the period of `now`, from the directory entries, and its size: the newest
    * owned file of the period when it is regular and has room, else the next name, else the first
    * name of the period.
    */
  private[logging] def periodPlan(
      now: Instant,
      recordBytes: ByteCount,
      listing: Seq[ListedFile]
  ): Result[RollingError.SequenceExhausted, (LogFileName, ByteCount)] =
    val today = RollingRules.day(now)
    val order = summon[Ordering[LogFileName]]
    val newest = listing.foldLeft(Option.empty[(LogFileName, ListedFile)]) { (known, file) =>
      parseName(file.name).filter(name => !policy.dated || name.epochDay.contains(today)) match
        case Some(name) if known.forall((best, _) => order.lt(best, name)) => Some((name, file))
        case _ => known
    }
    newest match
      case None => Result.succeed((LogFileName.first(this, now), ByteCount.zero))
      case Some((name, file)) =>
        if file.regular && hasRoom(file.size, recordBytes) then Result.succeed((name, file.size))
        else LogFileName.after(this, name).map(next => (next, ByteCount.zero))
  end periodPlan
end FileSet

/** The file action for the next record. The adapter does the action, and then tells the state the
  * result with `opened` and `wrote`.
  */
enum FilePlan:
  /** Write the record to the open active file. */
  case Append(name: LogFileName)

  /** No file is open: open this file to append, and then write the record. At a restart this can be
    * an existing file with `existingSize` bytes; the adapter never truncates it.
    */
  case Open(name: LogFileName, existingSize: ByteCount)

  /** Close the active file, open this file to append, and then write the record. After the open,
    * run retention. When the period changed, this can be an existing file of the new period with
    * `existingSize` bytes.
    */
  case Roll(name: LogFileName, existingSize: ByteCount)

/** The rolling state of one writer of a file set: the active file and its size. The value is
  * immutable: `opened` and `wrote` give a new state. The adapter calls them only after its I/O
  * succeeds, so a failed action does not move the state.
  *
  * @param fileSet
  *   the file set of the writer
  * @param active
  *   the open active file, or none before the first open
  * @param size
  *   the bytes in the active file: its size at the open and each write after it
  */
final case class RollingState private (
    fileSet: FileSet,
    active: Option[LogFileName],
    size: ByteCount
):
  /** True when `now` is in a later UTC day than the dated active file `name`. */
  private def laterDay(name: LogFileName, now: Instant): Boolean =
    name.epochDay.exists(day => RollingRules.day(now) > day)

  /** True when the next plan at `now` reads the directory listing: no file is open yet, or a daily
    * policy moves to a later UTC day. Read the clock once and give the same `now` to `plan`.
    */
  def needsListing(now: Instant): Boolean = active.forall(laterDay(_, now))

  /** The file action for a record of `recordBytes` bytes (the UTF-8 bytes of the rendered record,
    * including its LF) at the writer time `now`.
    *
    *   - With no open file, the plan reads `listing`, the entries of the log directory. It finds
    *     the newest owned file of the current period (the UTC day of `now` for a daily policy, all
    *     owned files for `Size`). When that is a regular file with room for the record, the plan
    *     opens it to append. When it is not, the plan opens the next sequence number. With no owned
    *     file, it opens the first name of the period.
    *   - With an open file and a later UTC day, a daily policy rolls. It reads `listing` for the
    *     files of the new day, as at a restart, so a file that an earlier run left for that day is
    *     appended to when it has room, else the next sequence number opens. A clock that moves back
    *     does not roll: the writer stays in the day of the active file.
    *   - Otherwise the plan does not read `listing`; `needsListing` tells when it does.
    *   - A size limit rolls a nonempty file when the record does not fit. An empty file takes a
    *     record larger than the limit, and the next record rolls. The plan never splits a record.
    *   - A time before 1970-01-01 plans as that day, and a time after 9999-12-31 plans as that day.
    *
    * It fails with `SequenceExhausted` when the period has no next name.
    */
  def plan(
      now: Instant,
      recordBytes: ByteCount,
      listing: Seq[ListedFile]
  ): Result[RollingError.SequenceExhausted, FilePlan] =
    active match
      case None =>
        fileSet.periodPlan(now, recordBytes, listing).map(FilePlan.Open(_, _))
      case Some(name) =>
        if laterDay(name, now) then
          fileSet.periodPlan(now, recordBytes, listing).map(FilePlan.Roll(_, _))
        else if fileSet.hasRoom(size, recordBytes) then Result.succeed(FilePlan.Append(name))
        else LogFileName.after(fileSet, name).map(FilePlan.Roll(_, ByteCount.zero))

  /** The state after the adapter opened `name` to append, with `size` bytes in it after the open.
    */
  def opened(name: LogFileName, size: ByteCount): RollingState =
    copy(active = Some(name), size = size)

  /** The state after the adapter wrote `bytes` bytes to the active file. */
  def wrote(bytes: ByteCount): RollingState = copy(size = size.plus(bytes))
end RollingState

object RollingState:
  /** The state of a writer of `set` that has no open file. */
  def apply(set: FileSet): RollingState = new RollingState(set, None, ByteCount.zero)
