package moonrockz.lander.testkit

import java.util.concurrent.CompletableFuture
import kyo.*

/** Blocking work of the JDK, such as a read of a `java.net.Socket`, on a thread of its own.
  *
  * A `Sync.defer` that blocks holds one of the threads that run every fiber. A small machine has
  * two or three of them, and `kyo-net` waits for its sockets on one more. So a test client that
  * blocks there can leave no thread for the server that it waits for, until Kyo adds one about a
  * second later.
  */
object OwnThread:
  /** Run `work` and wait for it without holding a thread of Kyo. An error of `work` is raised here.
    * An interrupt ends the wait and not the work, so give the work a limit of its own, such as the
    * read timeout of the socket.
    */
  def run[A](work: => A): A < Async =
    Sync.defer {
      val done = new CompletableFuture[A]
      val body: Runnable = () =>
        try
          val _ = done.complete(work)
        catch
          case error: Throwable =>
            val _ = done.completeExceptionally(error)
      val thread = new Thread(body, "moon-lander-test-blocking")
      thread.setDaemon(true)
      thread.start()
      Async.fromFuture(scala.jdk.FutureConverters.CompletionStageOps(done).asScala)
    }
end OwnThread
