package moonrockz.lander

import java.nio.file.Files
import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*

class TomlConfigTest extends Test[Any]:
  "R1 Read nested tables without reinterpreting quoted dotted keys" in {
    val parsed = TomlConfig.parse("\"greeting.name\" = 123\n[greeting]\nname = \"Grace\"")
    assert(
      parsed == Result.succeed(
        Map(
          "greeting.name" -> Value.Integer,
          "greeting" -> Value.Table(Map("name" -> Value.Text("Grace")))
        )
      )
    )
  }
  "R1 Reject duplicates and malformed TOML without parser excerpts" in {
    for text <- List("name = 1\nname = 2", "name = \"sentinel") do
      assert(TomlConfig.parse(text) == Result.fail(FileProblem.InvalidToml))
  }
  "R1 Distinguish unreadable, absent and unsupported files" in {
    val dir = Files.createTempDirectory("hello")
    val unreadable = Files.createDirectory(dir.resolve("folder.toml"))
    try
      assert(TomlConfig.read(dir, "folder.toml") == Result.fail(FileProblem.Unreadable))
      assert(TomlConfig.read(dir, "missing.toml") == Result.fail(FileProblem.Missing))
      assert(TomlConfig.read(dir, "other.yaml") == Result.fail(FileProblem.UnsupportedFormat))
    finally
      Files.delete(unreadable)
      Files.delete(dir)
  }
end TomlConfigTest
