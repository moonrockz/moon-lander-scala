package moonrockz.lander.browser

import kyo.{Async, Sync}
import kyo.test.*
import scala.scalajs.js.Promise

class BrowserRuntimeTest extends Test[Async]:
  "R49 execute a page callback without blocking the event loop" in
    BrowserRuntime.await(BrowserRuntime.run(Sync.defer(42))).map(value => assert(value == 42))
  "R49 defer a Promise until the program runs" in {
    var calls = 0
    val read = BrowserRuntime.await {
      calls += 1
      Promise.resolve[String]("ready")
    }
    assert(calls == 0)
    read.map(value => assert(value == "ready" && calls == 1))
  }
