package moonrockz.lander.hosting

import kyo.*
import kyo.test.*
import moonrockz.lander.core.AppName
import moonrockz.lander.testkit.must

class ForeignThreadTest extends Test[Async]:
  "R45 synchronous views agree on a foreign JVM thread" in {
    val app = must(AppName.parse("child"))
    val trace = new java.util.concurrent.CompletableFuture[List[Boolean]]
    ServicePlan
      .empty[Unit]
      .enclosing()
      .run(app, ())(_ => ()) { ctx =>
        Sync.defer {
          val callbacks = ctx.control.callbacks
          val token = ctx.control.token
          def read =
            List(ctx.stopRequestedNow(), callbacks.stopRequested(), token.stopRequestedNow())
          val thread = new Thread(() =>
            val before = read
            callbacks.requestStop()
            val _ = trace.complete(before ++ read)
          )
          thread.start()
          Fiber.never.map(_.get)
        }
      }
      .map { result =>
        assert(
          trace.get(5, java.util.concurrent.TimeUnit.SECONDS) == List(false, false, false, true,
            true, true)
        )
        assert(result.outcome.reason == StopReason.Requested)
      }
  }
end ForeignThreadTest
