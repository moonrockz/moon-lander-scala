package moonrockz.lander.logging

import kyo.test.*
import moonrockz.lander.logging.FileFormat.{JsonLines, Text}
import moonrockz.lander.logging.RollingPolicy.{Daily, DailyAndSize, Size}
import moonrockz.lander.testkit.must

/** The typed rolling values in the settings of a file, from code and from a configuration. The rows
  * about the plan are in `RollingParityTest` of `moon-lander-logging`.
  */
class RollingSettingsParityTest extends Test[Any]:
  import RollingParityTest.{b, keep, limit, on, show, stem, stemRule}
  import SettingsParityTest.{absolute, bind, blame, byteLimit, named, namedBase, settings, toml}
  import SettingsParityTest.{Blame, load}

  "R342 Settings hold the typed rolling values" - {
    "File settings made in code hold the defaults (Scala only)" in {
      val audit = must(SinkName.parse("audit"))
      val directory = must(LogDirectory.fromAbsolute(absolute("/var/log/acme")))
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
      val trace = must(SinkName.parse("trace"))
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
          .section(LoggingConfig.defaultPath)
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
end RollingSettingsParityTest
