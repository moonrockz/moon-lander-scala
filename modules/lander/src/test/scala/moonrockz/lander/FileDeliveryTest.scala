package moonrockz.lander

import java.nio.file.{Files, Path}
import kyo.{Async, Instant, Scope, Sync, Clock}
import kyo.test.*
import moonrockz.lander.config.ConfigNode
import moonrockz.lander.config.ConfigValue.*
import moonrockz.lander.logging.*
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
    LoggingSettings
      .bind(Some(node))(s => Some(dir.resolve(s).normalize()))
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
  "R32 UTC periods never go back" in Clock.withTimeControl { time =>
    Scope.run {
      for
        dir <- temp
        session <- Session.open(
          Vector(JvmLogging.file(file(dir, rolling = "daily_and_size", max = 5000)))
        )
        _ <- session.logger.info("start")
        _ <- time.set(Instant.parse("2026-12-16T00:00:00Z").getOrElse(fail("date")))
        _ <- session.logger.info("next")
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
      assert(end.failures.nonEmpty)
      assert(Files.readString(dir.resolve("unrelated")) == "keep")
      assert(Files.readString(dir.resolve("audit.jsonl")).contains("original"))
  }
end FileDeliveryTest
