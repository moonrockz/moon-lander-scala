package moonrockz.lander

import java.nio.file.{Files, Path}
import kyo.{Async, Instant, Scope, Sync, Clock}
import kyo.test.*
import moonrockz.lander.config.ConfigNode
import moonrockz.lander.config.ConfigValue.*
import moonrockz.lander.diagnostics.Severity
import moonrockz.lander.hosting.logging.HostReports
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must
import scala.util.Using
import scala.jdk.CollectionConverters.*

class FileDeliveryTest extends Test[Async]:
  private def file(
      dir: Path,
      mode: String = "ordered_array",
      rolling: String = "size",
      max: Int = 1,
      retain: Int = 2
  ) =
    val node = ConfigNode.fromValue(
      Record(
        Map(
          "files" -> Record(
            Map(
              "audit" -> Record(
                Map(
                  "directory" -> Text("."),
                  "format" -> Text("jsonl"),
                  "json_properties" -> Text(mode),
                  "rolling" -> Text(rolling),
                  "max_bytes" -> Whole(max),
                  "retain_files" -> Whole(retain)
                )
              )
            )
          )
        )
      )
    )
    JvmLogging
      .bind(Some(node), dir)
      .getOrElse(sys.error("file"))
      .files
      .head
  end file
  private def temp = Scope.acquireRelease(Sync.defer(Files.createTempDirectory("logging")))(dir =>
    Sync.defer {
      Using.resource(Files.list(dir))(_.iterator.asScala.foreach(Files.delete))
      Files.delete(dir)
    }
  )

  "R32 lazy ownership, restart, retention and metadata isolation" in Scope.run {
    for
      dir <- temp
      _ <- Sync.defer(Files.writeString(dir.resolve("audit_01.jsonl"), "keep"))
      a <- Session.open(Vector(JvmLogging.file(file(dir))))
      b <- Session.open(Vector(JvmLogging.file(file(dir))))
      lazyOpen <- Sync.defer(!Files.exists(dir.resolve("audit.jsonl")))
      _ <- a.logger.info("one")
      _ <- a.drain
      _ <- b.logger.info("collision")
      conflict <- b.close
      _ <- a.logger.info("two")
      _ <- a.close
      v1 <- Sync.defer(ujson.read(Files.readString(dir.resolve("audit_001.jsonl"))))
      c <- Session.open(Vector(JvmLogging.file(file(dir, "named_object"))))
      _ <- c.logger.withProperty("level", "old").info("three {level}", Arg(3))
      _ <- c.logger.info("four {level}", Arg(4))
      report <- c.close
    yield
      assert(lazyOpen && conflict.failures.nonEmpty && report.successful)
      assert(v1("schemaVersion").num == 1 && v1("properties").arr.isEmpty)
      assert(
        !Files.exists(dir.resolve("audit.jsonl")) && !Files.exists(dir.resolve("audit_001.jsonl"))
      )
      assert(Files.readString(dir.resolve("audit_01.jsonl")) == "keep")
      val third = ujson.read(Files.readString(dir.resolve("audit_002.jsonl")))
      val fourth = ujson.read(Files.readString(dir.resolve("audit_003.jsonl")))
      assert(third("level").str == "Information" && third("properties")("level").num == 3)
      assert(
        third("duplicateProperties")("level").arr.size == 2 && !fourth.obj.contains(
          "duplicateProperties"
        )
      )
  }
  "R34 preserve a truncated tail and resume on a clean JSON line" in Scope.run {
    for
      dir <- temp
      old = dir.resolve("audit.jsonl")
      _ <- Sync.defer(Files.writeString(old, "{\"schema"))
      session <- Session.open(Vector(JvmLogging.file(file(dir, max = 4096))))
      _ <- session.logger.info("resumed")
      result <- session.close
    yield
      assert(result.successful && Files.readString(old) == "{\"schema")
      assert(
        ujson.read(Files.readString(dir.resolve("audit_001.jsonl")))("message").str == "resumed"
      )
  }
  "R32 UTC periods never go back" in Clock.withTimeControl { time =>
    Scope.run {
      for
        dir <- temp
        session <- Session.open(
          Vector(JvmLogging.file(file(dir, rolling = "daily_and_size", max = 5000)))
        )
        // The file of a record comes from the writer clock at the write, so each record is
        // written before the clock moves.
        _ <- session.logger.info("start")
        _ <- session.drain
        _ <- time.set(must(Instant.parse("2026-12-16T00:00:00Z")))
        _ <- session.logger.info("next")
        _ <- session.drain
        _ <- time.set(Instant.Epoch)
        _ <- session.logger.info("back")
        end <- session.close
      yield
        assert(end.successful)
        assert(Files.readString(dir.resolve("audit-20261216.jsonl")).linesIterator.size == 2)
        assert(Files.readString(dir.resolve("audit-19700101.jsonl")).linesIterator.size == 1)
    }
  }
  "R34 failed replacement cannot follow a symlink or prune the previous file" in Scope.run {
    for
      dir <- temp
      session <- Session.open(Vector(JvmLogging.file(file(dir, retain = 1))))
      _ <- session.logger.info("original")
      _ <- session.drain
      _ <- Sync.defer {
        val replacement = dir.resolve("audit_001.jsonl")
        val other = Files.writeString(dir.resolve("unrelated"), "keep")
        if java.io.File.separatorChar == '/' then Files.createSymbolicLink(replacement, other)
        else Files.createDirectory(replacement)
      }
      _ <- session.logger.info("blocked")
      end <- session.close
    yield
      assert(end.failures.map(_.operation) == Vector(SinkOperation.OpenFile))
      assert(HostReports.delivery(end).map(_.code.value) == Vector("logging.delivery"))
      assert(Files.readString(dir.resolve("unrelated")) == "keep")
      assert(Files.readString(dir.resolve("audit.jsonl")).contains("original"))
  }
  "R34 retention failure leaves the current writer healthy" in Scope.run {
    for
      dir <- temp
      output = FileOutput.destination(
        file(dir, retain = 1),
        JvmFiles.deletingWith(_ => throw new java.io.IOException("cannot delete"))
      )
      session <- Session.open(Vector(output))
      _ <- session.logger.info("a")
      _ <- session.logger.info("b")
      _ <- session.logger.info("c")
      result <- session.close
    yield
      // A retention fault is a warning, so the delivery is a success.
      assert(result.written == 3 && result.successful)
      assert(result.warnings.map(_.operation) == Vector(SinkOperation.DeleteOldFile))
      assert(result.messages.exists(_.endsWith("cannot delete")), result.messages.toString)
      // The host tells it as a warning and without the error text.
      assert(
        HostReports.delivery(result).map(note => (note.code.value, note.severity, note.message)) ==
          Vector(("logging.maintenance", Severity.Warning, "Log maintenance failed"))
      )
      assert(ujson.read(Files.readString(dir.resolve("audit_002.jsonl")))("message").str == "c")
  }
  "R34 keep files outside the supported period and count a directory with an owned name at restart" in Scope
    .run {
      for
        dir <- temp
        keep = dir.resolve("audit-19691231.jsonl")
        _ <- Sync.defer(Files.writeString(keep, "keep"))
        daily <- Session.open(Vector(JvmLogging.file(file(dir, rolling = "daily", retain = 1))))
        _ <- daily.logger.info("new")
        first <- daily.close
        _ <- Sync.defer {
          Files.writeString(dir.resolve("audit.jsonl"), "old")
          Files.writeString(dir.resolve("audit_001.jsonl"), "full")
          Files.createDirectory(dir.resolve("audit_002.jsonl"))
        }
        restart <- Session.open(Vector(JvmLogging.file(file(dir, retain = 1))))
        _ <- restart.logger.info("blocked")
        end <- restart.close
      yield
        assert(first.successful && Files.readString(keep) == "keep")
        // The plan counts the directory `audit_002.jsonl`, so the writer opens the next name. That
        // open succeeds, so the retention keeps the open file and deletes the two older files.
        assert(end.successful && Files.isDirectory(dir.resolve("audit_002.jsonl")))
        assert(
          ujson.read(Files.readString(dir.resolve("audit_003.jsonl")))("message").str == "blocked"
        )
        assert(
          !Files.exists(dir.resolve("audit.jsonl")) && !Files.exists(dir.resolve("audit_001.jsonl"))
        )
    }
  "R34 a restart that cannot open a file prunes nothing" in Scope.run {
    for
      dir <- temp
      _ <- Sync.defer {
        Files.writeString(dir.resolve("audit.jsonl"), "old\n")
        Files.writeString(dir.resolve("audit_2147483647.jsonl"), "full\n")
      }
      restart <- Session.open(Vector(JvmLogging.file(file(dir, retain = 1))))
      _ <- restart.logger.info("blocked")
      end <- restart.close
    yield
      // The period has no name after the largest sequence number, so no file opens.
      assert(end.failures.map(_.operation) == Vector(SinkOperation.PlanFile))
      assert(Files.readString(dir.resolve("audit.jsonl")) == "old\n")
      assert(Files.readString(dir.resolve("audit_2147483647.jsonl")) == "full\n")
      // The writer took the ownership before the plan failed, so the marker is the third entry.
      assert(
        Using.resource(Files.list(dir))(_.iterator.asScala.map(_.getFileName.toString).toSet) ==
          Set("audit.jsonl", "audit_2147483647.jsonl", "audit.jsonl.lock")
      )
  }
  "R34 replacing a log directory cannot redirect rotation" in Scope.run {
    for
      dir <- temp
      unrelated <- temp
      _ <- Sync.defer(Files.writeString(unrelated.resolve("audit.jsonl"), "keep"))
      session <- Session.open(Vector(JvmLogging.file(file(dir, retain = 1))))
      _ <- session.logger.info("first")
      _ <- session.drain
      _ <- Sync.defer {
        if java.io.File.separatorChar == '/' then
          val saved = dir.resolveSibling(dir.getFileName.toString + ".original")
          Files.move(dir, saved)
          val _ = Files.createSymbolicLink(dir, unrelated)
      }
      _ <- session.logger.info("second")
      result <- session.close
      _ <- Sync.defer {
        if Files.isSymbolicLink(dir) then
          Files.delete(dir)
          val _ = Files.move(dir.resolveSibling(dir.getFileName.toString + ".original"), dir)
      }
    yield
      if java.io.File.separatorChar == '/' then assert(!result.successful)
      assert(Files.readString(unrelated.resolve("audit.jsonl")) == "keep")
      assert(!Files.exists(unrelated.resolve("audit_001.jsonl")))
  }
end FileDeliveryTest
