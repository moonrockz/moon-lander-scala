package moonrockz.lander

import java.nio.file.{Files, Path}
import java.util.Comparator
import kyo.{Async, Result, Schema, Scope, Sync, <}
import kyo.test.*
import moonrockz.lander.config.{MixedConfig, RawLayer}
import moonrockz.lander.logging.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The leaves of R336 that need a file: the pinned acceptance program `object_properties` of
  * `moonrockz/moon-lander` and the pinned file rows, on the public rolling file destination of the
  * JVM. Each file is decoded with `ujson`, which shares no code with the formatter. The portable
  * leaves are in `ObjectJsonParityTest` of `moon-lander-logging`.
  */
class ObjectJsonFilesTest extends Test[Async]:
  import ObjectJsonFilesTest.*

  "R336 Public rolling sink selection" - {
    "Object records across file rolls" in Scope.run {
      for
        dir <- temp
        closed <- pinnedProgram(dir)
        named <- Sync.defer(records(dir, "named"))
        legacy <- Sync.defer(records(dir, "array"))
        sets <- Sync.defer(Vector("array", "named").map(recordFiles(dir, _)))
      yield
        closed match
          case LogClose.Acknowledged(delivery, counts) =>
            assert(delivery.accepted == 4 && delivery.successful, delivery.toString)
            assert(delivery.totalDropped == 0)
            assert(
              counts.map((name, count) => name.value -> count) == Map(
                "file.array" -> SinkCounts(4, 0, 0),
                "file.named" -> SinkCounts(4, 0, 0)
              )
            )
          case other => fail(s"expected an acknowledged close, got $other")
        sets.foreach { files =>
          assert(files.size == 4, files.mkString(","))
          files.foreach(file => assert(Files.readString(file).count(_ == '\n') == 1, file.toString))
        }
        assert(named.size == 4)
        named.zipWithIndex.foreach { (record, index) =>
          assert(record("schemaVersion") == ujson.Num(2), s"record $index")
          assert(record("level") == ujson.Str("Information"), s"record $index")
          assert(record("properties") == ujson.read(pinnedProperties(index)), s"record $index")
          assert(
            record.obj.get("duplicateProperties") == pinnedHistory(index).map(ujson.read(_)),
            s"record $index"
          )
        }
        assert(legacy.size == 4)
        legacy.zipWithIndex.foreach { (record, index) =>
          assert(record("schemaVersion") == ujson.Num(1), s"record $index")
          assert(!record.obj.contains("duplicateProperties"), s"record $index")
          assert(record("properties").arr.size == Vector(6, 8, 3, 0)(index), s"record $index")
        }
        assert(true)
    }
    "Named record of the second pinned event (pinned test)" in Scope.run {
      for
        dir <- temp
        _ <- pinnedProgram(dir)
        named <- Sync.defer(records(dir, "named"))
      yield
        val second = named(1)
        assert(
          second("properties") == ujson.read(
            """{"path":{"nested":[true,2]},"level":false,"command":"project.list",""" +
              """"duplicateProperties":"inside","properties":"safe"}"""
          )
        )
        assert(
          second("duplicateProperties") == ujson.read(
            """{"path":[null,[1,null],{"nested":[true,2]}],"level":["event",false]}"""
          )
        )
        assert(
          second("properties").obj.keys.toVector ==
            Vector("path", "level", "command", "duplicateProperties", "properties")
        )
    }
    "A restart keeps the policy (pinned test)" in Scope.run {
      for
        dir <- temp
        first <- pinnedProgram(dir)
        second <- pinnedProgram(dir)
        named <- Sync.defer(records(dir, "named"))
        legacy <- Sync.defer(records(dir, "array"))
      yield
        assert(first.successful && second.successful)
        assert(named.size == 8 && legacy.size == 8)
        named.zipWithIndex.foreach { (record, index) =>
          assert(record("schemaVersion") == ujson.Num(2), s"record $index")
          assert(record("properties") == ujson.read(pinnedProperties(index % 4)), s"record $index")
          assert(
            record.obj.get("duplicateProperties") == pinnedHistory(index % 4).map(ujson.read(_)),
            s"record $index"
          )
        }
        assert(legacy.forall(_("schemaVersion") == ujson.Num(1)))
    }
    "Ordered array of the second pinned event (pinned test)" in Scope.run {
      for
        dir <- temp
        _ <- pinnedProgram(dir)
        legacy <- Sync.defer(records(dir, "array"))
      yield assert(
        legacy(1)("properties") == ujson.read(
          """[{"name":"path","value":null},{"name":"level","value":"event"},""" +
            """{"name":"path","value":[1,null]},{"name":"command","value":"project.list"},""" +
            """{"name":"path","value":{"nested":[true,2]}},{"name":"level","value":false},""" +
            """{"name":"duplicateProperties","value":"inside"},{"name":"properties","value":"safe"}]"""
        )
      )
    }
    "File sinks include context in both schemas (pinned test)" in Scope.run {
      val files = """[logging.files.jsonone]
                    |directory = "."
                    |format = "jsonl"
                    |rolling = "daily"
                    |
                    |[logging.files.jsontwo]
                    |directory = "."
                    |format = "jsonl"
                    |json_properties = "named_object"
                    |rolling = "daily"
                    |""".stripMargin
      for
        dir <- temp
        closed <- session(bound(dir, files)) { logger =>
          logger
            .withProperty("Target", "native")
            .withProperty("RequestId", "req-7")
            .info("Built {Target}", Arg("wasm"))
        }
        v1 <- Sync.defer(text(dir, "jsonone-"))
        v2 <- Sync.defer(text(dir, "jsontwo-"))
      yield
        assert(accepted(closed) == 1 && closed.successful)
        assert(
          v1.contains(
            """"properties":[{"name":"Target","value":"native"},""" +
              """{"name":"RequestId","value":"req-7"},{"name":"Target","value":"wasm"}]"""
          ),
          v1
        )
        assert(v2.contains(""""Target":"wasm""""), v2)
        assert(v2.contains(""""RequestId":"req-7""""), v2)
        assert(v2.contains(""""duplicateProperties":{"Target":["native","wasm"]}"""), v2)
      end for
    }
    "Context enrichment reaches a JSONL v2 file (pinned test)" in Scope.run {
      val files = """[logging.files.jsonctx]
                    |directory = "."
                    |format = "jsonl"
                    |json_properties = "named_object"
                    |rolling = "daily"
                    |""".stripMargin
      for
        dir <- temp
        closed <- session(bound(dir, files)) { logger =>
          logger
            .withProperty("Target", "native")
            .withProperty("RequestId", "req-99")
            .info("Built {Target}", Arg("wasm"))
        }
        written <- Sync.defer(records(dir, "jsonctx-"))
      yield
        assert(closed.successful && written.size == 1)
        val record = written.head
        assert(record("schemaVersion") == ujson.Num(2))
        assert(record("message") == ujson.Str("Built wasm"))
        assert(record("properties") == ujson.read("""{"Target":"wasm","RequestId":"req-99"}"""))
        assert(record("duplicateProperties") == ujson.read("""{"Target":["native","wasm"]}"""))
      end for
    }
    "A configured file drains JSONL v2 records (pinned test)" in Scope.run {
      // The file of the pinned host program. Upstream sets the level with `--log-level`, which
      // belongs to `host-lifecycle`. Here a later configuration layer sets it.
      val file = """[logging]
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
      def write(logger: Logger) = logger
        .category("morphir.build")
        .withProperty("RunId", "cfg-1")
        .debug("CLI override enabled debug")
      for
        quiet <- temp
        dir <- temp
        unchanged <- session(bound(quiet, file))(write)
        closed <- session(bound(dir, file, Map("ACME_LOGGING__LEVEL" -> "Debug")))(write)
        skipped <- Sync.defer(Files.exists(quiet.resolve("logs")))
        written <- Sync.defer(records(dir.resolve("logs"), "main-"))
      yield
        // With the level of the file, the debug event reaches no destination.
        assert(accepted(unchanged) == 0 && !skipped)
        assert(accepted(closed) == 1 && closed.successful && written.size == 1)
        val record = written.head
        assert(record("schemaVersion") == ujson.Num(2))
        assert(record("level") == ujson.Str("Debug"))
        assert(record("category") == ujson.Str("morphir.build"))
        assert(record("message") == ujson.Str("CLI override enabled debug"))
        assert(record("properties") == ujson.read("""{"RunId":"cfg-1"}"""))
        assert(!record.obj.contains("duplicateProperties"))
      end for
    }
    "The policy does not change file names, ownership or retention (Scala only)" in Scope.run {
      def set(stem: String, policy: String) =
        s"""[logging.files.$stem]
           |directory = "."
           |format = "jsonl"
           |json_properties = "$policy"
           |rolling = "size"
           |max_bytes = 1
           |retain_files = 2
           |""".stripMargin
      for
        dir <- temp
        closed <- session(bound(dir, set("array", "ordered_array") + set("named", "named_object"))) {
          logger =>
            for
              _ <- logger.info("one")
              _ <- logger.info("two")
              _ <- logger.info("three")
              _ <- logger.info("four")
            yield ()
        }
        all <- Sync.defer(names(dir))
        named <- Sync.defer(records(dir, "named"))
        legacy <- Sync.defer(records(dir, "array"))
      yield
        assert(closed.successful)
        val (arrayNames, namedNames) = all.partition(_.startsWith("array"))
        assert(
          arrayNames.size + namedNames.size == all.size && namedNames.forall(_.startsWith("named"))
        )
        // The same names after the stem: two record files and one ownership marker for each set.
        assert(arrayNames.map(_.stripPrefix("array")) == namedNames.map(_.stripPrefix("named")))
        assert(
          arrayNames.count(_.endsWith(".jsonl")) == 2 && arrayNames.count(_.endsWith(".lock")) == 1
        )
        assert(arrayNames.size == 3)
        assert(named.map(_("message").str) == Vector("three", "four"))
        assert(legacy.map(_("message").str) == Vector("three", "four"))
        assert(named.forall(_("schemaVersion") == ujson.Num(2)))
        assert(legacy.forall(_("schemaVersion") == ujson.Num(1)))
      end for
    }
  }
end ObjectJsonFilesTest

// The fixture classes are at the top level, so that the schema of a class does not wait for the
// test object.
/** `{ "nested": [true, 2] }` of the pinned program. */
final private case class NestedJson(nested: Vector[Boolean | Int]) derives Schema

/** `{ "nested": true }` of the pinned program. */
final private case class FlagJson(nested: Boolean) derives Schema

/** `{ "items": [false, 2] }` of the pinned program. */
final private case class ItemsJson(items: Vector[Boolean | Int]) derives Schema

object ObjectJsonFilesTest:
  def json[A: Schema](value: A): Arg = Arg(LogValue.encode(value))

  /** `Json::null()`. */
  val nothing: Arg = Arg(LogValue.empty)

  /** `[1, Json::null()]`. */
  val oneAndNull: Arg = json(Vector[Option[Int]](Some(1), None))

  /** The text of the pinned program: two letters outside ASCII, LF, CR, U+001B, `"` and `\`. */
  val awkward: String = "\u00e9 \ud83d\ude00\n\r\u001b\"\\"

  /** The two files of the pinned program: size rolling at 1 byte, and all files kept. */
  val pinnedFiles: String =
    """[logging.files.array]
      |directory = "."
      |format = "jsonl"
      |rolling = "size"
      |max_bytes = 1
      |retain_files = "all"
      |
      |[logging.files.named]
      |directory = "."
      |format = "jsonl"
      |json_properties = "named_object"
      |rolling = "size"
      |max_bytes = 1
      |retain_files = "all"
      |""".stripMargin

  /** The `properties` of each record of the `named` set, as in the pinned acceptance test. */
  val pinnedProperties: Vector[String] = Vector(
    """{"path":"/repo/morphir.toml","array":[1,null,{"nested":true}],""" +
      """"object":{"items":[false,2]},"nothing":null,"flag":true,"number":2.5}""",
    """{"path":{"nested":[true,2]},"level":false,"command":"project.list",""" +
      """"duplicateProperties":"inside","properties":"safe"}""",
    ujson.Obj("value" -> ujson.Null, "text" -> ujson.Str(awkward)).render(),
    "{}"
  )

  /** The `duplicateProperties` of each record of the `named` set, or none. */
  val pinnedHistory: Vector[Option[String]] = Vector(
    None,
    Some("""{"path":[null,[1,null],{"nested":[true,2]}],"level":["event",false]}"""),
    Some("""{"value":[1,null]}"""),
    None
  )

  /** A new directory that goes away, with all that is below it, when the scope ends. */
  def temp: Path < (Scope & Sync) =
    Scope.acquireRelease(Sync.defer(Files.createTempDirectory("named-json")))(dir =>
      Sync.defer(
        Using.resource(Files.walk(dir))(
          _.sorted(Comparator.reverseOrder[Path]()).iterator.asScala.foreach(Files.delete)
        )
      )
    )

  /** The settings of one TOML file and an environment, bound below `dir`. */
  def bound(dir: Path, toml: String, env: Map[String, String] = Map.empty): LoggingSettings[Path] =
    val config =
      MixedConfig.load(
        Vector(RawLayer("acme.toml", toml)),
        envPrefix = Option.when(env.nonEmpty)("ACME"),
        env = env
      ) match
        case Result.Success(loaded) => loaded
        case other => sys.error(s"fixture did not load: $other")
    JvmLogging.bind(config.root.section(LoggingSettings.defaultPath), dir) match
      case Result.Success(settings) => settings
      case other => sys.error(s"fixture did not bind: $other")

  /** Open a session on the files of `settings`, write, and close. */
  def session(settings: LoggingSettings[Path])(
      write: Logger => Unit < Sync
  ): LogClose < (Async & Scope) =
    for
      opened <- Session.open(settings.files.map(JvmLogging.file), settings.rules, settings.limits)
      _ <- write(opened.logger)
      closed <- opened.closeSnapshot
    yield closed

  def accepted(closed: LogClose): Long = closed match
    case LogClose.Acknowledged(delivery, _) => delivery.accepted
    case other => sys.error(s"expected an acknowledged close, got $other")

  /** The pinned program `object_properties`: four events with a drain after the second. */
  def pinnedProgram(dir: Path): LogClose < (Async & Scope) =
    val settings = bound(dir, pinnedFiles)
    for
      opened <- Session.open(settings.files.map(JvmLogging.file), settings.rules, settings.limits)
      logger = opened.logger
      _ <- logger.info(
        "{path} {array} {object} {nothing} {flag} {number}",
        Arg("/repo/morphir.toml"),
        json(Vector[Option[Int | FlagJson]](Some(1), None, Some(FlagJson(true)))),
        json(ItemsJson(Vector(false, 2))),
        nothing,
        Arg(true),
        Arg(2.5)
      )
      _ <- logger.info(
        "{path} {level} {path} {command} {path} {level} {duplicateProperties} {properties}",
        nothing,
        Arg("event"),
        oneAndNull,
        Arg("project.list"),
        json(NestedJson(Vector(true, 2))),
        Arg(false),
        Arg("inside"),
        Arg("safe")
      )
      _ <- opened.drain
      _ <- logger.info("{value} {value} {text}", Arg(1), nothing, Arg(awkward))
      _ <- logger.info("empty")
      closed <- opened.closeSnapshot
    yield closed
    end for
  end pinnedProgram

  /** The names of the files in `dir`, in the order of their text. */
  def names(dir: Path): Vector[String] =
    Using.resource(Files.list(dir))(_.iterator.asScala.map(_.getFileName.toString).toVector.sorted)

  /** The record files of one set, in the order of their names: the order of the writes. */
  def recordFiles(dir: Path, prefix: String): Vector[Path] =
    names(dir).filter(name => name.startsWith(prefix) && name.endsWith(".jsonl")).map(dir.resolve)

  def text(dir: Path, prefix: String): String =
    recordFiles(dir, prefix).map(Files.readString).mkString

  /** Each line of the record files of one set, decoded. */
  def records(dir: Path, prefix: String): Vector[ujson.Value] =
    text(dir, prefix).linesIterator.toVector.map(ujson.read(_))
end ObjectJsonFilesTest
