package moonrockz.lander

import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import kyo.*
import kyo.test.*
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must

class SessionConcurrencyTest extends Test[Async]:
  private def name(raw: String)(using Frame): SinkName =
    must(SinkName.parse(raw))

  "R77 observer running outside lock does not drop concurrent producer threads" in Scope.run {
    for
      sessionRef <- AtomicRef.init(Option.empty[Session])
      observerEntered <- Sync.defer(new CountDownLatch(1))
      producerDone <- Sync.defer(new CountDownLatch(1))
      observerSawProducer <- Sync.defer(new AtomicBoolean(false))
      producerFinished <- Fiber.Promise.init[Boolean, Any]
      healthyOut <- AtomicRef.init(Vector.empty[String])
      bad = Destination(
        SinkTarget.Custom(name("bad")),
        _.event.message,
        (_, _) => Sync.defer(sys.error("boom"))
      )
      healthy = Destination(
        SinkTarget.Custom(name("healthy")),
        _.event.message,
        (_, line) => healthyOut.updateAndGet(_ :+ line).unit
      )
      session <- Session.open(
        Vector(bad, healthy),
        observer = _ =>
          Sync
            .defer {
              observerEntered.countDown()
              observerSawProducer.set(producerDone.await(5, TimeUnit.SECONDS))
            }
            .andThen {
              sessionRef.get.map {
                case Some(s) => s.logger.info("observer-recursive")
                case None => ()
              }
            }
      )
      _ <- sessionRef.set(Some(session))
      _ <- session.logger.info("trigger")
      _ <- Sync.defer {
        val thread = new Thread(() =>
          import kyo.AllowUnsafe.embrace.danger
          var entered = false
          try
            entered = observerEntered.await(5, TimeUnit.SECONDS)
            if entered then Sync.Unsafe.evalOrThrow(session.logger.info("concurrent-producer"))
          finally
            producerDone.countDown()
            val _ = Sync.Unsafe.evalOrThrow(
              producerFinished.completeDiscard(Result.succeed(entered))
            )
        )
        thread.setDaemon(true)
        thread.start()
      }
      producerEntered <- producerFinished.get
      report <- session.close
      lines <- healthyOut.get
      sawProducer <- Sync.defer(observerSawProducer.get())
    yield
      assert(producerEntered && sawProducer)
      assert(lines == Vector("trigger", "concurrent-producer"))
      assert(report.accepted == 2 && report.reentrant == 1)
  }
end SessionConcurrencyTest
