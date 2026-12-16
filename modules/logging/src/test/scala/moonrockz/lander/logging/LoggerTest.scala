package moonrockz.lander.logging

import kyo.{AtomicInt, Clock, Env, Async, Scope, Fiber}
import kyo.test.*
import kyo.test.prop.*

class LoggerTest extends Test[Async]:
  "R33 preserve literal strings, large integers and null non-finite numbers in a nested property" in {
    val value = LogValue.encode(Vector(Double.NaN, Double.PositiveInfinity, 1.5))
    assert(value.json == "[null,null,1.5]")
    assert(LogValue.encode("NaN").json == "\"NaN\"")
    assert(LogValue.encode(9007199254740993L).json == "9007199254740993")
  }
  "R33 nested characters and nonfinite numbers remain a single JSON line in both schemas" in {
    val chars = Vector('\n', '"', '\\')
    val values = Vector(Double.NegativeInfinity, Double.NaN)
    val event = LogEvent.bind(
      Level.Information,
      None,
      "{Chars} {Numbers} {Literal}",
      Seq(Arg(LogValue.encode(chars)), Arg(LogValue.encode(values)), Arg("NaN"))
    )
    JsonProperties.values.foreach { mode =>
      val line = Format.json(LogRecord(1, kyo.Instant.Epoch, event), mode)
      assert(line.count(_ == '\n') == 1)
      val props = ujson.read(line)("properties")
      def read(key: String, index: Int) = mode match
        case JsonProperties.OrderedArray => props(index)("value")
        case JsonProperties.NamedObject => props(key)
      assert(read("Chars", 0).arr.map(_.str).toVector == chars.map(_.toString))
      assert(read("Numbers", 1).arr.toList == List(ujson.Null, ujson.Null))
      assert(read("Literal", 2).str == "NaN")
    }
  }
  "R30 filters see the assigned category in either decorator order" in {
    val db = CategoryPrefix.parse("app.db").getOrElse(fail("prefix"))
    val on = FilterRules(LevelFilter.Off, Map(db -> LevelFilter.AtLeast(Level.Debug)))
    val off = FilterRules(categories = Map(db -> LevelFilter.Off))
    for
      memory <- Logger.memory
      live <- FilterSwitch.init(on)
      dbLogger = memory.category("app.db").withProperty("id", 1)
      _ <- dbLogger.filtered(on).debug("first")
      _ <- memory.filtered(on).category("app.db").debug("second")
      _ <- dbLogger.filtered(live).debug("third")
      _ <- live.set(off)
      _ <- dbLogger.filtered(live).info("hidden {Value}", Arg.later(sys.error("disabled")))
      events <- memory.events
    yield
      assert(events.map(_.message) == Vector("first", "second", "third"))
      assert(events.forall(_.category.contains("app.db")))
  }
  "R30 live routing, lazy encoding and isolated scopes" in {
    assert(SinkName.parse("  ").isFailure && SinkName.parse("a\nb").isFailure)
    val prefix = CategoryPrefix.parse("app.db").getOrElse(fail("prefix"))
    val rules = FilterRules(LevelFilter.Off, Map(prefix -> LevelFilter.AtLeast(Level.Debug)))
    assert(!rules.allows(Some("app.db2"), Level.Critical))
    assert(rules.allows(Some("app.db.query"), Level.Debug))
    assert(List("a..b", " a", "a.", ".a", "a" * 257).forall(CategoryPrefix.parse(_).isFailure))
    for
      memory <- Logger.memory
      switch <- FilterSwitch.init(FilterRules(LevelFilter.Off))
      count <- AtomicInt.init
      logger = memory.filtered(switch).category("app.db.query")
      _ <- logger.debug("{Hidden}", Arg.later(sys.error("disabled")))
      _ <- switch.set(rules)
      _ <- logger.info("Building {Target} {Target}", Arg("wasm"), Arg("js"))
      _ <- Scope.run {
        KyoParallel.run(logger, count)
      }
      _ <- logger.info("Outside")
      events <- memory.events
      n <- count.get
    yield
      assert(events.head.message == "Building wasm wasm")
      assert(events.head.properties.map(_.value.text) == Vector("wasm", "js"))
      assert(n == 2 && events.size == 4 && events.last.context.isEmpty)
      assert(events.slice(1, 3).map(_.context.head.value.text).toSet == Set("A", "B"))
    end for
  }
  "R33 duplicate properties and terminal escapes" in {
    for
      memory <- Logger.memory
      _ <- memory
        .withProperty("level", "outer")
        .withProperty("level", "inner")
        .warn("x\u001b\r\n{level}", Arg(4))
      events <- memory.events
      now <- Clock.now
    yield
      val record = LogRecord(1, now, events.head)
      val json = ujson.read(Format.json(record, JsonProperties.NamedObject))
      assert(json("level").str == "Warning" && json("properties")("level").num == 4)
      assert(
        json("duplicateProperties")("level").arr.toList == List(
          ujson.Str("outer"),
          ujson.Str("inner"),
          ujson.Num(4)
        )
      )
      val text = Format.text(record)
      assert(!text.contains('\r') && !text.contains('\u001b') && text.contains("\n  "))
  }
end LoggerTest

private object KyoParallel:
  def run(logger: Logger, count: AtomicInt) =
    def one(value: String) = Env.run(logger)(
      Log.withProperty("id", value)(Log.info("Request")).map(_ => count.incrementAndGet.unit)
    )
    for
      a <- Fiber.init(one("A"))
      _ <- one("B")
      _ <- a.get
    yield ()

class TemplateLaws extends PropertyTest[Any]:
  "R30 numbers remain structured and missing holes literal" - forAll(Gen.int) { i =>
    val e = LogEvent.bind(Level.Information, None, "{{n}} {Count} {Missing}", Vector(Arg(i)))
    assert(e.message == s"{n} $i {Missing}")
    assert(e.properties.map(_.value.json) == Vector(i.toString))
    assert(e.segments.map(_.text).mkString == e.message)
  }
