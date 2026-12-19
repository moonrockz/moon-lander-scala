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
  "R57 surface Promise rejection as a typed failure" in
    kyo.Abort
      .run[Throwable](
        BrowserRuntime.attempt(Promise.reject("denied").asInstanceOf[Promise[String]])
      )
      .map { result =>
        assert(result.isFailure)
      }
  "R57 preserve independently supplied positions without parser messages" in {
    val path = "/workspace/acme.toml"
    val failure = CoreFailure.invalidToml(path, Some(SourcePosition(7, 3)))
    assert(
      failure.error == moonrockz.lander.config.ConfigError
        .File(path, moonrockz.lander.config.FileProblem.InvalidToml)
    )
    assert(failure.position.contains(SourcePosition(7, 3)))
  }
end BrowserRuntimeTest
