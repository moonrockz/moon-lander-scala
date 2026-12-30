package moonrockz.lander.logging

import kyo.test.*
import moonrockz.lander.config.{ConfigNode, ConfigValue}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.testkit.must

class SettingsTest extends Test[Any]:
  import ConfigValue.*
  private val base = must(AbsolutePath.parse("/srv/acme"))
  private def bind(fields: (String, ConfigValue)*) =
    LoggingSettings.bind(Some(ConfigNode.fromValue(Record(fields.toMap))), base)(Some(_))
  private val dir = "directory" -> Text("logs")
  "R31 strict nested binding" in {
    val standard = LoggingSettings.bind(None, base)(Some(_)).getOrElse(fail("defaults"))
    assert(standard.console.exists(_.stream == Stream.Stderr) && standard.files.isEmpty)
    assert(bind("console" -> Record(Map("colour" -> Text("always")))).isFailure)
    assert(bind("queue" -> Record(Map("max_events" -> Whole(0)))).isFailure)
    assert(
      bind(
        "queue" -> Record(Map("max_bytes" -> Whole(10), "max_record_bytes" -> Whole(11)))
      ).isFailure
    )
    val file = Record(Map(dir, "stem" -> Text("app")))
    assert(bind("files" -> Record(Map("one" -> file, "two" -> file))).isFailure)
    assert(
      List("app_001", "app-1", "CON", "_a", "a.b", "", "a" * 65).forall(Stem.parse(_).isFailure)
    )
    val settings = bind(
      "categories" -> Record(Map("app.db" -> Text("Debug"))),
      "files" -> Record(Map("audit" -> file))
    ).getOrElse(fail("rules"))
    assert(settings.rules.allows(Some("app.db.connect"), Level.Debug))
    assert(!settings.rules.allows(Some("app.dba"), Level.Debug))
    val other = Record(Map("directory" -> Text("other"), "stem" -> Text("app")))
    val named = bind("files" -> Record(Map("one" -> file, "two" -> other))).getOrElse(fail("names"))
    assert(named.files.map(_.name.value) == Vector("file.one", "file.two"))
    assert(bind("files" -> Record(Map(" " -> file))).isFailure)
    assert(settings.files.head.stem.value == "app")
  }
end SettingsTest
