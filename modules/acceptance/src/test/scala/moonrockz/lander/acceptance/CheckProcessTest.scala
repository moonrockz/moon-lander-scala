package moonrockz.lander.acceptance

import java.nio.file.Files
import kyo.test.*

class CheckProcessTest extends Test[Any]:
  "R13–15 Check rejects invalid input before invoking the command and recovers" in
    HelloProcess.inDirectory { dir =>
      def check(env: Map[String, String]) =
        HelloProcess(dir, env = env, main = "moonrockz.lander.Check")
      assert(check(Map.empty) == Output(0, "Server settings valid" + System.lineSeparator(), ""))
      val trace = Map("MOON_LANDER_TRACE" -> "1")
      val timeout = check(trace.updated("CHECK_SERVER__SHUTDOWN_TIMEOUT", "30sentinel"))
      assert(timeout.status == 2 && timeout.out.isEmpty)
      assert(
        timeout.err.linesIterator.toList == List(
          "server.shutdown_timeout: invalid time limit: unknown unit [environment CHECK_SERVER__SHUTDOWN_TIMEOUT]"
        )
      )
      val path = dir.resolve("check.toml")
      Files.writeString(path, "[server]\nport=0\nmin_workers=8")
      val invalid = check(trace.updated("CHECK_SERVER__MAX_WORKERS", "4"))
      assert(invalid.status == 2 && invalid.out.isEmpty)
      assert(
        invalid.err.linesIterator.toList == List(
          "server.port [file check.toml]: port out of range",
          "server.min_workers [file check.toml], server.max_workers [environment CHECK_SERVER__MAX_WORKERS]: inconsistent worker range"
        ),
        invalid.toString
      )
      Files.writeString(path, "[server]\nport=8081\nmin_workers=8\nshutdown_timeout='1m 30s'")
      val fixed = check(trace.updated("CHECK_SERVER__MAX_WORKERS", "12"))
      assert(fixed.status == 0 && fixed.out.linesIterator.toList == List("Server settings valid"))
      assert(
        fixed.err.linesIterator.toList == List(
          "check server.max_workers environment CHECK_SERVER__MAX_WORKERS",
          "check server.min_workers file check.toml",
          "check server.port file check.toml",
          "check server.shutdown_timeout file check.toml",
          "check Started",
          "check Stopping",
          "check Stopped"
        )
      )
    }
end CheckProcessTest
