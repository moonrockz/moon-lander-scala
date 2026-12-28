package moonrockz.lander.logging

import kyo.{AtomicInt, AtomicRef, Async, Env, Kyo, Render, Result, Schema, Sync, <}
import kyo.test.*
import moonrockz.lander.logging.CategoryPrefixRule.*
import moonrockz.lander.logging.Level.*
import scala.collection.immutable.ArraySeq
import scala.collection.mutable.ArrayBuffer

/** One group for each requirement of the pinned `logging` specification of `moonrockz/moon-lander`,
  * and one leaf for each scenario with the pinned values. A leaf marked "(pinned test)" asserts
  * rows of the pinned source tests that no scenario names. A leaf marked "(Scala only)" asserts a
  * rule that the port adds.
  */
class LoggingParityTest extends Test[Async]:
  import LoggingParityTest.{*, given}

  "R305 Bring-your-own logger" - {
    "Application logger receives events" in {
      for
        app <- appLogger
        _ <- app.write(Information, "Disk {Name} is low", Seq(Arg("C")))
        events <- app.events
      yield
        assert(events.size == 1)
        assert(events.head.level == Information)
        assert(events.head.template == "Disk {Name} is low")
        assert(pairs(events.head.properties) == Vector("Name" -> "\"C\""))
    }
    "Default level check enables all levels" in {
      for
        app <- appLogger
        _ <- app.trace("t")
        _ <- app.debug("d")
        _ <- app.info("i")
        _ <- app.warn("w")
        _ <- app.error("e")
        _ <- app.critical("c")
        events <- app.events
        checks <- Kyo.foreach(levels)(app.enabled)
        categoryChecks <- Kyo.foreach(levels)(app.enabledFor(Some("morphir.build"), _))
      yield
        assert(events.map(_.level) == levels)
        assert(events.map(_.template) == Vector("t", "d", "i", "w", "e", "c"))
        assert(checks.forall(identity) && categoryChecks.forall(identity))
    }
    "Default category-aware check delegates to enabled" in {
      for
        warnings <- counting(Warning)
        debug <- warnings.enabledFor(Some("morphir.build"), Debug)
        warning <- warnings.enabledFor(Some("morphir.build"), Warning)
        build = warnings.category("morphir.build")
        _ <- build.debug("Dropped")
        _ <- build.warn("Kept")
        calls <- warnings.count
      yield assert(!debug && warning && calls == 1)
    }
    "Library code does not know the backend" in {
      def library(logger: Logger): Unit < Sync = logger.info("Loaded files")
      for
        app <- appLogger
        memory <- Logger.memory
        _ <- library(app)
        _ <- library(memory)
        fromApp <- app.events
        fromMemory <- memory.events
      yield
        assert(fromApp.size == 1)
        assert(fromApp == fromMemory)
    }
  }

  "R306 Log levels" - {
    "Level order" in {
      assert(Debug < Warning && Critical > Error)
      assert(levels.zip(levels.tail).forall((left, right) => left < right && right >= left))
      assert(levels.reverse.sorted == levels)
      assert(
        levels.map(_.toString) == Vector(
          "Trace",
          "Debug",
          "Information",
          "Warning",
          "Error",
          "Critical"
        )
      )
    }
  }

  "R307 Level methods" - {
    "Warning method writes a warning event" in {
      for
        memory <- Logger.memory
        _ <- memory.warn("Disk {Name} is low", Arg("C"))
        _ <- memory.warn("Disk is low")
        events <- memory.events
      yield
        assert(events.size == 2)
        assert(events.head.level == Warning && events.head.template == "Disk {Name} is low")
        assert(events.head.property("Name").map(_.json) == Some("\"C\""))
        assert(events(1).level == Warning && events(1).template == "Disk is low")
        assert(events(1).category.isEmpty && events(1).error.isEmpty)
    }
    "Error method keeps the error value" in {
      val failure = LoadFailed("config.toml")
      for
        memory <- Logger.memory
        _ <- memory.error(failure, "Load failed")
        events <- memory.events
      yield
        assert(events.size == 1 && events.head.level == Error)
        assert(events.head.properties.isEmpty)
        assert(events.head.error.map(_.value) == Some(LoadFailed("config.toml")))
        assert(events.head.error.exists(_.value eq failure))
    }
    "each level method keeps an error value (pinned source)" in {
      val failure = LoadFailed("config.toml")
      for
        memory <- Logger.memory
        _ <- memory.trace(failure, "t")
        _ <- memory.debug(failure, "d")
        _ <- memory.info(failure, "i")
        _ <- memory.warn(failure, "w")
        _ <- memory.error(failure, "e")
        _ <- memory.critical(failure, "c {N}", Arg(1))
        events <- memory.events
      yield
        assert(events.map(_.level) == levels)
        assert(events.forall(_.error.exists(_.value eq failure)))
        assert(events.last.message == "c 1")
    }
    "each level method of the ambient logger keeps an error value (Scala only)" in {
      val failure = LoadFailed("config.toml")
      for
        memory <- Logger.memory
        _ <- Env.run(memory: Logger)(
          for
            _ <- Log.trace(failure, "t")
            _ <- Log.debug(failure, "d")
            _ <- Log.info(failure, "i")
            _ <- Log.warn(failure, "w")
            _ <- Log.error(failure, "e")
            _ <- Log.critical(failure, "c {N}", Arg(1))
          yield ()
        )
        _ <- memory.error(null: Throwable, "no error")
        events <- memory.events
      yield
        assert(events.take(6).map(_.level) == levels)
        assert(events.take(6).forall(_.error.exists(_.value eq failure)))
        assert(events(5).message == "c 1")
        assert(events(6).error.isEmpty)
      end for
    }
  }

  "R308 Level check before event construction" - {
    "Disabled level builds no event" in {
      for
        warnings <- counting(Warning)
        _ <- warnings.debug(sys.error("template was read"), Arg.later(sys.error("value was read")))
        calls <- warnings.count
      yield assert(calls == 0)
    }
    "Enabled level builds the event" in {
      for
        warnings <- counting(Warning)
        _ <- warnings.debug("Not written")
        _ <- warnings.error("Written")
        calls <- warnings.count
      yield assert(calls == 1)
    }
  }

  "R309 Structured log events" - {
    "Event keeps a number as a number" in {
      for
        memory <- Logger.memory
        _ <- memory.info("Loaded {Count} files", Arg(3))
        events <- memory.events
      yield
        assert(events.head.property("Count").map(_.json) == Some("3"))
        assert(LogEncoder[String].encode("3").json == "\"3\"")
    }
    "Event keeps a nested value" in {
      for
        memory <- Logger.memory
        _ <- memory.info("Saved {Order}", Arg(LogValue.encode(Order(1, 9.5))))
        events <- memory.events
      yield assert(events.head.property("Order").map(_.json) == Some("""{"id":1,"total":9.5}"""))
    }
    "a nested value read from an event stays as it was written (pinned test)" in {
      for
        memory <- Logger.memory
        _ <- memory.info("Saved {Order}", Arg(LogValue.encode(Items(Vector(1, 2)))))
        first <- memory.events
        // A `LogValue` holds text and a `Vector` cannot change, so a reader can only make a copy.
        read = first.head.property("Order").map(_.json)
        again <- memory.events
      yield
        assert(read == Some("""{"items":[1,2]}"""))
        assert(again.head.property("Order").map(_.json) == Some("""{"items":[1,2]}"""))
        assert(pairs(again.head.properties) == Vector("Order" -> """{"items":[1,2]}"""))
    }
    "A change to the read properties does not change the event" in {
      for
        memory <- Logger.memory
        _ <- memory.info("Loaded {Count}", Arg(3))
        first <- memory.events
        changed = first.head.properties.drop(1)
        second <- memory.events
      yield
        assert(changed.isEmpty)
        assert(pairs(second.head.properties) == Vector("Count" -> "3"))
        assert(second.head.message == "Loaded 3")
    }
    "A change to an argument does not change the event" in {
      val items = ArrayBuffer(1, 2)
      for
        memory <- Logger.memory
        _ <- memory.info("Saved {Items}", Arg.later(LogValue.encode(items.toVector)))
        _ = items.append(3)
        events <- memory.events
      yield
        assert(items.size == 3)
        assert(events.head.message == "Saved [1,2]")
    }
    "A change to read context does not change the event" in {
      val items = ArrayBuffer(1, 2)
      for
        memory <- Logger.memory
        enriched = memory.withProperty("Ids", items)
        _ = items.append(3)
        _ <- enriched.info("First")
        first <- memory.events
        changed = first.head.context.drop(1) ++ first.head.allProperties.drop(1)
        second <- memory.events
      yield
        assert(changed.isEmpty)
        assert(pairs(second.head.context) == Vector("Ids" -> "[1,2]"))
        assert(pairs(second.head.allProperties) == Vector("Ids" -> "[1,2]"))
    }
    "each logger of a fan-out keeps the same properties (pinned test)" in {
      for
        first <- Logger.memory
        second <- Logger.memory
        _ <- Logger.fanOut(first, second).info("Loaded {Count}", Arg(3))
        one <- first.events
        two <- second.events
      yield
        assert(pairs(one.head.properties) == Vector("Count" -> "3"))
        assert(one == two)
    }
  }

  "R310 Message template binding" - {
    "Two holes bind in order" in {
      val event = bound("Loaded {Count} files from {Path}", Arg(3), Arg("src"))
      assert(pairs(event.properties) == Vector("Count" -> "3", "Path" -> "\"src\""))
      assert(event.message == "Loaded 3 files from src")
    }
    "Escaped braces are not holes" in {
      val event = bound("Use {{Name}} for {Value}", Arg(7))
      assert(pairs(event.properties) == Vector("Value" -> "7"))
      assert(event.message == "Use {Name} for 7")
    }
    "a repeated name keeps each value and shows the first (pinned test)" in {
      val event = bound("{Name} and {Name}", Arg("a"), Arg("b"))
      assert(pairs(event.properties) == Vector("Name" -> "\"a\"", "Name" -> "\"b\""))
      assert(event.message == "a and a")
      assert(event.property("Name").map(_.text) == Some("a"))
    }
  }

  "R311 Template mismatches do not fail" - {
    "Missing argument" in {
      val event = bound("From {Path} to {Target}", Arg("a"))
      assert(pairs(event.properties) == Vector("Path" -> "\"a\""))
      assert(event.message == "From a to {Target}")
    }
    "Extra argument" in {
      val event = bound("Done {Count}", Arg(1), Arg(2))
      assert(pairs(event.properties) == Vector("Count" -> "1"))
      assert(event.message == "Done 1")
    }
    "Unclosed brace" in {
      val event = bound("Value {Name", Arg(5))
      assert(event.properties.isEmpty)
      assert(event.message == "Value {Name")
    }
    "a mismatch reaches the logger as one event (pinned source)" in {
      for
        memory <- Logger.memory
        _ <- memory.info("Value {Name", Arg(5))
        _ <- memory.info("Done {Count}", Arg(1), Arg(2))
        _ <- memory.info("From {Path} to {Target}", Arg("a"))
        events <- memory.events
      yield assert(events.map(_.message) == Vector("Value {Name", "Done 1", "From a to {Target}"))
    }
    "a hole name holds ASCII letters, digits and the underscore only (pinned source)" in {
      val literal = bound("Value {\u00e9} {a-b} {}", Arg(5))
      assert(literal.properties.isEmpty)
      assert(literal.message == "Value {\u00e9} {a-b} {}")
      val named = bound("Value {n_1} {N2}", Arg(5), Arg(6))
      assert(pairs(named.properties) == Vector("n_1" -> "5", "N2" -> "6"))
      assert(named.message == "Value 5 6")
    }
  }

  "R312 Message rendering" - {
    "String and number values" in
      assert(
        bound("Loaded {Count} files from {Path}", Arg(3), Arg("src")).message ==
          "Loaded 3 files from src"
      )
    "Object value" in
      assert(bound("Saved {Order}", Arg(LogValue.encode(Ident(1)))).message == """Saved {"id":1}""")
    "each JSON type renders as its compact text (pinned test)" in {
      val event = bound(
        "{A} {B} {C} {D} {E}",
        Arg("text"),
        Arg(true),
        Arg(LogValue.empty),
        Arg(LogValue.encode(Vector(1, 2))),
        Arg(1.5)
      )
      assert(event.message == "text true null [1,2] 1.5")
    }
  }

  "R313 Text line rendering" - {
    "Line with a category" in {
      for
        memory <- Logger.memory
        _ <- memory
          .category("morphir.build")
          .info("Loaded {Count} files from {Path}", Arg(3), Arg("src"))
        events <- memory.events
      yield assert(Format.line(events.head) == "[INF] morphir.build: Loaded 3 files from src")
    }
    "Line without a category" in {
      for
        memory <- Logger.memory
        _ <- memory.warn("Disk {Name} is low", Arg("C"))
        events <- memory.events
      yield assert(Format.line(events.head) == "[WRN] Disk C is low")
    }
    "Line with an error" in {
      for
        memory <- Logger.memory
        _ <- memory.error(NotFound, "Load failed")
        events <- memory.events
      yield assert(Format.line(events.head) == "[ERR] Load failed\n  error: NotFound")
    }
    "each level has its code (pinned test)" in {
      val lines = levels.map(level => Format.line(LogEvent.bind(level, None, "x", Seq.empty)))
      assert(lines == Vector("[TRC] x", "[DBG] x", "[INF] x", "[WRN] x", "[ERR] x", "[CRT] x"))
    }
    "the error type decides the error text (pinned test)" in {
      for
        memory <- Logger.memory
        _ <- memory.error(TokenRejected("s3cr3t"), "Sign-in failed")
        events <- memory.events
      yield
        val line = Format.line(events.head)
        assert(line == "[ERR] Sign-in failed\n  error: TokenRejected(token=<redacted>)")
        assert(!line.contains("s3cr3t"))
    }
    "a line keeps control characters out of the terminal (Scala only)" in {
      val event = LogEvent.bind(Warning, Some("app"), "a\u001b[31m{V}", Seq(Arg("b\r\nc")))
      val line = Format.line(event)
      assert(line == "[WRN] app: a\\u001b[31mb\\u000d\n  c")
    }
  }

  "R314 Null logger" - {
    "Null logger drops events" in {
      for
        memory <- Logger.memory
        _ <- Logger.silent.critical(sys.error("template was read"))
        checks <- Kyo.foreach(levels)(Logger.silent.enabled)
        categoryChecks <- Kyo.foreach(levels)(Logger.silent.enabledFor(Some("app"), _))
        fan <- Logger.fanOut(Logger.silent).enabled(Critical)
        // Beside another logger, the null logger takes nothing and blocks nothing.
        _ <- Logger.fanOut(Logger.silent, memory).critical("kept by the other logger")
        events <- memory.events
      yield
        assert(checks.forall(!_) && categoryChecks.forall(!_))
        assert(!fan)
        assert(events.map(_.message) == Vector("kept by the other logger"))
    }
  }

  "R315 In-memory logger" - {
    "Events kept in order" in {
      for
        memory <- Logger.memory
        _ <- memory.info("first")
        _ <- memory.warn("second")
        events <- memory.events
        changed = events.drop(1)
        again <- memory.events
      yield
        assert(events.map(_.level) == Vector(Information, Warning))
        assert(events.map(_.template) == Vector("first", "second"))
        assert(changed.size == 1 && again.size == 2)
    }
  }

  "R316 Minimum level filter" - {
    "Lower levels are dropped" in {
      for
        memory <- Logger.memory
        _ <- writeEach(memory.minLevel(Warning))
        events <- memory.events
      yield assert(events.map(_.level) == Vector(Warning, Error, Critical))
    }
    "Wrapped logger can disable more" in {
      for
        errors <- counting(Error)
        wrapped = errors.minLevel(Debug)
        enabled <- wrapped.enabled(Warning)
        _ <- wrapped.warn("Not passed")
        calls <- errors.count
      yield assert(!enabled && calls == 0)
    }
    "an event given to receive passes the same check (pinned test)" in {
      val debug = LogEvent.bind(Debug, None, "direct", Seq.empty)
      for
        memory <- Logger.memory
        _ <- memory.minLevel(Warning).receive(debug)
        _ <- memory.minLevel(Warning).category("x").receive(debug)
        _ <- Logger.fanOut(memory.minLevel(Warning)).receive(debug)
        events <- memory.events
      yield assert(events.isEmpty)
    }
    "a category wrapper outside the filter names the kept event (pinned test)" in {
      for
        memory <- Logger.memory
        logger = memory.minLevel(Information).category("morphir.build")
        _ <- logger.debug("Dropped")
        _ <- logger.info("Kept")
        events <- memory.events
      yield
        assert(events.map(_.message) == Vector("Kept"))
        assert(events.map(_.category) == Vector(Some("morphir.build")))
    }
  }

  "R317 Fan-out logger" - {
    "Two loggers receive one event" in {
      for
        first <- Logger.memory
        second <- Logger.memory
        _ <- Logger.fanOut(first, second.minLevel(Trace)).info("Both")
        one <- first.events
        two <- second.events
      yield
        assert(one.map(_.level) == Vector(Information) && one.map(_.message) == Vector("Both"))
        assert(one == two)
    }
    "Each logger keeps its own level" in {
      for
        first <- Logger.memory
        second <- Logger.memory
        fan = Logger.fanOut(first, second.minLevel(Error))
        enabled <- fan.enabled(Warning)
        _ <- fan.warn("Only first")
        one <- first.events
        two <- second.events
      yield
        assert(enabled)
        assert(one.map(_.level) == Vector(Warning) && two.isEmpty)
    }
    "a later change to the given loggers does not change the fan-out (pinned test)" in {
      for
        memory <- Logger.memory
        loggers = Array[Logger](memory)
        fan = Logger.fanOut(ArraySeq.unsafeWrapArray(loggers)*)
        _ = loggers(0) = Logger.silent
        _ <- fan.info("Still sent")
        events <- memory.events
      yield assert(events.map(_.level) == Vector(Information))
    }
    "each logger applies its own category rules (pinned test)" in {
      for
        console <- Logger.memory
        diagnostics <- Logger.memory
        root = Logger.fanOut(
          console.filtered(FilterRules.fromLevel(Warning)),
          diagnostics.filtered(
            FilterRules.fromLevel(Information).withRule(prefix("morphir.build"), atLeast(Debug))
          )
        )
        build = root.category("morphir.build")
        _ <- build.debug("Debug event")
        _ <- build.error("Error event")
        one <- console.events
        two <- diagnostics.events
      yield
        assert(one.map(_.level) == Vector(Error))
        assert(two.map(_.level) == Vector(Debug, Error))
    }
  }

  "R318 Category wrapper" - {
    "Category is set" in {
      for
        memory <- Logger.memory
        _ <- memory.category("morphir.build").info("Loaded {Count} files", Arg(3))
        events <- memory.events
      yield
        assert(events.size == 1)
        assert(events.head.category == Some("morphir.build"))
        assert(events.head.level == Information)
        assert(events.head.template == "Loaded {Count} files")
        assert(pairs(events.head.properties) == Vector("Count" -> "3"))
    }
    "Innermost category wins in nested wrappers" in {
      for
        memory <- Logger.memory
        _ <- memory.category("morphir").category("morphir.build").info("Built")
        events <- memory.events
      yield assert(events.map(_.category) == Vector(Some("morphir.build")))
    }
    "Disabled category builds no event" in {
      for
        backend <- filterCounting
        root = backend.filtered(pinnedRules)
        _ <- root
          .category("morphir.http")
          .warn(sys.error("template was read"), Arg.later(sys.error("value was read")))
        calls <- backend.logCalls
        checks <- backend.enabledForCalls
      yield assert(calls == 0 && checks == 0)
    }
    "the call-site category decides the level check in nested wrappers (pinned source)" in {
      val rules = FilterRules
        .fromLevel(Warning)
        .withRule(prefix("morphir.build"), atLeast(Debug))
      for
        memory <- Logger.memory
        root = memory.filtered(rules)
        _ <- root.category("morphir").category("morphir.build").debug("Kept")
        _ <- root.category("morphir.build").category("morphir").debug("Dropped")
        events <- memory.events
      yield
        assert(events.map(_.message) == Vector("Kept"))
        assert(events.map(_.category) == Vector(Some("morphir.build")))
    }
    "a category wrapper asks the inner logger before it gives an event (pinned source)" in {
      val debug = LogEvent.bind(Debug, None, "direct", Seq.empty)
      val warning = LogEvent.bind(Warning, Some("call.site"), "direct", Seq.empty)
      for
        warnings <- counting(Warning)
        _ <- warnings.category("x").receive(debug)
        dropped <- warnings.count
        memory <- Logger.memory
        _ <- memory.category("x").receive(warning)
        events <- memory.events
      yield
        assert(dropped == 0)
        assert(events.map(_.category) == Vector(Some("call.site")))
    }
    "a filter outside a category wrapper uses that category (Scala only)" in {
      val rules = FilterRules.off.withRule(prefix("app.db"), atLeast(Debug))
      for
        memory <- Logger.memory
        _ <- memory.category("app.db").filtered(rules).debug("Kept")
        _ <- memory.category("app.web").filtered(rules).critical("Dropped")
        events <- memory.events
      yield
        assert(events.map(_.message) == Vector("Kept"))
        assert(events.map(_.category) == Vector(Some("app.db")))
    }
  }

  "R319 Logging never fails the caller" - {
    "Write has no error path" in {
      // These lines compile only while no write and no receive has an `Abort` effect.
      val write: Logger => Unit < Sync = _.write(Critical, "x", Seq.empty, Some(NotFound))
      val methods: Vector[Logger => Unit < Sync] =
        Vector(_.trace("x"), _.debug("x"), _.info("x"), _.warn("x"), _.error("x"), _.critical("x"))
      val receive: (Logger, LogEvent) => Unit < Sync = _.receive(_)
      val ambient: Unit < (Env[Logger] & Sync) = Log.error("x")
      for
        memory <- Logger.memory
        _ <- write(memory)
        _ <- Kyo.foreachDiscard(methods)(_(memory))
        _ <- receive(memory, LogEvent.bind(Information, None, "x", Seq.empty))
        _ <- Env.run(memory: Logger)(ambient)
        events <- memory.events
      yield assert(events.size == 9)
    }
  }

  "R320 Same behavior on all targets" - {
    "Suite runs on each target" in
      // The runs of this suite are the evidence: `PORTING.md` names the run and the count of
      // tests for each target. This leaf fails on a target where a plain write differs.
      assert(bound("Loaded {Count}", Arg(3)).message == "Loaded 3")
    "a decimal number has the same text on each target (Scala only)" in {
      val event = bound(
        "{A} {B} {C} {D} {E} {F}",
        Arg(3.0),
        Arg(1.5),
        Arg(0.001),
        Arg(1.0e21),
        Arg(1.0e-7),
        Arg(-2.5e8)
      )
      assert(event.message == "3.0 1.5 0.001 1.0E21 1.0E-7 -2.5E8", event.message)
      assert(LogValue.encode(Vector(3.0, 1.0e21, 1.0e-7)).json == "[3.0,1.0E21,1.0E-7]")
      val edges = Vector(
        9999999.0 -> "9999999.0",
        1.0e7 -> "1.0E7",
        12345678.9 -> "1.23456789E7",
        0.001 -> "0.001",
        9.999e-4 -> "9.999E-4",
        0.0125 -> "0.0125",
        100.0 -> "100.0",
        -0.5 -> "-0.5",
        1.2345e25 -> "1.2345E25"
      )
      edges.foreach((number, text) => assert(LogEncoder[Double].encode(number).json == text, text))
    }
  }

  "R321 Immutable message segments for formatters" - {
    "Renderers distinguish text and values" in {
      val event = bound("Loaded {Count} files from {Path}", Arg(3), Arg("src"))
      assert(
        shape(event) == Vector(
          Left("Loaded "),
          Right("Count" -> "3"),
          Left(" files from "),
          Right("Path" -> "\"src\"")
        )
      )
      assert(event.segments.map(_.text).mkString == "Loaded 3 files from src")
    }
    "Existing template behavior is preserved" in {
      assert(
        shape(bound("From {Path} to {Target}", Arg("a"))) ==
          Vector(Left("From "), Right("Path" -> "\"a\""), Left(" to {Target}"))
      )
      assert(
        shape(bound("Use {{Name}} for {Value}", Arg(7))) ==
          Vector(Left("Use {Name} for "), Right("Value" -> "7"))
      )
      assert(shape(bound("Value {Name", Arg(5))) == Vector(Left("Value {Name")))
      assert(shape(bound("")) == Vector.empty)
      assert(
        shape(bound("{Name} and {Name}", Arg("a"), Arg("b"))) ==
          Vector(Right("Name" -> "\"a\""), Left(" and "), Right("Name" -> "\"a\""))
      )
      corpus.foreach { (template, args, message) =>
        val event = bound(template, args*)
        assert(event.message == message, template)
        assert(event.segments.map(_.text).mkString == message, template)
      }
    }
    "A renderer cannot mutate a kept event" in {
      val event = bound(
        "Saved {Order} and {Items}",
        Arg(LogValue.encode(Items(Vector(1, 2)))),
        Arg(LogValue.encode(Vector(3)))
      )
      val changed = event.segments.drop(4)
      assert(changed.isEmpty)
      assert(
        shape(event) == Vector(
          Left("Saved "),
          Right("Order" -> """{"items":[1,2]}"""),
          Left(" and "),
          Right("Items" -> "[3]")
        )
      )
      assert(event.message == """Saved {"items":[1,2]} and [3]""")
    }
    "a bound segment keeps the JSON type (pinned test)" in {
      val event = bound(
        "{A} {B} {C} {D} {E}",
        Arg("text"),
        Arg(true),
        Arg(LogValue.empty),
        Arg(LogValue.encode(Vector(1, 2))),
        Arg(LogValue.encode(Ident(1)))
      )
      assert(
        event.segments.map(_.text).mkString("|") == """text| |true| |null| |[1,2]| |{"id":1}"""
      )
      assert(
        event.properties.map(_.value.json) ==
          Vector("\"text\"", "true", "null", "[1,2]", """{"id":1}""")
      )
    }
  }

  "R322 Level filter without unemit-able event levels" - {
    "Off rejects every level including Critical" in
      assert(levels.forall(level => !LevelFilter.Off.allows(level)))
    "AtLeast matches level order" in {
      val warning = atLeast(Warning)
      assert(!warning.allows(Information) && warning.allows(Warning) && warning.allows(Error))
    }
    "a filter has a text and a default (pinned test)" in {
      assert(Render.asString(atLeast(Warning)) == "Warning")
      assert(Render.asString(LevelFilter.Off: LevelFilter) == "Off")
      assert(LevelFilter.default == atLeast(Information))
      assert(Level.values.length == 6)
    }
  }

  "R323 Category prefix rules" - {
    "Longest dot-segment prefix wins" in {
      val rules = FilterRules
        .fromLevel(Warning)
        .withRule(prefix("morphir"), atLeast(Information))
        .withRule(prefix("morphir.build"), atLeast(Debug))
        .withRule(prefix("noisy"), LevelFilter.Off)
      assert(rules.resolve(Some("morphir.build.ir")) == atLeast(Debug))
      assert(rules.resolve(Some("morphir.build")) == atLeast(Debug))
      assert(rules.resolve(Some("morphir.cli")) == atLeast(Information))
      assert(rules.resolve(Some("morphir2")) == atLeast(Warning))
      assert(rules.resolve(Some("noisy.worker")) == LevelFilter.Off)
      assert(rules.resolve(None) == atLeast(Warning))
    }
    "Invalid prefix is rejected at parse time" in {
      def rejected(input: String, rule: CategoryPrefixRule) =
        assert(
          CategoryPrefix.parse(input) ==
            Result.fail(FilterError.InvalidCategoryPrefix(input, rule)),
          input
        )
      rejected("", Empty)
      rejected("a" * 257, TooLong)
      rejected(".morphir", LeadingDot)
      rejected("morphir.", TrailingDot)
      rejected("morphir..build", EmptySegment)
      rejected("morphir build", InvalidCharacter(' '))
      rejected("morphir\nbuild", InvalidCharacter('\n'))
      rejected("morphir\u007fbuild", InvalidCharacter(0x7f))
      Vector("a", "!~", "morphir.build-v1_2", "a" * 256).foreach { input =>
        assert(CategoryPrefix.parse(input).map(_.value) == Result.succeed(input), input)
      }
    }
    "Filter combinator enforces rules on enabled_for and log" in {
      for
        backend <- filterCounting
        root = backend.filtered(pinnedRules)
        _ <- root.category("morphir.http").warn("Ignored warning")
        _ <- root.category("noisy.worker").critical(sys.error("template was read"))
        muted <- backend.logCalls
        checks <- backend.enabledForCalls
        _ <- root.category("morphir.build.ir").debug("Enabled debug")
        enabled <- backend.logCalls
        _ <- root.debug("Uncategorized debug dropped")
        dropped <- backend.logCalls
        _ <- root.info("Uncategorized info kept")
        kept <- backend.logCalls
      yield
        assert(muted == 0 && checks == 0)
        assert(enabled == 1 && dropped == 1 && kept == 2)
    }
    "a prefix matches only at a segment boundary (pinned test)" in {
      val morphir = prefix("morphir")
      assert(Vector("morphir", "morphir.build", "morphir.build.ir").forall(morphir.matches))
      assert(!Vector("morphir2", "morphi", "other.morphir").exists(morphir.matches))
    }
    "the first broken rule from the left is named (pinned source)" in {
      def rule(input: String) = CategoryPrefix.parse(input) match
        case Result.Failure(FilterError.InvalidCategoryPrefix(_, broken)) => Some(broken)
        case _ => None
      assert(rule("a b..c") == Some(InvalidCharacter(' ')))
      assert(rule("a..b c") == Some(EmptySegment))
      assert(rule(".a b") == Some(LeadingDot))
      assert(rule(" a.") == Some(TrailingDot))
      assert(rule("." * 257) == Some(TooLong))
      assert(rule("\ud83d\ude00" * 200) == Some(InvalidCharacter(0x1f600)))
      assert(rule("\ud83d\ude00" * 257) == Some(TooLong))
    }
    "a message names the input and the rule (pinned source)" in {
      def message(input: String) = CategoryPrefix.parse(input) match
        case Result.Failure(error) => error.message
        case _ => ""
      assert(
        message(".morphir") ==
          "Invalid category prefix \".morphir\": prefix must not start with '.'"
      )
      assert(message("") == "Invalid category prefix \"\": prefix must not be empty")
      assert(
        message("a" * 257) ==
          s"Invalid category prefix \"${"a" * 257}\": prefix must be at most 256 characters"
      )
      assert(
        message("morphir.") == "Invalid category prefix \"morphir.\": prefix must not end with '.'"
      )
      assert(
        message("morphir..build") ==
          "Invalid category prefix \"morphir..build\": prefix must not contain an empty segment ('..')"
      )
      assert(
        message("morphir build") ==
          "Invalid category prefix \"morphir build\": character ' ' is not allowed in a category prefix"
      )
      assert(
        message("a\nb") ==
          "Invalid category prefix \"a\\nb\": character '\\n' is not allowed in a category prefix"
      )
      assert(
        message("a\u007fb") ==
          "Invalid category prefix \"a\u007fb\": character '\\u{7f}' is not allowed in a category prefix"
      )
      assert(
        message("a\u00e9") ==
          "Invalid category prefix \"a\u00e9\": character '\u00e9' is not allowed in a category prefix"
      )
      assert(
        message("a\u200b") ==
          "Invalid category prefix \"a\u200b\": character '\\u{200b}' is not allowed in a category prefix"
      )
    }
    "rules are equal in each order, and a new rule replaces an old one (pinned test)" in {
      val one = FilterRules
        .fromLevel(Warning)
        .withRule(prefix("morphir"), atLeast(Information))
        .withRule(prefix("morphir.build"), atLeast(Debug))
        .withRule(prefix("noisy"), LevelFilter.Off)
      val two = FilterRules
        .fromLevel(Warning)
        .withRule(prefix("noisy"), LevelFilter.Off)
        .withRule(prefix("morphir.build"), atLeast(Debug))
        .withRule(prefix("morphir"), atLeast(Information))
      val replaced = one.withRule(prefix("morphir.build"), atLeast(Trace))
      assert(one == two)
      assert(replaced.resolve(Some("morphir.build")) == atLeast(Trace))
      assert(one.resolve(Some("morphir.build")) == atLeast(Debug))
      assert(replaced.rules.size == 3)
      // Longest first, and prefixes of one length in the order of their text (pinned source).
      assert(one.rules.map(_._1.value) == Vector("morphir.build", "morphir", "noisy"))
      val sameLength = FilterRules()
        .withRule(prefix("b.a"), LevelFilter.Off)
        .withRule(
          prefix("a.b"),
          LevelFilter.Off
        )
      assert(sameLength.rules.map(_._1.value) == Vector("a.b", "b.a"))
      assert(
        FilterRules().default == atLeast(Information) && FilterRules.off.default == LevelFilter.Off
      )
    }
  }

  "R324 Dynamic level and filter switches" - {
    "LevelSwitch raises and lowers verbosity live" in {
      for
        memory <- Logger.memory
        switch <- LevelSwitch.init(atLeast(Warning))
        logger = memory.minLevel(switch)
        initial <- switch.get
        _ <- logger.debug("First debug dropped")
        first <- memory.events
        _ <- switch.set(atLeast(Debug))
        raised <- switch.get
        _ <- logger.debug("Second debug kept")
        second <- memory.events
        _ <- switch.set(LevelFilter.Off)
        critical <- logger.enabled(Critical)
        allowed <- switch.allows(Critical)
        _ <- logger.critical("Muted critical")
        last <- memory.events
      yield
        assert(initial == atLeast(Warning) && first.isEmpty)
        assert(raised == atLeast(Debug))
        assert(second.map(_.message) == Vector("Second debug kept"))
        assert(!critical && !allowed)
        assert(last.map(_.message) == Vector("Second debug kept"))
    }
    "FilterSwitch swaps category rules for existing derived loggers" in {
      val next = FilterRules
        .fromLevel(Warning)
        .withRule(prefix("morphir.build"), atLeast(Trace))
        .withRule(prefix("morphir.http"), LevelFilter.Off)
      for
        memory <- Logger.memory
        switch <- FilterSwitch.init(FilterRules.fromLevel(Warning))
        root = memory.filtered(switch)
        build = root.category("morphir.build")
        http = root.category("morphir.http")
        before <- build.enabled(Trace)
        _ <- build.trace("Before swap")
        none <- memory.events
        _ <- switch.set(next)
        current <- switch.get
        after <- build.enabled(Trace)
        _ <- build.trace("After swap")
        muted <- http.enabled(Critical)
        allowed <- switch.allows(Some("morphir.http"), Critical)
        _ <- http.critical("Muted http")
        events <- memory.events
      yield
        assert(!before && none.isEmpty)
        assert(current == next && after && !muted && !allowed)
        assert(events.map(_.message) == Vector("After swap"))
        assert(events.map(_.category) == Vector(Some("morphir.build")))
      end for
    }
    "a switch starts at the default (pinned test)" in {
      for
        level <- LevelSwitch.init()
        filter <- FilterSwitch.init()
        first <- level.get
        second <- filter.get
      yield assert(first == atLeast(Information) && second == FilterRules())
    }
  }

  "R325 Explicit context enrichment" - {
    "Nested enrichment preserves outer-to-inner order" in {
      for
        memory <- Logger.memory
        logger = memory
          .withProperty("Tenant", "acme")
          .withProperties(Vector(Property.of("RequestId", "req-42"), Property.of("Step", 1)))
        _ <- logger.info("Loaded {Count} files", Arg(3))
        events <- memory.events
      yield
        val context = Vector("Tenant" -> "\"acme\"", "RequestId" -> "\"req-42\"", "Step" -> "1")
        assert(pairs(events.head.context) == context)
        assert(pairs(events.head.properties) == Vector("Count" -> "3"))
        assert(pairs(events.head.allProperties) == context :+ ("Count" -> "3"))
    }
    "context from two wrappers and a scope stays in order (pinned test)" in {
      for
        memory <- Logger.memory
        request = memory
          .withProperty("Tenant", "acme")
          .withProperties(Vector(Property.of("RequestId", "req-42")))
        _ <- Env.run(request: Logger)(
          Logger.scoped(Vector(Property.of("Target", "linux")))(
            _.info("Building {Target}", Arg("wasm"))
          )
        )
        events <- memory.events
      yield
        assert(events.head.message == "Building wasm")
        assert(
          pairs(events.head.context) ==
            Vector("Tenant" -> "\"acme\"", "RequestId" -> "\"req-42\"", "Target" -> "\"linux\"")
        )
        assert(pairs(events.head.properties) == Vector("Target" -> "\"wasm\""))
    }
    "Mutating caller inputs does not affect the enricher" in {
      val items = ArrayBuffer(1, 2)
      for
        memory <- Logger.memory
        enriched = memory.withProperty("Ids", items)
        _ = items.append(3)
        _ <- enriched.info("First")
        events <- memory.events
      yield
        assert(items.size == 3)
        assert(pairs(events.head.context) == Vector("Ids" -> "[1,2]"))
    }
    "Lexical scoped helper runs with enriched logger" in {
      for
        memory <- Logger.memory
        result <- Env.run(memory: Logger) {
          Logger.scoped(Vector(Property.of("RequestId", "req-9")))(log =>
            log.info("Handled").map(_ => 42)
          )
        }
        _ <- memory.info("Outside")
        events <- memory.events
      yield
        assert(result == 42 && events.size == 2)
        assert(pairs(events(0).context) == Vector("RequestId" -> "\"req-9\""))
        assert(events(1).context.isEmpty)
    }
    "an enriched logger passes the level checks on (pinned test)" in {
      val rules = FilterRules.fromLevel(Warning).withRule(prefix("morphir.build"), atLeast(Debug))
      for
        backend <- filterCounting
        root = backend.filtered(rules)
        _ <- root.withProperty("RequestId", "req-1").category("morphir.http").debug("Dropped")
        dropped <- backend.logCalls
        checks <- backend.enabledForCalls
        _ <- root.withProperty("RequestId", "req-2").category("morphir.build").debug("Accepted")
        accepted <- backend.logCalls
      yield assert(dropped == 0 && checks == 0 && accepted == 1)
    }
    "an enriched logger asks only the level check of a write (pinned test)" in {
      for
        backend <- enabledOnly
        _ <- backend.withProperty("RequestId", "req-1").info("Accepted via enabled")
        events <- backend.events
      yield
        assert(events.size == 1)
        assert(pairs(events.head.context) == Vector("RequestId" -> "\"req-1\""))
    }
  }

  "R326 Template isolation from context" - {
    "Context property with same name does not alter rendered message" in {
      for
        memory <- Logger.memory
        _ <- memory.withProperty("Target", "linux").info("Building {Target}", Arg("wasm"))
        events <- memory.events
      yield
        val event = events.head
        assert(event.message == "Building wasm")
        assert(shape(event) == Vector(Left("Building "), Right("Target" -> "\"wasm\"")))
        assert(pairs(event.properties) == Vector("Target" -> "\"wasm\""))
        assert(event.property("Target").map(_.text) == Some("wasm"))
        assert(pairs(event.context) == Vector("Target" -> "\"linux\""))
        assert(
          pairs(event.allProperties) == Vector("Target" -> "\"linux\"", "Target" -> "\"wasm\"")
        )
    }
    "Context property does not fill an unbound template hole" in {
      for
        memory <- Logger.memory
        _ <- memory.withProperty("Target", "linux").info("Building {Target}")
        events <- memory.events
      yield
        val event = events.head
        assert(event.message == "Building {Target}")
        assert(shape(event) == Vector(Left("Building {Target}")))
        assert(event.properties.isEmpty && event.property("Target").isEmpty)
        assert(pairs(event.context) == Vector("Target" -> "\"linux\""))
    }
  }
end LoggingParityTest

private object LoggingParityTest:
  val levels: Vector[Level] = Vector(Trace, Debug, Information, Warning, Error, Critical)

  final case class Order(id: Int, total: Double)
  given Schema[Order] = Schema.derived
  final case class Ident(id: Int)
  given Schema[Ident] = Schema.derived
  final case class Items(items: Vector[Int])
  given Schema[Items] = Schema.derived

  /** A list that a caller can change after it gave the list to the logger. */
  given LogEncoder[ArrayBuffer[Int]] = LogEncoder.derived[Vector[Int]].contramap(_.toVector)

  final case class LoadFailed(path: String) extends Exception(path):
    override def toString: String = s"LoadFailed($path)"
  object NotFound extends Exception("not found"):
    override def toString: String = "NotFound"
  final case class TokenRejected(token: String) extends Exception("rejected"):
    override def toString: String = "TokenRejected(token=<redacted>)"

  /** An application logger that implements only `receive`. */
  final class AppLogger(kept: AtomicRef[Vector[LogEvent]]) extends Logger:
    def receive(event: LogEvent): Unit < Sync = kept.updateAndGet(_ :+ event).unit
    def events: Vector[LogEvent] < Sync = kept.get
  def appLogger: AppLogger < Sync = AtomicRef.init(Vector.empty[LogEvent]).map(new AppLogger(_))

  /** Enables `minimum` and higher through `enabled` only, and counts the calls of `receive`. */
  final class CountingLogger(minimum: Level, calls: AtomicInt) extends Logger:
    override def enabled(level: Level): Boolean < Sync = level >= minimum
    def receive(event: LogEvent): Unit < Sync = calls.incrementAndGet.unit
    def count: Int < Sync = calls.get
  def counting(minimum: Level): CountingLogger < Sync =
    AtomicInt.init.map(new CountingLogger(minimum, _))

  /** Enables each level and category, and counts the calls of `enabledFor` and `receive`. */
  final class FilterCountingLogger(checks: AtomicInt, calls: AtomicInt) extends Logger:
    override def enabledFor(category: Option[String], level: Level): Boolean < Sync =
      checks.incrementAndGet.map(_ => true)
    def receive(event: LogEvent): Unit < Sync = calls.incrementAndGet.unit
    def enabledForCalls: Int < Sync = checks.get
    def logCalls: Int < Sync = calls.get
  def filterCounting: FilterCountingLogger < Sync =
    for
      checks <- AtomicInt.init
      calls <- AtomicInt.init
    yield new FilterCountingLogger(checks, calls)

  /** Enables `Information` and higher through `enabled`, and nothing through `enabledFor`. */
  final class EnabledOnly(kept: AtomicRef[Vector[LogEvent]]) extends Logger:
    override def enabled(level: Level): Boolean < Sync = level >= Information
    override def enabledFor(category: Option[String], level: Level): Boolean < Sync = false
    def receive(event: LogEvent): Unit < Sync = kept.updateAndGet(_ :+ event).unit
    def events: Vector[LogEvent] < Sync = kept.get
  def enabledOnly: EnabledOnly < Sync =
    AtomicRef.init(Vector.empty[LogEvent]).map(new EnabledOnly(_))

  def atLeast(level: Level): LevelFilter = LevelFilter.AtLeast(level)
  def prefix(text: String): CategoryPrefix =
    CategoryPrefix.parse(text).getOrElse(sys.error(s"fixture prefix $text"))

  /** The rules of the pinned combinator tests. */
  val pinnedRules: FilterRules = FilterRules
    .fromLevel(Information)
    .withRule(prefix("morphir.http"), atLeast(Error))
    .withRule(prefix("morphir.build"), atLeast(Debug))
    .withRule(prefix("noisy"), LevelFilter.Off)

  def bound(template: String, args: Arg*): LogEvent =
    LogEvent.bind(Information, None, template, args)

  def pairs(values: Vector[Property]): Vector[(String, String)] =
    values.map(property => property.name -> property.value.json)

  /** Literal text on the left, the name and JSON of a bound value on the right. */
  def shape(event: LogEvent): Vector[Either[String, (String, String)]] = event.segments.map {
    case Segment.Literal(text) => Left(text)
    case Segment.Bound(property) => Right(property.name -> property.value.json)
  }

  def writeEach(logger: Logger): Unit < Sync =
    Kyo.foreachDiscard(levels)(level => logger.write(level, "event"))

  /** The pinned templates and arguments, with the message that the pinned grammar gives. */
  val corpus: Vector[(String, Seq[Arg], String)] = Vector(
    ("Disk {Name} is low", Seq(Arg("C")), "Disk C is low"),
    ("Loaded {Count} files from {Path}", Seq(Arg(3), Arg("src")), "Loaded 3 files from src"),
    ("{A}{B_2}", Seq(Arg(1), Arg(2)), "12"),
    ("Use {{Name}} for {Value}", Seq(Arg(7)), "Use {Name} for 7"),
    ("Value {Name", Seq(Arg(5)), "Value {Name"),
    ("Empty {} here", Seq(Arg(1)), "Empty {} here"),
    ("A {first name} B", Seq(Arg("x")), "A {first name} B"),
    ("Close } only", Seq.empty, "Close } only"),
    ("", Seq.empty, ""),
    ("From {Path} to {Target}", Seq(Arg("a")), "From a to {Target}"),
    ("{Missing}", Seq.empty, "{Missing}"),
    ("Done {Count}", Seq(Arg(1), Arg(2)), "Done 1"),
    ("{Name} and {Name}", Seq(Arg("a"), Arg("b")), "a and a"),
    ("{Name} and {Name} and {Other}", Seq(Arg("a"), Arg("b")), "a and a and {Other}"),
    ("Saved {Order}", Seq(Arg(LogValue.encode(Ident(1)))), """Saved {"id":1}"""),
    (
      "{A} {B} {C} {D} {E}",
      Seq(
        Arg("text"),
        Arg(true),
        Arg(LogValue.empty),
        Arg(LogValue.encode(Vector(1, 2))),
        Arg(1.5)
      ),
      "text true null [1,2] 1.5"
    ),
    ("{{{Name}}}", Seq(Arg("x")), "{x}"),
    ("}}{{", Seq.empty, "}{"),
    ("{{{", Seq.empty, "{{"),
    ("Line {One}\nLine {Two}", Seq(Arg("a\nb"), Arg(2)), "Line a\nb\nLine 2"),
    (
      "Unicode {Word} \u2713",
      Seq(Arg("h\u00e9llo \ud83d\ude00")),
      "Unicode h\u00e9llo \ud83d\ude00 \u2713"
    )
  )
end LoggingParityTest
