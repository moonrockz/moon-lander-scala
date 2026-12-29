package moonrockz.lander.mediator

import kyo.*
import kyo.test.*
import scala.scalajs.js as sjs
import scala.scalajs.js.timers.setTimeout

class PromiseDispatchTest extends Test[Async]:
  "j27.exit R529 JavaScript Promise completes later" in Scope.run {
    for
      events <- AtomicRef.init(Vector.empty[String])
      record = (s: String) => events.updateAndGet(_ :+ s).unit
      ready = scala.concurrent.Promise[() => Unit]()
      sender = Mediator
        .sender[Unit, Int, Int, Nothing] { (_, value) =>
          for
            _ <- record("handler began")
            reply <- Sync.defer {
              val promise = new sjs.Promise[Int]((resolve, _) =>
                val _ = ready.success { () =>
                  val _ = setTimeout(0) { resolve(value); () }
                  ()
                }
              )
              Async.fromFuture(promise.toFuture)
            }
            _ <- record("handler completed")
          yield reply
        }
        .use(Middleware.ensuring((_, _) => record("finally")))
        .use(Middleware.before((_, _) => record("before")))
        .use(Middleware.after((_, _, _) => record("after")))
      call <- Fiber.init(sender.send((), 42))
      finish <- Async.fromFuture(ready.future)
      pending <- call.poll
      before <- events.get
      _ <- Sync.defer(finish())
      result <- call.getResult
      _ <- record("caller returned")
      after <- events.get
    yield
      assert(pending.isEmpty && before == Vector("before", "handler began"))
      assert(result == Result.succeed(42))
      assert(after == before ++ Vector("handler completed", "after", "finally", "caller returned"))
  }
end PromiseDispatchTest
