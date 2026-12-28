package moonrockz.lander.acceptance.steps

import io.cucumber.datatable.DataTable
import io.cucumber.scala.{EN, ScalaDsl}
import java.nio.file.{Files, Path}
import java.util.Comparator
import kyo.{Async, Duration, Fiber, Instant, Result, Scope, Sync, <}
import moonrockz.lander.JvmLogging
import moonrockz.lander.config.{MixedConfig, RawLayer}
import moonrockz.lander.logging.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Steps of the J1.16 journey: a maintainer reads named properties in a record and in the rolled
  * files of the JVM file destination. Each record is decoded with `ujson`.
  */
final class NamedPropertiesSteps extends ScalaDsl with EN:
  import kyo.AllowUnsafe.embrace.danger

  private def run[A](body: A < Sync): A = Sync.Unsafe.evalOrThrow(body)
  private def runAsync[A](effect: A < Async): A =
    Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(effect).map(_.block(Duration.Infinity))) match
      case Result.Success(value) => value
      case Result.Failure(error) => throw new AssertionError(s"Kyo failure: $error")
      case Result.Panic(error) => throw error

  private val memory = run(Logger.memory)
  private var logger: Logger = memory
  private var line = Option.empty[String]
  private var files = Option.empty[String]
  private var directory = Option.empty[Path]

  private def event: LogEvent = run(memory.events) match
    case Vector(only) => only
    case other => sys.error(s"expected one log event, found ${other.size}")
  private def record: ujson.Value =
    ujson.read(line.getOrElse(sys.error("no formatted log record")))
  private def json(text: String): ujson.Value = ujson.read(text.replace("\r\n", "\n"))

  /** A value of a feature file: a text in quotation marks, `null`, a flag, a whole number, or an
    * array of whole numbers and `null`.
    */
  private def value(written: String): Arg =
    val text = written.trim
    if text == "null" then Arg(LogValue.empty)
    else if text == "true" || text == "false" then Arg(text.toBoolean)
    else if text.startsWith("\"") && text.endsWith("\"") && text.length >= 2 then
      Arg(text.substring(1, text.length - 1))
    else if text.startsWith("[") && text.endsWith("]") then
      val items = text.substring(1, text.length - 1).split(',').toVector.map(_.trim)
      Arg(LogValue.encode(items.map(item => Option.when(item != "null")(item.toInt))))
    else Arg(text.toInt)

  /** The record files of one set in `directory`, in the order of their names. */
  private def set(prefix: String): Vector[ujson.Value] =
    val dir = directory.getOrElse(sys.error("no log directory"))
    val names = Using.resource(Files.list(dir))(
      _.iterator.asScala.map(_.getFileName.toString).toVector.sorted
    )
    names.filter(name => name.startsWith(prefix) && name.endsWith(".jsonl")).map { name =>
      val text = Files.readString(dir.resolve(name))
      assert(text.count(_ == '\n') == 1 && text.endsWith("\n"), s"$name is not one record")
      ujson.read(text)
    }
  private def member(prefix: String, number: Int): ujson.Value =
    set(prefix).lift(number - 1).getOrElse(sys.error(s"no record $number in the set $prefix"))

  After {
    directory.foreach { dir =>
      Using.resource(Files.walk(dir))(
        _.sorted(Comparator.reverseOrder[Path]()).iterator.asScala.foreach(Files.delete)
      )
    }
  }

  Given("a log scope with the property {string} set to {string}") { (name: String, text: String) =>
    logger = logger.withProperty(name, text)
  }
  Given("the rolling log files:") { (toml: String) =>
    files = Some(toml.replace("\r\n", "\n"))
    directory = Some(Files.createTempDirectory("named-properties"))
  }
  When("I write the log template {string} with the values:") { (template: String, table: DataTable) =>
    run(logger.info(template, table.row(0).asScala.toVector.map(value)*))
  }
  When("I format the log record with named properties") { () =>
    line = Some(Format.json(LogRecord(1, Instant.Epoch, event), JsonProperties.NamedObject))
  }
  When("I format the log record with no property policy") { () =>
    line = Some(Format.json(LogRecord(1, Instant.Epoch, event)))
  }
  When("a log session writes these events and closes:") { (table: DataTable) =>
    val dir = directory.getOrElse(sys.error("no log directory"))
    val config = MixedConfig
      .load(Vector(RawLayer("acme.toml", files.getOrElse(sys.error("no log files")))))
      .getOrElse(sys.error("the log files did not load"))
    val settings = JvmLogging
      .bind(config.root.section(LoggingSettings.defaultPath), dir)
      .getOrElse(sys.error("the log files did not bind"))
    val events = table.asMaps().asScala.toVector.map { row =>
      val values = Option(row.get("values")).map(_.trim).filter(_.nonEmpty)
      row.get("template") -> values.toVector.flatMap(_.split(';')).map(value)
    }
    val closed = runAsync {
      Scope.run {
        for
          session <- Session.open(
            settings.files.map(JvmLogging.file),
            settings.rules,
            settings.limits
          )
          _ <- kyo.Kyo.foreachDiscard(events)((template, values) =>
            session.logger.info(template, values*)
          )
          closed <- session.closeSnapshot
        yield closed
      }
    }
    assert(closed.successful, closed.toString)
  }
  Then("the log record has schema version {int}") { (version: Int) =>
    assert(record("schemaVersion") == ujson.Num(version), record.toString)
  }
  Then("the log record level is {string}") { (level: String) =>
    assert(record("level") == ujson.Str(level), record.toString)
  }
  Then("the log record properties are:") { (expected: String) =>
    assert(record("properties") == json(expected), record("properties").toString)
  }
  Then("the log record history is:") { (expected: String) =>
    assert(record.obj.get("duplicateProperties") == Some(json(expected)), record.toString)
  }
  Then("the log record has no history") { () =>
    assert(!record.obj.contains("duplicateProperties"), record.toString)
  }
  Then("the log record is one line") { () =>
    val text = line.getOrElse(sys.error("no formatted log record"))
    assert(text.count(_ == '\n') == 1 && text.endsWith("\n"), text)
  }
  Then("the log file set {string} has {int} files of one record with schema version {int}") {
    (prefix: String, count: Int, version: Int) =>
      val records = set(prefix)
      assert(records.size == count, s"${records.size} files")
      assert(records.forall(_("schemaVersion") == ujson.Num(version)), records.toString)
  }
  Then("record {int} of the log file set {string} has the properties:") {
    (number: Int, prefix: String, expected: String) =>
      val found = member(prefix, number)("properties")
      assert(found == json(expected), found.toString)
  }
  Then("record {int} of the log file set {string} has the history:") {
    (number: Int, prefix: String, expected: String) =>
      val found = member(prefix, number)
      assert(found.obj.get("duplicateProperties") == Some(json(expected)), found.toString)
  }
  Then("record {int} of the log file set {string} has no history") {
    (number: Int, prefix: String) =>
      val found = member(prefix, number)
      assert(!found.obj.contains("duplicateProperties"), found.toString)
  }
end NamedPropertiesSteps
