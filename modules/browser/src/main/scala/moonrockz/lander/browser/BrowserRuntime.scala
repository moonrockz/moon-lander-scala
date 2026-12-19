package moonrockz.lander.browser

import kyo.{Async, Fiber, Sync, <}
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

object BrowserRuntime:
  /** Start the program at a JavaScript entry point without blocking the page. */
  def run[A](program: => A < Async): js.Promise[A] =
    import kyo.AllowUnsafe.embrace.danger
    Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(program).map(_.toFuture)).toJSPromise

  def await[A](operation: => js.Promise[A]): A < Async =
    Sync.defer(Async.fromFuture(operation.toFuture))

  /** Convert a rejected Promise before entering Async.fromFuture, which treats failed futures as
    * panics. Interruption of the waiting fiber stays separate.
    */
  def attempt[A](operation: => js.Promise[A]): A < (Async & kyo.Abort[Throwable]) =
    Sync.defer {
      val settled = scala.util.Try(operation.toFuture) match
        case scala.util.Success(f) => f.transform(t => scala.util.Success(t))
        case scala.util.Failure(e) => scala.concurrent.Future.successful(scala.util.Failure(e))
      Async.fromFuture(settled).map {
        case scala.util.Success(value) => value
        case scala.util.Failure(error) => kyo.Abort.fail(error)
      }
    }
end BrowserRuntime
