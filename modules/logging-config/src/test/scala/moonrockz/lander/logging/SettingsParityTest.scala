package moonrockz.lander.logging

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.{
  ConfigError,
  ConfigNode,
  ConfigValue,
  DecodePath,
  MixedConfig,
  Origin,
  RawLayer
}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.Level.*
import moonrockz.lander.logging.LevelFilter.{AtLeast, Off}
import moonrockz.lander.testkit.must

/** One group for each requirement of the pinned `logging-configuration` specification of
  * `moonrockz/moon-lander`, and one leaf for each scenario with the pinned values. A leaf marked
  * "(pinned test)" asserts rows of the pinned source tests that no scenario names. A leaf marked
  * "(pinned source)" asserts a rule read from the pinned source. A leaf marked "(Scala only)"
  * asserts a rule that the port adds.
  */
class SettingsParityTest extends Test[Any]:
  import SettingsParityTest.*

  "R327 Portable declarative logging binding" - {
    "Absent logging section yields standard defaults" in {
      val bound = settings(None)
      val console = bound.console.getOrElse(fail("expected console"))
      assert(console.stream == Stream.Stderr)
      assert(console.minimum == Information)
      assert(console.color == Color.Auto)
      assert(console.theme == Theme.Literate)
      assert(!console.context)
      assert(bound.files.isEmpty)
      assert(bound.limits.events == 1024)
      assert(bound.limits.bytes == 8388608L)
      assert(bound.limits.record == 1048576L)
      assert(bound.limits.deadline.toMillis == 5000L)
      assert(bound == LoggingSettings.standard[LogDirectory])
    }
    "Binding runs on all targets without I/O" in {
      // The two result types have no effect: binding is a function of its arguments.
      val bound: Result[ConfigError, LoggingSettings[LogDirectory]] =
        LoggingConfig.bind(named, posix)(Some(_))
      val rules: Result[ConfigError, FilterRules] = LoggingConfig.bindRules(layered)
      assert(bound.isSuccess && rules.isSuccess)
    }
    "Absent section returns the caller's defaults (pinned source)" in {
      val defaults = LoggingSettings
        .standard[LogDirectory]
        .withRules(FilterRules.fromLevel(Debug))
        .withConsole(Some(ConsoleSettings(stream = Stream.Stdout)))
        .withLimits(events(16))
      assert(settings(None, defaults = defaults) == defaults)
      assert(defaults.limits.events == 16 && defaults.rules.default == AtLeast(Debug))
    }
    "Present section keeps the defaults for keys it does not set (pinned source)" in {
      val defaults = LoggingSettings
        .standard[LogDirectory]
        .withRules(FilterRules.fromLevel(Debug).withRule(prefix("app.db"), AtLeast(Trace)))
        .withConsole(Some(ConsoleSettings(stream = Stream.Stdout)))
        .withLimits(events(16))
      val bound = settings(
        toml("""[logging]
               |include_context = true
               |[logging.categories]
               |"app.http" = "Error"
               |""".stripMargin),
        defaults = defaults
      )
      assert(bound.rules.default == AtLeast(Debug))
      assert(bound.rules.resolve(Some("app.db.pool")) == AtLeast(Trace))
      assert(bound.rules.resolve(Some("app.http")) == AtLeast(Error))
      assert(bound.console == Some(ConsoleSettings(stream = Stream.Stdout, context = true)))
      assert(bound.limits == defaults.limits)
      // With no context key the console of the defaults stays as it is.
      val plain =
        settings(toml("[logging.categories]\n\"app.http\" = \"Error\"\n"), defaults = defaults)
      assert(plain.console == defaults.console)
      // A configured prefix replaces the rule of the defaults, and the level replaces the default.
      val replaced = settings(
        toml("[logging]\nlevel = \"Error\"\n[logging.categories]\n\"app.db\" = \"Off\"\n"),
        defaults = defaults
      )
      assert(replaced.rules == FilterRules(AtLeast(Error), Map(prefix("app.db") -> Off)))
      // Each queue limit of the defaults stays unless its key is set.
      val queued = settings(toml("[logging.queue]\nmax_bytes = 2097152\n"), defaults = defaults)
      assert(queued.limits.events == 16 && queued.limits.bytes == 2097152L)
      assert(queued.limits.record == 1048576L && queued.limits.deadline.toMillis == 5000L)
    }
    "Console table replaces the console of the defaults (pinned source)" in {
      val defaults = LoggingSettings
        .standard[LogDirectory]
        .withConsole(Some(ConsoleSettings(stream = Stream.Stdout, theme = Theme.Plain)))
      val bound = settings(toml("[logging.console]\ncolor = \"never\"\n"), defaults = defaults)
      assert(bound.console == Some(ConsoleSettings(color = Color.Never)))
      assert(bound.console.exists(c => c.stream == Stream.Stderr && c.theme == Theme.Literate))
      // Defaults with no console stay with no console.
      val silent = LoggingSettings.standard[LogDirectory].withConsole(None)
      assert(
        settings(toml("[logging]\ninclude_context = true\n"), defaults = silent).console.isEmpty
      )
    }
    "Files table replaces the files of the defaults (pinned source)" in {
      val first = settings(toml("[logging.files.main]\ndirectory = \"logs\"\n"))
      assert(names(first) == Vector("file.main"))
      val replaced =
        settings(toml("[logging.files.audit]\ndirectory = \"logs\"\n"), defaults = first)
      assert(names(replaced) == Vector("file.audit"))
      val kept =
        settings(toml("[logging]\nlevel = \"Debug\"\ninclude_context = true\n"), defaults = first)
      assert(kept.files == first.files)
    }
    "Section path with a quoted name (pinned test)" in {
      val bound = settings(worker, path = workerPath)
      assert(bound.rules.allows(Some("morphir.worker.job"), Debug))
      assert(!bound.rules.allows(None, Information))
      assert(bound.console.isEmpty)
      assert(bound.files.size == 1)
      assert(bound.files.head.directory.value == "/srv/acme/logs")
    }
    "Rules-only binding (pinned test)" in {
      val rules = LoggingConfig.bindRules(layered).getOrElse(fail("layered rules"))
      assert(rules.resolve(None) == AtLeast(Warning))
      assert(rules.resolve(Some("morphir.build.ir")) == AtLeast(Debug))
      assert(rules.resolve(Some("noisy.dep.worker")) == Off)
      val nested = LoggingConfig.bindRules(worker, workerPath).getOrElse(fail("worker rules"))
      assert(nested.default == AtLeast(Warning))
      assert(nested.allows(Some("morphir.worker.job"), Debug))
    }
    "Rules-only binding reads the level and the categories only (pinned source)" in {
      assert(
        LoggingConfig.bindRules(None, defaultLevel = AtLeast(Error)) ==
          Result.succeed(FilterRules(AtLeast(Error)))
      )
      assert(LoggingConfig.bindRules(None) == Result.succeed(FilterRules(AtLeast(Information))))
      val loose = toml("[logging]\nlevel = \"Debug\"\nconsole = \"text\"\nextra = 1\n")
      assert(LoggingConfig.bindRules(loose) == Result.succeed(FilterRules(AtLeast(Debug))))
      // The default level stays when the section sets no level.
      val quiet = toml("[logging.categories]\n\"app.db\" = \"Trace\"\n")
      assert(
        LoggingConfig.bindRules(quiet, defaultLevel = Off) ==
          Result.succeed(FilterRules(Off, Map(prefix("app.db") -> AtLeast(Trace))))
      )
      assert(
        paths(LoggingConfig.bindRules(toml("[logging]\nlevel = \"loud\"\n"))) == Vector(
          "logging.level"
        )
      )
      assert(paths(LoggingConfig.bindRules(Some(text("x")))) == Vector("logging"))
    }
    "Default section path (pinned test)" in {
      assert(LoggingConfig.defaultPath.render == "logging")
      assert(LoggingConfig.defaultPath == DecodePath.field("logging"))
    }
  }

  "R328 Declarative level, category and console schema" - {
    "Layered config and CLI overrides compose cleanly" in {
      val bound = settings(layered)
      assert(bound.rules.default == AtLeast(Warning))
      assert(bound.rules.resolve(Some("morphir.build")) == AtLeast(Debug))
      assert(bound.rules.resolve(Some("noisy.dep")) == Off)
      val console = bound.console.getOrElse(fail("expected console"))
      assert(console.stream == Stream.Stdout)
      assert(console.color == Color.Always)
      assert(console.theme == Theme.Plain)
      assert(console.context)
    }
    "Console can be disabled declaratively" in {
      assert(settings(toml("[logging.console]\nenabled = false\n")).console.isEmpty)
      assert(settings(toml("[logging.console]\nenabled = true\n")).console.nonEmpty)
    }
    "Console inherits the session rules (pinned test)" in {
      val bound = settings(layered)
      assert(!bound.consoleAllows(None, Information))
      assert(bound.consoleAllows(Some("morphir.build"), Debug))
      assert(!bound.consoleAllows(Some("noisy.dep"), Critical))
      assert(!settings(toml("[logging.console]\nenabled = false\n")).consoleAllows(None, Critical))
    }
    "Environment layer overrides the base file (pinned test)" in {
      val config = load(
        Vector(
          RawLayer(
            "base.toml",
            """[logging]
                                       |level = "Information"
                                       |
                                       |[logging.files.main]
                                       |directory = "logs"
                                       |level = "Debug"
                                       |""".stripMargin
          )
        ),
        Map("ACME_LOGGING__LEVEL" -> "Warning", "ACME_LOGGING__FILES__MAIN__LEVEL" -> "Error")
      )
      val level = config.root.section(LoggingConfig.defaultPath.field("level"))
      assert(level.flatMap(_.origin) == Some(Origin.Environment("ACME_LOGGING__LEVEL")))
      val bound = settings(config.root.section(LoggingConfig.defaultPath))
      assert(!bound.consoleAllows(None, Information))
      assert(bound.consoleAllows(None, Warning))
      assert(bound.files.head.minimum == Error)
    }
    "Configured level replaces the level of the defaults (pinned test)" in {
      val defaults = LoggingSettings
        .standard[LogDirectory]
        .withRules(FilterRules.fromLevel(Debug))
        .withConsole(Some(ConsoleSettings()))
      val bound = settings(toml("[logging]\nlevel = \"Off\"\n"), defaults = defaults)
      assert(!bound.consoleAllows(None, Debug))
      assert(!bound.consoleAllows(None, Critical))
      // The caller's value is as it was.
      assert(defaults.consoleAllows(None, Debug))
      assert(defaults.rules == FilterRules.fromLevel(Debug))
    }
    "Option text ignores ASCII case and outer white space (pinned source)" in {
      val bound = settings(toml("""[logging]
                                  |level = " WARNING\t"
                                  |[logging.console]
                                  |stream = "Standard_Output"
                                  |color = "ALWAYS \r"
                                  |theme = "\nPlain"
                                  |""".stripMargin))
      assert(bound.rules.default == AtLeast(Warning))
      assert(
        bound.console == Some(ConsoleSettings(Stream.Stdout, Color.Always, Theme.Plain))
      )
      val names = Vector(
        "stderr" -> Stream.Stderr,
        "StandardError" -> Stream.Stderr,
        "standard_error" -> Stream.Stderr,
        "stdout" -> Stream.Stdout,
        "standardoutput" -> Stream.Stdout,
        "STANDARD_OUTPUT" -> Stream.Stdout
      )
      names.foreach { (written, expected) =>
        val console = settings(toml(s"[logging.console]\nstream = \"$written\"\n")).console
        assert(console.map(_.stream) == Some(expected), written)
      }
      Vector("auto" -> Color.Auto, "Always" -> Color.Always, "NEVER" -> Color.Never).foreach {
        (written, expected) =>
          val console = settings(toml(s"[logging.console]\ncolor = \"$written\"\n")).console
          assert(console.map(_.color) == Some(expected), written)
      }
      val levels = Vector(
        "trace" -> AtLeast(Trace),
        "Debug" -> AtLeast(Debug),
        "INFORMATION" -> AtLeast(Information),
        "warning" -> AtLeast(Warning),
        "Error" -> AtLeast(Error),
        "critical" -> AtLeast(Critical),
        "off" -> Off
      )
      levels.foreach { (written, expected) =>
        assert(settings(toml(s"[logging]\nlevel = \"$written\"\n")).rules.default == expected)
      }
    }
    "Option text outside the list fails at its key (pinned source)" in {
      val rows = Vector(
        "[logging]\nlevel = \"verbose\"\n" -> Blame(
          "logging.level",
          "invalid log level: expected Trace, Debug, Information, Warning, Error, Critical, or Off"
        ),
        "[logging.console]\nstream = \"std out\"\n" -> Blame(
          "logging.console.stream",
          "invalid console stream: expected stderr or stdout"
        ),
        "[logging.console]\nstream = \"\u017Ftdout\"\n" -> Blame(
          "logging.console.stream",
          "invalid console stream: expected stderr or stdout"
        ),
        "[logging.console]\ncolor = \"sometimes\"\n" -> Blame(
          "logging.console.color",
          "invalid color mode: expected auto, always, or never"
        ),
        "[logging.console]\ntheme = \"dark\"\n" -> Blame(
          "logging.console.theme",
          "invalid console theme: expected literate or plain"
        ),
        // A level name is not an abbreviation, and inner white space stays.
        "[logging]\nlevel = \"warn\"\n" -> Blame(
          "logging.level",
          "invalid log level: expected Trace, Debug, Information, Warning, Error, Critical, or Off"
        ),
        "[logging]\nlevel = 3\n" -> Blame("logging.level", "expected text"),
        "[logging]\ninclude_context = \"yes\"\n" -> Blame(
          "logging.include_context",
          "expected boolean"
        ),
        "[logging.console]\nenabled = \"no\"\n" -> Blame(
          "logging.console.enabled",
          "expected boolean"
        )
      )
      rows.foreach { (text, expected) =>
        val found = blame(bind(toml(text)))
        assert(found.map(b => Blame(b.path, b.rule)) == Vector(expected), text)
        assert(found.head.sources == Vector(Origin.File("acme.toml")), text)
      }
    }
    "Destination rules replace the session rules (pinned source)" in {
      val bound = settings(toml("""[logging]
                                  |level = "Warning"
                                  |[logging.categories]
                                  |"app.db" = "Debug"
                                  |[logging.console]
                                  |level = "Error"
                                  |[logging.console.categories]
                                  |"app.ui" = "Trace"
                                  |[logging.files.audit]
                                  |directory = "logs"
                                  |[logging.files.audit.categories]
                                  |"app.http" = "Trace"
                                  |""".stripMargin))
      assert(bound.rules.allows(Some("app.db"), Debug))
      val console = bound.console.getOrElse(fail("expected console"))
      assert(console.minimum == Error)
      assert(bound.consoleAllows(Some("app.ui"), Trace))
      assert(!bound.consoleAllows(Some("app.db"), Debug))
      assert(!bound.consoleAllows(None, Warning) && bound.consoleAllows(None, Error))
      val file = bound.files.head
      assert(file.filter.map(_.default) == Some(AtLeast(Warning)))
      assert(file.minimum == Warning)
      assert(bound.allows(file.filter, Some("app.http"), Trace))
      assert(!bound.allows(file.filter, Some("app.db"), Debug))
    }
    "Minimum of a destination (pinned source)" in {
      def minimum(text: String) =
        settings(toml(text)).console.getOrElse(fail("expected console")).minimum
      assert(
        minimum(
          "[logging]\nlevel = \"Trace\"\n[logging.console]\ncolor = \"auto\"\n"
        ) == Information
      )
      assert(minimum("[logging.console]\nlevel = \"Off\"\n") == Critical)
      assert(minimum("[logging.console]\nlevel = \"Trace\"\n") == Trace)
      val files = settings(toml("""[logging.files.a]
                                  |directory = "logs"
                                  |[logging.files.b]
                                  |directory = "logs"
                                  |level = "off"
                                  |""".stripMargin)).files
      assert(files.map(_.minimum) == Vector(Information, Critical))
    }
    "Category named as a secret key (pinned source)" in {
      val file = settings(toml("[logging.categories]\nfile = \"Debug\"\n"))
      assert(file.rules == FilterRules(AtLeast(Information), Map(prefix("file") -> AtLeast(Debug))))
      val env = toml("[logging]\nlevel = \"Warning\"\n[logging.categories]\nenv = \"Off\"\n")
      assert(settings(env).rules == FilterRules(AtLeast(Warning), Map(prefix("env") -> Off)))
      assert(
        LoggingConfig.bindRules(env) ==
          Result.succeed(FilterRules(AtLeast(Warning), Map(prefix("env") -> Off)))
      )
      val console = settings(toml("[logging.console.categories]\nfile = \"Trace\"\n"))
      assert(console.consoleAllows(Some("file.io"), Trace) && !console.consoleAllows(None, Debug))
      val bad = blame(bind(toml("[logging.categories]\nfile = \"loud\"\n")))
      assert(bad.map(_.path) == Vector("logging.categories.file"))
      assert(bad.head.sources == Vector(Origin.File("acme.toml")))
      // The other tables read such a table as a table too, so its key is checked as a key.
      val key = toml("[logging.console]\nfile = \"x\"\n")
      assert(
        blame(bind(key)) ==
          Vector(Blame("logging.console.file", "unknown key", Vector(Origin.File("acme.toml"))))
      )
      assert(
        bind(key, unknown = UnknownKeys.Allow).map(_.console) == Result.succeed(
          Some(ConsoleSettings())
        )
      )
      val queue = blame(bind(toml("[logging.queue]\nenv = \"x\"\n")))
      assert(queue.map(_.path) == Vector("logging.queue.env"))
      // The two other shapes of a secret reference are a list and a table, which are not levels.
      val command = blame(bind(toml("[logging.categories]\ncommand = [\"a\"]\n")))
      assert(
        command.map(b => Blame(b.path, b.rule)) == Vector(
          Blame("logging.categories.command", "expected text")
        )
      )
      val keyring = blame(
        bind(toml("[logging.categories.keyring]\nservice = \"s\"\naccount = \"a\"\n"))
      )
      assert(
        keyring.map(b => Blame(b.path, b.rule)) == Vector(
          Blame("logging.categories.keyring", "expected text")
        )
      )
    }
  }

  "R329 Named rolling file sinks with explicit base directory" - {
    "Named file sink merges across layers and resolves relative path" in {
      val main = settings(named).files.head
      assert(main.name.value == "file.main")
      assert(main.directory.value == "/srv/acme/logs")
      assert(main.stem.value == "main")
      assert(main.format == FileFormat.JsonLines)
      assert(main.properties == JsonProperties.NamedObject)
      assert(main.files.policy == RollingPolicy.DailyAndSize(byteLimit(2048L)))
      assert(main.retention == keep(7))
      assert(main.minimum == Warning)
    }
    "Overlay disables one named file sink" in {
      assert(names(settings(named)) == Vector("file.main"))
      val base =
        load(Vector(RawLayer("base.toml", namedBase))).root.section(LoggingConfig.defaultPath)
      val both = settings(base)
      assert(names(both) == Vector("file.main", "file.trace"))
      val trace = both.files(1)
      assert(trace.directory.value == "/var/log/acme" && trace.stem.value == "traces")
      assert(trace.format == FileFormat.Text && trace.files.policy == RollingPolicy.Daily)
      assert(trace.retention == Retention.KeepAll && trace.context)
    }
    "Windows base directory resolves a relative directory (pinned test)" in {
      val bound = settings(
        toml("[logging.files.app]\ndirectory = \"logs/diag\"\nretain_files = \"all\"\n"),
        base = absolute("C:\\srv\\acme")
      )
      assert(bound.files.head.directory.value == "C:/srv/acme/logs/diag")
      assert(bound.files.head.retention == Retention.KeepAll)
    }
    "File defaults (pinned source)" in {
      val file = settings(toml("[logging.files.audit]\ndirectory = \"logs\"\n")).files.head
      assert(file.stem.value == "audit")
      assert(file.format == FileFormat.Text)
      assert(file.properties == JsonProperties.OrderedArray)
      assert(file.files.policy == RollingPolicy.DailyAndSize(byteLimit(10485760L)))
      assert(file.retention == keep(31))
      assert(!file.context)
      assert(file.filter.isEmpty)
    }
    "Rolling, format and property texts (pinned source)" in {
      val files = settings(toml("""[logging.files.a]
                                  |directory = "logs"
                                  |rolling = "daily"
                                  |format = "text"
                                  |json_properties = "orderedarray"
                                  |[logging.files.b]
                                  |directory = "logs"
                                  |rolling = "size"
                                  |format = "json_lines"
                                  |json_properties = "NamedObject"
                                  |max_bytes = 4096
                                  |[logging.files.c]
                                  |directory = "logs"
                                  |rolling = "DailyAndSize"
                                  |format = "JSONLINES"
                                  |json_properties = "ordered_array"
                                  |retain_files = " ALL "
                                  |[logging.files.d]
                                  |directory = "logs"
                                  |rolling = "daily_and_size"
                                  |format = "jsonl"
                                  |json_properties = "named_object"
                                  |retain_files = 1
                                  |""".stripMargin)).files
      assert(
        files.map(_.files.policy) == Vector(
          RollingPolicy.Daily,
          RollingPolicy.Size(byteLimit(4096L)),
          RollingPolicy.DailyAndSize(byteLimit(10485760L)),
          RollingPolicy.DailyAndSize(byteLimit(10485760L))
        )
      )
      assert(
        files.map(_.format) ==
          Vector(FileFormat.Text, FileFormat.JsonLines, FileFormat.JsonLines, FileFormat.JsonLines)
      )
      assert(
        files.map(_.properties) == Vector(
          JsonProperties.OrderedArray,
          JsonProperties.NamedObject,
          JsonProperties.OrderedArray,
          JsonProperties.NamedObject
        )
      )
      assert(files.map(_.retention) == Vector(keep(31), keep(31), Retention.KeepAll, keep(1)))
      val rows = Vector(
        "format = \"json\"" -> Blame(
          "logging.files.a.format",
          "invalid file format: expected text or jsonl"
        ),
        "json_properties = \"object\"" -> Blame(
          "logging.files.a.json_properties",
          "invalid json_properties: expected ordered_array or named_object"
        ),
        "rolling = \"hourly\"" -> Blame(
          "logging.files.a.rolling",
          "invalid rolling policy: expected daily, size, or daily_and_size"
        )
      )
      rows.foreach { (line, expected) =>
        val found = blame(bind(toml(s"[logging.files.a]\ndirectory = \"logs\"\n$line\n")))
        assert(found.map(b => Blame(b.path, b.rule)) == Vector(expected), line)
      }
    }
    "Files are read by length and then by text (pinned source)" in {
      val bound = settings(toml("""[logging.files.web]
                                  |directory = "web"
                                  |[logging.files.trace]
                                  |directory = "trace"
                                  |[logging.files.api]
                                  |directory = "api"
                                  |""".stripMargin))
      assert(names(bound) == Vector("file.api", "file.web", "file.trace"))
      val same = bind(toml("""[logging.files.web]
                             |directory = "logs"
                             |stem = "shared"
                             |[logging.files.trace]
                             |directory = "logs"
                             |stem = "shared"
                             |""".stripMargin))
      assert(paths(same) == Vector("logging.files.trace"))
    }
    "Directory text rules (pinned source)" in {
      val rows = Vector(
        "logs" -> "/srv/acme/logs",
        "logs/diag/" -> "/srv/acme/logs/diag",
        "./logs//app" -> "/srv/acme/logs/app",
        "." -> "/srv/acme",
        "../logs" -> "/srv/acme/../logs",
        "/var/log/acme" -> "/var/log/acme",
        "/srv/acme/./logs/" -> "/srv/acme/logs",
        "/a/../b" -> "/a/../b",
        "/" -> "/",
        "C:\\logs\\app" -> "C:/logs/app",
        "c:/Logs/./App/" -> "c:/Logs/App",
        "\\\\server\\share\\logs" -> "//server/share/logs",
        "//server/share" -> "//server/share",
        "//server/share/a//b/" -> "//server/share/a/b",
        "/var/log\\x" -> "/var/log\\x",
        "/var/./log\\x/" -> "/var/./log\\x/"
      )
      rows.foreach { (text, expected) =>
        assert(LogDirectory.resolve(posix, text).map(_.value) == Result.succeed(expected), text)
        val file =
          settings(Some(fileSection("main", "directory" -> ConfigValue.Text(text)))).files.head
        assert(file.directory.value == expected, text)
      }
      val bases = Vector(
        ("C:\\srv\\acme", "logs/diag", "C:/srv/acme/logs/diag"),
        ("\\\\fs\\share\\acme", "logs", "//fs/share/acme/logs"),
        ("//fs/share", "logs", "//fs/share/logs"),
        ("/", "logs", "/logs"),
        ("/srv/./acme//", "logs", "/srv/acme/logs"),
        ("/srv/ac\\me", "/var/log", "/var/log")
      )
      bases.foreach { (base, text, expected) =>
        assert(
          LogDirectory.resolve(absolute(base), text).map(_.value) == Result.succeed(expected),
          base
        )
      }
      val directory = LogDirectory.resolve(posix, "logs").getOrElse(fail("logs"))
      assert(directory.path == absolute("/srv/acme/logs"))
      assert(LogDirectory.fromAbsolute(absolute("/a/./b")).map(_.value) == Result.succeed("/a/./b"))
    }
    "Invalid directory text fails at the directory key (pinned source)" in {
      val rows = Vector(
        "" -> LogDirectoryRule.Empty,
        "logs\\app" -> LogDirectoryRule.Backslash,
        "\\logs" -> LogDirectoryRule.Backslash,
        "\\\\server" -> LogDirectoryRule.Backslash,
        "C:logs" -> LogDirectoryRule.DriveRelative,
        "C:" -> LogDirectoryRule.DriveRelative,
        "//server" -> LogDirectoryRule.IncompleteUnc,
        "//server//x" -> LogDirectoryRule.IncompleteUnc,
        "a\u0000b" -> LogDirectoryRule.Nul,
        "/a\u0000b" -> LogDirectoryRule.Nul,
        "a\u0000\\b" -> LogDirectoryRule.Nul,
        "a\\\u0000b" -> LogDirectoryRule.Backslash
      )
      rows.foreach { (text, rule) =>
        assert(LogDirectory.resolve(posix, text) == Result.fail(rule), text)
        val found = blame(bind(Some(fileSection("main", "directory" -> ConfigValue.Text(text)))))
        assert(
          found.map(b => Blame(b.path, b.rule)) ==
            Vector(Blame("logging.files.main.directory", "invalid log directory: " + rule.text)),
          text
        )
      }
      // A relative text needs a base that reads as a portable path.
      assert(
        LogDirectory.resolve(absolute("/srv/ac\\me"), "logs") ==
          Result.fail(LogDirectoryRule.Backslash)
      )
      assert(
        LogDirectory.fromAbsolute(absolute("/a\u0000b")) == Result.fail(LogDirectoryRule.Nul)
      )
      val wrong = blame(bind(toml("[logging.files.main]\ndirectory = 3\n")))
      assert(
        wrong.map(b => Blame(b.path, b.rule)) == Vector(
          Blame("logging.files.main.directory", "expected text")
        )
      )
    }
    "Disabled destination is checked for unknown keys only (pinned source)" in {
      val quiet =
        settings(toml("[logging.files.old]\nenabled = false\nstem = \"CON\"\nmax_bytes = 0\n"))
      assert(quiet.files.isEmpty)
      val unknown = bind(toml("[logging.files.old]\nenabled = false\nstem = \"CON\"\ncolour = 1\n"))
      assert(paths(unknown) == Vector("logging.files.old.colour"))
      val console = bind(toml("[logging.console]\nenabled = false\nstream = \"nowhere\"\n"))
      assert(console.map(_.console) == Result.succeed(None))
      val typo = bind(toml("[logging.console]\nenabled = false\ncolour = 1\n"))
      assert(paths(typo) == Vector("logging.console.colour"))
    }
    "Root context setting is the default of each destination (pinned source)" in {
      val bound = settings(toml("""[logging]
                                  |include_context = true
                                  |[logging.console]
                                  |stream = "stdout"
                                  |[logging.files.a]
                                  |directory = "logs"
                                  |[logging.files.b]
                                  |directory = "logs"
                                  |include_context = false
                                  |""".stripMargin))
      assert(bound.console.exists(_.context))
      assert(bound.files.map(_.context) == Vector(true, false))
      val off = settings(toml("""[logging]
                                |include_context = true
                                |[logging.console]
                                |include_context = false
                                |""".stripMargin))
      assert(off.console.exists(c => !c.context))
      val none = settings(
        toml("[logging.console]\ninclude_context = true\n[logging.files.a]\ndirectory = \"logs\"\n")
      )
      assert(none.console.exists(_.context) && none.files.forall(f => !f.context))
    }
  }

  "R330 Queue limits and strict validation with blame" - {
    "Unknown key fails with config path blame" in {
      val found = blame(bind(toml("[logging.console]\ncolour = \"always\"\n")))
      assert(
        found == Vector(
          Blame("logging.console.colour", "unknown key", Vector(Origin.File("acme.toml")))
        )
      )
    }
    "Invalid rolling or queue limit reports exact key blame" in {
      val queue = blame(bind(toml("[logging.queue]\nmax_bytes = 100\nmax_record_bytes = 200\n")))
      assert(queue.head.path == "logging.queue.max_record_bytes")
      assert(queue.forall(_.sources == Vector(Origin.File("acme.toml"))))
      val stem = blame(bind(toml("[logging.files.main]\ndirectory = \"logs\"\nstem = \"CON\"\n")))
      assert(
        stem == Vector(
          Blame(
            "logging.files.main.stem",
            "invalid log file stem: the text is a reserved Windows device name",
            Vector(Origin.File("acme.toml"))
          )
        )
      )
      // A stem that comes from the name is blamed on the file table.
      val named = blame(bind(toml("[logging.files.CON]\ndirectory = \"logs\"\n")))
      assert(named.map(_.path) == Vector("logging.files.CON"))
      val suffix =
        blame(bind(toml("[logging.files.main]\ndirectory = \"logs\"\nstem = \"app-1\"\n")))
      assert(
        suffix.map(_.rule) ==
          Vector("invalid log file stem: the text must not end with _ or - and digits")
      )
    }
    "Two directories with one handle are one file set (Scala only)" in {
      // A Windows `Path` is such a handle: it ignores the case of the text.
      val section = toml("""[logging.files.a]
                           |directory = "logs"
                           |stem = "shared"
                           |
                           |[logging.files.b]
                           |directory = "Logs"
                           |stem = "shared"
                           |""".stripMargin)
      val found = blame(LoggingConfig.bind(section, posix)(at => Some(at.value.toLowerCase)))
      assert(
        found.map(b => Blame(b.path, b.rule)) == Vector(
          Blame("logging.files.b", "duplicate log file set")
        )
      )
      // And two handles without an equality of their own are still one directory.
      final class Handle
      val same = toml("""[logging.files.a]
                                         |directory = "logs"
                                         |stem = "shared"
                                         |
                                         |[logging.files.b]
                                         |directory = "./logs"
                                         |stem = "shared"
                                         |""".stripMargin)
      assert(
        blame(LoggingConfig.bind(same, posix)(_ => Some(new Handle))).map(_.path) ==
          Vector("logging.files.b")
      )
    }
    "Duplicate enabled file sets are rejected at bind time" in {
      val found = blame(bind(toml("""[logging.files.a]
                                    |directory = "logs"
                                    |stem = "shared"
                                    |
                                    |[logging.files.b]
                                    |directory = "/srv/acme/logs"
                                    |stem = "shared"
                                    |""".stripMargin)))
      assert(
        found.map(b => Blame(b.path, b.rule)) == Vector(
          Blame("logging.files.b", "duplicate log file set")
        )
      )
      // Another format, another stem or a disabled file is another file set.
      val distinct = settings(toml("""[logging.files.a]
                                     |directory = "logs"
                                     |stem = "shared"
                                     |[logging.files.b]
                                     |directory = "logs"
                                     |stem = "shared"
                                     |format = "jsonl"
                                     |[logging.files.c]
                                     |directory = "logs"
                                     |stem = "Shared"
                                     |[logging.files.d]
                                     |directory = "logs"
                                     |stem = "shared"
                                     |enabled = false
                                     |[logging.files.e]
                                     |directory = "Logs"
                                     |stem = "shared"
                                     |""".stripMargin))
      assert(names(distinct) == Vector("file.a", "file.b", "file.c", "file.e"))
    }
    "Queue settings bind limits and a drain limit (pinned test)" in {
      val limits = settings(toml("""[logging.queue]
                                   |max_events = 256
                                   |max_bytes = 65536
                                   |max_record_bytes = 4096
                                   |drain_limit = "12s"
                                   |""".stripMargin)).limits
      assert(limits.events == 256)
      assert(limits.bytes == 65536L)
      assert(limits.record == 4096L)
      assert(limits.deadline.toMillis == 12000L)
    }
    "Equivalent relative and absolute directories are duplicates (pinned test)" in {
      val found = bind(toml("""[logging.files.a]
                              |directory = "logs"
                              |stem = "shared"
                              |
                              |[logging.files.b]
                              |directory = "/srv/acme/./logs/"
                              |stem = "shared"
                              |""".stripMargin))
      assert(paths(found) == Vector("logging.files.b"))
    }
    "Exception paths are relative to the section (pinned test)" in {
      val console = toml("[logging.console]\ncolour = \"always\"\n")
      assert(bind(console, unknown = except("console.colour")).isSuccess)
      assert(paths(bind(console, unknown = except("colour"))) == Vector("logging.console.colour"))
      val queue = toml("[logging.queue]\ncolour = \"always\"\n")
      assert(
        paths(bind(queue, unknown = except("console.colour"))) == Vector("logging.queue.colour")
      )
    }
    "Queue limit failure names one key or both (pinned test)" in {
      val one = blame(bind(toml("[logging.queue]\nmax_bytes = 100\n")))
      assert(one.map(_.path) == Vector("logging.queue.max_bytes"))
      val both = blame(bind(toml("[logging.queue]\nmax_bytes = 100\nmax_record_bytes = 200\n")))
      assert(
        both.map(_.path) == Vector("logging.queue.max_record_bytes", "logging.queue.max_bytes")
      )
      assert(
        both.map(_.rule).distinct ==
          Vector("invalid record byte limit: it must not be more than the queue byte limit")
      )
      // Equal limits are valid.
      assert(
        settings(
          toml("[logging.queue]\nmax_bytes = 200\nmax_record_bytes = 200\n")
        ).limits.record == 200L
      )
    }
    "Queue conflict across two layers names each source (pinned source)" in {
      val config = load(
        Vector(
          RawLayer("base.toml", "[logging.queue]\nmax_bytes = 100\n"),
          RawLayer("prod.toml", "[logging.queue]\nmax_record_bytes = 200\n")
        )
      )
      val found = blame(bind(config.root.section(LoggingConfig.defaultPath)))
      assert(
        found.map(b => b.path -> b.sources) == Vector(
          "logging.queue.max_record_bytes" -> Vector(Origin.File("prod.toml")),
          "logging.queue.max_bytes" -> Vector(Origin.File("base.toml"))
        )
      )
    }
    "Only the record limit above the default queue limit (pinned source)" in {
      val found = blame(bind(toml("[logging.queue]\nmax_record_bytes = 16777216\n")))
      assert(found.map(_.path) == Vector("logging.queue.max_record_bytes"))
      // The limits of the caller's defaults are the other side of the comparison.
      val small = LoggingSettings
        .standard[LogDirectory]
        .withLimits(
          must(Limits.create(8, 64L, 32L, Limits.standard.deadline))
        )
      assert(bind(toml("[logging.queue]\nmax_record_bytes = 64\n"), defaults = small).isSuccess)
      assert(
        paths(bind(toml("[logging.queue]\nmax_record_bytes = 65\n"), defaults = small)) ==
          Vector("logging.queue.max_record_bytes")
      )
      assert(
        paths(bind(toml("[logging.queue]\nmax_bytes = 31\n"), defaults = small)) ==
          Vector("logging.queue.max_bytes")
      )
    }
    "Unknown key policy (pinned source)" in {
      val section = toml("""[logging.extra.depth]
                           |key = 1
                           |[logging.files.main]
                           |directory = "logs"
                           |alias = "x"
                           |""".stripMargin)
      assert(paths(bind(section)) == Vector("logging.extra"))
      assert(bind(section, unknown = UnknownKeys.Allow).isSuccess)
      assert(bind(section, unknown = except("extra", "files.main.alias")).isSuccess)
      assert(
        paths(bind(section, unknown = except("extra.depth"))) == Vector("logging.files.main.alias")
      )
      assert(paths(bind(section, unknown = except("files.main.alias"))) == Vector("logging.extra"))
      // A name is compared as written.
      assert(paths(bind(toml("[logging]\nLevel = \"Debug\"\n"))) == Vector("logging.Level"))
      // A listed path accepts the keys below it, and not a key that only starts with its text.
      assert(
        paths(bind(section, unknown = except("extra.dep", "files.main.alias"))) == Vector(
          "logging.extra.depth"
        )
      )
      // A listed path of a known table accepts each key below it.
      val below = toml("[logging.console]\ncolour = 1\n[logging.console.deep]\nkey = 1\n")
      assert(bind(below, unknown = except("console")).isSuccess)
      assert(
        paths(bind(below, unknown = except("console.deep"))) == Vector("logging.console.colour")
      )
      // The policy `Allow` still checks the values of known keys.
      assert(
        paths(
          bind(toml("[logging]\nlevel = \"loud\"\nextra = 1\n"), unknown = UnknownKeys.Allow)
        ) ==
          Vector("logging.level")
      )
    }
    "Table above an exception path is checked against the paths (pinned source)" in {
      val section = toml("[logging.extra]\ndepth = 1\nother = 2\n")
      assert(paths(bind(section, unknown = except("extra.depth"))) == Vector("logging.extra.other"))
      assert(bind(section, unknown = except("extra.depth", "extra.other")).isSuccess)
      // A key above a listed path that is not a table is unknown.
      val scalar = toml("[logging]\nextra = 1\n")
      assert(paths(bind(scalar, unknown = except("extra.depth"))) == Vector("logging.extra"))
    }
    "Each table must be a table (pinned source)" in {
      assert(
        blame(bind(Some(text("x")))).map(b => Blame(b.path, b.rule)) == Vector(
          Blame("logging", "expected table")
        )
      )
      val rows = Vector(
        "[logging]\nconsole = \"x\"\n" -> "logging.console",
        "[logging]\nqueue = \"x\"\n" -> "logging.queue",
        "[logging]\nfiles = \"x\"\n" -> "logging.files",
        "[logging.files]\nmain = \"x\"\n" -> "logging.files.main",
        "[logging]\ncategories = \"x\"\n" -> "logging.categories",
        "[logging.console]\ncategories = 3\n" -> "logging.console.categories",
        "[logging.files.main]\ndirectory = \"logs\"\ncategories = true\n" -> "logging.files.main.categories"
      )
      rows.foreach { (written, path) =>
        val found = blame(bind(toml(written)))
        assert(
          found.map(b => Blame(b.path, b.rule)) == Vector(Blame(path, "expected table")),
          written
        )
      }
    }
    "Invalid counts, limits and prefixes fail at their keys (pinned source)" in {
      val rows = Vector(
        "[logging.queue]\nmax_events = 0\n" -> Blame(
          "logging.queue.max_events",
          "invalid queue event limit: it must be 1 or more"
        ),
        "[logging.queue]\nmax_events = -5\n" -> Blame(
          "logging.queue.max_events",
          "invalid queue event limit: it must be 1 or more"
        ),
        "[logging.queue]\nmax_events = 4294967296\n" -> Blame(
          "logging.queue.max_events",
          "expected signed 32-bit integer"
        ),
        "[logging.queue]\nmax_bytes = 0\n" -> Blame(
          "logging.queue.max_bytes",
          "invalid queue byte limit: it must be 1 or more"
        ),
        "[logging.queue]\nmax_record_bytes = 0\n" -> Blame(
          "logging.queue.max_record_bytes",
          "invalid record byte limit: it must be 1 or more"
        ),
        "[logging.queue]\nmax_bytes = \"big\"\n" -> Blame(
          "logging.queue.max_bytes",
          "expected signed 64-bit integer"
        ),
        "[logging.categories]\n\"a..b\" = \"Debug\"\n" -> Blame(
          "logging.categories.\"a..b\"",
          "invalid category prefix: prefix must not contain an empty segment ('..')"
        ),
        "[logging.categories]\n\"app.db\" = \"loud\"\n" -> Blame(
          "logging.categories.\"app.db\"",
          "invalid log level: expected Trace, Debug, Information, Warning, Error, Critical, or Off"
        ),
        "[logging.files.main]\ndirectory = \"logs\"\nmax_bytes = 0\n" -> Blame(
          "logging.files.main.max_bytes",
          "invalid file byte limit: the value must be greater than zero"
        ),
        "[logging.files.main]\ndirectory = \"logs\"\nrolling = \"daily\"\nmax_bytes = -1\n" -> Blame(
          "logging.files.main.max_bytes",
          "invalid file byte limit: the value must be greater than zero"
        ),
        "[logging.files.main]\ndirectory = \"logs\"\nretain_files = 0\n" -> Blame(
          "logging.files.main.retain_files",
          "invalid retained file count: the value must be greater than zero"
        ),
        "[logging.files.main]\ndirectory = \"logs\"\nretain_files = \"some\"\n" -> Blame(
          "logging.files.main.retain_files",
          "invalid retain_files: expected a positive integer or \"all\""
        ),
        "[logging.files.main]\ndirectory = \"logs\"\nretain_files = true\n" -> Blame(
          "logging.files.main.retain_files",
          "expected signed 32-bit integer"
        )
      )
      rows.foreach { (written, expected) =>
        val found = blame(bind(toml(written)))
        assert(found.map(b => Blame(b.path, b.rule)) == Vector(expected), written)
      }
      val drain = blame(bind(toml("[logging.queue]\ndrain_limit = \"soon\"\n")))
      assert(drain.map(_.path) == Vector("logging.queue.drain_limit"))
      assert(drain.head.rule.startsWith("invalid time limit"), drain.head.rule)
    }
    "First failure follows the order of the checks (pinned source)" in {
      val file = "[logging.files.main]\ndirectory = \"logs\"\nstem = \"CON\"\n"
      val rows = Vector(
        "[logging]\nlevel = \"bad\"\n[logging.queue]\ncolour = 1\n" -> "logging.level",
        "[logging]\ncolour = 1\nlevel = \"bad\"\n" -> "logging.colour",
        "[logging.categories]\n\"a..b\" = \"Debug\"\n[logging.console]\ncolour = 1\n" -> "logging.categories.\"a..b\"",
        s"[logging.console]\ncolour = 1\n$file" -> "logging.console.colour",
        "[logging.console]\nlevel = \"bad\"\n[logging.console.categories]\n\"a..b\" = \"Debug\"\n" -> "logging.console.level",
        "[logging.console]\nstream = \"bad\"\ncolor = \"bad\"\n" -> "logging.console.stream",
        "[logging.console]\ncolor = \"bad\"\ntheme = \"bad\"\n" -> "logging.console.color",
        "[logging.console]\ntheme = \"bad\"\nlevel = \"bad\"\n" -> "logging.console.theme",
        s"$file[logging.queue]\nmax_events = 0\n" -> "logging.files.main.stem",
        "[logging.files.main]\ndirectory = \"\"\nstem = \"CON\"\n" -> "logging.files.main.directory",
        "[logging.files.main]\ndirectory = \"logs\"\nstem = \"CON\"\nformat = \"bad\"\n" -> "logging.files.main.stem",
        "[logging.files.main]\ndirectory = \"logs\"\nformat = \"bad\"\nmax_bytes = 0\n" -> "logging.files.main.format",
        "[logging.files.main]\ndirectory = \"logs\"\nmax_bytes = 0\nrolling = \"bad\"\n" -> "logging.files.main.max_bytes",
        "[logging.files.main]\ndirectory = \"logs\"\nrolling = \"bad\"\nretain_files = 0\n" -> "logging.files.main.rolling",
        "[logging.files.main]\ndirectory = \"logs\"\nretain_files = 0\nlevel = \"bad\"\n" -> "logging.files.main.retain_files",
        "[logging.queue]\nmax_events = 0\nmax_bytes = 0\n" -> "logging.queue.max_events",
        "[logging.queue]\nmax_bytes = 0\nmax_record_bytes = 0\n" -> "logging.queue.max_bytes",
        "[logging.queue]\nmax_bytes = 100\nmax_record_bytes = 200\ndrain_limit = \"soon\"\n" -> "logging.queue.drain_limit"
      )
      rows.foreach { (written, path) =>
        assert(paths(bind(toml(written))).headOption == Some(path), written)
      }
      // The duplicate check of a file runs after the values of that file.
      val duplicate = bind(toml("""[logging.files.a]
                                  |directory = "logs"
                                  |stem = "shared"
                                  |[logging.files.b]
                                  |directory = "logs"
                                  |stem = "shared"
                                  |level = "bad"
                                  |""".stripMargin))
      assert(paths(duplicate) == Vector("logging.files.b.level"))
    }
    "Failure path starts with the section path (pinned test)" in {
      val config = load(
        Vector(
          RawLayer(
            "acme.toml",
            """[services."worker.a".logging.console]
              |colour = 1
              |[services."worker.a".logging.queue]
              |max_bytes = 100
              |max_record_bytes = 200
              |""".stripMargin
          )
        )
      )
      val section = config.root.section(workerPath)
      assert(
        paths(bind(section, path = workerPath)) == Vector(
          "services.\"worker.a\".logging.console.colour"
        )
      )
      // A violation holds only key paths, so this section path names the record key alone.
      val queue = bind(section, path = workerPath, unknown = UnknownKeys.Allow)
      assert(paths(queue) == Vector("services.\"worker.a\".logging.queue.max_record_bytes"))
      val plain = DecodePath.field("services").field("worker").field("logging")
      assert(
        paths(bind(section, path = plain, unknown = UnknownKeys.Allow)) == Vector(
          "services.worker.logging.queue.max_record_bytes",
          "services.worker.logging.queue.max_bytes"
        )
      )
      assert(paths(bind(section, path = DecodePath.root)) == Vector("console.colour"))
    }
  }

  "R332 Safe failures and Scala rules" - {
    "Failure text holds no configured value (Scala only)" in {
      val marker = "zzmarkerzz"
      val number = "987654321"
      val rows = Vector(
        s"[logging]\nlevel = \"$marker\"\n",
        s"[logging.console]\nstream = \"$marker\"\n",
        s"[logging.console]\ncolor = \"$marker\"\n",
        s"[logging.console]\ntheme = \"$marker\"\n",
        s"[logging.console]\ncolour = \"$marker\"\n",
        s"[logging.console]\nenabled = \"$marker\"\n",
        s"[logging.files.main]\ndirectory = \"logs\"\nstem = \"$marker-1\"\n",
        s"[logging.files.main]\ndirectory = \"logs\"\nstem = \"$marker.x\"\n",
        s"[logging.files.main]\ndirectory = 'C:$marker'\n",
        s"[logging.files.main]\ndirectory = '$marker\\x'\n",
        s"[logging.files.main]\ndirectory = \"logs\"\nformat = \"$marker\"\n",
        s"[logging.files.main]\ndirectory = \"logs\"\nrolling = \"$marker\"\n",
        s"[logging.files.main]\ndirectory = \"logs\"\njson_properties = \"$marker\"\n",
        s"[logging.files.main]\ndirectory = \"logs\"\nretain_files = \"$marker\"\n",
        s"[logging.files.main]\ndirectory = \"logs\"\nretain_files = -$number\n",
        s"[logging.files.main]\ndirectory = \"logs\"\nmax_bytes = -$number\n",
        s"[logging.queue]\nmax_events = -$number\n",
        s"[logging.queue]\nmax_bytes = -$number\n",
        s"[logging.queue]\nmax_record_bytes = ${number}0\n",
        s"[logging.queue]\nmax_bytes = $number\nmax_record_bytes = ${number}0\n",
        s"[logging.queue]\ndrain_limit = \"$marker\"\n",
        s"[logging.categories]\n\"app.db\" = \"$marker\"\n"
      )
      rows.foreach { written =>
        bind(toml(written)) match
          case Result.Failure(error) =>
            val shown = error.toString + error.message
            assert(!shown.contains(marker), shown)
            assert(!shown.contains(number), shown)
          case other => fail(s"expected a failure for $written, got $other")
      }
    }
    "File name must be a sink name (Scala only)" in {
      val file = ConfigValue.Record(
        Map("directory" -> ConfigValue.Text("logs"), "stem" -> ConfigValue.Text("app"))
      )
      val section = ConfigNode.fromValue(
        ConfigValue.Record(Map("files" -> ConfigValue.Record(Map(" " -> file))))
      )
      val found = blame(bind(Some(section)))
      assert(
        found.map(b => Blame(b.path, b.rule)) == Vector(
          Blame(
            "logging.files. ",
            "invalid file name: the name is blank or has a control character"
          )
        )
      )
      // A disabled file is not an output, so its name has no rule.
      val disabled = ConfigNode.fromValue(
        ConfigValue.Record(
          Map(
            "files" -> ConfigValue.Record(
              Map(" " -> ConfigValue.Record(Map("enabled" -> ConfigValue.Flag(false))))
            )
          )
        )
      )
      assert(bind(Some(disabled)).map(_.files.size) == Result.succeed(0))
    }
    "Sibling keys are checked shorter names first (Scala only)" in {
      val keys = bind(toml("[logging.console]\nalphabet = 1\nzeta = 2\n"))
      assert(paths(keys) == Vector("logging.console.zeta"))
      val same = bind(toml("[logging.console]\nzeta = 1\nbeta = 2\n"))
      assert(paths(same) == Vector("logging.console.beta"))
      val prefixes =
        bind(toml("[logging.categories]\n\"a...b\" = \"Debug\"\n\"z..\" = \"Debug\"\n"))
      assert(paths(prefixes) == Vector("logging.categories.\"z..\""))
    }
    "Missing directory names the file table and the field (Scala only)" in {
      val found = blame(bind(toml("[logging.files.main]\nstem = \"app\"\n")))
      assert(
        found == Vector(
          Blame("logging.files.main", "missing field directory", Vector(Origin.File("acme.toml")))
        )
      )
    }
    "Empty exception path accepts every key (Scala only)" in {
      val section = toml("[logging]\nextra = 1\n[logging.console]\ncolour = \"always\"\n")
      assert(bind(section, unknown = UnknownKeys.RejectExcept(Vector(DecodePath.root))).isSuccess)
      assert(
        paths(bind(section, unknown = UnknownKeys.RejectExcept(Vector.empty))) == Vector(
          "logging.extra"
        )
      )
      // An index step names no key of a table.
      val indexed = UnknownKeys.RejectExcept(Vector(DecodePath.field("console").index(0)))
      assert(
        paths(bind(toml("[logging.console]\ncolour = 1\n"), unknown = indexed)) == Vector(
          "logging.console.colour"
        )
      )
    }
    "Queue conflict of values with no source (Scala only)" in {
      val section = ConfigNode.fromValue(
        ConfigValue.Record(
          Map(
            "queue" -> ConfigValue.Record(
              Map("max_bytes" -> ConfigValue.Whole(10), "max_record_bytes" -> ConfigValue.Whole(11))
            )
          )
        )
      )
      val found = blame(bind(Some(section)))
      assert(
        found.map(b => b.path -> b.sources) == Vector(
          "logging.queue.max_record_bytes" -> Vector(Origin.Explicit),
          "logging.queue.max_bytes" -> Vector(Origin.Explicit)
        )
      )
      assert(Origin.Explicit.label == "none")
    }
  }
end SettingsParityTest

object SettingsParityTest:
  /** A failure location: the path text, the rule text and the sources. */
  final case class Blame(path: String, rule: String, sources: Vector[Origin] = Vector.empty)

  type Bound = Result[ConfigError, LoggingSettings[LogDirectory]]

  def absolute(text: String): AbsolutePath =
    must(AbsolutePath.parse(text))

  /** The base directory of the pinned tests. */
  val posix: AbsolutePath = absolute("/srv/acme")

  val workerPath: DecodePath = DecodePath.field("services").field("worker.a").field("logging")

  def prefix(text: String): CategoryPrefix =
    must(CategoryPrefix.parse(text))

  def events(count: Int): Limits =
    must(
      Limits.create(count, Limits.standard.bytes, Limits.standard.record, Limits.standard.deadline)
    )

  def text(value: String): ConfigNode = ConfigNode.fromValue(ConfigValue.Text(value))

  def byteLimit(bytes: Long): FileByteLimit =
    must(FileByteLimit.bytes(bytes))

  /** Keep the newest `count` files. */
  def keep(count: Int): Retention =
    Retention.KeepNewest(
      must(RetainedFileCount.count(count))
    )

  /** A section with one file made from values in code, for a text that TOML cannot hold. */
  def fileSection(name: String, fields: (String, ConfigValue)*): ConfigNode =
    ConfigNode.fromValue(
      ConfigValue.Record(
        Map("files" -> ConfigValue.Record(Map(name -> ConfigValue.Record(fields.toMap))))
      )
    )

  def load(layers: Vector[RawLayer], env: Map[String, String] = Map.empty): MixedConfig =
    MixedConfig.load(layers, envPrefix = Option.when(env.nonEmpty)("ACME"), env = env) match
      case Result.Success(config) => config
      case other => sys.error(s"fixture did not load: $other")

  /** The `logging` section of one file named `acme.toml`, as in the pinned tests. */
  def toml(text: String): Option[ConfigNode] =
    load(Vector(RawLayer("acme.toml", text))).root.section(LoggingConfig.defaultPath)

  def except(paths: String*): UnknownKeys =
    UnknownKeys.RejectExcept(
      paths.toVector.map(_.split('.').foldLeft(DecodePath.root)((path, name) => path.field(name)))
    )

  def bind(
      section: Option[ConfigNode],
      base: AbsolutePath = posix,
      path: DecodePath = LoggingConfig.defaultPath,
      defaults: LoggingSettings[LogDirectory] = LoggingSettings.standard[LogDirectory],
      unknown: UnknownKeys = UnknownKeys.Reject
  ): Bound = LoggingConfig.bind(section, base, path, defaults, unknown)(Some(_))

  def settings(
      section: Option[ConfigNode],
      base: AbsolutePath = posix,
      path: DecodePath = LoggingConfig.defaultPath,
      defaults: LoggingSettings[LogDirectory] = LoggingSettings.standard[LogDirectory]
  ): LoggingSettings[LogDirectory] =
    bind(section, base, path, defaults) match
      case Result.Success(bound) => bound
      case other => sys.error(s"expected settings, got $other")

  def names(settings: LoggingSettings[LogDirectory]): Vector[String] =
    settings.files.map(_.name.value)

  /** Each location of a failure, in order. */
  def blame(result: Result[ConfigError, Any]): Vector[Blame] = result match
    case Result.Failure(ConfigError.Decode(key, reason, sources)) =>
      Vector(Blame(key.dotted, reason.rule, sources))
    case Result.Failure(ConfigError.DecodeAt(path, reason, sources)) =>
      Vector(Blame(path.render, reason.rule, sources))
    case Result.Failure(ConfigError.Validation(first, rest)) =>
      (first +: rest).flatMap(issue =>
        (issue.first +: issue.rest).map(at => Blame(at.value.dotted, issue.rule, Vector(at.origin)))
      )
    case other => sys.error(s"expected a binding failure, got $other")

  def paths(result: Result[ConfigError, Any]): Vector[String] = blame(result).map(_.path)

  /** The first test of `bind_test.mbt` with two layers: a base file and an override. */
  val layered: Option[ConfigNode] =
    load(
      Vector(
        RawLayer(
          "base.toml",
          """[logging]
            |level = "Information"
            |include_context = true
            |
            |[logging.categories]
            |"morphir.build" = "debug"
            |"noisy.dep" = "OFF"
            |
            |[logging.console]
            |stream = "stdout"
            |color = "always"
            |theme = "plain"
            |""".stripMargin
        ),
        RawLayer("override.toml", "[logging]\nlevel = \"Warning\"\n", Some(Origin.Explicit))
      )
    ).root.section(LoggingConfig.defaultPath)

  val namedBase: String =
    """[logging.files.main]
      |directory = "logs"
      |format = "jsonl"
      |json_properties = "named_object"
      |rolling = "daily_and_size"
      |max_bytes = 2048
      |retain_files = 7
      |
      |[logging.files.trace]
      |directory = "/var/log/acme"
      |stem = "traces"
      |format = "text"
      |rolling = "daily"
      |retain_files = "all"
      |include_context = true
      |""".stripMargin

  /** The named file fixture of `bind_test.mbt`: a base file and a production overlay. */
  val named: Option[ConfigNode] =
    load(
      Vector(
        RawLayer("base.toml", namedBase),
        RawLayer(
          "prod.toml",
          """[logging.files.main]
            |level = "Warning"
            |
            |[logging.files.trace]
            |enabled = false
            |""".stripMargin
        )
      )
    ).root.section(LoggingConfig.defaultPath)

  /** The quoted key fixture of `bind_test.mbt`. */
  val worker: Option[ConfigNode] =
    load(
      Vector(
        RawLayer(
          "acme.toml",
          """[services."worker.a".logging]
            |level = "Warning"
            |
            |[services."worker.a".logging.categories]
            |"morphir.worker" = "Debug"
            |
            |[services."worker.a".logging.console]
            |enabled = false
            |
            |[services."worker.a".logging.files.worker]
            |directory = "logs"
            |""".stripMargin
        )
      )
    ).root.section(workerPath)
end SettingsParityTest
