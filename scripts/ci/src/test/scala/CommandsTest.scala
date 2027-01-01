package moonrockz.ci

import java.nio.file.{Files, Path}
import kyo.Json
import kyo.test.*

class CommandsTest extends Test[Any]:
  private val dispatch = """["linux","js"]"""
  private val states =
    """{"linux":"run","windows":"skip","macos":"skip","js":"run","native":"skip","windows-native":"skip","tck":"skip","browser":"skip","signalr":"skip","signalr-macos":"skip","signalr-windows":"skip"}"""

  "manual dispatch passes real output files between commands" in {
    val file = Files.createTempFile("ci-output-", ".txt")
    val event = Files.createTempFile("ci-event-", ".json")
    try
      def invoke(command: String, env: (String, String)*): String =
        val _ = Files.writeString(file, "")
        val builder = new ProcessBuilder(
          Path.of(sys.props("java.home"), "bin", "java").toString,
          "-cp",
          sys.props("java.class.path"),
          "moonrockz.ci.Ci",
          command
        )
        builder.environment().put("GITHUB_OUTPUT", file.toString)
        env.foreach { case (key, value) => val _ = builder.environment().put(key, value) }
        val proc = builder.redirectErrorStream(true).start()
        val log =
          new String(proc.getInputStream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
        assert(proc.waitFor() == 0, log)
        Files.readString(file)
      end invoke
      Files.writeString(event, "{}")
      def outputs(lines: String) =
        lines.linesIterator.map(_.split("=", 2)).map(pair => pair(0) -> pair(1)).toMap
      val selection = invoke(
        "select",
        "GITHUB_EVENT_NAME" -> "workflow_dispatch",
        "CI_SLICES" -> "js",
        "GITHUB_EVENT_PATH" -> event.toString
      )
      assert(selection == s"selected=$dispatch\nsuffix=\n")
      val steps = Json.encode(Map("select" -> Map("outputs" -> outputs(selection))))
      val plan = invoke("plan", "STEPS" -> steps)
      assert(plan == s"plan=$states\n")
      val encoded = Json.encode(outputs(plan)("plan"))
      val needs = s"""{"scope":{"result":"success","outputs":{"plan":$encoded,"suffix":""}},
        "lint":{"result":"success"},"docs":{"result":"success"},"linux":{"result":"success"},
        "js":{"result":"success"},"windows":{"result":"skipped"},"macos":{"result":"skipped"},
        "native":{"result":"skipped"},"tck":{"result":"skipped"},"browser":{"result":"skipped"},
        "windows-native":{"result":"skipped"},"signalr":{"result":"skipped"},
        "signalr-macos":{"result":"skipped"},"signalr-windows":{"result":"skipped"}}"""
      assert(invoke("evaluate", "NEEDS" -> needs) == "passed=[]\nok=true\n")
      val partial = needs
        .replace("\"suffix\":\"\"", "\"suffix\":\"7-" + "a" * 64 + "\"")
        .replace("\"js\":{\"result\":\"success\"}", "\"js\":{\"result\":\"cancelled\"}")
      assert(invoke("evaluate", "NEEDS" -> partial) == "passed=[\"linux\"]\nok=false\n")
    finally
      Files.delete(file)
      Files.delete(event)
    end try
  }
end CommandsTest
