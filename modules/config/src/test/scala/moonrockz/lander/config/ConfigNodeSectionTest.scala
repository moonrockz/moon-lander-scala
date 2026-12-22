package moonrockz.lander.config

import kyo.test.*
import moonrockz.lander.config.ConfigValue.{Record, Sequence, Text, Whole}

/** `ConfigNode.section` finds the node at a decode path, also below a name that a `KeyPath` cannot
  * hold.
  */
class ConfigNodeSectionTest extends Test[Any]:
  private val root = ConfigNode.fromValue(
    Record(
      Map(
        "services" -> Record(
          Map("worker.a" -> Record(Map("logging" -> Record(Map("level" -> Text("Debug"))))))
        ),
        "ports" -> Sequence(Vector(Whole(80), Whole(443)))
      )
    )
  )

  "R327 a section is the node at a path of field steps" in {
    val path = DecodePath.field("services").field("worker.a").field("logging")
    val section = root.section(path).getOrElse(fail("expected the logging section"))
    assert(section.fields.keySet == Set("level"))
    assert(root.section(path.field("level")).map(_.value) == Some(Value.Text("Debug")))
    assert(path.toKeyPath.isEmpty)
    // The path with no step is the node itself.
    assert(root.section(DecodePath.root).map(_.fields.keySet) == Some(Set("services", "ports")))
  }
  "R327 a missing field and an index step give no section" in {
    assert(root.section(DecodePath.field("services").field("worker")).isEmpty)
    assert(root.section(DecodePath.field("absent").field("logging")).isEmpty)
    assert(
      root
        .section(
          DecodePath.field("services").field("worker.a").field("logging").field("level").field("x")
        )
        .isEmpty
    )
    assert(root.section(DecodePath.field("ports")).isDefined)
    assert(root.section(DecodePath.field("ports").index(0)).isEmpty)
    assert(root.section(DecodePath.root.index(0)).isEmpty)
  }
end ConfigNodeSectionTest
