package moonrockz.lander.logging

import kyo.{Async, Instant, Schema, Sync, <}
import kyo.test.*
import moonrockz.lander.logging.Level.*

/** One group for each requirement of the pinned `object-json-properties` specification of
  * `moonrockz/moon-lander`, and one leaf for each scenario with the pinned values. A leaf marked
  * "(pinned test)" asserts rows of the pinned source tests that no scenario names. A leaf marked
  * "(Scala only)" asserts a rule that the port adds. Each record is decoded with `ujson`, which
  * shares no code with the formatter. The leaves of R336 that need a file are in
  * `ObjectJsonFilesTest` of `moon-lander`.
  */
class ObjectJsonParityTest extends Test[Async]:
  import ObjectJsonParityTest.*
  import SettingsParityTest.{bind, blame, settings, toml, Blame}

  "R333 Opt-in object format" - {
    "Direct lookup without metadata collision" in {
      val record = named(
        LogEvent.bind(
          Warning,
          None,
          "{path} {level}",
          Seq(Arg("/repo/morphir.toml"), Arg("event value"))
        )
      )
      assert(record("schemaVersion") == ujson.Num(2))
      assert(record("properties")("path") == ujson.Str("/repo/morphir.toml"))
      assert(record("properties")("level") == ujson.Str("event value"))
      assert(record("level") == ujson.Str("Warning"))
    }
    "Existing default" in {
      val event = info("{path} {level}", Arg("/repo/morphir.toml"), Arg("event value"))
      val line = Format.json(at(event))
      assert(line == Format.json(at(event), JsonProperties.OrderedArray))
      val record = ujson.read(line)
      assert(record("schemaVersion") == ujson.Num(1))
      assert(
        record("properties") == ujson.read(
          """[{"name":"path","value":"/repo/morphir.toml"},{"name":"level","value":"event value"}]"""
        )
      )
      assert(!record.obj.contains("duplicateProperties"))
      val file =
        settings(
          toml("[logging.files.audit]\ndirectory = \"logs\"\nformat = \"jsonl\"\n")
        ).files.head
      assert(file.properties == JsonProperties.OrderedArray)
      assert(file.render(at(event)) == line)
    }
    "Named JSON with complete duplicate history (pinned test)" in {
      val record = named(
        info(
          "{path} {path} {level}",
          Arg("/repo/morphir.toml"),
          Arg("/repo/app/morphir.toml"),
          Arg("event value")
        )
      )
      assert(record("schemaVersion") == ujson.Num(2))
      assert(record("level") == ujson.Str("Information"))
      assert(
        record("properties") == ujson.read(
          """{"path":"/repo/app/morphir.toml","level":"event value"}"""
        )
      )
      assert(
        record("duplicateProperties") == ujson.read(
          """{"path":["/repo/morphir.toml","/repo/app/morphir.toml"]}"""
        )
      )
    }
    "Registry consumer reads the last path (pinned test)" in {
      val event = info("{path} {path} {array}", Arg("first"), Arg("last"), oneAndNull)
      val record = named(event)
      assert(record("schemaVersion") == ujson.Num(2))
      assert(record("properties") == ujson.read("""{"path":"last","array":[1,null]}"""))
      assert(record("duplicateProperties") == ujson.read("""{"path":["first","last"]}"""))
      val legacy = ordered(event)
      assert(legacy("schemaVersion") == ujson.Num(1))
      assert(legacy("properties").arr.size == 3)
    }
    "Properties with metadata names stay inside properties (Scala only)" in {
      val template = metadataKeys.map(key => s"{$key}").mkString(" ")
      val values = metadataKeys.indices.map(index => s"p$index")
      val event = LogEvent.bind(Information, Some("app"), template, values.map(Arg(_)))
      val record = named(event)
      assert(
        record("properties") ==
          ujson.Obj.from(metadataKeys.zip(values).map((key, value) => key -> ujson.Str(value)))
      )
      assert(keys(record("properties")) == metadataKeys)
      assert(record("schemaVersion") == ujson.Num(2))
      assert(record("timestamp") == ujson.Str(at(event).utc))
      assert(record("level") == ujson.Str("Information"))
      assert(record("category") == ujson.Str("app"))
      assert(record("messageTemplate") == ujson.Str(template))
      assert(record("message") == ujson.Str(values.mkString(" ")))
      assert(record("error") == ujson.Null)
      assert(keys(record) == metadataKeys.filterNot(_ == "duplicateProperties"))
    }
    "Record keys keep the pinned order (pinned source)" in {
      val repeated = named(info("{a} {a}", Arg(1), Arg(2)))
      val unique = named(info("{a}", Arg(1)))
      assert(keys(repeated) == metadataKeys)
      assert(keys(unique) == metadataKeys.filterNot(_ == "duplicateProperties"))
      assert(keys(ordered(info("{a} {a}", Arg(1), Arg(2)))) == keys(unique))
    }
    "Event lookup keeps the first occurrence (pinned source)" in {
      val event = info("{path} {path}", Arg("first"), Arg("second"))
      assert(event.property("path").map(_.json) == Some("\"first\""))
      assert(named(event)("properties")("path") == ujson.Str("second"))
    }
    "Named properties run on all targets" in {
      // The same bytes on each target: the README event of the pinned source at the first instant.
      val event = info(
        "{path} {path} {level}",
        Arg("/repo/morphir.toml"),
        Arg("/repo/app/morphir.toml"),
        Arg("event value")
      )
      assert(
        Format.json(at(event), JsonProperties.NamedObject) ==
          """{"schemaVersion":2,"timestamp":"1970-01-01T00:00:00.000Z","level":"Information",""" +
          """"category":null,"messageTemplate":"{path} {path} {level}",""" +
          """"message":"/repo/morphir.toml /repo/morphir.toml event value",""" +
          """"properties":{"path":"/repo/app/morphir.toml","level":"event value"},""" +
          """"duplicateProperties":{"path":["/repo/morphir.toml","/repo/app/morphir.toml"]},""" +
          """"error":null}""" + "\n"
      )
    }
  }

  "R334 Last value and complete duplicate history" - {
    "Interleaved repeated names" in {
      val record = named(
        info(
          "{path} {user} {command} {path} {count} {command} {path}",
          Arg("/a"),
          Arg("ada"),
          Arg("build"),
          Arg("/b"),
          Arg(2),
          Arg("test"),
          Arg("/c")
        )
      )
      assert(
        record("properties") ==
          ujson.read("""{"path":"/c","user":"ada","command":"test","count":2}""")
      )
      assert(
        record("duplicateProperties") ==
          ujson.read("""{"path":["/a","/b","/c"],"command":["build","test"]}""")
      )
    }
    "Object properties retain last values and complete interleaved histories (pinned test)" in {
      val event = info(
        "{path} {level} {path} {onlyArray} {path} {level} {duplicateProperties}",
        Arg("first"),
        Arg("event"),
        nothing,
        oneAndNull,
        nested,
        Arg(false),
        Arg("inside")
      )
      val record = named(event)
      assert(record("schemaVersion") == ujson.Num(2))
      assert(record("level") == ujson.Str("Information"))
      assert(
        record("properties") == ujson.read(
          """{"path":{"nested":[true,2]},"level":false,"onlyArray":[1,null],"duplicateProperties":"inside"}"""
        )
      )
      assert(
        record("duplicateProperties") == ujson.read(
          """{"path":["first",null,{"nested":[true,2]}],"level":["event",false]}"""
        )
      )
      // The record of schema version 1 stays ordered and complete.
      val legacy = ordered(event)
      assert(legacy("schemaVersion") == ujson.Num(1))
      assert(legacy("properties").arr.size == 7)
    }
    "No repeated names" in {
      val rows = Vector(
        info("{array} {object} {null}", json(Vector(1, 2)), json(EmptyJson()), nothing) ->
          """{"array":[1,2],"object":{},"null":null}""",
        info("empty") -> "{}"
      )
      rows.foreach { (event, expected) =>
        val record = named(event)
        assert(record("properties") == ujson.read(expected), expected)
        assert(!record.obj.contains("duplicateProperties"), expected)
      }
      assert(true)
    }
    "A null last value wins (pinned test)" in {
      val record = named(info("{value} {value} {text}", Arg(1), nothing, Arg(awkward)))
      assert(record("properties")("value") == ujson.Null)
      assert(record("duplicateProperties") == ujson.read("""{"value":[1,null]}"""))
    }
    "Names keep the order of their first occurrence (pinned source)" in {
      val record = named(info("{b} {a} {b} {c} {a}", Arg(1), Arg(2), Arg(3), Arg(4), Arg(5)))
      assert(keys(record("properties")) == Vector("b", "a", "c"))
      assert(keys(record("duplicateProperties")) == Vector("b", "a"))
      assert(record("properties") == ujson.read("""{"b":3,"a":5,"c":4}"""))
      assert(record("duplicateProperties") == ujson.read("""{"b":[1,3],"a":[2,5]}"""))
    }
  }

  "R335 Preserve JSON values" - {
    "Scala values write the pinned JSON values (Scala only)" in {
      // The JSON text of each upstream fixture value in its Scala form.
      assert(LogValue.empty.json == "null")
      assert(LogValue.encode(Vector[Option[Int]](Some(1), None)).json == "[1,null]")
      assert(LogValue.encode(NestedJson(Vector(true, 2))).json == """{"nested":[true,2]}""")
      assert(LogValue.encode(ItemsJson(Vector(false, 2))).json == """{"items":[false,2]}""")
      assert(
        LogValue.encode(Vector[Option[Int | FlagJson]](Some(1), None, Some(FlagJson(true)))).json ==
          """[1,null,{"nested":true}]"""
      )
      assert(LogValue.encode(EmptyJson()).json == "{}")
      assert(LogValue.encode(Vector(1, 2)).json == "[1,2]")
      assert(LogEncoder[Double].encode(2.5).json == "2.5")
      assert(LogEncoder[Boolean].encode(true).json == "true")
    }
    "Mixed duplicate values" in {
      val record = named(info("{path} {path} {path}", nothing, oneAndNull, nested))
      assert(record("properties") == ujson.read("""{"path":{"nested":[true,2]}}"""))
      assert(
        record("duplicateProperties") ==
          ujson.read("""{"path":[null,[1,null],{"nested":[true,2]}]}""")
      )
    }
    "One array-valued property" in {
      val record = named(info("{onlyArray}", oneAndNull))
      assert(record("properties") == ujson.read("""{"onlyArray":[1,null]}"""))
      assert(!record.obj.contains("duplicateProperties"))
    }
    "Each JSON type keeps its type (pinned test)" in {
      val record = named(firstPinnedEvent)
      assert(record("properties") == ujson.read(firstPinnedProperties))
      assert(!record.obj.contains("duplicateProperties"))
      assert(ordered(firstPinnedEvent)("properties").arr.size == 6)
    }
    "Strings remain one physical JSON line (pinned test)" in {
      val event = info("{value} {value} {text}", Arg(1), nothing, Arg(awkward))
      JsonProperties.values.foreach { mode =>
        val line = Format.json(at(event), mode)
        assert(line.count(_ == '\n') == 1 && line.endsWith("\n"), mode.toString)
        assert(!line.contains('\r') && !line.contains('\u001b'), mode.toString)
      }
      assert(named(event)("properties")("text") == ujson.Str(awkward))
      assert(ordered(event)("properties")(2)("value") == ujson.Str(awkward))
    }
    "Names use JSON escapes (Scala only)" in {
      val name = "a\"b\n\u001b \u00e9"
      logged(
        _.withProperty(name, 1).withProperty("__proto__", true).withProperty(name, 2).info("x")
      ).map { event =>
        JsonProperties.values.foreach { mode =>
          val line = Format.json(at(event), mode)
          assert(line.count(_ == '\n') == 1 && line.endsWith("\n"), mode.toString)
          assert(!line.contains('\u001b'), mode.toString)
        }
        assert(keys(named(event)("properties")) == Vector(name, "__proto__"))
        assert(named(event)("properties")(name) == ujson.Num(2))
        // The repeated name is a key of the history, in the file record and in the console payload.
        val both = ujson.Arr(ujson.Num(1), ujson.Num(2))
        assert(named(event)("duplicateProperties")(name) == both)
        val payload =
          ConsolePayload
            .split(ConsolePayload.render(at(event), context = true))
            ._2
            .map(ujson.read(_))
        assert(payload.map(_("duplicateProperties")(name)) == Some(both))
        assert(payload.map(data => keys(data("properties"))) == Some(Vector(name, "__proto__")))
        assert(
          ordered(event)("properties").arr.map(_("name").str).toVector ==
            Vector(name, "__proto__", name)
        )
      }
    }
    "Numbers that are not finite stay null in both schemas" in {
      val event = info(
        "{n} {n} {list}",
        Arg(Double.NaN),
        Arg(Double.PositiveInfinity),
        json(Vector(Double.NegativeInfinity, 1.5))
      )
      val record = named(event)
      assert(record("properties") == ujson.read("""{"n":null,"list":[null,1.5]}"""))
      assert(record("duplicateProperties") == ujson.read("""{"n":[null,null]}"""))
      assert(
        ordered(event)("properties").arr.map(_("value")).toVector ==
          Vector(ujson.Null, ujson.Null, ujson.read("[null,1.5]"))
      )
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

  "R337 Context property precedence in named JSON" - {
    "Event property overrides inner context and outer context" in
      logged(
        _.withProperty("Target", "native")
          .withProperty("Target", "js")
          .info("Building {Target}", Arg("wasm"))
      ).map { event =>
        val record = named(event)
        assert(record("properties")("Target") == ujson.Str("wasm"))
        assert(record("duplicateProperties")("Target") == ujson.read("""["native","js","wasm"]"""))
      }
    "Unique context properties do not create duplicateProperties" in
      logged(_.withProperty("RequestId", "req-42").info("Loaded {Count}", Arg(3))).map { event =>
        val line = Format.json(at(event), JsonProperties.NamedObject)
        assert(
          line.contains("""'properties':{'RequestId':'req-42','Count':3}""".replace('\'', '"'))
        )
        val record = ujson.read(line)
        assert(record("properties") == ujson.read("""{"RequestId":"req-42","Count":3}"""))
        assert(keys(record("properties")) == Vector("RequestId", "Count"))
        assert(!record.obj.contains("duplicateProperties"))
      }
    "Context property named level cannot overwrite record metadata" in
      logged(_.withProperty("level", "custom").info("Building")).map { event =>
        val record = named(event)
        assert(record("level") == ujson.Str("Information"))
        assert(record("properties")("level") == ujson.Str("custom"))
        assert(!record.obj.contains("duplicateProperties"))
      }
    "Precedence and metadata isolation in one record (pinned test)" in
      logged(
        _.withProperty("Target", "native")
          .withProperty("level", "custom")
          .withProperty("Target", "js")
          .info("Building {Target}", Arg("wasm"))
      ).map { event =>
        val record = named(event)
        assert(record("schemaVersion") == ujson.Num(2))
        assert(record("level") == ujson.Str("Information"))
        assert(record("properties") == ujson.read("""{"Target":"wasm","level":"custom"}"""))
        assert(keys(record("properties")) == Vector("Target", "level"))
        assert(
          record("duplicateProperties") == ujson.read("""{"Target":["native","js","wasm"]}""")
        )
      }
    "Ordered array writes context before event properties (pinned test)" in
      logged(_.withProperty("RequestId", "req-42").info("Loaded {Count}", Arg(3))).map { event =>
        val record = ordered(event)
        assert(record("schemaVersion") == ujson.Num(1))
        assert(
          record("properties") == ujson.read(
            """[{"name":"RequestId","value":"req-42"},{"name":"Count","value":3}]"""
          )
        )
      }
  }
end ObjectJsonParityTest

/** `{ "nested": [true, 2] }` of the pinned tests. The fixture classes are at the top level: the
  * schema of a class inside a test object waits for that object, and two suites that start together
  * would then wait for each other.
  */
final case class NestedJson(nested: Vector[Boolean | Int]) derives Schema

/** `{ "nested": true }` of the pinned acceptance program. */
final case class FlagJson(nested: Boolean) derives Schema

/** `{ "items": [false, 2] }` of the pinned acceptance program. */
final case class ItemsJson(items: Vector[Boolean | Int]) derives Schema

/** `{}` of the pinned tests. */
final case class EmptyJson() derives Schema

object ObjectJsonParityTest:
  /** The keys of a record of schema version 2 with a repeated name, in the pinned order. */
  val metadataKeys: Vector[String] = Vector(
    "schemaVersion",
    "timestamp",
    "level",
    "category",
    "messageTemplate",
    "message",
    "properties",
    "duplicateProperties",
    "error"
  )

  /** The text of the pinned test: two letters outside ASCII, LF, CR, U+001B, `"` and `\`. */
  val awkward: String = "\u00e9 \ud83d\ude00\n\r\u001b\"\\"

  def json[A: Schema](value: A): Arg = Arg(LogValue.encode(value))

  /** `Json::null()`. */
  val nothing: Arg = Arg(LogValue.empty)

  /** `[1, Json::null()]`. */
  val oneAndNull: Arg = json(Vector[Option[Int]](Some(1), None))

  /** `{ "nested": [true, 2] }`. */
  val nested: Arg = json(NestedJson(Vector(true, 2)))

  def info(template: String, args: Arg*): LogEvent =
    LogEvent.bind(Information, None, template, args)

  /** The first event of the pinned acceptance program, and its named properties. */
  val firstPinnedEvent: LogEvent = info(
    "{path} {array} {object} {nothing} {flag} {number}",
    Arg("/repo/morphir.toml"),
    json(Vector[Option[Int | FlagJson]](Some(1), None, Some(FlagJson(true)))),
    json(ItemsJson(Vector(false, 2))),
    nothing,
    Arg(true),
    Arg(2.5)
  )
  val firstPinnedProperties: String =
    """{"path":"/repo/morphir.toml","array":[1,null,{"nested":true}],""" +
      """"object":{"items":[false,2]},"nothing":null,"flag":true,"number":2.5}"""

  /** The record of an event at the first instant, as `LogTimestamp::earliest()` upstream. */
  def at(event: LogEvent): LogRecord = LogRecord(1, Instant.Epoch, event)

  def named(event: LogEvent): ujson.Value =
    ujson.read(Format.json(at(event), JsonProperties.NamedObject))

  def ordered(event: LogEvent): ujson.Value = ujson.read(Format.json(at(event)))

  /** The keys of a JSON object in the order of the text. */
  def keys(value: ujson.Value): Vector[String] = value.obj.keys.toVector

  /** The one event that `write` gives to a memory logger. */
  def logged(write: Logger => Unit < Sync): LogEvent < Sync =
    for
      memory <- Logger.memory
      _ <- write(memory)
      events <- memory.events
    yield events.headOption.getOrElse(sys.error("no event"))
end ObjectJsonParityTest
