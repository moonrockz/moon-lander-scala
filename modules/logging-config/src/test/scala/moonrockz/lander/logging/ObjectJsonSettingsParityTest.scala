package moonrockz.lander.logging

import kyo.Async
import kyo.test.*

/** The property layout of JSON records as a configuration selects it. The rows about the record are
  * in `ObjectJsonParityTest` of `moon-lander-logging`.
  */
class ObjectJsonSettingsParityTest extends Test[Async]:
  import ObjectJsonParityTest.{at, info, logged}
  import SettingsParityTest.{bind, blame, settings, toml, Blame}

  "R333 Opt-in object format" - {
    "Existing default" in {
      val event = info("{path} {level}", Arg("/repo/morphir.toml"), Arg("event value"))
      val file =
        settings(
          toml("[logging.files.audit]\ndirectory = \"logs\"\nformat = \"jsonl\"\n")
        ).files.head
      assert(file.properties == JsonProperties.OrderedArray)
      assert(file.render(at(event)) == Format.json(at(event)))
    }
  }

  "R336 Public rolling sink selection" - {
    "Select named properties for a rolling JSON file (pinned test)" in {
      val file = settings(toml("""[logging.files.diagnostics]
                                 |directory = "/var/log/acme"
                                 |format = "jsonl"
                                 |json_properties = "named_object"
                                 |""".stripMargin)).files.head
      assert(file.directory.value == "/var/log/acme" && file.stem.value == "diagnostics")
      assert(file.properties == JsonProperties.NamedObject)
      assert(file.format == FileFormat.JsonLines)
    }
    "JSON policies share file ownership and default to the ordered array (pinned test)" in {
      val legacy =
        "[logging.files.legacy]\ndirectory = \"/logs\"\nstem = \"diagnostics\"\nformat = \"jsonl\"\n"
      val object2 = "[logging.files.named]\ndirectory = \"/logs\"\nstem = \"diagnostics\"\n" +
        "format = \"jsonl\"\njson_properties = \"named_object\"\n"
      val first = settings(toml(legacy)).files.head
      val second = settings(toml(object2)).files.head
      assert(first.properties == JsonProperties.OrderedArray)
      assert(second.properties == JsonProperties.NamedObject)
      // One file set: the policy is no part of the directory, the stem or the format.
      assert(first.directory.value == second.directory.value && first.stem == second.stem)
      assert(first.format == second.format)
      // Files are read shorter names first, so `legacy` is the second file of the set.
      assert(
        blame(bind(toml(legacy + object2))).map(b => Blame(b.path, b.rule)) ==
          Vector(Blame("logging.files.legacy", "duplicate log file set"))
      )
    }
    "The policy does not change text rendering (Scala only)" in {
      def file(format: String, policy: String, context: Boolean) =
        settings(toml(s"""[logging.files.audit]
                         |directory = "logs"
                         |format = "$format"
                         |json_properties = "$policy"
                         |include_context = $context
                         |""".stripMargin)).files.head
      logged(_.withProperty("Target", "native").info("Built {Target}", Arg("wasm"))).map { event =>
        val record = at(event)
        Vector(false, true).foreach { context =>
          val text = file("text", "named_object", context).render(record)
          assert(text == file("text", "ordered_array", context).render(record))
          assert(text == Format.text(record, context))
          assert(text.contains("Target=native") == context)
        }
        val v2 = file("jsonl", "named_object", false).render(record)
        val v1 = file("jsonl", "ordered_array", false).render(record)
        assert(v2 == Format.json(record, JsonProperties.NamedObject))
        assert(v1 == Format.json(record, JsonProperties.OrderedArray))
        assert(ujson.read(v2)("schemaVersion") == ujson.Num(2))
        assert(ujson.read(v1)("schemaVersion") == ujson.Num(1))
      }
    }
  }
end ObjectJsonSettingsParityTest
