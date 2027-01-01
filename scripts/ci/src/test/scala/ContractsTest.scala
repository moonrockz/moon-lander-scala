package moonrockz.ci

import kyo.{Json, Result}
import kyo.test.*

class ContractsTest extends Test[Any]:
  "GitHub JSON" - {
    "reads only the fields needed for the event and validates the PR number" in {
      def event(number: String) =
        Wire.pull(
          s"""{"extra":[{}],"number":$number,"pull_request":{"base":{},"head":{"repo":null},"labels":[]}}"""
        )
      List("1", "9007199254740991").foreach { n =>
        assert(event(n).map(_.number.toLong) == Result.succeed(n.toLong))
      }
      assert(event("1.0000000000000001").map(_.number) == Result.succeed(1.0))
      assert(event("9007199254740990.9").map(_.number) == Result.succeed(9007199254740991d))
      assert(event("1e1").map(_.number) == Result.succeed(10.0))
      List("0", "-1", "1.25", "9007199254740992", "\"7\"", "null").foreach { n =>
        assert(event(n).isFailure, n)
      }
      assert(Wire.pull("""{"number":1}""").isFailure)
      assert(Wire.pull("""{"number":1,"pull_request":{"base":{}}}""").isSuccess)
      assert(
        Wire.labels("""{"id":1,"labels":[{"name":"ci:js","other":true}]}""") == Result.succeed(
          List("ci:js")
        )
      )
    }
    "accepts only an exact string hit, with a suffix" in {
      def plan(hit: String, suffix: String) =
        Wire.plan(raw"""{"select":{"outputs":{"selected":"[\"linux\"]","suffix":"$suffix"}},
          "linux":{"outputs":{"cache-hit":$hit}},"native":{"outcome":"skipped"}}""")
      val key = "7-" + "a" * 64
      val cached =
        """{"linux":"cached","windows":"skip","macos":"skip","js":"skip","native":"skip","windows-native":"skip","tck":"skip","browser":"skip","signalr":"skip","signalr-macos":"skip","signalr-windows":"skip"}"""
      assert(plan("\"true\"", key) == Result.succeed(cached))
      assert(plan("\"true\"", "") == Result.succeed(cached.replace("cached", "run")))
      List("true", "null", "1", "\"True\"", "\"false\"").foreach { value =>
        assert(plan(value, key) == Result.succeed(cached.replace("cached", "run")), value)
      }
    }
    "rejects malformed inputs and nested output JSON" in {
      assert(Wire.plan("{").isFailure)
      assert(Wire.plan("""{"select":{"outputs":{"selected":"["}}}""").isFailure)
      assert(Wire.evaluate("""{"scope":{"outputs":{"plan":"{"}}}""").isFailure)
      assert(Wire.evaluate("!").isFailure)
      assert(Json.encode(List("linux", "js")) == """["linux","js"]""")
    }
  }
end ContractsTest
