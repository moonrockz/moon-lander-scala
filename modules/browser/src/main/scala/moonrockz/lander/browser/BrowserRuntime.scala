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

  private[browser] def await[A](operation: => js.Promise[A]): A < Async =
    Sync.defer(Async.fromFuture(operation.toFuture))
