package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.eventing.*

/** The start hook and the host compete for one failure. This case uses the private start of the
  * projection actor, so it is not in the contract.
  */
private[tck] trait StartupCases:
  self: EventingContract =>

  "@j217.host R675 The hook leaves while the first failure is reported" in check {
    val error = EventStoreError.StorageError("s3cret")
    def run(leaves: Boolean) =
      for
        pair <- seeded(1)
        ready <- Fiber.Promise.init[StartupEnd, Any]
        host <- AtomicRef.init(Vector.empty[EventStoreError])
        worker <- ProjectionActor.launch(
          catchUp(pair)(_ => Abort.fail(error)),
          ProjectionOptions(),
          EventingObserver.silent,
          e => host.updateAndGet(_ :+ e).unit,
          {
            // The reporter chose the hook already, and the hook leaves before it gets the failure.
            case ProjectionStep.Ended(_, Stage.Startup) if leaves =>
              ready.completeDiscard(Result.succeed(StartupEnd.LeftToHost))
            case _ => ()
          },
          () => false,
          Some(ready)
        )
        _ <- worker.join
        hook <- ready.get
        told <- host.get
      yield (hook, told)
    for
      stays <- run(leaves = false)
      left <- run(leaves = true)
    yield
      assert(stays == (StartupEnd.Failed(error), Vector()))
      assert(left == (StartupEnd.LeftToHost, Vector(error)))
  }
end StartupCases
