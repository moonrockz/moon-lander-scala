package moonrockz.lander.testkit

import java.util.concurrent.CountDownLatch
import kyo.*
import kyo.test.*

class OwnThreadTest extends Test[Async]:
  "work that blocks leaves the threads of Kyo free, also when there is more of it than processors" in {
    val blocked = Runtime.getRuntime.availableProcessors() * 2
    val latch = new CountDownLatch(1)
    for
      waiting <- Kyo.foreach(1 to blocked)(number =>
        Fiber.initUnscoped(OwnThread.run { latch.await(); number })
      )
      // This runs only when a thread of Kyo is free. Nothing else ends the wait of the work.
      _ <- Fiber.initUnscoped(Sync.defer(latch.countDown())).map(_.get)
      numbers <- Kyo.foreach(waiting)(_.get)
    yield assert(numbers.toVector == (1 to blocked).toVector)
  }

  "work runs on a daemon thread of its own" in
    OwnThread.run(Thread.currentThread()).map { thread =>
      assert(thread.getName == "moon-lander-test-blocking" && thread.isDaemon)
    }

  "an error of the work is raised with its own type" in
    Abort.run[Throwable](OwnThread.run[Int](throw new java.io.IOException("closed"))).map {
      case Result.Panic(error: java.io.IOException) => assert(error.getMessage == "closed")
      case other => assert(false, s"The work gave $other.")
    }
end OwnThreadTest
