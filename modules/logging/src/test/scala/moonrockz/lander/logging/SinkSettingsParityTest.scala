package moonrockz.lander.logging

import kyo.{Stream as _, *}
import kyo.test.*
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.testkit.must

/** A test for each row of `settings_test.mbt` about values that a program makes in code, and for
  * the pinned scenarios about them. The rows about colors are in `ConsoleParityTest`, and the rows
  * about reports are in `DeliveryContract` and `FileWriterParityTest`.
  */
class SinkSettingsParityTest extends Test[Any]:
  import SinkSettingsParityTest.*

  "R629 Typed settings of a session" - {
    "Invalid limits fail before work starts" in {
      // Each result is a value with no effect, so no output can be open.
      assert(create(events = 0) == Result.fail(LimitError.Events(0)))
      assert(create(bytes = -1) == Result.fail(LimitError.Bytes(-1)))
      assert(create(record = 0) == Result.fail(LimitError.Record(0)))
      assert(create(drain = Duration.Zero) == Result.fail(LimitError.Deadline(Duration.Zero)))
      assert(
        create(drain = Duration.Infinity) == Result.fail(LimitError.Deadline(Duration.Infinity))
      )
      assert(FileByteLimit.bytes(0L) == Result.fail(RollingError.NotPositiveByteLimit(0L)))
      assert(RetainedFileCount.count(-1) == Result.fail(RollingError.NotPositiveFileCount(-1)))
      assert(
        LimitError.Deadline(Duration.Zero).message ==
          s"Invalid drain limit ${Duration.Zero.show}: it must be more than zero and have an end"
      )
    }

    "Typed defaults" in {
      val settings = LoggingSettings.standard[String]
      assert(settings.console == Some(ConsoleSettings(Stream.Stderr, Color.Auto, Theme.Literate)))
      assert(settings.console.map(_.minimum) == Some(Level.Information))
      assert(settings.files.isEmpty && settings.limits == Limits.standard)
      assert(settings.rules == FilterRules.fromLevel(Level.Information))
      assert(Limits.standard.deadline == 5.seconds)
      val file = acme()
      assert(file.format == FileFormat.Text && file.properties == JsonProperties.OrderedArray)
      assert(file.files.policy == RollingPolicy.DailyAndSize(FileByteLimit.default))
      assert(FileByteLimit.default.value == 10485760L && file.retention == Retention.default)
      assert(file.minimum == Level.Information && !file.context)
    }

    "queue event limit accepts 1 and more, and rejects 0 and less (pinned test)" in {
      assert(must(create(events = 1)).events == 1 && Limits.standard.events == 1024)
      Vector(0, -1).foreach { count =>
        assert(create(events = count) == Result.fail(LimitError.Events(count)))
      }
      assert(
        LimitError.Events(0).message == "Invalid queue event limit 0: it must be 1 or more"
      )
    }

    "queue and record byte limits accept 1 and more, and reject 0 and less (pinned test)" in {
      val least = must(create(bytes = 1, record = 1))
      assert(least.bytes == 1L && least.record == 1L)
      assert(Limits.standard.bytes == 8388608L && Limits.standard.record == 1048576L)
      Vector(0L, -1L).foreach { count =>
        assert(create(bytes = count) == Result.fail(LimitError.Bytes(count)))
        assert(create(record = count) == Result.fail(LimitError.Record(count)))
      }
      assert(LimitError.Bytes(0).message == "Invalid queue byte limit 0: it must be 1 or more")
      assert(LimitError.Record(-1).message == "Invalid record byte limit -1: it must be 1 or more")
    }

    "a record limit equal to the queue limit is accepted and one byte more is rejected (pinned test)" in {
      assert(must(create(bytes = 100, record = 100)).record == 100L)
      val above = LimitError.RecordAboveQueue(101, 100)
      assert(create(bytes = 100, record = 101) == Result.fail(above))
      assert(
        above.message ==
          "Invalid record byte limit 101: it must not be more than the queue byte limit 100"
      )
    }

    "two file destinations cannot share a file set, but the formats can share a directory (pinned test)" in {
      val settings = LoggingSettings.standard[String]
      val (text, json) = (acme(), acme(FileFormat.JsonLines))
      assert(must(settings.withFiles(Vector(text, json))).files == Vector(text, json))
      val daily = acme(policy = RollingPolicy.Daily).copy(name = file("daily"))
      val duplicate = DuplicateFileSet(text.name, daily.name, "acme.log.lock")
      assert(settings.withFiles(Vector(text, json, daily)) == Result.fail(duplicate))
      assert(
        duplicate.message == "The destinations \"file.acme\" and \"file.daily\" use the file set " +
          "\"acme.log.lock\" in one directory"
      )
      // The same names in another directory are another file set.
      assert(settings.withFiles(Vector(text, daily.copy(directory = "/other"))).isSuccess)
    }

    "JSON policies share file ownership and default to the ordered array (pinned test)" in {
      val legacy = acme(FileFormat.JsonLines)
      val named =
        legacy.copy(name = file("named"), properties = JsonProperties.NamedObject)
      assert(legacy.properties == JsonProperties.OrderedArray)
      assert(legacy.files.markerName == named.files.markerName)
      assert(
        LoggingSettings.standard[String].withFiles(Vector(legacy, named)) ==
          Result.fail(DuplicateFileSet(legacy.name, named.name, "acme.jsonl.lock"))
      )
    }

    "a log directory consumes an absolute path and rejects a NUL character (pinned test)" in {
      val path = must(AbsolutePath.parse("/var/log/acme"))
      assert(must(LogDirectory.fromAbsolute(path)).path == path)
      val withNul = must(AbsolutePath.parse("/var/log\u0000x"))
      assert(LogDirectory.fromAbsolute(withNul) == Result.fail(LogDirectoryRule.Nul))
      assert(LogDirectoryRule.Nul.text == "the path holds a NUL character")
    }

    "sinks inherit session FilterRules or override with minimum or per-sink rules (pinned test)" in {
      val own = FilterRules.fromLevel(Level.Information).withRule(build, from(Level.Trace))
      val settings = must(
        LoggingSettings
          .standard[String]
          .withRules(
            FilterRules
              .fromLevel(Level.Warning)
              .withRule(build, from(Level.Debug))
              .withRule(prefix("noisy"), LevelFilter.Off)
          )
          .withFiles(Vector(acme().copy(filter = Some(own))))
      )
      assert(settings.console.exists(_.filter.isEmpty))
      assert(!settings.consoleAllows(None, Level.Information))
      assert(settings.consoleAllows(Some("morphir.build.ir"), Level.Debug))
      assert(!settings.consoleAllows(Some("noisy.worker"), Level.Critical))
      assert(settings.allows(Some(own), Some("morphir.build"), Level.Trace))
      assert(!settings.allows(Some(own), None, Level.Debug))
    }

    "include_context defaults to false and can be opted in on console and file sinks (pinned test)" in {
      assert(!ConsoleSettings().context && ConsoleSettings(context = true).context)
      assert(!acme().context && acme().copy(context = true).context)
    }
  }

  "R630 Names of the destinations of a program" - {
    "Invalid custom sink names fail at parse time" in {
      assert(SinkName.parse("") == Result.fail(SinkNameError("", SinkNameRule.Blank)))
      assert(SinkName.parse("   ") == Result.fail(SinkNameError("   ", SinkNameRule.Blank)))
      val broken = SinkNameError("bad\nname", SinkNameRule.Control)
      assert(SinkName.parse("bad\nname") == Result.fail(broken))
      assert(broken.message == "Invalid sink name \"bad\\nname\": the name has a control character")
    }

    "Valid custom sink name formats in reports" in {
      val target = SinkTarget.Custom(must(SinkName.parse("browser-console")))
      assert(target.text == "custom browser-console" && target.name.value == "browser-console")
      val failure = SinkFault(SinkOperation.Write, None, "blocked")
      assert(
        SinkFailure(target, failure).message ==
          "logging: write failed for custom browser-console: blocked"
      )
      val report = Delivery(
        SessionPhase.Closed,
        Vector(DestinationReport(target, SinkCounts(0, 1, 0), Some(failure)))
      )
      assert(report.counts.keys.map(_.value).toVector == Vector("browser-console"))
      assert(
        report.messages == Vector("logging: write failed for custom browser-console: blocked")
      )
    }

    "CustomSinkName parses valid names and rejects empty, whitespace, NUL and control characters (pinned test)" in {
      Vector("browser-console", "a", "my sink").foreach { text =>
        assert(SinkName.parse(text).map(_.value) == Result.succeed(text))
      }
      Vector("", " ", "   ").foreach { text =>
        assert(SinkName.parse(text) == Result.fail(SinkNameError(text, SinkNameRule.Blank)))
      }
      val nul = SinkNameError("bad\u0000name", SinkNameRule.Nul)
      assert(SinkName.parse("bad\u0000name") == Result.fail(nul))
      assert(nul.message == "Invalid sink name \"bad\\u{00}name\": the name has a NUL character")
      Vector("bad\nname", "bad\rname", "bad\tname", "bad\u001bname", "bad\u007fname").foreach {
        text =>
          assert(SinkName.parse(text) == Result.fail(SinkNameError(text, SinkNameRule.Control)))
      }
    }
  }
end SinkSettingsParityTest

private object SinkSettingsParityTest:
  def create(
      events: Int = Limits.standard.events,
      bytes: Long = Limits.standard.bytes,
      record: Long = Limits.standard.record,
      drain: Duration = Limits.standard.deadline
  ): Result[LimitError, Limits] = Limits.create(events, bytes, record, drain)

  def file(text: String): SinkName = SinkName.file(must(SinkName.parse(text)))

  /** The file set `acme` in `/logs`. */
  def acme(
      format: FileFormat = FileFormat.default,
      policy: RollingPolicy = RollingPolicy.default
  ): FileSettings[String] =
    FileSettings(file("acme"), "/logs", FileSet(RollingParityTest.stem("acme"), format, policy))

  def prefix(text: String): CategoryPrefix = must(CategoryPrefix.parse(text))
  val build: CategoryPrefix = prefix("morphir.build")
  def from(level: Level): LevelFilter = LevelFilter.AtLeast(level)
end SinkSettingsParityTest
