package moonrockz.lander.acceptance

import java.nio.file.{Files, Path}
import kyo.{Abort, Sync}
import kyo.test.*
import moonrockz.lander.{Check, Launcher, TomlConfig}
import moonrockz.lander.config.KeyPath
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.CommandError

object ObservedFailure:
  def main(args: Array[String]): Unit =
    val app = AppName.parse("check").getOrElse(sys.error("app"))
    val base = Path.of("").toAbsolutePath
    val key = KeyPath.parse("logging").getOrElse(sys.error("key"))
    val result =
      Launcher.configured[Check.Checked](app, args.toVector, Check.discovery, base) { opts =>
        Sync.defer(Abort.get(TomlConfig.discover(base, app, opts, sys.env).flatMap(Check.settings)))
      }(_.snapshot.section(key)) { (_, logger) =>
        logger.info("command").map(_ => Abort.fail(CommandError.Failed))
      }
    sys.exit(result)

class ObservedProcessTest extends Test[Any]:
  private val machine = Map("MOON_LANDER_DIAGNOSTICS" -> "jsonl", "MOON_LANDER_TRACE" -> "1")
  private val main = "moonrockz.lander.Check"
  private val failure = "moonrockz.lander.acceptance.ObservedFailure"
  private val file = """[logging.files.audit]
directory="."
rolling="size"
format="jsonl"
"""
  private def records(out: Output) = out.err.linesIterator.map(s => ujson.read(s)).toVector

  "R29 R31 preflight rejects an unknown logging key without output" in HelloProcess.inDirectory {
    dir =>
      Files.writeString(dir.resolve("check.toml"), file + "[logging.console]\ncolour='sentinel'")
      assert(HelloProcess(dir, Vector("--help"), machine, main).status == 0)
      val usage = HelloProcess(dir, Vector("--oops"), machine, main)
      assert(usage.status == 2 && records(usage).map(_("code").str) == Vector("command.usage"))
      val out = HelloProcess(dir, env = machine, main = main)
      assert(out.status == 2 && out.out.isEmpty && records(out).size == 1, out.toString)
      assert(
        out.err.contains("colour") && out.err.contains("check.toml") && !out.err.contains(
          "sentinel"
        )
      )
      assert(!Files.exists(dir.resolve("audit.jsonl.lock")))
  }
  "R34 final error follows Stopped and drains once" in HelloProcess.inDirectory { dir =>
    Files.writeString(dir.resolve("check.toml"), file)
    val out = HelloProcess(dir, env = machine, main = failure)
    assert(
      out.status == 1 && records(out).map(_("code").str) == Vector("command.failed"),
      out.toString
    )
    val events = Files
      .readString(dir.resolve("audit.jsonl"))
      .linesIterator
      .map(s => ujson.read(s)("message").str)
      .toVector
    assert(
      events == Vector(
        "Started",
        "command",
        "Stopping",
        "Stopped",
        "command.failed Command failed"
      ),
      events.toString
    )
  }
  "R34 report a broken file sink without contaminating JSON diagnostics" in HelloProcess
    .inDirectory { dir =>
      Files.writeString(dir.resolve("blocked"), "keep")
      Files.writeString(dir.resolve("check.toml"), file.replace("\".\"", "\"blocked\""))
      val success = HelloProcess(dir, env = machine, main = main)
      assert(
        success.status == 1 && records(success).map(_("code").str) == Vector("logging.delivery"),
        success.toString
      )
      val failed = HelloProcess(dir, env = machine, main = failure)
      assert(
        failed.status == 1 && records(failed).map(_("code").str) == Vector(
          "command.failed",
          "logging.delivery"
        )
      )
      assert(Files.readString(dir.resolve("blocked")) == "keep")
    }
  "R31 explicit category rule and layered override" in HelloProcess.inDirectory { dir =>
    Files.writeString(
      dir.resolve("check.toml"),
      """[logging]
level="Warning"
[logging.categories]
"host"="Information"
"""
    )
    val out = HelloProcess(dir, env = Map("CHECK_LOGGING__LEVEL" -> "Off"), main = main)
    assert(
      out.status == 0 && out.err.linesIterator.toList
        .map(_.split(": ").last) == List("Started", "Stopping", "Stopped"),
      out.toString
    )
  }

  "R34 a local collision cannot release the first session's inter-process lock" in HelloProcess
    .inDirectory { dir =>
      import kyo.{Scope, Fiber, Duration}
      import kyo.AllowUnsafe.embrace.danger
      import moonrockz.lander.logging.Session
      import moonrockz.lander.JvmLogging
      Files.writeString(dir.resolve("check.toml"), file)
      val key = KeyPath.parse("logging").getOrElse(fail("key"))
      val section = TomlConfig
        .discover(dir, AppName.parse("check").getOrElse(fail("app")), Check.discovery, Map.empty)
        .getOrElse(fail("snapshot"))
        .section(key)
      val settings = JvmLogging.bind(section, dir).getOrElse(fail("file settings"))
      def open = Session.open(JvmLogging.outputs(settings, true))
      val program = Scope.run {
        for
          owner <- open
          _ <- owner.logger.info("owner")
          _ <- owner.drain
          second <- open
          _ <- second.logger.info("contender")
          local <- second.close
          other <- Sync.defer(HelloProcess(dir, env = machine, main = main))
          _ <- owner.close
        yield (local, other)
      }
      val (local, other) = Sync.Unsafe
        .evalOrThrow(Fiber.initUnscoped(program).map(_.block(Duration.Infinity)))
        .getOrElse(fail("session"))
      assert(
        !local.successful && other.status == 1 && records(other)
          .head("code")
          .str == "logging.delivery"
      )
      assert(HelloProcess(dir, env = machine, main = main).status == 0)
    }
end ObservedProcessTest
