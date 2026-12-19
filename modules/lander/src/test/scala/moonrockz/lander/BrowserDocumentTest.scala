package moonrockz.lander

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*

class BrowserDocumentTest extends Test[Any]:
  "R58 JVM baseline for WEB-1 typed documents and independent diagnostics" in {
    val text = """large=9007199254740993
min=-9223372036854775808
max=9223372036854775807
"a.b"=1
a.b=2
[profiles]
active=["metrics"]
"""
    val expected = Map(
      "large" -> Value.Whole(9007199254740993L),
      "min" -> Value.Whole(Long.MinValue),
      "max" -> Value.Whole(Long.MaxValue),
      "a.b" -> Value.Whole(1),
      "a" -> Value.Table(Map("b" -> Value.Whole(2))),
      "profiles" -> Value.Table(Map("active" -> Value.Elements(Vector(Value.Text("metrics")))))
    )
    assert(TomlConfig.parseDocument(text) == Result.succeed(expected))
    val malformed = "[server]\nport = ]"
    for input <- List("x=9223372036854775808", "a=1\na=2", malformed) do
      assert(TomlConfig.parseDocument(input) == Result.fail(FileProblem.InvalidToml))
    val position = org.tomlj.Toml.parse(malformed).errors().get(0).position()
    assert(position.line() == 2 && position.column() == 8)
  }
end BrowserDocumentTest

class JvmBrowserReplayTest extends Test[Any]:
  "R58 parse the common browser bundle on the JVM" in
    assert(
      moonrockz.lander.cases.BrowserCases.verify(Some(TomlConfig.parseDocument)).distinct.size == 6
    )
