package moonrockz.lander.logging

import FileWriterParityTest.{direct, sample, sink as fileSink}
import kyo.*
import kyo.test.*
import moonrockz.lander.testkit.{must, Waits}

/** A test for each pinned case of `session/session_cases_wbtest.mbt`, with its name and its values,
  * and for the pinned scenarios of `logging-sinks` about a session.
  *
  * The clock is virtual and starts at 2026-10-27T14:23:07.024Z. No test waits for real time. A leaf
  * with no mark has the name of a pinned scenario. A leaf marked "(pinned test)" has the name of a
  * pinned test.
  */
class SessionParityTest extends Test[Async]:
  import SessionParityTest.*

  "R631 One captured record for each accepted event" - {
    "A delayed write retains its timestamp" in session { time =>
      for
        console <- Recorder.stalled(Recorder.console)
        memory <- MemoryFiles.init
        file = FileOutput.destination(fileSink(policy = RollingPolicy.Daily), memory.io)
        _ <- time.set(beforeMidnight)
        opened <- Session.open(Vector(console.destination(), file))
        _ <- opened.logger.info("last of the day")
        _ <- console.busy
        _ <- time.set(afterMidnight)
        _ <- console.release
        report <- opened.close
        seen <- console.texts
        names <- memory.names("/logs")
        text <- memory.text("/logs/acme-20261028.log")
      yield
        assert(report.successful, report.toString)
        assert(seen == Vector("2026-10-27T23:59:59.999Z last of the day\n"))
        // The file is the one of the day of the write, and the line has the time of the event.
        assert(names == Vector("acme-20261028.log"), names.toString)
        assert(text == Some("2026-10-27T23:59:59.999Z [INF] last of the day\n"), text.toString)
    }

    "Two destinations observe one record" in session { _ =>
      for
        console <- Recorder.healthy(Recorder.console)
        file <- Recorder.healthy(Recorder.files)
        opened <- Session.open(Vector(console.destination(), file.destination()))
        _ <- opened.logger
          .category("app")
          .withProperty("RequestId", "req-42")
          .error(Fault("first"), "Loaded {Count} files", Arg(3))
        _ <- opened.close
        first <- console.records
        second <- file.records
      yield
        assert(first.size == 1 && first == second)
        val record = first.head
        assert(record.timestamp == sample && record.sequence == 1L)
        assert(record.event.level == Level.Error && record.event.category == Some("app"))
        assert(record.event.template == "Loaded {Count} files")
        assert(record.event.message == "Loaded 3 files")
        assert(record.event.error.map(_.text) == Some("first"))
        assert(
          record.event.allProperties.map(p => p.name -> p.value.json) ==
            Vector("RequestId" -> "\"req-42\"", "Count" -> "3")
        )
    }

    "accepted events reach each destination in order with one captured time (pinned test)" in
      session { _ =>
        for
          console <- Recorder.healthy(Recorder.console)
          file <- Recorder.healthy(Recorder.files)
          opened <- Session.open(Vector(console.destination(), file.destination()))
          _ <- opened.logger.info("Loaded {Count} files", Arg(3))
          _ <- opened.logger.info("Done")
          report <- opened.close
          first <- console.texts
          second <- file.texts
          levels <- console.records.map(_.map(_.event.level))
          closes <- console.closed
        yield
          assert(
            first == Vector(
              "2026-10-27T14:23:07.024Z Loaded 3 files\n",
              "2026-10-27T14:23:07.024Z Done\n"
            )
          )
          assert(second == first && levels == Vector(Level.Information, Level.Information))
          assert(report.accepted == 2L && closes == 1)
          assert(report.destinations.map(_.counts) == Vector.fill(2)(SinkCounts(2, 0, 0)))
          assert(report.successful)
      }

    "capture keeps each part of the event and the error text of that time (pinned test)" in
      session { _ =>
        var text = "before"
        val changing = new Exception:
          override def toString: String = text
        for
          console <- Recorder.stalled(Recorder.console)
          opened <- Session.open(Vector(console.destination()))
          _ <- opened.logger
            .category("app")
            .warn(
              changing,
              "Disk {Name} at {Percent}",
              Arg("C"),
              Arg(91)
            )
          _ <- Sync.defer { text = "after" }
          _ <- console.release
          _ <- opened.close
          records <- console.records
        yield
          val event = records.head.event
          assert(event.level == Level.Warning && event.category == Some("app"))
          assert(event.template == "Disk {Name} at {Percent}" && event.message == "Disk C at 91")
          assert(
            event.properties.map(p => p.name -> p.value.json) ==
              Vector("Name" -> "\"C\"", "Percent" -> "91")
          )
          assert(event.segments.size == 4)
          assert(event.error.map(_.text) == Some("before"))
        end for
      }
  }

  "R632 Bounded delivery that raises nothing" - {
    "A slow writer cannot grow the queue without limit" in session { _ =>
      // A record of the second session has 33 bytes, so two of them fit and a third does not.
      val (twoEvents, twoRecords) = (limits(events = 2), limits(bytes = 80, record = 80))
      for
        slow <- Recorder.stalled(Recorder.console)
        healthy <- Recorder.healthy(Recorder.files)
        byCount <- Session.open(
          Vector(slow.destination(), healthy.destination()),
          limits = twoEvents
        )
        _ <- Kyo.foreachDiscard(1 to 5)(i => byCount.logger.info("event {N}", Arg(i)))
        counted <- byCount.status
        slowBytes <- Recorder.stalled(Recorder.console)
        byBytes <- Session.open(Vector(slowBytes.destination()), limits = twoRecords)
        _ <- Kyo.foreachDiscard(1 to 5)(i => byBytes.logger.info("event {N}", Arg(i)))
        sized <- byBytes.status
        _ <- slow.release
        _ <- slowBytes.release
        _ <- byCount.close
        _ <- byBytes.close
        first <- messages(slow)
        second <- messages(healthy)
        third <- messages(slowBytes)
      yield
        assert(counted.accepted == 2L && counted.full == 3L, counted.toString)
        assert(sized.accepted == 2L && sized.full == 3L, sized.toString)
        val kept = Vector("event 1", "event 2")
        assert(first == kept && second == kept && third == kept)
      end for
    }

    "A record exceeds its own limit" in session { _ =>
      for
        output <- Recorder.stalled(Recorder.console)
        opened <- Session.open(Vector(output.destination()), limits = limits(record = 40))
        _ <- opened.logger.info("short")
        _ <- opened.logger.info("a message that is longer than the record limit")
        _ <- opened.logger.info("tail")
        during <- opened.status
        _ <- output.release
        report <- opened.close
        seen <- messages(output)
      yield
        assert(during.accepted == 2L && during.oversized == 1L && during.full == 0L)
        assert(seen == Vector("short", "tail"))
        assert(
          report.oversized == 1L && report.counts.values.toVector == Vector(SinkCounts(2, 0, 0))
        )
    }

    "a stalled writer bounds the queue by count and keeps the order (pinned test)" in session { _ =>
      for
        output <- Recorder.stalled(Recorder.console)
        opened <- Session.open(Vector(output.destination()), limits = limits(events = 3))
        _ <- Kyo.foreachDiscard(0 until 10)(i => opened.logger.info("event {N}", Arg(i)))
        during <- opened.status
        enabled <- opened.logger.enabled(Level.Information)
        _ <- output.release
        report <- opened.close
        seen <- messages(output)
      yield
        assert(during.accepted == 3L && during.full == 7L && enabled)
        assert(seen == Vector("event 0", "event 1", "event 2"))
        assert(report.full == 7L && report.totalDropped == 7L)
    }

    "the byte limit counts every destination and the in-flight record (pinned test)" in session {
      _ =>
        // Each payload is `2026-10-27T14:23:07.024Z abcd` and LF: 30 bytes, so one record has 60
        // bytes for two destinations.
        for
          first <- Recorder.stalled(Recorder.console)
          second <- Recorder.healthy(Recorder.files)
          opened <- Session.open(
            Vector(first.destination(), second.destination()),
            limits = limits(bytes = 150, record = 150)
          )
          _ <- Kyo.foreachDiscard(0 until 5)(_ => opened.logger.info("abcd"))
          _ <- first.busy
          _ <- opened.logger.info("abcd")
          _ <- first.release
          report <- opened.close
        yield assert(report.accepted == 2L && report.full == 4L, report.toString)
    }

    "a record at each byte limit fits, and a written record gives its bytes back (Scala only)" in
      session { _ =>
        for
          output <- Recorder.stalled(Recorder.console)
          // A record has 30 bytes: one is at its own limit, and two are at the limit of the queue.
          opened <- Session.open(
            Vector(output.destination()),
            limits = limits(bytes = 60, record = 30)
          )
          _ <- Kyo.foreachDiscard(0 until 3)(_ => opened.logger.info("abcd"))
          full <- opened.status
          _ <- output.release
          _ <- opened.drain
          _ <- opened.logger.info("efgh")
          report <- opened.close
          seen <- messages(output)
        yield
          assert(full.accepted == 2L && full.full == 1L && full.oversized == 0L, full.toString)
          assert(report.accepted == 3L && report.full == 1L, report.toString)
          assert(seen == Vector("abcd", "abcd", "efgh"))
      }

    "an oversized record is counted and does not evict earlier records (pinned test)" in session {
      _ =>
        for
          output <- Recorder.healthy(Recorder.console)
          opened <- Session.open(
            Vector(output.destination()),
            limits = limits(bytes = 1000, record = 40)
          )
          _ <- opened.logger.info("short")
          _ <- opened.logger.info("a message that is longer than the record limit")
          _ <- opened.logger.info("tail")
          report <- opened.close
          seen <- output.texts
        yield assert(report.oversized == 1L && report.accepted == 2L && seen.size == 2)
    }

    "a log call from the observer is dropped as reentrant (pinned test)" in session { _ =>
      for
        broken <- Recorder.failingAfter(0, Recorder.console)
        healthy <- Recorder.healthy(Recorder.files)
        session <- AtomicRef.init(Option.empty[Session])
        observed <- AtomicRef.init(Vector.empty[SinkOperation])
        opened <- Session.open(
          Vector(broken.destination(), healthy.destination()),
          observer = failure =>
            observed
              .updateAndGet(_ :+ failure.operation)
              .andThen(session.get)
              .map(Kyo.foreachDiscard(_)(_.logger.info("from the observer")))
        )
        _ <- session.set(Some(opened))
        _ <- opened.logger.info("first")
        _ <- opened.drain
        report <- opened.close
        operations <- observed.get
        seen <- messages(healthy)
      yield
        assert(operations == Vector(SinkOperation.Write) && seen == Vector("first"))
        assert(report.reentrant == 1L && report.accepted == 1L)
    }

    "a log call from the Show of an error is dropped as reentrant (pinned test)" in session { _ =>
      for
        output <- Recorder.healthy(Recorder.console)
        opened <- Session.open(Vector(output.destination()))
        _ <- opened.logger.error(Loud(opened), "failed")
        report <- opened.close
        seen <- messages(output)
        errors <- output.records.map(_.flatMap(_.event.error).map(_.text))
      yield
        assert(report.reentrant == 1L && report.accepted == 1L)
        assert(seen == Vector("failed") && errors == Vector("loud"))
    }
  }

  "R633 Drain and close" - {
    "Producers continue during drain" in session { _ =>
      for
        output <- Recorder.stalled(Recorder.console)
        opened <- Session.open(Vector(output.destination()))
        _ <- Kyo.foreachDiscard(0 until 5)(i => opened.logger.info("early {N}", Arg(i)))
        drain <- Fiber.init(opened.drain)
        stop <- AtomicBoolean.init(false)
        // This producer does not stop before the drain ends, so the queue need not be empty then.
        producer <- Fiber.init(produce(opened.logger, stop))
        _ <- output.release
        drained <- drain.get
        _ <- stop.set(true)
        late <- producer.get
        report <- opened.close
        seen <- messages(output)
      yield
        assert(drained.phase == SessionPhase.Open && drained.written >= 5L, drained.toString)
        assert(seen.take(5) == Vector.tabulate(5)(i => s"early $i"))
        assert(report.accepted + report.full == 5L + late && !report.timedOut)
    }

    "Repeated close and writes after close" in session { _ =>
      for
        output <- Recorder.healthy(Recorder.console)
        opened <- Session.open(Vector(output.destination()))
        _ <- opened.logger.info("before")
        first <- opened.close
        second <- opened.close
        closes <- output.closed
        enabled <- Kyo.foreach(Level.values.toVector)(opened.logger.enabled(_))
        // A level method sees a disabled logger, and reads none of its values.
        _ <- opened.logger.critical("{Value}", Arg.later(sys.error("read")))
        untouched <- opened.status
        _ <- opened.logger.receive(LogEvent.bind(Level.Information, None, "late", Seq.empty))
        last <- opened.status
        seen <- messages(output)
      yield
        assert(first == second && closes == 1 && first.phase == SessionPhase.Closed)
        assert(enabled.forall(_ == false) && untouched == first)
        assert(first.rejected == 0L && last == first.copy(rejected = 1))
        assert(seen == Vector("before"))
    }

    "drain waits for its barrier while producers continue (pinned test)" in session { _ =>
      for
        output <- Recorder.healthy(Recorder.console)
        opened <- Session.open(Vector(output.destination()))
        _ <- Kyo.foreachDiscard(0 until 5)(i => opened.logger.info("early {N}", Arg(i)))
        producer <- Fiber.init(
          Kyo.foreachDiscard(0 until 200)(i =>
            opened.logger.info("late {N}", Arg(i)).andThen(Waits.pause)
          )
        )
        drained <- opened.drain
        seen <- messages(output)
        _ <- producer.get
        report <- opened.close
      yield
        assert(!drained.timedOut && seen.size >= 5 && seen(4) == "early 4")
        assert(report.accepted == 205L)
    }

    "cancelling hosted close still drains once and concurrent finalization waits (pinned test)" in
      session { _ =>
        for
          output <- Recorder.stalled(Recorder.console)
          opened <- Session.open(Vector(output.destination()))
          _ <- opened.logger.info("accepted before close")
          hosted <- Fiber.init(opened.close)
          _ <- Waits.eventually(opened.status)(_.phase == SessionPhase.Closing)
          _ <- hosted.interrupt
          last <- Fiber.init(opened.close)
          _ <- Waits.settle()
          early <- last.poll
          _ <- output.release
          report <- last.get
          again <- opened.close
          closes <- output.closed
          seen <- messages(output)
        yield
          assert(early.isEmpty && report.phase == SessionPhase.Closed && again == report)
          assert(report.successful && report.written == 1L)
          assert(closes == 1 && seen == Vector("accepted before close"))
      }

    "a drain timeout ends close and counts the records it did not write (pinned test)" in session {
      time =>
        for
          output <- Recorder.stalled(Recorder.console)
          opened <- Session.open(Vector(output.destination()), limits = brief)
          _ <- Kyo.foreachDiscard(0 until 3)(_ => opened.logger.info("stuck"))
          report <- closeAtLimit(opened, time)
          closes <- Waits.eventually(output.closed)(_ > 0)
        yield
          assert(report.phase == SessionPhase.TimedOut && !report.successful)
          assert(report.destinations.map(_.counts) == Vector(SinkCounts(0, 0, 3)))
          assert(closes == 1)
    }

    "with_outputs closes the session when the body raises (pinned test)" in session { _ =>
      for
        output <- Recorder.healthy(Recorder.console)
        result <- Abort.run[Throwable](Scope.run {
          Session.open(Vector(output.destination())).map { opened =>
            opened.logger
              .info("before the failure")
              .andThen(Abort.fail(new Exception("body failed")))
          }
        })
        seen <- messages(output)
        closes <- output.closed
      yield
        assert(result.failure.map(_.getMessage) == Present("body failed"))
        assert(seen == Vector("before the failure") && closes == 1)
    }

    "a drain after a drain timeout returns false at once (pinned test)" in session { time =>
      for
        output <- Recorder.stalled(Recorder.console)
        opened <- Session.open(Vector(output.destination()), limits = brief)
        _ <- opened.logger.info("stuck")
        _ <- closeAtLimit(opened, time)
        // The clock does not move here, so a drain that waits would not end.
        drain <- Fiber.init(opened.drain)
        ended <- Waits.ends(drain)
        drained <- if ended then drain.get else fail("the drain waits")
      yield assert(drained.timedOut)
    }

    "a timeout at the second destination counts the front record once (pinned test)" in session {
      time =>
        for
          first <- Recorder.healthy(Recorder.console)
          second <- Recorder.stalled(Recorder.files)
          opened <- Session.open(
            Vector(first.destination(), second.destination()),
            limits = brief
          )
          _ <- opened.logger.info("one")
          _ <- opened.logger.info("two")
          _ <- second.busy
          report <- closeAtLimit(opened, time)
          closes <- Waits.eventually(second.closed)(_ > 0)
        yield
          assert(
            report.destinations.map(_.counts) == Vector(SinkCounts(1, 0, 1), SinkCounts(0, 0, 2))
          )
          assert(report.failures.isEmpty && closes == 1)
    }
  }

  "R634 Filters of a session and of a destination" - {
    "SessionLogger fast-paths disabled categories" in session { _ =>
      for
        console <- Recorder.healthy(Recorder.console)
        file <- Recorder.healthy(Recorder.files)
        opened <- Session.open(
          Vector(console.destination(Some(atLeast(Level.Warning))), file.destination(Some(build)))
        )
        enabled <- opened.logger.enabledFor(Some("morphir.http"), Level.Debug)
        unread = Arg.later(sys.error("the value of a disabled event is read"))
        _ <- opened.logger.category("morphir.http").debug("{Value}", unread)
        report <- opened.close
      yield assert(!enabled && report.accepted == 0L && report.totalDropped == 0L)
    }

    "Existing minimum parameter stays compatible" in session { _ =>
      // A console and a file with a level as their one rule, as `minimum=` upstream.
      val console = ConsoleSettings(filter = Some(FilterRules.fromLevel(Level.Warning)))
      val file = fileSink().copy(filter = Some(FilterRules.fromLevel(Level.Debug)))
      for
        screen <- Recorder.healthy(Recorder.console)
        disk <- Recorder.healthy(Recorder.files)
        opened <- Session.open(
          Vector(screen.destination(console.filter), disk.destination(file.filter))
        )
        _ <- Kyo.foreachDiscard(Level.values.toVector) { level =>
          opened.logger
            .write(level, level.toString)
            .andThen(
              opened.logger.category("morphir.build").write(level, s"$level in a category")
            )
        }
        _ <- opened.close
        onScreen <- messages(screen)
        onDisk <- messages(disk)
      yield
        def from(level: Level) = Level.values.toVector
          .filter(_ >= level)
          .flatMap(l => Vector(l.toString, s"$l in a category"))
        assert(onScreen == from(Level.Warning) && onDisk == from(Level.Debug))
        assert(console.minimum == Level.Warning && file.minimum == Level.Debug)
        val rules = FilterRules(LevelFilter.AtLeast(Level.Warning), Map.empty)
        assert(console.filter == Some(rules))
      end for
    }

    "Live switch enables debug records in an active session" in session { _ =>
      for
        output <- Recorder.healthy(Recorder.console)
        opened <- Session.open(Vector(output.destination()), atLeast(Level.Warning))
        logger = opened.logger.category("morphir.build")
        _ <- logger.debug("before switch")
        before <- opened.status
        _ <- opened.filters.set(atLeast(Level.Warning).withRule(buildPrefix, debug))
        enabled <- opened.logger.enabledFor(Some("morphir.build"), Level.Debug)
        _ <- logger.debug("after switch")
        report <- opened.close
        seen <- output.texts
        closes <- output.closed
      yield
        assert(before.accepted == 0L && enabled)
        assert(seen == Vector("2026-10-27T14:23:07.024Z after switch\n"))
        assert(report.accepted == 1L && report.written == 1L && report.successful && closes == 1)
    }

    "each destination writes only the levels at or above its minimum (pinned test)" in session {
      _ =>
        for
          console <- Recorder.healthy(Recorder.console)
          file <- Recorder.healthy(Recorder.files)
          opened <- Session.open(
            Vector(
              console.destination(Some(atLeast(Level.Warning))),
              file.destination(Some(atLeast(Level.Debug)))
            )
          )
          _ <- opened.logger.trace("trace")
          _ <- opened.logger.debug("debug")
          _ <- opened.logger.warn("warn")
          trace <- opened.logger.enabled(Level.Trace)
          debug <- opened.logger.enabled(Level.Debug)
          _ <- opened.close
          first <- messages(console)
          second <- messages(file)
        yield
          assert(!trace && debug)
          assert(first == Vector("warn") && second == Vector("debug", "warn"))
    }

    "per-sink FilterRules route categories differently and enabled_for short-circuits (pinned test)" in
      session { _ =>
        for
          console <- Recorder.healthy(Recorder.console)
          file <- Recorder.healthy(Recorder.files)
          opened <- Session.open(
            Vector(console.destination(Some(atLeast(Level.Warning))), file.destination(Some(build)))
          )
          inBuild <- opened.logger.enabledFor(Some("morphir.build"), Level.Debug)
          inHttp <- opened.logger.enabledFor(Some("morphir.http"), Level.Debug)
          _ <- opened.logger.category("morphir.http").debug("ignored")
          _ <- opened.logger.category("morphir.build").debug("build debug")
          _ <- opened.logger.category("morphir.build").error("build error")
          report <- opened.close
          first <- messages(console)
          second <- messages(file)
        yield
          assert(inBuild && !inHttp && report.accepted == 2L)
          assert(first == Vector("build error") && second == Vector("build debug", "build error"))
      }

    "filter switch mutation during clock capture cannot admit a zero-destination record (pinned test)" in
      session { _ =>
        // The pinned test changes the switch when the session reads its clock. Kyo lets nobody make
        // a clock, so the renderer does it here, which is the next step of the same capture.
        var current = Option.empty[Session]
        for
          output <- Recorder.healthy(Recorder.console)
          opened <- Session.open(
            Vector(output.destination(onRender = () => turnOff(current))),
            atLeast(Level.Information)
          )
          _ <- Sync.defer { current = Some(opened) }
          _ <- opened.logger.info("captured before flip")
          rules <- opened.filters.get
          report <- opened.close
          seen <- output.texts
        yield
          assert(rules == FilterRules.off && report.accepted == 1L && report.written == 1L)
          assert(seen == Vector("2026-10-27T14:23:07.024Z captured before flip\n"))
      }
  }

  "R635 Destinations of a program" - {
    "Custom destination receives structured record and rendered line" in session { _ =>
      for
        devtools <- Recorder.healthy(Recorder.custom("devtools"))
        opened <- Session.open(Vector(devtools.destination()))
        _ <- opened.logger.info("Loaded {Count} widgets", Arg(4))
        _ <- opened.logger.warn("Slow render")
        _ <- opened.logger
          .category("ui")
          .withProperty("RequestId", "req-42")
          .error(Fault("lost"), "Broken")
        report <- opened.close
        records <- devtools.records
        texts <- devtools.texts
      yield
        assert(
          texts == Vector("Loaded 4 widgets", "Slow render", "Broken")
            .map(message => s"2026-10-27T14:23:07.024Z $message\n")
        )
        assert(records.forall(_.timestamp == sample))
        assert(
          records.map(_.event.level) == Vector(Level.Information, Level.Warning, Level.Error)
        )
        assert(
          records.map(_.event.properties.map(p => p.name -> p.value.json)) ==
            Vector(Vector("Count" -> "4"), Vector.empty, Vector.empty)
        )
        val last = records.last.event
        assert(last.category == Some("ui") && last.error.map(_.text) == Some("lost"))
        assert(last.context.map(p => p.name -> p.value.text) == Vector("RequestId" -> "req-42"))
        assert(
          report.destinations ==
            Vector(DestinationReport(Recorder.custom("devtools"), SinkCounts(3, 0, 0)))
        )
        assert(report.accepted == 3L && report.successful)
    }

    "Custom destination failure isolates and reports without stopping others" in session { _ =>
      for
        // The first destination holds the writer, so each event is accepted for both of them.
        console <- Recorder.stalled(Recorder.console)
        telemetry <- Recorder.failingAfter(1, Recorder.custom("telemetry"))
        observed <- AtomicRef.init(Vector.empty[SinkOperation])
        opened <- Session.open(
          Vector(console.destination(), telemetry.destination()),
          observer = failure => observed.updateAndGet(_ :+ failure.operation).unit
        )
        _ <- Kyo.foreachDiscard(0 until 4)(i => opened.logger.info("event {N}", Arg(i)))
        _ <- console.release
        report <- opened.close
        seen <- messages(console)
        written <- messages(telemetry)
        tried <- telemetry.tried
        operations <- observed.get
      yield
        assert(seen == Vector.tabulate(4)(i => s"event $i"))
        // The failed write is not tried again, and no later record comes to that destination.
        assert(written == Vector("event 0") && tried == 2)
        val failed = report.destinations(1)
        assert(failed.target == Recorder.custom("telemetry"))
        assert(failed.counts == SinkCounts(1, 3, 0), report.toString)
        assert(failed.failure == Some(SinkFault(SinkOperation.Write, None, "disk full")))
        assert(!report.successful && operations == Vector(SinkOperation.Write))
        assert(
          report.messages == Vector("logging: write failed for custom telemetry: disk full")
        )
    }
  }

  "R636 A session on each target with no I/O of its own" - {
    "Session package runs on wasm-gc under virtual time" in session { time =>
      for
        memory <- Recorder.healthy(Recorder.custom("memory"))
        stuck <- Recorder.stalled(Recorder.custom("stuck"))
        opened <- Session.open(Vector(memory.destination(), stuck.destination()), limits = brief)
        _ <- opened.logger.info("one")
        _ <- opened.logger.info("two")
        _ <- stuck.busy
        report <- closeAtLimit(opened, time)
        ended <- Clock.now
        seen <- memory.texts
      yield
        // 50 ms passed on the clock of the test, and the counts are the ones of each target.
        assert(ended == sample + 50.millis)
        assert(seen == Vector("2026-10-27T14:23:07.024Z one\n"))
        assert(
          report.destinations.map(_.counts) == Vector(SinkCounts(1, 0, 1), SinkCounts(0, 0, 2))
        )
        assert(report.accepted == 2L && report.phase == SessionPhase.TimedOut)
    }

    "Session package builds on all four targets without OS I/O" in session { _ =>
      // A session has the destinations that the program gives it, and no others.
      for
        opened <- Session.open(Vector.empty)
        _ <- opened.logger.info("no destination")
        enabled <- opened.logger.enabled(Level.Critical)
        report <- opened.close
      yield
        assert(!enabled && report.destinations.isEmpty && report.accepted == 0L)
        assert(report.phase == SessionPhase.Closed && report.successful)
    }
  }
end SessionParityTest

object SessionParityTest:
  import AllowUnsafe.embrace.danger

  /** An error whose text is exactly `text`. */
  final private class Fault(text: String) extends Exception(text):
    override def toString: String = text

  /** An error that logs to `session` when someone reads its text. */
  final private class Loud(session: Session) extends Exception:
    override def toString: String =
      Sync.Unsafe.evalOrThrow(session.logger.info("from show"))
      "loud"

  /** Turn the filter of `session` off, inside a renderer. */
  private def turnOff(session: Option[Session]): Unit =
    session.foreach(opened => Sync.Unsafe.evalOrThrow(opened.filters.set(FilterRules.off)))

  private val beforeMidnight = instant("2026-10-27T23:59:59.999Z")
  private val afterMidnight = instant("2026-10-28T00:00:00.001Z")
  private def instant(text: String): Instant = Instant.fromJava(java.time.Instant.parse(text))

  /** Run a test in a scope, with the virtual clock at the pinned time. */
  private def session[A](body: Clock.TimeControl => A < (Async & Scope)): A < Async =
    direct()(time => Scope.run(body(time)))

  private def limits(
      events: Int = Limits.standard.events,
      bytes: Long = Limits.standard.bytes,
      record: Long = Limits.standard.record,
      drain: Duration = Limits.standard.deadline
  ): Limits = must(Limits.create(events, bytes, record, drain))

  /** The pinned drain limit of 50 ms. */
  private val brief: Limits = limits(drain = 50.millis)

  /** Close `session`, and move the clock to the end of the limit `brief`. */
  private def closeAtLimit(session: Session, time: Clock.TimeControl): Delivery < (Async & Scope) =
    for
      closing <- Fiber.init(session.close)
      _ <- time.awaitPendingSleepers(1)
      _ <- time.advance(50.millis, Duration.Zero)
      report <- closing.get
    yield report

  /** Log until `stop` is set, and give the number of events. */
  private def produce(logger: Logger, stop: AtomicBoolean, sent: Int = 0): Int < Async =
    stop.get.map { stopped =>
      if stopped then sent
      else
        logger
          .info("late {N}", Arg(sent))
          .andThen(Waits.pause)
          .andThen(produce(logger, stop, sent + 1))
    }

  private def messages(recorder: Recorder): Vector[String] < Sync =
    recorder.records.map(_.map(_.event.message))

  private def atLeast(level: Level): FilterRules = FilterRules.fromLevel(level)
  private val debug: LevelFilter = LevelFilter.AtLeast(Level.Debug)
  private val buildPrefix: CategoryPrefix = must(CategoryPrefix.parse("morphir.build"))

  /** The pinned rules of a file: `Information`, and `Debug` for `morphir.build`. */
  private val build: FilterRules = atLeast(Level.Information).withRule(buildPrefix, debug)
end SessionParityTest
