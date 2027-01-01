package moonrockz.lander.programs

import java.nio.file.{Files, Path}
import kyo.{Path as _, *}
import kyo.test.*
import moonrockz.lander.logging.FileFormat

/** The tests of `tests/logging-sinks-acceptance` of `moonrockz/moon-lander` whose program reads a
  * configuration file, with their pinned names.
  */
abstract class ConfiguredProgramsContract extends ProcessContract:
  import ProcessContract.*

  /** Run `scenario` with `toml` as the file `acme.toml`, and check the result and the directory. */
  private def configured(scenario: ConfiguredScenario, code: Int, toml: String)(
      check: (Ran, Path) => Unit
  )(using AssertScope): Unit < Async =
    inDirectory { directory =>
      val _ = Files.writeString(directory.resolve("acme.toml"), toml)
      program.run(Program.Configure(scenario, portable(directory))).map { ran =>
        assert(ran.code == code, ran.toString)
        check(ran, directory)
      }
    }

  private val malformed = "not valid toml = [[\n"

  "R628 config-driven host keeps --help, malformed file, and invalid logging config side-effect-free" - {
    def untouched(directory: Path)(using AssertScope) =
      assert(names(directory) == Vector("acme.toml"), names(directory).toString)

    "help beside a malformed file" in
      configured(ConfiguredScenario.Help, 0, malformed) { (ran, directory) =>
        assert(ran.out.contains("--log-level") && ran.err.isEmpty, ran.toString)
        untouched(directory)
      }
    "a malformed file" in
      configured(ConfiguredScenario.Bad, 2, malformed) { (ran, directory) =>
        assert(ran.err.contains("acme.toml") && ran.out.isEmpty, ran.toString)
        untouched(directory)
      }
    "an unknown key of the logging section" in
      configured(
        ConfiguredScenario.Bad,
        2,
        """[logging.console]
          |colour = "always"
          |
          |[logging.files.main]
          |directory = "logs"
          |""".stripMargin
      ) { (ran, directory) =>
        assert(ran.err.contains("logging.console.colour") && ran.out.isEmpty, ran.toString)
        untouched(directory)
      }
  }

  "R628 config-driven host applies CLI --log-level override and drains JSONL v2 files" in
    configured(
      ConfiguredScenario.CommandLine,
      0,
      """[logging]
        |level = "Warning"
        |include_context = true
        |
        |[logging.console]
        |color = "never"
        |
        |[logging.files.main]
        |directory = "logs"
        |format = "jsonl"
        |json_properties = "named_object"
        |rolling = "daily"
        |""".stripMargin
    ) { (ran, directory) =>
      assert(ran.err.contains("CLI override enabled debug {RunId=cfg-1}"), ran.toString)
      val logs = directory.resolve("logs")
      val records = lines(read(logs, "main", FileFormat.JsonLines)).map(ujson.read(_))
      val own = records.filter(_("category").str == "morphir.build")
      assert(own.size == 1, records.toString)
      assert(own.head("schemaVersion").num == 2)
      assert(own.head("level").str == "Debug")
      assert(own.head("message").str == "CLI override enabled debug")
      assert(own.head("properties")("RunId").str == "cfg-1")
      assertNoOwner(logs)
    }

  "R628 config-driven host preserves running signal, early hosted close, and completion" in
    configured(
      ConfiguredScenario.Signal,
      0,
      """[logging]
        |level = "Information"
        |
        |[logging.console]
        |enabled = false
        |
        |[logging.files.main]
        |directory = "logs"
        |rolling = "daily"
        |""".stripMargin
    ) { (ran, directory) =>
      assert(
        lines(ran.out) ==
          Vector("""{"reason":"signal","exit_code":0,"hooks":2,"commands":1,"closed":true}"""),
        ran.toString
      )
      assert(ran.err.isEmpty, ran.err)
      val logs = directory.resolve("logs")
      val text = read(logs, "main", FileFormat.Text)
      assert(text.contains("factory.configured") && text.contains("command.running"), text)
      assertNoOwner(logs)
    }
end ConfiguredProgramsContract
