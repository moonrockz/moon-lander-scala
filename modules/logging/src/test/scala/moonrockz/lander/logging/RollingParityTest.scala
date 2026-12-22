package moonrockz.lander.logging

import java.time.Instant as JInstant
import kyo.{Instant, Result}
import kyo.test.*
import moonrockz.lander.logging.FileFormat.{JsonLines, Text}
import moonrockz.lander.logging.RollingPolicy.{Daily, DailyAndSize, Size}

/** One group for each local requirement of the rolling plan, and one leaf for each scenario. A leaf
  * marked "(pinned test)" has the name, the fixture values and the expected texts of one test of
  * the pinned package `pkgs/logging/rolling` of `moonrockz/moon-lander`. A leaf marked "(pinned
  * README)" does the same for a checked example of its README. A leaf marked "(pinned source)"
  * asserts a rule read in the pinned source, and a leaf marked "(Scala only)" asserts a rule that
  * the port adds. No leaf opens a file: the plan is a value.
  */
class RollingParityTest extends Test[Any]:
  import RollingParityTest.*
  import SettingsParityTest.{absolute, bind, blame, byteLimit, named, namedBase, settings, toml}
  import SettingsParityTest.{Blame, load}

  "R338 Typed rolling values" - {
    "a stem has 1 to 64 characters (pinned test)" in {
      assert(stemRule("") == Some(StemRule.Empty))
      assert(stemRule("a") == None)
      assert(stemRule("a" * 64) == None)
      assert(stemRule("a" * 65) == Some(StemRule.TooLong))
    }
    "a stem starts with an ASCII letter (pinned test)" in {
      assert(stemRule("acme") == None)
      assert(stemRule("Zeta") == None)
      assert(stemRule("1acme") == Some(StemRule.NotLetterStart))
      assert(stemRule("_acme") == Some(StemRule.NotLetterStart))
      assert(stemRule("-acme") == Some(StemRule.NotLetterStart))
      assert(stemRule("\u00e9acme") == Some(StemRule.NotLetterStart))
    }
    "a stem holds only ASCII letters, digits, _ and - (pinned test)" in {
      assert(stemRule("my_app-2b") == None)
      assert(stemRule("a.b") == Some(StemRule.InvalidCharacter('.')))
      assert(stemRule("a b") == Some(StemRule.InvalidCharacter(' ')))
      assert(stemRule("a/b") == Some(StemRule.InvalidCharacter('/')))
      assert(stemRule("caf\u00e9") == Some(StemRule.InvalidCharacter(0xe9)))
    }
    "a stem does not end with _ or - and digits (pinned test)" in {
      assert(stemRule("acme_001") == Some(StemRule.NumericSuffix))
      assert(stemRule("acme-20261027") == Some(StemRule.NumericSuffix))
      assert(stemRule("acme-1") == Some(StemRule.NumericSuffix))
      assert(stemRule("acme2") == None)
      assert(stemRule("acme-v1") == None)
      assert(stemRule("acme_") == None)
      assert(stemRule("acme-") == None)
    }
    "a stem is not a Windows device name in any letter case (pinned test)" in {
      val reserved = Vector(
        "CON",
        "con",
        "Con",
        "PRN",
        "aux",
        "NUL",
        "COM1",
        "com9",
        "COM0",
        "lpt1",
        "LPT9",
        "Lpt0"
      )
      reserved.foreach(name => assert(stemRule(name) == Some(StemRule.ReservedDeviceName), name))
      Vector("CONX", "cons", "COM10", "COMA", "LPT", "nulls", "AUXI").foreach { name =>
        assert(stemRule(name) == None, name)
      }
    }
    "a stem error names the input and the rule (pinned test)" in {
      val message = Stem.parse("a.b") match
        case Result.Failure(error) => error.message
        case _ => ""
      assert(
        message ==
          "Invalid log file stem \"a.b\": the character \".\" is not an ASCII letter, an ASCII digit, _ or -"
      )
    }
    "a file byte limit is greater than zero (pinned test)" in {
      assert(FileByteLimit.bytes(1L).map(_.value) == Result.succeed(1L))
      assert(FileByteLimit.bytes(0L) == Result.fail(RollingError.NotPositiveByteLimit(0L)))
      assert(FileByteLimit.bytes(-1L) == Result.fail(RollingError.NotPositiveByteLimit(-1L)))
      assert(FileByteLimit.default.value == 10485760L)
    }
    "a retained file count is greater than zero (pinned test)" in {
      assert(RetainedFileCount.count(1).map(_.value) == Result.succeed(1))
      assert(RetainedFileCount.count(0) == Result.fail(RollingError.NotPositiveFileCount(0)))
      assert(RetainedFileCount.count(-1) == Result.fail(RollingError.NotPositiveFileCount(-1)))
      assert(RetainedFileCount.default.value == 31)
    }
    "the defaults (pinned test)" in {
      assert(RollingPolicy.default == DailyAndSize(FileByteLimit.default))
      assert(Retention.default == Retention.KeepNewest(RetainedFileCount.default))
      assert(FileFormat.default == Text)
      assert(Text.extension == "log")
      assert(JsonLines.extension == "jsonl")
    }
    "Each rolling error has its message (pinned source)" in {
      def stemMessage(text: String): String = Stem.parse(text) match
        case Result.Failure(error) => error.message
        case _ => ""
      assert(stemMessage("") == "Invalid log file stem \"\": the text is empty")
      assert(
        stemMessage("a" * 65) ==
          "Invalid log file stem \"" + "a" * 65 + "\": the text must have at most 64 characters"
      )
      assert(
        stemMessage("1acme") ==
          "Invalid log file stem \"1acme\": the first character must be an ASCII letter"
      )
      assert(
        stemMessage("acme_001") == "Invalid log file stem \"acme_001\": the text must not end " +
          "with _ or - and digits, because the file names of another stem have that form"
      )
      assert(
        stemMessage("Con") ==
          "Invalid log file stem \"Con\": the text is a reserved Windows device name"
      )
      // The input and the character have the escapes of the MoonBit `String::escape`.
      assert(
        stemMessage("a\"b\n") == "Invalid log file stem \"a\\\"b\\n\": the character \"\\\"\" " +
          "is not an ASCII letter, an ASCII digit, _ or -"
      )
      assert(
        RollingError.NotPositiveByteLimit(0L).message ==
          "Invalid file byte limit 0: the value must be greater than zero"
      )
      assert(
        RollingError.NotPositiveFileCount(-1).message ==
          "Invalid retained file count -1: the value must be greater than zero"
      )
      assert(
        RollingError.NegativeByteCount(-1L).message ==
          "Invalid byte count -1: the value must not be less than zero"
      )
      assert(
        RollingError.SequenceExhausted("acme_2147483647.log").message ==
          "No file name after \"acme_2147483647.log\": the sequence number is at its largest value"
      )
    }
    "The first broken stem rule follows the order of the cases (pinned source)" in {
      assert(stemRule("1" + "." * 70) == Some(StemRule.TooLong))
      assert(stemRule("1.b-1") == Some(StemRule.NotLetterStart))
      assert(stemRule("a.b-1") == Some(StemRule.InvalidCharacter('.')))
      assert(stemRule("a-1." + "a" * 61) == Some(StemRule.TooLong))
      assert(stemRule("com1-1") == Some(StemRule.NumericSuffix))
    }
    "Rolling values compare by their numbers (pinned source)" in {
      assert(Vector(b(2L), ByteCount.zero, b(1L)).sorted.map(_.value) == Vector(0L, 1L, 2L))
      assert(Vector(limit(100L), limit(1L)).max == limit(100L))
      assert(Vector(count(31), count(1)).min == count(1))
      // A shorter text is first, as `Compare for String` of the MoonBit core library has it.
      assert(Vector(stem("b"), stem("a2"), stem("a")).sorted.map(_.value) == Vector("a", "b", "a2"))
      val text = ownedName(fileSet("acme", Text, Daily), "acme-20261027.log")
      val json = ownedName(fileSet("acme", JsonLines, Daily), "acme-20261027.jsonl")
      assert(Vector(json, text).sorted == Vector(text, json))
      // Half of a surrogate pair counts as three bytes, as `utf8_length` counts it.
      assert(ByteCount.ofText("a\ud83d").value == 4L)
      assert(ByteCount.of(0L) == Result.succeed(ByteCount.zero))
    }
    "A stem counts Unicode code points (pinned source)" in {
      // U+1F600 is two UTF-16 code units and one character.
      val face = "\ud83d\ude00"
      assert(stemRule("a" + face) == Some(StemRule.InvalidCharacter(0x1f600)))
      assert(
        RollingError.InvalidStem("a" + face, StemRule.InvalidCharacter(0x1f600)).message ==
          "Invalid log file stem \"a" + face + "\": the character \"" + face +
          "\" is not an ASCII letter, an ASCII digit, _ or -"
      )
      assert(stemRule(face * 33) == Some(StemRule.NotLetterStart))
      assert(stemRule("a" + face * 63) == Some(StemRule.InvalidCharacter(0x1f600)))
      assert(stemRule("a" + face * 64) == Some(StemRule.TooLong))
    }
  }

  "R339 Owned file names" - {
    "dated names parse with their day and sequence (pinned test)" in {
      val set = fileSet("acme", Text, Daily)
      assert(owned(set, "acme-20261027.log") == "acme-20261027.log day=Some(20753) seq=0")
      assert(owned(set, "acme-20261027_001.log") == "acme-20261027_001.log day=Some(20753) seq=1")
      assert(
        owned(set, "acme-20261027_999.log") == "acme-20261027_999.log day=Some(20753) seq=999"
      )
      assert(
        owned(set, "acme-20261027_1000.log") == "acme-20261027_1000.log day=Some(20753) seq=1000"
      )
      assert(owned(set, "acme-19700101.log") == "acme-19700101.log day=Some(0) seq=0")
      assert(owned(set, "acme-99991231.log") == "acme-99991231.log day=Some(2932896) seq=0")
      assert(owned(set, "acme-20240229.log") == "acme-20240229.log day=Some(19782) seq=0")
    }
    "names without a date belong to a size-only set (pinned test)" in {
      val set = fileSet("acme", JsonLines, Size(FileByteLimit.default))
      assert(owned(set, "acme.jsonl") == "acme.jsonl day=None seq=0")
      assert(owned(set, "acme_001.jsonl") == "acme_001.jsonl day=None seq=1")
      assert(
        owned(set, "acme_2147483647.jsonl") == "acme_2147483647.jsonl day=None seq=2147483647"
      )
      assert(owned(set, "acme-20261027.jsonl") == "-")
      assert(owned(set, "acme.log") == "-")
    }
    "names with a similar form are not owned (pinned test)" in {
      val set = fileSet("acme", Text, DailyAndSize(FileByteLimit.default))
      val names = Vector(
        "acme-old.log",
        "acme-20261027.log.bak",
        "acmex.log",
        "acme.log",
        "acme_001.log",
        "other-20261027.log",
        "ACME-20261027.log",
        "acme-20261027.jsonl",
        "acme.log.lock",
        set.markerName,
        "acme-2026102.log",
        "acme-202610271.log",
        "acme-20260231.log",
        "acme-20261301.log",
        "acme-20261000.log",
        "acme-19691231.log",
        "acme-20230229.log",
        "acme-20261027_.log",
        "acme-20261027_000.log",
        "acme-20261027_01.log",
        "acme-20261027_0001.log",
        "acme-20261027_0999.log",
        "acme-20261027_2147483648.log",
        "acme-20261027_99999999999.log",
        "acme-20261027_001_001.log",
        "acme-20261027-001.log",
        "acme-20261027.",
        "acme-20261027",
        "acme",
        "",
        "acme-20261027.LOG",
        "acme-+0261027.log"
      )
      names.foreach(name => assert(owned(set, name) == "-", name))
    }
    "the marker name has the stem and the format (pinned test)" in {
      assert(fileSet("acme", Text, Daily).markerName == "acme.log.lock")
      assert(
        fileSet("acme", JsonLines, Size(FileByteLimit.default)).markerName == "acme.jsonl.lock"
      )
    }
    "names of one set sort by day and then by sequence (pinned test)" in {
      val set = fileSet("acme", Text, Daily)
      val names = Vector(
        "acme-20261028.log",
        "acme-20261027_1000.log",
        "acme-20261027_999.log",
        "acme-20261027.log"
      ).map(ownedName(set, _))
      assert(
        names.sorted.map(_.value).mkString(" ") ==
          "acme-20261027.log acme-20261027_999.log acme-20261027_1000.log acme-20261028.log"
      )
    }
    "the file set owns only its exact names (pinned README)" in {
      val set = FileSet(stem("acme"), Text, RollingPolicy.default)
      assert(set.parseName("acme-20261027_001.log").isDefined)
      assert(set.parseName("acme-old.log").isEmpty)
      assert(set.parseName("acme-20261027.log.bak").isEmpty)
      assert(set.parseName("acme-20261027.jsonl").isEmpty)
      assert(set.markerName == "acme.log.lock")
      assert(set.parseName(set.markerName).isEmpty)
    }
    "An owned name holds its text, and equal texts give equal names (Scala only)" in {
      val set = fileSet("acme", Text, Daily)
      val first = ownedName(set, "acme-20261027_001.log")
      assert(first.value == "acme-20261027_001.log" && first.toString == first.value)
      assert(first.epochDay == Some(20753L) && first.sequence == 1)
      assert(first == ownedName(fileSet("acme", Text, DailyAndSize(limit(1L))), first.value))
      assert(first != ownedName(set, "acme-20261027_002.log"))
      // A date at the end of a month and of a leap day, and the day after each.
      assert(owned(set, "acme-20000229.log") == "acme-20000229.log day=Some(11016) seq=0")
      assert(owned(set, "acme-20000301.log") == "acme-20000301.log day=Some(11017) seq=0")
      assert(owned(set, "acme-21000229.log") == "-")
      assert(owned(set, "acme-20261131.log") == "-")
      assert(owned(set, "acme-20261130.log") == "acme-20261130.log day=Some(20787) seq=0")
      // Each number has one text form, with three digits up to 999.
      assert(owned(set, "acme-20261027_010.log") == "acme-20261027_010.log day=Some(20753) seq=10")
      assert(owned(set, "acme-20261027_099.log") == "acme-20261027_099.log day=Some(20753) seq=99")
      assert(owned(set, "acme-20261027_100.log") == "acme-20261027_100.log day=Some(20753) seq=100")
      assert(owned(set, "acme-20261027_0010.log") == "-")
      assert(owned(set, "acme-20261027_0100.log") == "-")
      // A stem of the same length with one other letter is another stem.
      assert(owned(set, "acmx-20261027.log") == "-")
      assert(owned(set, "Acme-20261027.log") == "-")
    }
  }

  "R340 The file plan" - {
    "the first record opens the first file of the day (pinned test)" in {
      val state = RollingState(acme(RollingPolicy.default))
      assert(show(state.plan(on(0L), b(10L), Nil)) == "open acme-20261027.log at 0")
      val sizeOnly = RollingState(acme(Size(FileByteLimit.default)))
      assert(show(sizeOnly.plan(on(0L), b(10L), Nil)) == "open acme.log at 0")
    }
    "an exact fit appends and one byte over rolls (pinned test)" in {
      val state = RollingState(acme(DailyAndSize(limit(100L))))
      val (plans, last) = writeAll(state, on(0L), Vector(60L, 40L, 1L))
      assert(
        plans == Vector(
          "open acme-20261027.log at 0",
          "append acme-20261027.log",
          "roll acme-20261027_001.log"
        )
      )
      assert(last.size.value == 1L)
      val (over, _) = writeAll(state, on(0L), Vector(60L, 41L))
      assert(over == Vector("open acme-20261027.log at 0", "roll acme-20261027_001.log"))
    }
    "a record larger than the limit goes whole into an empty file (pinned test)" in {
      val state = RollingState(acme(Size(limit(10L))))
      val (plans, last) = writeAll(state, on(0L), Vector(25L, 1L, 25L, 25L))
      assert(
        plans == Vector(
          "open acme.log at 0",
          "roll acme_001.log",
          "roll acme_002.log",
          "roll acme_003.log"
        )
      )
      assert(last.size.value == 25L)
    }
    "multibyte text counts UTF-8 bytes (pinned test)" in {
      val bytes = ByteCount.ofText("\u00e9\u2713\ud83d\ude00\n")
      assert(bytes.value == 10L)
      val state = RollingState(acme(Size(limit(20L))))
      val (plans, _) = writeAll(state, on(0L), Vector(bytes.value, bytes.value, bytes.value))
      assert(plans == Vector("open acme.log at 0", "append acme.log", "roll acme_001.log"))
    }
    "a new UTC day rolls to the first file of that day (pinned test)" in {
      val state = RollingState(acme(DailyAndSize(limit(100L))))
      val (_, day27) = writeAll(state, on(0L), Vector(90L, 90L))
      assert(day27.active.map(_.value) == Some("acme-20261027_001.log"))
      val beforeMidnight = on(0L, millis = 86399999L)
      assert(show(day27.plan(beforeMidnight, b(5L), Nil)) == "append acme-20261027_001.log")
      val midnight = on(1L)
      assert(show(day27.plan(midnight, b(5L), Nil)) == "roll acme-20261028.log")
    }
    "a clock that moves back stays in the day of the active file (pinned test)" in {
      val state = RollingState(acme(Daily))
      val (_, day28) = writeAll(state, on(1L), Vector(10L))
      assert(show(day28.plan(on(0L), b(10L), Nil)) == "append acme-20261028.log")
      assert(show(day28.plan(on(2L), b(10L), Nil)) == "roll acme-20261029.log")
    }
    "a size-only policy does not roll at a new day (pinned test)" in {
      val state = RollingState(acme(Size(limit(100L))))
      val (_, opened) = writeAll(state, on(0L), Vector(10L))
      assert(show(opened.plan(on(5L), b(10L), Nil)) == "append acme.log")
    }
    "a daily-only policy does not roll at any size (pinned test)" in {
      val state = RollingState(acme(Daily))
      val (plans, last) = writeAll(state, on(0L), Vector(100000000L, 100000000L, 100000000L))
      assert(
        plans == Vector(
          "open acme-20261027.log at 0",
          "append acme-20261027.log",
          "append acme-20261027.log"
        )
      )
      assert(last.size.value == 300000000L)
    }
    "an open file does not read the listing (pinned test)" in {
      val state = RollingState(acme(Daily))
      val (_, opened) = writeAll(state, on(0L), Vector(10L))
      val listing = Vector(regular("acme-20261027_005.log", 1L))
      assert(show(opened.plan(on(0L), b(10L), listing)) == "append acme-20261027.log")
    }
    "a restart appends to the newest file of the day when it has room (pinned test)" in {
      val state = RollingState(acme(DailyAndSize(limit(100L))))
      val listing = Vector(
        regular("acme-20261027_001.log", 50L),
        regular("acme-20261026_007.log", 1L),
        regular("acme-20261027.log", 100L),
        regular("acme-old.log", 1L)
      )
      assert(show(state.plan(on(0L), b(50L), listing)) == "open acme-20261027_001.log at 50")
      assert(show(state.plan(on(0L), b(51L), listing)) == "open acme-20261027_002.log at 0")
      assert(show(state.plan(on(1L), b(51L), listing)) == "open acme-20261028.log at 0")
    }
    "a restart puts an oversized record in an empty newest file (pinned test)" in {
      val state = RollingState(acme(Size(limit(10L))))
      val listing = Vector(regular("acme.log", 10L), regular("acme_001.log", 0L))
      assert(show(state.plan(on(0L), b(50L), listing)) == "open acme_001.log at 0")
    }
    "a restart of a daily-only set appends at any size (pinned test)" in {
      val state = RollingState(acme(Daily))
      val listing = Vector(regular("acme-20261027.log", 999999999L))
      assert(show(state.plan(on(0L), b(50L), listing)) == "open acme-20261027.log at 999999999")
    }
    "a restart does not append to a directory or a link (pinned test)" in {
      val state = RollingState(acme(Size(limit(100L))))
      val listing = Vector(regular("acme.log", 1L), ListedFile("acme_001.log", b(0L), false))
      assert(show(state.plan(on(0L), b(1L), listing)) == "open acme_002.log at 0")
    }
    "A dated set does not continue a directory or a link (pinned source)" in {
      val set = acme(DailyAndSize(limit(100L)))
      val listing = Vector(
        regular("acme-20261027.log", 1L),
        ListedFile("acme-20261027_001.log", b(0L), false)
      )
      // At a restart, and at the roll to a new day, the newest owned entry is not a regular file.
      assert(
        show(RollingState(set).plan(on(0L), b(1L), listing)) == "open acme-20261027_002.log at 0"
      )
      val earlier = RollingState(set).opened(ownedName(set, "acme-20261026.log"), b(10L))
      assert(show(earlier.plan(on(0L), b(1L), listing)) == "roll acme-20261027_002.log")
    }
    "the state counts the existing size after a restart (pinned test)" in {
      val state = RollingState(acme(Size(limit(100L))))
      val plan = planned(state.plan(on(0L), b(30L), Vector(regular("acme.log", 60L))))
      val after = applied(state, plan, 30L)
      assert(after.size.value == 90L)
      assert(show(after.plan(on(0L), b(10L), Nil)) == "append acme.log")
      assert(show(after.plan(on(0L), b(11L), Nil)) == "roll acme_001.log")
    }
    "the last sequence number is exhausted, not used again (pinned test)" in {
      val set = acme(Size(limit(10L)))
      val last = ownedName(set, "acme_2147483647.log")
      val state = RollingState(set).opened(last, b(10L))
      val exhausted = Result.fail(RollingError.SequenceExhausted("acme_2147483647.log"))
      assert(state.plan(on(0L), b(1L), Nil) == exhausted)
      assert(show(state.plan(on(0L), b(0L), Nil)) == "append acme_2147483647.log")
      val restart =
        RollingState(set).plan(on(0L), b(1L), Vector(regular("acme_2147483647.log", 10L)))
      assert(restart == exhausted)
    }
    "a byte count is zero or more (pinned test)" in {
      assert(ByteCount.of(-1L) == Result.fail(RollingError.NegativeByteCount(-1L)))
      assert(ByteCount.of(0L) == Result.succeed(ByteCount.zero))
      assert(ByteCount.ofText("\u00e9\n").value == 3L)
      val state = RollingState(acme(Daily))
      assert(show(state.plan(on(0L), b(0L), Nil)) == "open acme-20261027.log at 0")
    }
    "a new day reads the listing and continues the files of an earlier run (pinned test)" in {
      val set = acme(DailyAndSize(limit(100L)))
      val state = RollingState(set).opened(ownedName(set, "acme-20261027.log"), b(10L))
      assert(!state.needsListing(on(0L)))
      assert(state.needsListing(on(1L)))
      assert(RollingState(set).needsListing(on(0L)))
      val listing =
        Vector(regular("acme-20261028.log", 100L), regular("acme-20261028_002.log", 40L))
      assert(show(state.plan(on(1L), b(10L), listing)) == "roll acme-20261028_002.log at 40")
      assert(show(state.plan(on(1L), b(70L), listing)) == "roll acme-20261028_003.log")
      assert(show(state.plan(on(1L), b(10L), Nil)) == "roll acme-20261028.log")
    }
    "a day with two size rolls (pinned README)" in {
      val set = FileSet(stem("acme"), JsonLines, DailyAndSize(limit(100L)))
      val (plans, _) =
        writeAll(RollingState(set), at(1793110987024L), Vector(60L, 40L, 1L, 99L, 1L))
      assert(
        plans == Vector(
          "open acme-20261027.jsonl at 0",
          "append acme-20261027.jsonl",
          "roll acme-20261027_001.jsonl",
          "append acme-20261027_001.jsonl",
          "roll acme-20261027_002.jsonl"
        )
      )
    }
    "a restart appends to the newest file of the day (pinned README)" in {
      val set = FileSet(stem("acme"), Text, RollingPolicy.default)
      val listing = Vector(
        regular("acme-20261027.log", 10485760L),
        regular("acme-20261027_001.log", 2048L),
        ListedFile("acme.log.lock", ByteCount.zero, true)
      )
      val plan = planned(RollingState(set).plan(at(1793110987024L), b(120L), listing))
      assert(plan == FilePlan.Open(ownedName(set, "acme-20261027_001.log"), b(2048L)))
    }
    "A new state has its file set, no active file and no bytes (pinned source)" in {
      val set = acme(Daily)
      val state = RollingState(set)
      assert(state.fileSet == set && state.active.isEmpty && state.size == ByteCount.zero)
      val opened = state.opened(ownedName(set, "acme-20261027.log"), b(7L)).wrote(b(5L))
      assert(opened.active.map(_.value) == Some("acme-20261027.log") && opened.size.value == 12L)
      // The first state is a value: the open and the write did not change it.
      assert(state.active.isEmpty && state.size.value == 0L)
    }
    "A size-only set needs the listing only before the first open (pinned source)" in {
      val set = acme(Size(limit(10L)))
      assert(RollingState(set).needsListing(on(0L)))
      val state = RollingState(set).opened(ownedName(set, "acme.log"), b(1L))
      assert(!state.needsListing(on(0L)) && !state.needsListing(on(9L)))
      // A daily set that stays in its day or moves back does not need it.
      val daily = acme(Daily)
      val day28 = RollingState(daily).opened(ownedName(daily, "acme-20261028.log"), b(1L))
      assert(!day28.needsListing(on(0L)) && !day28.needsListing(on(1L, millis = 86399999L)))
      assert(day28.needsListing(on(2L)))
    }
    "A roll gives the next sequence number in its one text form (Scala only)" in {
      val set = acme(Size(limit(10L)))
      def after(text: String): String =
        show(RollingState(set).opened(ownedName(set, text), b(10L)).plan(on(0L), b(1L), Nil))
      assert(after("acme.log") == "roll acme_001.log")
      assert(after("acme_009.log") == "roll acme_010.log")
      assert(after("acme_099.log") == "roll acme_100.log")
      assert(after("acme_999.log") == "roll acme_1000.log")
      assert(after("acme_2147483646.log") == "roll acme_2147483647.log")
      // A restart with a full newest file gives the same next name.
      val restart =
        RollingState(set).plan(on(0L), b(1L), Vector(regular("acme_099.log", 10L)))
      assert(show(restart) == "open acme_100.log at 0")
    }
    "A time outside 1970 to 9999 plans the nearest day (Scala only)" in {
      val set = acme(Daily)
      val early = Vector(at(-1L), at(-86400001L), Instant.Min)
      val late = Vector(at(253402300800000L), Instant.Max)
      early.foreach { now =>
        assert(show(RollingState(set).plan(now, b(1L), Nil)) == "open acme-19700101.log at 0")
      }
      late.foreach { now =>
        assert(show(RollingState(set).plan(now, b(1L), Nil)) == "open acme-99991231.log at 0")
      }
      // The file set owns each of these names, so a restart finds the file again.
      val first = ownedName(set, "acme-19700101.log")
      val last = ownedName(set, "acme-99991231.log")
      assert(first.epochDay == Some(0L) && last.epochDay == Some(2932896L))
      val restart = RollingState(set).plan(at(-1L), b(1L), Vector(regular(first.value, 5L)))
      assert(show(restart) == "open acme-19700101.log at 5")
      // A writer in the first day stays there for an earlier time, and rolls at 1970-01-02.
      val inFirst = RollingState(set).opened(first, b(5L))
      assert(!inFirst.needsListing(Instant.Min))
      assert(show(inFirst.plan(Instant.Min, b(1L), Nil)) == "append acme-19700101.log")
      assert(show(inFirst.plan(at(86400000L), b(1L), Nil)) == "roll acme-19700102.log")
      // A writer in the last day has no later day.
      val inLast = RollingState(set).opened(last, b(5L))
      assert(!inLast.needsListing(Instant.Max))
      assert(show(inLast.plan(Instant.Max, b(1L), Nil)) == "append acme-99991231.log")
      // The last instant of 9999 and the first of 1970 are in the range.
      assert(
        show(RollingState(set).plan(at(253402300799999L), b(1L), Nil)) ==
          "open acme-99991231.log at 0"
      )
      assert(show(RollingState(set).plan(at(0L), b(1L), Nil)) == "open acme-19700101.log at 0")
    }
    "The size of the active file stops at the largest number (Scala only)" in {
      val set = acme(Size(limit(10L)))
      val full = RollingState(set).opened(ownedName(set, "acme.log"), b(Long.MaxValue)).wrote(b(1L))
      assert(full.size.value == Long.MaxValue)
      assert(show(full.plan(on(0L), b(1L), Nil)) == "roll acme_001.log")
    }
  }

  "R341 Retention selection" - {
    "retention keeps the newest files including the active file (pinned test)" in {
      val set = dailySet
      val listing = files(
        "acme-20261027_001.log",
        "acme-20261025.log",
        "acme-20261028.log",
        "acme-20261027.log",
        "acme-20261026.log"
      )
      val active = ownedName(set, "acme-20261028.log")
      assert(deleted(set, keep(3), listing, active) == "acme-20261025.log acme-20261026.log")
      assert(
        deleted(set, keep(1), listing, active) ==
          "acme-20261025.log acme-20261026.log acme-20261027.log acme-20261027_001.log"
      )
      assert(set.retention(keep(5), listing, active).isEmpty)
      assert(set.retention(keep(31), listing, active).isEmpty)
      assert(set.retention(Retention.KeepAll, listing, active).isEmpty)
    }
    "retention counts the active file when the listing does not have it (pinned test)" in {
      val set = dailySet
      val active = ownedName(set, "acme-20261029.log")
      val listing = files("acme-20261027.log", "acme-20261028.log")
      assert(deleted(set, keep(2), listing, active) == "acme-20261027.log")
    }
    "retention never deletes the active file, even when it is not newest (pinned test)" in {
      val set = dailySet
      val active = ownedName(set, "acme-20261027.log")
      val listing = files("acme-20261027.log", "acme-20261028.log", "acme-20261026.log")
      assert(deleted(set, keep(2), listing, active) == "acme-20261026.log")
    }
    "retention sorts by sequence number, not by name text (pinned test)" in {
      val set = dailySet
      val active = ownedName(set, "acme-20261027_1001.log")
      val listing =
        files("acme-20261027_1000.log", "acme-20261027_999.log", "acme-20261027_998.log")
      assert(deleted(set, keep(3), listing, active) == "acme-20261027_998.log")
    }
    "retention deletes only regular files of the complete owned form (pinned test)" in {
      val set = dailySet
      val active = ownedName(set, "acme-20261028.log")
      val listing = files(
        "acme-old.log",
        "acme-20261027.log.bak",
        "acmex.log",
        "other-20261020.log",
        "acme-20261020.jsonl",
        "acme.log.lock",
        "acme.log",
        "notes.txt"
      ) ++ Vector(
        ListedFile("acme-20261021.log", b(0L), false),
        ListedFile("acme-20261022.log", b(1L), false),
        ListedFile("acme-20261023.log", b(1L), true),
        ListedFile("acme-20261023.log", b(1L), true)
      )
      assert(deleted(set, keep(1), listing, active) == "acme-20261023.log")
    }
    "two formats of one stem keep their own files (pinned test)" in {
      val text = FileSet(stem("acme"), Text, Daily)
      val json = FileSet(stem("acme"), JsonLines, Daily)
      val listing = files(
        "acme-20261026.log",
        "acme-20261027.log",
        "acme-20261026.jsonl",
        "acme-20261027.jsonl"
      )
      val textActive = ownedName(text, "acme-20261027.log")
      val jsonActive = ownedName(json, "acme-20261027.jsonl")
      assert(
        text.retention(keep(1), listing, textActive).map(_.value) == Vector("acme-20261026.log")
      )
      assert(
        json.retention(keep(1), listing, jsonActive).map(_.value) == Vector("acme-20261026.jsonl")
      )
    }
    "keep the newest three files (pinned README)" in {
      val set = FileSet(stem("acme"), Text, Daily)
      val listing = files(
        "acme-20261024.log",
        "acme-20261025.log",
        "acme-20261026.log",
        "acme-20261027.log",
        "acme-20261027.log.bak"
      )
      val active = ownedName(set, "acme-20261027.log")
      assert(set.retention(keep(3), listing, active).map(_.value) == Vector("acme-20261024.log"))
    }
    "Retention of a size-only set sorts by sequence number (Scala only)" in {
      val set = acme(Size(limit(10L)))
      val listing = files("acme_1000.log", "acme.log", "acme_999.log", "acme_002.log")
      val active = ownedName(set, "acme_1000.log")
      assert(deleted(set, keep(2), listing, active) == "acme.log acme_002.log")
      // A dated name is not a name of a size-only set, so it stays.
      val mixed = listing ++ files("acme-20261027.log")
      assert(deleted(set, keep(1), mixed, active) == "acme.log acme_002.log acme_999.log")
    }
  }

  "R342 Settings hold the typed rolling values" - {
    "File settings made in code hold the defaults (Scala only)" in {
      val audit = SinkName.parse("audit").getOrElse(fail("sink name"))
      val directory = LogDirectory.fromAbsolute(absolute("/var/log/acme")).getOrElse(fail("path"))
      val file = FileSettings(SinkName.file(audit), directory, FileSet(stem("audit")))
      assert(file.files == FileSet(stem("audit"), Text, DailyAndSize(byteLimit(10485760L))))
      assert(file.retention == keep(31))
      assert(file.properties == JsonProperties.OrderedArray)
      assert(!file.context && file.filter.isEmpty)
      assert(file.stem.value == "audit" && file.format == Text)
      assert(file.minimum == Level.Information)
      // The binder gives the same value for a file with no other key.
      assert(
        file == settings(toml("[logging.files.audit]\ndirectory = \"/var/log/acme\"\n")).files.head
      )
      // The settings give the plan its file set.
      assert(
        show(RollingState(file.files).plan(on(0L), b(10L), Nil)) == "open audit-20261027.log at 0"
      )
    }
    "File settings made in code take each typed value (Scala only)" in {
      val trace = SinkName.parse("trace").getOrElse(fail("sink name"))
      val file = FileSettings(
        SinkName.file(trace),
        "logs",
        FileSet(stem("traces"), JsonLines, Size(limit(4096L))),
        retention = Retention.KeepAll,
        properties = JsonProperties.NamedObject,
        context = true,
        filter = Some(FilterRules(LevelFilter.AtLeast(Level.Warning)))
      )
      assert(file.name.value == "file.trace" && file.directory == "logs")
      assert(file.stem.value == "traces" && file.format == JsonLines)
      assert(file.files.policy == Size(limit(4096L)) && file.retention == Retention.KeepAll)
      assert(file.properties == JsonProperties.NamedObject && file.context)
      assert(file.minimum == Level.Warning)
      assert(file.files.markerName == "traces.jsonl.lock")
    }
    "The binder gives the file set and the retention of a file (Scala only)" in {
      val main = settings(named).files.head
      assert(main.files == FileSet(stem("main"), JsonLines, DailyAndSize(byteLimit(2048L))))
      assert(main.retention == keep(7))
      val base =
        load(Vector(moonrockz.lander.config.RawLayer("base.toml", namedBase))).root
          .section(LoggingSettings.defaultPath)
      val trace = settings(base).files(1)
      assert(trace.files == FileSet(stem("traces"), Text, Daily))
      assert(trace.retention == Retention.KeepAll)
      val sized = settings(
        toml("[logging.files.app]\ndirectory = \"logs\"\nrolling = \"size\"\nmax_bytes = 4096\n")
      ).files.head
      assert(sized.files == FileSet(stem("app"), Text, Size(byteLimit(4096L))))
      // A daily policy has no limit, so the configured limit is not held.
      val daily = settings(
        toml("[logging.files.app]\ndirectory = \"logs\"\nrolling = \"daily\"\nmax_bytes = 4096\n")
      ).files.head
      assert(daily.files.policy == Daily)
    }
    "Binding failures keep their paths and texts (Scala only)" in {
      val syntax =
        "invalid log file stem: expected an ASCII letter and then at most 63 ASCII letters, ASCII digits, _ or -"
      val stems = Vector(
        "" -> (StemRule.Empty, syntax),
        "a" * 65 -> (StemRule.TooLong, syntax),
        "1acme" -> (StemRule.NotLetterStart, syntax),
        "a.b" -> (StemRule.InvalidCharacter('.'), syntax),
        "acme-1" -> (
          StemRule.NumericSuffix,
          "invalid log file stem: the text must not end with _ or - and digits"
        ),
        "con" -> (
          StemRule.ReservedDeviceName,
          "invalid log file stem: the text is a reserved Windows device name"
        )
      )
      stems.foreach { case (written, (rule, text)) =>
        assert(stemRule(written) == Some(rule), written)
        val found =
          blame(bind(toml(s"[logging.files.main]\ndirectory = \"logs\"\nstem = \"$written\"\n")))
        assert(
          found.map(b => Blame(b.path, b.rule)) == Vector(Blame("logging.files.main.stem", text)),
          written
        )
      }
      val limits = Vector(
        "max_bytes = 0" -> Blame(
          "logging.files.main.max_bytes",
          "invalid file byte limit: the value must be greater than zero"
        ),
        "rolling = \"daily\"\nmax_bytes = -1" -> Blame(
          "logging.files.main.max_bytes",
          "invalid file byte limit: the value must be greater than zero"
        ),
        "retain_files = 0" -> Blame(
          "logging.files.main.retain_files",
          "invalid retained file count: the value must be greater than zero"
        ),
        "retain_files = -1" -> Blame(
          "logging.files.main.retain_files",
          "invalid retained file count: the value must be greater than zero"
        ),
        "max_bytes = 0\nrolling = \"hourly\"\nretain_files = 0" -> Blame(
          "logging.files.main.max_bytes",
          "invalid file byte limit: the value must be greater than zero"
        ),
        "rolling = \"hourly\"\nretain_files = 0" -> Blame(
          "logging.files.main.rolling",
          "invalid rolling policy: expected daily, size, or daily_and_size"
        )
      )
      limits.foreach { (written, expected) =>
        val found = blame(bind(toml(s"[logging.files.main]\ndirectory = \"logs\"\n$written\n")))
        assert(found.map(b => Blame(b.path, b.rule)) == Vector(expected), written)
      }
    }
  }

  "R343 One suite on each target" - {
    "The rolling plan runs on all targets" in {
      // The same texts on each target: a stem message, a day of plans, a restart and a retention.
      val set = FileSet(stem("acme"), JsonLines, DailyAndSize(limit(100L)))
      val (plans, last) = writeAll(RollingState(set), on(0L, millis = 51787024L), Vector(60L, 41L))
      assert(plans == Vector("open acme-20261027.jsonl at 0", "roll acme-20261027_001.jsonl"))
      val listing = files("acme-20261026.jsonl", "acme-20261027.jsonl", "acme-20261027_001.jsonl")
      assert(show(last.plan(on(1L), b(1L), listing)) == "roll acme-20261028.jsonl")
      val active = last.active.getOrElse(fail("no active file"))
      assert(deleted(set, keep(2), listing, active) == "acme-20261026.jsonl")
      assert(
        RollingError.InvalidStem("acme-1", StemRule.NumericSuffix).message ==
          "Invalid log file stem \"acme-1\": the text must not end with _ or - and digits, " +
          "because the file names of another stem have that form"
      )
    }
  }
end RollingParityTest

object RollingParityTest:
  /** The start of 2026-10-27 UTC in milliseconds after the Unix epoch, as in the pinned tests. */
  val fixtureMillis = 1793059200000L

  def at(millis: Long): Instant = Instant.fromJava(JInstant.ofEpochMilli(millis))

  /** The time `millis` milliseconds after the start of 2026-10-27 UTC, plus `days` days. */
  def on(days: Long, millis: Long = 0L): Instant = at(fixtureMillis + days * 86400000L + millis)

  /** The rule that `text` breaks, or none when it parses. It also checks that the error holds the
    * input.
    */
  def stemRule(text: String): Option[StemRule] = Stem.parse(text) match
    case Result.Success(_) => None
    case Result.Failure(error) =>
      if error.input == text then Some(error.rule) else sys.error(s"input ${error.input}")
    case Result.Panic(error) => throw error

  def stem(text: String): Stem = Stem.parse(text).getOrElse(sys.error(s"not a stem: $text"))

  def limit(bytes: Long): FileByteLimit =
    FileByteLimit.bytes(bytes).getOrElse(sys.error(s"not a file byte limit: $bytes"))

  def count(files: Int): RetainedFileCount =
    RetainedFileCount.count(files).getOrElse(sys.error(s"not a file count: $files"))

  /** Keep the newest `files` files. */
  def keep(files: Int): Retention = Retention.KeepNewest(count(files))

  /** A byte count for tests. */
  def b(bytes: Long): ByteCount = ByteCount.of(bytes).getOrElse(sys.error("a valid byte count"))

  /** The file set of `stem` in `format` with `policy`. */
  def fileSet(text: String, format: FileFormat, policy: RollingPolicy): FileSet =
    FileSet(stem(text), format, policy)

  /** A set of stem `acme` in text format with `policy`. */
  def acme(policy: RollingPolicy): FileSet = fileSet("acme", FileFormat.Text, policy)

  /** The set of stem `acme` in text format with a daily policy. */
  val dailySet: FileSet = acme(RollingPolicy.Daily)

  /** The owned name `text` of `set`. */
  def ownedName(set: FileSet, text: String): LogFileName =
    set.parseName(text).getOrElse(sys.error(s"not owned: $text"))

  /** The owned name of `text` in `set`, as text, or `"-"` when it is not owned. */
  def owned(set: FileSet, text: String): String = set.parseName(text) match
    case Some(name) => s"${name.value} day=${name.epochDay} seq=${name.sequence}"
    case None => "-"

  /** A regular file of the listing. */
  def regular(name: String, size: Long): ListedFile = ListedFile(name, b(size), true)

  /** A listing of regular files of size 1 with the names `names`. */
  def files(names: String*): Vector[ListedFile] = names.toVector.map(regular(_, 1L))

  def planned(result: Result[RollingError.SequenceExhausted, FilePlan]): FilePlan =
    result.getOrElse(sys.error(s"expected a plan, got $result"))

  /** The plan as short text: the action and the file name. */
  def showPlan(plan: FilePlan): String = plan match
    case FilePlan.Append(name) => s"append ${name.value}"
    case FilePlan.Open(name, existing) => s"open ${name.value} at ${existing.value}"
    case FilePlan.Roll(name, existing) =>
      if existing.value > 0L then s"roll ${name.value} at ${existing.value}"
      else s"roll ${name.value}"

  def show(result: Result[RollingError.SequenceExhausted, FilePlan]): String =
    showPlan(planned(result))

  /** Do the action of `plan` for a record of `bytes` bytes, as an adapter does after its I/O
    * succeeds.
    */
  def applied(state: RollingState, plan: FilePlan, bytes: Long): RollingState =
    val opened = plan match
      case FilePlan.Append(_) => state
      case FilePlan.Open(name, existing) => state.opened(name, existing)
      case FilePlan.Roll(name, existing) => state.opened(name, existing)
    opened.wrote(b(bytes))

  /** Write records of the sizes `sizes` at `now` from `state`, and give the plans as text and the
    * last state.
    */
  def writeAll(
      state: RollingState,
      now: Instant,
      sizes: Vector[Long]
  ): (Vector[String], RollingState) =
    sizes.foldLeft((Vector.empty[String], state)) { case ((plans, current), size) =>
      val plan = planned(current.plan(now, b(size), Nil))
      (plans :+ showPlan(plan), applied(current, plan, size))
    }

  /** The names that retention deletes, as one text. */
  def deleted(
      set: FileSet,
      retention: Retention,
      listing: Seq[ListedFile],
      active: LogFileName
  ): String = set.retention(retention, listing, active).map(_.value).mkString(" ")
end RollingParityTest
