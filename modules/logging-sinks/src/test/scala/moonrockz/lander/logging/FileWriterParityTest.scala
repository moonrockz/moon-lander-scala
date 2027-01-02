package moonrockz.lander.logging

import kyo.{Abort, AtomicRef, Async, Clock, Emit, Fiber, Instant, Kyo, Result, Scope, Sync, <}
import kyo.test.*
import moonrockz.lander.logging.FileFormat.{JsonLines, Text}
import moonrockz.lander.logging.MemoryKind.{Folder, Link, Regular}
import moonrockz.lander.logging.RollingPolicy.{Daily, DailyAndSize, Size}
import moonrockz.lander.testkit.must

/** One group for each local requirement of the file writer, and one leaf for each scenario. A leaf
  * marked "(pinned test)" has the name, the fixture values and the expected values of one test of
  * `pkgs/logging-hosting-async/runtime/files_wbtest.mbt` of `moonrockz/moon-lander`. A leaf marked
  * "(pinned source)" asserts a rule read in the pinned `destinations.mbt`, and a leaf marked
  * "(Scala only)" asserts a rule that the port adds. Each leaf writes to an in-memory file system,
  * so the suite is the same on each target.
  */
class FileWriterParityTest extends Test[Async]:
  import FileWriterParityTest.*
  import RollingParityTest.{at, keep, limit}

  "R344 The file system port, the file destination and the typed fault" - {
    "Each sink operation has its text (pinned source)" in
      assert(
        SinkOperation.values.toVector.map(operation => s"$operation=${operation.text}") == Vector(
          "CreateDirectory=create directory",
          "AcquireOwnership=acquire ownership",
          "ListDirectory=list directory",
          "PlanFile=plan file",
          "OpenFile=open file",
          "Write=write",
          "CloseFile=close file",
          "ReleaseOwnership=release ownership",
          "DeleteOldFile=delete old file",
          "Render=render",
          "Drain=drain"
        )
      )
    "A fault message names the operation, the target, the subject and the detail (pinned source)" in {
      for fs <- MemoryFiles.init
      yield
        val target = SinkTarget.Files(sinkName("audit"), "/logs/acme.log.lock")
        val named = SinkFault(SinkOperation.Write, Some("acme-20261027.log"), "disk full")
        assert(
          SinkFailure(target, named).message ==
            "logging: write failed for files /logs/acme.log.lock (acme-20261027.log): disk full"
        )
        val bare = SinkFault(SinkOperation.CloseFile, None, "EIO")
        assert(
          SinkFailure(SinkTarget.Console(Stream.Stderr), bare).message ==
            "logging: close file failed for stderr: EIO"
        )
        assert(
          SinkFailure(SinkTarget.Custom(sinkName("telemetry")), bare).message ==
            "logging: close file failed for custom telemetry: EIO"
        )
        // The target of a writer is the word `files` and the path of its marker.
        assert(FileOutput(sink(), fs.io).target.text == "files /logs/acme.log.lock")
        assert(
          FileOutput(sink(format = JsonLines), fs.io).target.text == "files /logs/acme.jsonl.lock"
        )
    }
    "The first record calls each step of the port in the pinned order (pinned source)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          output = FileOutput(sink(retention = keep(2)), fs.io)
          first <- output.write(line("first"))
          opened <- fs.calls
          second <- output.write(line("second"))
          appended <- fs.calls
          closed <- output.close
          all <- fs.calls
        yield
          assert(first == clean && second == clean && closed.isEmpty)
          assert(
            opened == Vector(
              "mkdir /logs",
              "take acme.log.lock",
              "list /logs",
              "open acme-20261027.log",
              "list /logs",
              "write acme-20261027.log"
            )
          )
          assert(appended.drop(opened.size) == Vector("write acme-20261027.log"))
          assert(
            all.drop(appended.size) == Vector("close acme-20261027.log", "release acme.log.lock")
          )
    }
    "live FilterSwitch updates an inheriting file sink without reopening the file (pinned test)" in {
      for
        fs <- MemoryFiles.init
        report <- run(fs, Vector(sink(policy = Daily)), FilterRules.fromLevel(Level.Warning)) { r =>
          val build = r.session.logger.category("morphir.build")
          for
            _ <- build.debug("dropped before switch")
            _ <- build.warn("first kept")
            _ <- r.session.drain
            _ <- r.session.filters.set(
              FilterRules
                .fromLevel(Level.Warning)
                .withRule(
                  must(CategoryPrefix.parse("morphir.build")),
                  LevelFilter.AtLeast(Level.Debug)
                )
            )
            _ <- build.debug("kept after switch")
          yield ()
        }
        text <- fs.text("/logs/acme-20261027.log")
        calls <- fs.calls
      yield
        assert(report.delivery.accepted == 2L)
        assert(report.counts("acme.log").confirmed == 2L)
        val written = text.getOrElse(fail("no file"))
        assert(!written.contains("dropped before switch"))
        assert(written.contains("[WRN] morphir.build: first kept"))
        assert(written.contains("[DBG] morphir.build: kept after switch"))
        assert(calls.count(_.startsWith("open ")) == 1)
    }
    "file sinks respect include_context for Text and include context in JSONL v1 and v2 (pinned test)" in {
      for
        fs <- MemoryFiles.init
        report <- run(
          fs,
          Vector(
            sink(stem = "plain", policy = Daily),
            sink(stem = "withctx", policy = Daily, context = true),
            sink(stem = "jsonone", format = JsonLines, policy = Daily),
            sink(
              stem = "jsontwo",
              format = JsonLines,
              policy = Daily,
              properties = JsonProperties.NamedObject
            )
          )
        ) { r =>
          r.session.logger
            .withProperty("Target", "native")
            .withProperty("RequestId", "req-7")
            .info("Built {Target}", Arg("wasm"))
        }
        plain <- fs.text("/logs/plain-20261027.log")
        context <- fs.text("/logs/withctx-20261027.log")
        v1 <- fs.text("/logs/jsonone-20261027.jsonl")
        v2 <- fs.text("/logs/jsontwo-20261027.jsonl")
      yield
        assert(report.delivery.accepted == 1L)
        assert(!plain.getOrElse(fail("no plain file")).contains("RequestId"))
        assert(
          context.getOrElse(fail("no context file")).contains("{Target=native RequestId=req-7}")
        )
        assert(
          v1.getOrElse(fail("no v1 file"))
            .contains(
              """"properties":[{"name":"Target","value":"native"},""" +
                """{"name":"RequestId","value":"req-7"},{"name":"Target","value":"wasm"}]"""
            )
        )
        val named = v2.getOrElse(fail("no v2 file"))
        assert(named.contains(""""Target":"wasm""""))
        assert(named.contains(""""RequestId":"req-7""""))
        assert(named.contains(""""duplicateProperties":{"Target":["native","wasm"]}"""))
    }
    "The report keeps the fault that stopped a file set apart from its latest warning (pinned source)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261020.log", Regular, "old\n")
        _ <- fs.update(
          _.copy(
            failRemove = Map("acme-20261020.log" -> "EBUSY", "acme.log.lock" -> "EPERM"),
            failClose = Map("acme-20261027.log" -> "EIO")
          )
        )
        report <- run(fs, Vector(sink(retention = keep(1)), sink(stem = "other")), held = true) {
          r =>
            for
              _ <- r.session.logger.info("kept")
              _ <- r.session.logger.info("again")
              _ <- fs.update(_.copy(failOpen = Map("other-20261027.log" -> "EACCES")))
            yield ()
        }
      yield
        val acme = target("acme.log")
        val busy = SinkFault(SinkOperation.DeleteOldFile, Some("acme-20261020.log"), "EBUSY")
        val held =
          SinkFault(SinkOperation.ReleaseOwnership, Some("/logs/acme.log.lock"), "EPERM")
        val unclosed = SinkFault(SinkOperation.CloseFile, None, "EIO")
        val refused = SinkFault(SinkOperation.OpenFile, Some("other-20261027.log"), "EACCES")
        assert(
          report.delivery.destinations == Vector(
            // The release at the close came after the deletion, so it is the latest warning.
            DestinationReport(acme, SinkCounts(2, 0, 0), Some(unclosed), Some(held)),
            DestinationReport(target("other.log"), SinkCounts(0, 2, 0), Some(refused), None)
          )
        )
        // The observer gets each fault one time. The second record deletes nothing.
        assert(
          report.observed == Vector(
            SinkFailure(acme, busy),
            SinkFailure(target("other.log"), refused),
            SinkFailure(acme, unclosed),
            SinkFailure(acme, held)
          )
        )
        assert(
          report.delivery.messages == Vector(
            "logging: close file failed for files /logs/acme.log.lock: EIO",
            "logging: open file failed for files /logs/other.log.lock (other-20261027.log): EACCES",
            "logging: release ownership failed for files /logs/acme.log.lock " +
              "(/logs/acme.log.lock): EPERM"
          )
        )
        assert(!report.delivery.successful)
    }
    "A file set that stopped keeps the release as its latest warning after a failed close (pinned source)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.update(
          _.copy(
            writeBudget = Some(0),
            failRemove = Map("acme.log.lock" -> "EPERM"),
            failClose = Map("acme-20261027.log" -> "EIO")
          )
        )
        report <- run(fs, Vector(sink()), held = true)(_.session.logger.info("lost"))
      yield
        val acme = target("acme.log")
        val full =
          SinkFault(SinkOperation.Write, None, "ENOSPC: no space left on device (after 0 bytes)")
        val unclosed = SinkFault(SinkOperation.CloseFile, None, "EIO")
        val held =
          SinkFault(SinkOperation.ReleaseOwnership, Some("/logs/acme.log.lock"), "EPERM")
        assert(
          report.delivery.destinations ==
            Vector(DestinationReport(acme, SinkCounts(0, 1, 0), Some(full), Some(held)))
        )
        assert(report.observed == Vector(full, unclosed, held).map(SinkFailure(acme, _)))
    }
    "A failed release is a warning of a healthy file set (pinned source)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.update(_.copy(failRemove = Map("acme.log.lock" -> "EPERM")))
        report <- run(fs, Vector(sink()), held = true)(_.session.logger.info("kept"))
      yield
        val held =
          SinkFault(SinkOperation.ReleaseOwnership, Some("/logs/acme.log.lock"), "EPERM")
        assert(
          report.delivery.destinations ==
            Vector(DestinationReport(target("acme.log"), SinkCounts(1, 0, 0), None, Some(held)))
        )
        assert(report.delivery.successful)
    }
    "A write that fails after a retention fault reports the two faults (pinned source)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261020.log", Regular, "old\n")
        _ <- fs.update(
          _.copy(failRemove = Map("acme-20261020.log" -> "EBUSY"), writeBudget = Some(0))
        )
        report <- run(fs, Vector(sink(retention = keep(1))))(_.session.logger.info("lost"))
      yield
        val acme = target("acme.log")
        val busy = SinkFault(SinkOperation.DeleteOldFile, Some("acme-20261020.log"), "EBUSY")
        val full =
          SinkFault(SinkOperation.Write, None, "ENOSPC: no space left on device (after 0 bytes)")
        assert(
          report.delivery.destinations ==
            Vector(DestinationReport(acme, SinkCounts(0, 1, 0), Some(full), Some(busy)))
        )
        assert(report.observed == Vector(SinkFailure(acme, busy), SinkFailure(acme, full)))
    }
  }

  "R345 Ownership of a file set" - {
    "no file-directed event creates no directory, marker or file (pinned test)" in {
      for
        fs <- MemoryFiles.init
        report <- run(fs, Vector(sink()))(_.session.logger.debug("below the minimum"))
        state <- fs.state
      yield
        assert(state.entries.isEmpty && state.calls.isEmpty)
        assert(report.delivery.accepted == 0L)
    }
    "the first event creates the directory, marker and file; close releases the marker (pinned test)" in {
      for
        fs <- MemoryFiles.init
        report <- run(fs, Vector(sink())) { r =>
          for
            _ <- r.session.logger.info("first")
            _ <- r.session.drain
            owned <- fs.names("/logs")
          yield assert(owned == Vector("acme-20261027.log", "acme.log.lock"))
        }
        names <- fs.names("/logs")
        text <- fs.text("/logs/acme-20261027.log")
      yield
        assert(names == Vector("acme-20261027.log"))
        assert(text == Some(line("first")))
        assert(report.delivered)
    }
    "a file set that another writer owns fails, and no file changes (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme.log.lock", Regular)
        _ <- fs.add("/logs/acme-20261027.log", Regular, "old\n")
        report <- run(fs, Vector(sink()), held = true) { r =>
          r.session.logger.info("first").andThen(r.session.logger.info("second"))
        }
        names <- fs.names("/logs")
        text <- fs.text("/logs/acme-20261027.log")
      yield
        assert(names == Vector("acme-20261027.log", "acme.log.lock"))
        assert(text == Some("old\n"))
        assert(
          report.stopping == Vector(
            SinkFault(
              SinkOperation.AcquireOwnership,
              Some("/logs/acme.log.lock"),
              "EEXIST: file already exists"
            )
          )
        )
        assert(report.counts("acme.log") == SinkCounts(0, 2, 0))
        assert(report.delivery.lost == 2L)
    }
    "two formats in one directory keep their own markers and files (pinned test)" in {
      for
        fs <- MemoryFiles.init
        report <- run(fs, Vector(sink(), sink(format = JsonLines))) { r =>
          for
            _ <- r.session.logger.info("both")
            _ <- r.session.drain
            owned <- fs.names("/logs")
          yield assert(
            owned == Vector(
              "acme-20261027.jsonl",
              "acme-20261027.log",
              "acme.jsonl.lock",
              "acme.log.lock"
            )
          )
        }
        names <- fs.names("/logs")
      yield
        assert(names == Vector("acme-20261027.jsonl", "acme-20261027.log"))
        assert(report.counts("acme.log").confirmed == 1L)
        assert(report.counts("acme.jsonl").confirmed == 1L)
    }
    "The writer takes the ownership one time (pinned source)" in direct() { _ =>
      for
        fs <- MemoryFiles.init
        output = FileOutput(sink(policy = Size(limit(40L))), fs.io)
        _ <- output.write(line("one"))
        _ <- output.write(line("two"))
        _ <- output.write(line("three"))
        calls <- fs.calls
        names <- fs.names("/logs")
      yield
        assert(calls.count(_.startsWith("mkdir ")) == 1 && calls.count(_.startsWith("take ")) == 1)
        assert(names == Vector("acme.log", "acme.log.lock", "acme_001.log", "acme_002.log"))
    }
    "A writer with no record calls no step, also at its close (pinned source)" in direct() { _ =>
      for
        fs <- MemoryFiles.init
        output = FileOutput(sink(), fs.io)
        destination = output.destination
        closed <- output.close
        (warnings, end) <- Emit.run[SinkFault](Abort.run[SinkFault](destination.close()))
        state <- fs.state
      yield
        assert(closed.isEmpty && warnings.isEmpty && end.isSuccess)
        assert(state.calls.isEmpty && state.entries.isEmpty)
    }
  }

  "R346 Rolling through the plan" - {
    "a restart appends to the newest file of the period and keeps its bytes (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261027.log", Regular, "old line\n")
        _ <- run(fs, Vector(sink()))(_.session.logger.info("new"))
        text <- fs.text("/logs/acme-20261027.log")
      yield assert(text == Some("old line\n" + line("new")))
    }
    "a size roll writes whole records, exact fits stay, and one byte more rolls (pinned test)" in {
      for
        fs <- MemoryFiles.init
        // line("aa") is 34 bytes, so two records fit 68 bytes exactly.
        _ <- run(fs, Vector(sink(policy = DailyAndSize(limit(68L))))) { r =>
          for
            _ <- r.session.logger.info("aa")
            _ <- r.session.logger.info("aa")
            _ <- r.session.logger.info("a")
          yield ()
        }
        first <- fs.text("/logs/acme-20261027.log")
        second <- fs.text("/logs/acme-20261027_001.log")
      yield
        assert(ByteCount.ofText(line("aa")).value == 34L)
        assert(first == Some(line("aa") + line("aa")))
        assert(second == Some(line("a")))
    }
    "a record larger than the file limit goes whole into an empty file (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- run(fs, Vector(sink(policy = Size(limit(10L))))) { r =>
          r.session.logger.info("larger than ten bytes").andThen(r.session.logger.info("next"))
        }
        first <- fs.text("/logs/acme.log")
        second <- fs.text("/logs/acme_001.log")
      yield
        assert(first == Some(line("larger than ten bytes")))
        assert(second == Some(line("next")))
    }
    "the writer period does not move back with the clock (pinned test)" in {
      for
        fs <- MemoryFiles.init
        // 2026-10-28T00:00:01.000Z, then 2026-10-27T23:59:58.000Z.
        _ <- run(fs, Vector(sink(policy = Daily)), start = at(1793145601000L)) { r =>
          for
            _ <- r.session.logger.info("day two")
            _ <- r.session.drain
            _ <- r.time.set(at(1793145598000L))
            _ <- r.session.logger.info("clock moved back")
          yield ()
        }
        names <- fs.names("/logs")
        text <- fs.text("/logs/acme-20261028.log")
      yield
        assert(names == Vector("acme-20261028.log"))
        assert(
          text
            .getOrElse(fail("no file"))
            .contains("2026-10-27T23:59:58.000Z [INF] clock moved back")
        )
    }
    "a new day continues a file of that day from an earlier run (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261028.log", Regular, "earlier run\n")
        // 2026-10-27T23:59:58.000Z, then 2026-10-28T00:00:01.000Z.
        _ <- run(fs, Vector(sink(policy = Daily)), start = at(1793145598000L)) { r =>
          for
            _ <- r.session.logger.info("day one")
            _ <- r.session.drain
            _ <- r.time.set(at(1793145601000L))
            _ <- r.session.logger.info("day two")
          yield ()
        }
        names <- fs.names("/logs")
        text <- fs.text("/logs/acme-20261028.log")
        calls <- fs.calls
      yield
        assert(names == Vector("acme-20261027.log", "acme-20261028.log"))
        val written = text.getOrElse(fail("no file"))
        assert(written.startsWith("earlier run\n"), written)
        assert(written.contains("[INF] day two"), written)
        // The writer lists for the new day, closes the file of the first day, then opens the new file.
        assert(
          calls.containsSlice(
            Vector("list /logs", "close acme-20261027.log", "open acme-20261028.log")
          ),
          calls.toString
        )
    }
    "The file comes from the writer clock, and the record keeps its captured time (pinned source)" in {
      for
        fs <- MemoryFiles.init
        // The event is accepted at 2026-10-27T23:59:58.000Z and written at 2026-10-28T00:00:01.000Z.
        _ <- run(
          fs,
          Vector(sink(policy = Daily), sink(format = JsonLines, policy = Daily)),
          held = true,
          start = at(1793145598000L)
        ) { r =>
          r.session.logger.info("late").andThen(r.time.set(at(1793145601000L)))
        }
        names <- fs.names("/logs")
        text <- fs.text("/logs/acme-20261028.log")
        json <- fs.text("/logs/acme-20261028.jsonl")
      yield
        assert(names == Vector("acme-20261028.jsonl", "acme-20261028.log"))
        assert(text == Some("2026-10-27T23:59:58.000Z [INF] late\n"))
        assert(
          json.getOrElse(fail("no file")).contains(""""timestamp":"2026-10-27T23:59:58.000Z"""")
        )
    }
    "A restart counts only the files of the day of the record (pinned source)" in direct() { _ =>
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261028.log", Regular, "a later day\n")
        _ <- fs.add("/logs/acme-20261026_003.log", Regular, "an earlier day\n")
        written <- FileOutput(sink(policy = DailyAndSize(limit(100L))), fs.io).write(line("today"))
        names <- fs.names("/logs")
        today <- fs.text("/logs/acme-20261027.log")
        later <- fs.text("/logs/acme-20261028.log")
      yield
        assert(written == clean)
        assert(
          names == Vector(
            "acme-20261026_003.log",
            "acme-20261027.log",
            "acme-20261028.log",
            "acme.log.lock"
          )
        )
        assert(today == Some(line("today")) && later == Some("a later day\n"))
    }
    "A directory or a link with an owned name is counted, and the next name opens (pinned source)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.add("/logs", Folder)
          _ <- fs.add("/logs/acme.log", Regular, "x")
          _ <- fs.add("/logs/acme_001.log", Folder)
          _ <- fs.add("/logs/acme-20261027.jsonl", Regular, "{}\n")
          _ <- fs.add("/logs/acme-20261027_001.jsonl", Link)
          sized <- FileOutput(sink(policy = Size(limit(100L))), fs.io).write(line("sized"))
          dated <- FileOutput(sink(format = JsonLines, policy = Daily), fs.io).write("{\"a\":1}\n")
          first <- fs.text("/logs/acme.log")
          next <- fs.text("/logs/acme_002.log")
          daily <- fs.text("/logs/acme-20261027.jsonl")
          after <- fs.text("/logs/acme-20261027_002.jsonl")
          calls <- fs.calls
        yield
          assert(sized == clean && dated == clean)
          assert(first == Some("x") && next == Some(line("sized")))
          assert(daily == Some("{}\n") && after == Some("{\"a\":1}\n"))
          // The writer opens no entry that is not a regular file.
          assert(!calls.contains("open acme_001.log"))
          assert(!calls.contains("open acme-20261027_001.jsonl"))
    }
    "No next file name is a plan file fault (pinned source)" in direct() { _ =>
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme_2147483647.log", Regular, "0123456789")
        output = FileOutput(sink(policy = Size(limit(10L))), fs.io)
        written <- output.write("x\n")
        names <- fs.names("/logs")
        calls <- fs.calls
      yield
        assert(
          written == stopped(
            SinkOperation.PlanFile,
            None,
            "No file name after \"acme_2147483647.log\": the sequence number is at its largest value"
          )
        )
        assert(names == Vector("acme.log.lock", "acme_2147483647.log"))
        assert(!calls.exists(_.startsWith("open ")))
    }
    "The size of a record is the count of its UTF-8 bytes (pinned source)" in direct() { _ =>
      for
        fs <- MemoryFiles.init
        output = FileOutput(sink(policy = Size(limit(8L))), fs.io)
        // `éé` and a line feed are 3 characters and 5 bytes, so two records do not fit 8 bytes.
        first <- output.write("éé\n")
        second <- output.write("éé\n")
        names <- fs.names("/logs")
      yield
        assert(first == clean && second == clean)
        assert(names == Vector("acme.log", "acme.log.lock", "acme_001.log"))
    }
    "A time outside 1970 to 9999 writes the file of the nearest day (Scala only)" in {
      val early = direct(at(-1L)) { _ =>
        for
          fs <- MemoryFiles.init
          written <- FileOutput(sink(policy = Daily), fs.io).write("early\n")
          names <- fs.names("/logs")
        yield (written, names)
      }
      val late = direct(at(253402300800000L)) { _ =>
        for
          fs <- MemoryFiles.init
          written <- FileOutput(sink(policy = Daily), fs.io).write("late\n")
          names <- fs.names("/logs")
        yield (written, names)
      }
      early.map { (first, before) =>
        late.map { (second, after) =>
          assert(first == clean && second == clean)
          assert(before == Vector("acme-19700101.log", "acme.log.lock"))
          assert(after == Vector("acme-99991231.log", "acme.log.lock"))
        }
      }
    }
    "A JSON Lines file with a broken last line is not continued (Scala only)" in direct() { _ =>
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme.jsonl", Regular, "{\"schema")
        _ <- fs.add("/logs/acme.log", Regular, "a line with no end")
        _ <- fs.add("/logs/whole.jsonl", Regular, "{}\n")
        broken = FileOutput(sink(format = JsonLines, policy = Size(limit(4096L))), fs.io)
        first <- broken.write("{\"a\":1}\n")
        second <- broken.write("{\"a\":2}\n")
        text <- FileOutput(sink(policy = Size(limit(4096L))), fs.io).write("text\n")
        whole <- FileOutput(
          sink(stem = "whole", format = JsonLines, policy = Size(limit(4096L))),
          fs.io
        ).write("{\"a\":3}\n")
        old <- fs.text("/logs/acme.jsonl")
        next <- fs.text("/logs/acme_001.jsonl")
        log <- fs.text("/logs/acme.log")
        kept <- fs.text("/logs/whole.jsonl")
        calls <- fs.calls
      yield
        assert(first == clean && second == clean && text == clean && whole == clean)
        // The broken file keeps its bytes, and the writer closes it before it opens the next name.
        assert(old == Some("{\"schema"))
        assert(next == Some("{\"a\":1}\n{\"a\":2}\n"))
        assert(
          calls.containsSlice(
            Vector("open acme.jsonl", "tail acme.jsonl", "close acme.jsonl", "open acme_001.jsonl")
          ),
          calls.toString
        )
        // A text file takes the record after a line with no end, and a whole JSON Lines file is
        // continued.
        assert(log == Some("a line with no end" + "text\n"))
        assert(kept == Some("{}\n{\"a\":3}\n"))
    }
    "A broken JSON Lines file of a new day is not continued (Scala only)" in direct() { time =>
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261028.jsonl", Regular, "{\"cut")
        output = FileOutput(sink(format = JsonLines, policy = Daily, retention = keep(2)), fs.io)
        first <- output.write("{\"day\":27}\n")
        _ <- time.set(at(1793145601000L))
        second <- output.write("{\"day\":28}\n")
        names <- fs.names("/logs")
        cut <- fs.text("/logs/acme-20261028.jsonl")
        next <- fs.text("/logs/acme-20261028_001.jsonl")
        calls <- fs.calls
      yield
        assert(first == clean && second == clean)
        assert(cut == Some("{\"cut") && next == Some("{\"day\":28}\n"))
        // Retention ran one time for the new day, for the file that took the record. It keeps that
        // file and the newest other file.
        assert(names == Vector("acme-20261028.jsonl", "acme-20261028_001.jsonl", "acme.jsonl.lock"))
        assert(calls.count(_ == "remove acme-20261027.jsonl") == 1)
    }
    "A broken JSON Lines file with no next name is a fault, and its failed close is a fault (Scala only)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.add("/logs", Folder)
          _ <- fs.add("/logs/acme_2147483647.jsonl", Regular, "{\"cut")
          _ <- fs.add("/logs/other.jsonl", Regular, "{\"cut")
          _ <- fs.update(_.copy(failClose = Map("other.jsonl" -> "EIO")))
          settings = sink(format = JsonLines, policy = Size(limit(4096L)))
          last <- FileOutput(settings, fs.io).write("{}\n")
          other <- FileOutput(
            sink(stem = "other", format = JsonLines, policy = Size(limit(4096L))),
            fs.io
          ).write("{}\n")
          names <- fs.names("/logs")
          cut <- fs.text("/logs/acme_2147483647.jsonl")
        yield
          assert(
            last == stopped(
              SinkOperation.PlanFile,
              None,
              "No file name after \"acme_2147483647.jsonl\": the sequence number is at its largest value"
            )
          )
          assert(other == stopped(SinkOperation.CloseFile, None, "EIO"))
          assert(cut == Some("{\"cut"))
          assert(
            names == Vector(
              "acme.jsonl.lock",
              "acme_2147483647.jsonl",
              "other.jsonl",
              "other.jsonl.lock"
            )
          )
    }
    "A JSON Lines file whose end cannot be read is an open file fault, and a text file is never read (Scala only)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.add("/logs", Folder)
          _ <- fs.add("/logs/acme.jsonl", Regular, "{}\n")
          _ <- fs.add("/logs/acme.log", Regular, "text\n")
          _ <- fs.update(_.copy(failTail = Map("acme.jsonl" -> "EACCES", "acme.log" -> "EACCES")))
          output = FileOutput(sink(format = JsonLines, policy = Size(limit(4096L))), fs.io)
          first <- output.write("{\"a\":1}\n")
          _ <- fs.update(_.copy(failTail = Map("acme.log" -> "EACCES")))
          second <- output.write("{\"a\":2}\n")
          text <- FileOutput(sink(policy = Size(limit(4096L))), fs.io).write("more\n")
          fresh <- FileOutput(
            sink(stem = "fresh", format = JsonLines, policy = Size(limit(4096L))),
            fs.io
          ).write("{}\n")
          json <- fs.text("/logs/acme.jsonl")
          log <- fs.text("/logs/acme.log")
          calls <- fs.calls
        yield
          assert(first == stopped(SinkOperation.OpenFile, Some("acme.jsonl"), "EACCES"))
          // The writer closed the file that it could not read, and the next record opens it again.
          assert(second == clean && text == clean && fresh == clean)
          assert(json == Some("{}\n{\"a\":2}\n") && log == Some("text\nmore\n"))
          assert(
            calls.containsSlice(Vector("open acme.jsonl", "tail acme.jsonl", "close acme.jsonl")),
            calls.toString
          )
          // Only a JSON Lines file that holds bytes is read: not the text file, not the new file.
          assert(
            calls.filter(_.startsWith("tail ")) == Vector("tail acme.jsonl", "tail acme.jsonl")
          )
    }
    "FileSet.after gives the next name of the period (Scala only)" in {
      val dated = FileSet(RollingParityTest.stem("acme"), Text, Daily)
      val sized = FileSet(RollingParityTest.stem("acme"), JsonLines, Size(limit(10L)))
      def next(set: FileSet, text: String): String =
        set.after(RollingParityTest.ownedName(set, text)) match
          case Result.Success(name) => s"${name.value} day=${name.epochDay} seq=${name.sequence}"
          case Result.Failure(error) => error.message
          case Result.Panic(error) => throw error
      assert(next(dated, "acme-20261027.log") == "acme-20261027_001.log day=Some(20753) seq=1")
      assert(
        next(dated, "acme-20261027_999.log") == "acme-20261027_1000.log day=Some(20753) seq=1000"
      )
      assert(next(sized, "acme.jsonl") == "acme_001.jsonl day=None seq=1")
      assert(
        next(sized, "acme_2147483646.jsonl") == "acme_2147483647.jsonl day=None seq=2147483647"
      )
      assert(
        next(sized, "acme_2147483647.jsonl") ==
          "No file name after \"acme_2147483647.jsonl\": the sequence number is at its largest value"
      )
    }
  }

  "R347 Retention at each open" - {
    "a replacement that cannot open stops the file and skips retention (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261020.log", Regular, "x\n")
        _ <- fs.add("/logs/acme-20261021.log", Regular, "y\n")
        _ <- fs.update(
          _.copy(failOpen = Map("acme-20261027_001.log" -> "EACCES: permission denied"))
        )
        report <- run(
          fs,
          Vector(sink(policy = DailyAndSize(limit(40L)), retention = keep(2))),
          held = true
        ) { r =>
          for
            _ <- r.session.logger.info("one")
            _ <- r.session.logger.info("two")
            _ <- r.session.logger.info("three")
          yield ()
        }
        names <- fs.names("/logs")
      yield
        // The first open kept the active file and the newest other file.
        assert(names == Vector("acme-20261021.log", "acme-20261027.log"))
        assert(
          report.stopping == Vector(
            SinkFault(
              SinkOperation.OpenFile,
              Some("acme-20261027_001.log"),
              "EACCES: permission denied"
            )
          )
        )
        assert(report.counts("acme.log") == SinkCounts(1, 2, 0))
    }
    "a deletion failure is reported and the active file keeps the event (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- Kyo.foreachDiscard(Vector("20", "21", "22")) { day =>
          fs.add(s"/logs/acme-202610$day.log", Regular, "old\n")
        }
        _ <- fs.update(_.copy(failRemove = Map("acme-20261020.log" -> "EBUSY: resource busy")))
        report <- run(fs, Vector(sink(retention = keep(2))))(_.session.logger.info("kept"))
        names <- fs.names("/logs")
        text <- fs.text("/logs/acme-20261027.log")
      yield
        assert(names == Vector("acme-20261020.log", "acme-20261022.log", "acme-20261027.log"))
        assert(text == Some(line("kept")))
        assert(report.stopping.isEmpty)
        assert(
          report.warnings == Vector(
            SinkFault(
              SinkOperation.DeleteOldFile,
              Some("acme-20261020.log"),
              "EBUSY: resource busy"
            )
          )
        )
        // The pinned `report.delivery_failed()` is false.
        assert(report.delivered && report.delivery.successful)
        assert(report.counts("acme.log") == SinkCounts(1, 0, 0))
    }
    "Retention deletion fails" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme.log", Regular, "old\n")
        _ <- fs.update(_.copy(failRemove = Map("acme.log" -> "EBUSY: resource busy")))
        report <- run(
          fs,
          Vector(sink(policy = RollingPolicy.Size(limit(4L)), retention = keep(1)))
        ) { r =>
          r.session.logger.info("first").andThen(r.session.logger.info("second"))
        }
        names <- fs.names("/logs")
        text <- fs.text("/logs/acme_002.log")
      yield
        // The active file takes its record, and the next roll tries the deletion again.
        assert(names == Vector("acme.log", "acme_002.log"), names.toString)
        assert(text == Some(line("second")))
        val busy =
          SinkFault(SinkOperation.DeleteOldFile, Some("acme.log"), "EBUSY: resource busy")
        assert(report.warnings == Vector(busy, busy) && report.stopping.isEmpty)
        assert(report.counts("acme.log") == SinkCounts(2, 0, 0) && report.delivery.successful)
    }
    "retention leaves links, directories, unrelated files and other sets (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261001.log", Link)
        _ <- fs.add("/logs/acme-20261002.log", Folder)
        _ <- Kyo.foreachDiscard(
          Vector(
            "acme-old.log",
            "acmex-20261003.log",
            "acme-20261004.jsonl",
            "acme-20261005.log.bak",
            "acme-20261006.log",
            "acme-20261007.log"
          )
        )(entry => fs.add("/logs/" + entry, Regular, "old\n"))
        _ <- run(fs, Vector(sink(retention = keep(2))))(_.session.logger.info("new"))
        names <- fs.names("/logs")
      yield assert(
        names == Vector(
          "acme-20261001.log",
          "acme-20261002.log",
          "acme-20261004.jsonl",
          "acme-20261005.log.bak",
          "acme-20261007.log",
          "acme-20261027.log",
          "acme-old.log",
          "acmex-20261003.log"
        )
      )
    }
    "keep all deletes nothing (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261001.log", Regular, "old\n")
        _ <- run(fs, Vector(sink(retention = Retention.KeepAll)))(_.session.logger.info("new"))
        names <- fs.names("/logs")
        calls <- fs.calls
      yield
        assert(names == Vector("acme-20261001.log", "acme-20261027.log"))
        // One listing for the plan, and none for the retention.
        assert(calls.count(_ == "list /logs") == 1)
    }
    "Retention keeps the active file and the newest n - 1 other files (pinned source)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.add("/logs", Folder)
          _ <- fs.add("/logs/acme-20261028.log", Regular, "later\n")
          _ <- fs.add("/logs/acme-20261029.log", Regular, "latest\n")
          _ <- fs.add("/logs/acme-20261026.log", Regular, "earlier\n")
          written <- FileOutput(sink(policy = Daily, retention = keep(2)), fs.io).write(line("now"))
          names <- fs.names("/logs")
        yield
          assert(written == clean)
          // The active file is not among the two newest files, and two files stay.
          assert(names == Vector("acme-20261027.log", "acme-20261029.log", "acme.log.lock"))
    }
    "Retention runs after each open and before the write, also at a restart (pinned source)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.add("/logs", Folder)
          _ <- fs.add("/logs/acme.log", Regular, line("a"))
          _ <- fs.add("/logs/acme_001.log", Regular, line("b"))
          // The disk is full: the open succeeds, the retention runs, and the write fails.
          _ <- fs.update(_.copy(writeBudget = Some(0)))
          output = FileOutput(sink(policy = Size(limit(40L)), retention = keep(1)), fs.io)
          written <- output.write(line("c"))
          names <- fs.names("/logs")
          calls <- fs.calls
        yield
          assert(
            written == stopped(
              SinkOperation.Write,
              None,
              "ENOSPC: no space left on device (after 0 bytes)"
            )
          )
          assert(names == Vector("acme.log.lock", "acme_002.log"))
          assert(
            calls.drop(3) == Vector(
              "open acme_002.log",
              "list /logs",
              "remove acme.log",
              "remove acme_001.log",
              "write acme_002.log"
            )
          )
    }
    "A listing failure in the retention is a warning and deletes nothing (pinned source)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.add("/logs", Folder)
          _ <- fs.add("/logs/acme-20261020.log", Regular, "old\n")
          // The first listing is for the plan, and the second is for the retention.
          _ <- fs.update(_.copy(failListing = Map(2 -> "EIO: listing failed")))
          output = FileOutput(sink(retention = keep(1)), fs.io)
          first <- output.write(line("kept"))
          names <- fs.names("/logs")
          text <- fs.text("/logs/acme-20261027.log")
          calls <- fs.calls
        yield
          assert(
            first == FileOutput.Written(
              Vector(SinkFault(SinkOperation.ListDirectory, Some("/logs"), "EIO: listing failed")),
              None
            )
          )
          assert(names == Vector("acme-20261020.log", "acme-20261027.log", "acme.log.lock"))
          assert(text == Some(line("kept")))
          assert(!calls.exists(_.startsWith("remove ")))
    }
    "An append runs no retention, and each roll runs it one time (pinned source)" in direct() { _ =>
      for
        fs <- MemoryFiles.init
        output = FileOutput(sink(policy = Size(limit(70L)), retention = keep(2)), fs.io)
        _ <- output.write(line("one"))
        _ <- output.write(line("two"))
        afterAppend <- fs.calls
        _ <- output.write(line("three"))
        _ <- output.write(line("four"))
        names <- fs.names("/logs")
        calls <- fs.calls
      yield
        // One listing for the plan and one for the retention of the first open.
        assert(afterAppend.count(_ == "list /logs") == 2)
        assert(afterAppend.takeRight(2) == Vector("write acme.log", "write acme.log"))
        // Each roll lists one time, for its retention. The plan of a roll reads no listing.
        assert(calls.count(_ == "list /logs") == 4)
        assert(calls.filter(_.startsWith("remove ")) == Vector("remove acme.log"))
        assert(names == Vector("acme.log.lock", "acme_001.log", "acme_002.log"))
    }
  }

  "R348 Failures of a file set" - {
    "a full disk stops the file and a partial write is not replayed (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.update(_.copy(writeBudget = Some(10)))
        report <- run(fs, Vector(sink()), held = true) { r =>
          r.session.logger.info("first").andThen(r.session.logger.info("second"))
        }
        state <- fs.state
        names <- fs.names("/logs")
        text <- fs.text("/logs/acme-20261027.log")
      yield
        assert(state.writeCalls == 1)
        assert(text == Some("2026-10-27"))
        assert(
          report.stopping == Vector(
            SinkFault(
              SinkOperation.Write,
              None,
              "ENOSPC: no space left on device (after 10 bytes)"
            )
          )
        )
        assert(report.counts("acme.log") == SinkCounts(0, 2, 0))
        // The marker of a failed file set is still released at close.
        assert(names == Vector("acme-20261027.log"))
    }
    "a directory that cannot be created is a create directory failure (pinned test)" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.update(_.copy(failMkdir = Some("EACCES: permission denied")))
        report <- run(fs, Vector(sink()))(_.session.logger.info("lost"))
        state <- fs.state
      yield
        assert(
          report.stopping ==
            Vector(
              SinkFault(SinkOperation.CreateDirectory, Some("/logs"), "EACCES: permission denied")
            )
        )
        assert(
          report.delivery.messages == Vector(
            "logging: create directory failed for files /logs/acme.log.lock (/logs): " +
              "EACCES: permission denied"
          )
        )
        assert(state.entries.isEmpty && state.calls == Vector("mkdir /logs"))
    }
    "A listing failure before the plan is a list directory fault, and the next record lists again (pinned source)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.update(_.copy(failListing = Map(1 -> "EIO: listing failed")))
          output = FileOutput(sink(retention = Retention.KeepAll), fs.io)
          first <- output.write(line("lost"))
          before <- fs.names("/logs")
          second <- output.write(line("kept"))
          text <- fs.text("/logs/acme-20261027.log")
          calls <- fs.calls
        yield
          assert(
            first == stopped(SinkOperation.ListDirectory, Some("/logs"), "EIO: listing failed")
          )
          assert(before == Vector("acme.log.lock"))
          assert(second == clean && text == Some(line("kept")))
          assert(
            calls == Vector(
              "mkdir /logs",
              "take acme.log.lock",
              "list /logs",
              "list /logs",
              "open acme-20261027.log",
              "write acme-20261027.log"
            )
          )
    }
    "A failed open does not move the state (pinned source)" in direct() { _ =>
      for
        fs <- MemoryFiles.init
        _ <- fs.update(_.copy(failOpen = Map("acme.log" -> "EACCES")))
        output = FileOutput(sink(policy = Size(limit(40L)), retention = Retention.KeepAll), fs.io)
        first <- output.write(line("one"))
        _ <- fs.update(_.copy(failOpen = Map("acme_001.log" -> "EMFILE")))
        second <- output.write(line("one"))
        third <- output.write(line("two"))
        _ <- fs.update(_.copy(failOpen = Map.empty))
        fourth <- output.write(line("two"))
        names <- fs.names("/logs")
        calls <- fs.calls
      yield
        assert(first == stopped(SinkOperation.OpenFile, Some("acme.log"), "EACCES"))
        // The writer has no active file yet, so the next record plans the first open again.
        assert(second == clean)
        assert(third == stopped(SinkOperation.OpenFile, Some("acme_001.log"), "EMFILE"))
        // The failed roll closed the first file and did not change the active name.
        assert(fourth == clean)
        assert(names == Vector("acme.log", "acme.log.lock", "acme_001.log"))
        assert(
          calls.filter(call => call.startsWith("open ") || call.startsWith("close ")) == Vector(
            "open acme.log",
            "open acme.log",
            "close acme.log",
            "open acme_001.log",
            "open acme_001.log"
          )
        )
    }
    "A failed write does not count its bytes (pinned source)" in direct() { _ =>
      for
        fs <- MemoryFiles.init
        output = FileOutput(sink(policy = Size(limit(68L))), fs.io)
        first <- output.write(line("aa"))
        _ <- fs.update(_.copy(writeBudget = Some(0)))
        second <- output.write(line("bb"))
        _ <- fs.update(_.copy(writeBudget = None))
        // The state holds 34 bytes, so a record of 34 bytes is an exact fit.
        third <- output.write(line("cc"))
        fourth <- output.write(line("d"))
        names <- fs.names("/logs")
        text <- fs.text("/logs/acme.log")
      yield
        assert(first == clean && third == clean && fourth == clean)
        assert(
          second ==
            stopped(SinkOperation.Write, None, "ENOSPC: no space left on device (after 0 bytes)")
        )
        assert(text == Some(line("aa") + line("cc")))
        assert(names == Vector("acme.log", "acme.log.lock", "acme_001.log"))
    }
    "A failed close at a roll drops the file, and a record with no open file is a write fault (pinned source)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.update(_.copy(failClose = Map("acme.log" -> "EIO: close failed")))
          output = FileOutput(sink(policy = Size(limit(40L)), retention = Retention.KeepAll), fs.io)
          first <- output.write(line("one"))
          second <- output.write(line("two"))
          afterClose <- fs.calls
          // The state still has `acme.log` with 35 bytes, so a record of 2 bytes plans an append.
          third <- output.write("x\n")
          fourth <- output.write(line("two"))
          calls <- fs.calls
          rolled <- fs.text("/logs/acme_001.log")
        yield
          assert(first == clean)
          assert(second == stopped(SinkOperation.CloseFile, None, "EIO: close failed"))
          assert(afterClose.last == "close acme.log")
          assert(third == stopped(SinkOperation.Write, None, "no file is open"))
          assert(fourth == clean && rolled == Some(line("two")))
          // The file that did not close is not closed a second time.
          assert(calls.count(_ == "close acme.log") == 1)
          assert(calls.takeRight(2) == Vector("open acme_001.log", "write acme_001.log"))
    }
    "Close gives each fault, keeps the ownership after a failed release, and a later close is safe (pinned source)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.update(
            _.copy(
              failClose = Map("acme-20261027.log" -> "EIO: close failed"),
              failRemove = Map("acme.log.lock" -> "EPERM: not permitted")
            )
          )
          output = FileOutput(sink(), fs.io)
          _ <- output.write(line("one"))
          before <- fs.calls
          first <- output.close
          afterFirst <- fs.calls
          held <- fs.names("/logs")
          refused <- output.write(line("blocked"))
          afterWrite <- fs.calls
          _ <- fs.update(_.copy(failRemove = Map.empty))
          second <- output.close
          afterSecond <- fs.calls
          released <- fs.names("/logs")
          third <- output.close
          afterThird <- fs.calls
        yield
          assert(
            first == Vector(
              SinkFault(SinkOperation.CloseFile, None, "EIO: close failed"),
              SinkFault(
                SinkOperation.ReleaseOwnership,
                Some("/logs/acme.log.lock"),
                "EPERM: not permitted"
              )
            )
          )
          assert(
            afterFirst.drop(before.size) ==
              Vector("close acme-20261027.log", "release acme.log.lock")
          )
          assert(held == Vector("acme-20261027.log", "acme.log.lock"))
          assert(refused.fault == first.lastOption && afterWrite == afterFirst)
          // The second close releases the ownership and does not close the file again.
          assert(second.isEmpty)
          assert(afterSecond.drop(afterFirst.size) == Vector("release acme.log.lock"))
          assert(released == Vector("acme-20261027.log"))
          assert(third.isEmpty && afterThird == afterSecond)
    }
    "A failed step of the acquisition is tried again at the next record (pinned source)" in direct() {
      _ =>
        for
          fs <- MemoryFiles.init
          _ <- fs.update(_.copy(failMkdir = Some("EACCES")))
          output = FileOutput(sink(), fs.io)
          first <- output.write(line("one"))
          _ <- fs.update(_.copy(failMkdir = None))
          _ <- fs.add("/logs", Folder)
          _ <- fs.add("/logs/acme.log.lock", Regular)
          second <- output.write(line("two"))
          _ <- fs.update(state => state.copy(entries = state.entries - "/logs/acme.log.lock"))
          third <- output.write(line("three"))
          fourth <- output.write(line("four"))
          calls <- fs.calls
        yield
          assert(first == stopped(SinkOperation.CreateDirectory, Some("/logs"), "EACCES"))
          assert(
            second == stopped(
              SinkOperation.AcquireOwnership,
              Some("/logs/acme.log.lock"),
              "EEXIST: file already exists"
            )
          )
          assert(third == clean && fourth == clean)
          assert(calls.count(_ == "mkdir /logs") == 3 && calls.count(_.startsWith("take ")) == 2)
    }
  }

  "R349 One file writer on each target" - {
    "The file writer runs on all targets" in {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- fs.add("/logs/acme-20261025.jsonl", Regular, "{}\n")
        _ <- fs.add("/logs/acme-20261026.jsonl", Regular, "{}\n")
        _ <- fs.add("/logs/acme-old.jsonl", Regular, "keep\n")
        report <- run(
          fs,
          Vector(
            sink(format = JsonLines, policy = DailyAndSize(limit(150L)), retention = keep(2))
          )
        ) { r =>
          for
            _ <- r.session.logger.info("one")
            _ <- r.session.logger.info("two")
            _ <- r.session.drain
            _ <- r.time.set(at(1793145601000L))
            _ <- r.session.logger.info("three")
          yield ()
        }
        names <- fs.names("/logs")
        first <- fs.text("/logs/acme-20261027.jsonl")
        second <- fs.text("/logs/acme-20261027_001.jsonl")
        third <- fs.text("/logs/acme-20261028.jsonl")
      yield
        assert(report.delivered && report.counts("acme.jsonl") == SinkCounts(3, 0, 0))
        // Two records of this fixture do not fit 150 bytes, so the second record rolls.
        assert(first.isEmpty)
        assert(names == Vector("acme-20261027_001.jsonl", "acme-20261028.jsonl", "acme-old.jsonl"))
        assert(second.exists(_.contains("\"message\":\"two\"")))
        assert(third.exists(_.contains("\"message\":\"three\"")))
    }
  }
end FileWriterParityTest

object FileWriterParityTest:
  /** 2026-10-27T14:23:07.024Z, the time of the pinned tests. */
  val sample: Instant = RollingParityTest.at(1793110987024L)

  /** A text line of an information event at the sample time. */
  def line(text: String): String = s"2026-10-27T14:23:07.024Z [INF] $text\n"

  /** The result of a write with no fault. */
  val clean: FileOutput.Written = FileOutput.Written(Vector.empty, None)

  /** The result of a write that one fault stopped. */
  def stopped(
      operation: SinkOperation,
      subject: Option[String],
      detail: String
  ): FileOutput.Written =
    FileOutput.Written(Vector.empty, Some(SinkFault(operation, subject, detail)))

  def sinkName(text: String): SinkName =
    must(SinkName.parse(text))

  /** The settings of a file set in `/logs`, as `FileSink::new(logs(), acme())` of the pinned tests.
    * The sink name is `file.` and the stem and the extension, for example `file.acme.log`.
    */
  def sink(
      stem: String = "acme",
      format: FileFormat = FileFormat.Text,
      policy: RollingPolicy = RollingPolicy.default,
      retention: Retention = Retention.default,
      properties: JsonProperties = JsonProperties.OrderedArray,
      context: Boolean = false
  ): FileSettings[String] =
    FileSettings(
      SinkName.file(sinkName(s"$stem.${format.extension}")),
      "/logs",
      FileSet(RollingParityTest.stem(stem), format, policy),
      retention,
      properties,
      context
    )

  /** A session of a test, its clock and the gate of its writers. */
  final class Run(val session: Session, val time: Clock.TimeControl)

  /** The target of the file set with the sink name `file.<sink>` in `/logs`. */
  def target(sink: String): SinkTarget =
    SinkTarget.Files(SinkName.file(sinkName(sink)), s"/logs/$sink.lock")

  /** What a test saw of a session: the report of the close and each failure that the observer got,
    * in order.
    */
  final case class Report(delivery: Delivery, observed: Vector[SinkFailure]):
    /** The counts of the destination `file.<sink>`. */
    def counts(sink: String): SinkCounts = delivery.counts(SinkName.file(sinkName(sink)))

    /** The faults that stopped a file set. */
    def stopping: Vector[SinkFault] = delivery.failures.map(_.fault)

    /** The faults that stopped no file set, each one. */
    def warnings: Vector[SinkFault] =
      observed.filterNot(delivery.failures.contains).map(_.fault)

    /** True when no destination failed and no record was lost, as `!delivery_failed()` upstream. */
    def delivered: Boolean = stopping.isEmpty && delivery.lost == 0 && !delivery.timedOut

  /** Run `body` with a session of file destinations over `fs`, at the time `start`, then close the
    * session. With `held`, no destination writes before `body` ends.
    */
  def run(
      fs: MemoryFiles,
      files: Vector[FileSettings[String]],
      rules: FilterRules = FilterRules(),
      held: Boolean = false,
      start: Instant = sample
  )(body: Run => Any < Async): Report < Async =
    Clock.withTimeControl { time =>
      Scope.run {
        for
          _ <- time.set(start)
          gate <- Fiber.Promise.init[Unit, Any]
          _ <- if held then Kyo.unit else gate.completeUnitDiscard
          observed <- AtomicRef.init(Vector.empty[SinkFailure])
          // A write waits for the gate, so the session accepts each event before the first write.
          gated = files.map(FileOutput.destination(_, fs.io)).map { file =>
            file.copy(write = (record, text) => gate.get.andThen(file.write(record, text)))
          }
          session <- Session.open(
            gated,
            rules,
            observer = failure => observed.updateAndGet(_ :+ failure).unit
          )
          _ <- body(new Run(session, time)).unit
          _ <- gate.completeUnitDiscard
          closed <- session.close
          seen <- observed.get
        yield Report(closed, seen)
      }
    }

  /** Run `body` at the time `start`, for a test that calls a writer with no session. */
  def direct[A](start: Instant = sample)(body: Clock.TimeControl => A < Async): A < Async =
    Clock.withTimeControl(time => time.set(start).andThen(body(time)))
end FileWriterParityTest
