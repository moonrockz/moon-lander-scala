package consumer

import kyo.{ExitCode as _, *}
import kyo.test.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.testkit.must

/** A program of a user: this package sees no private name of the framework. */
class PublicControlsTest extends Test[Async]:
  private val app = must(AppName.parse("consumer"))

  /** One service that keeps the reasons of its stop hooks. */
  private def plan(reasons: AtomicRef[Vector[Option[StopReason]]]) =
    val hook: Hook[Unit] = ctx => ctx.reason.map(r => reasons.updateAndGet(_ :+ r).unit)
    val service = Service[Unit](
      must(ServiceName.parse("owned")),
      Map(Phase.Stopping -> hook, Phase.Stop -> hook, Phase.Stopped -> hook)
    )
    must(ServicePlan.empty[Unit].add(service)).enclosing()

  "R367 Portable public controls and runtime acceptance" - {
    "Public consumer evidence" in Scope.run {
      for
        reasons <- AtomicRef.init(Vector.empty[Option[StopReason]])
        ready <- Fiber.Promise.init[RunControl, Any]
        child <- plan(reasons).start(app, ())(_ => ())(ctx =>
          ready.completeDiscard(Result.succeed(ctx.control)).andThen(Fiber.never.map(_.get))
        )
        control <- ready.get
        _ <- Sync.defer(control.callbacks.stopFromEmbedder(Some(must(ExitCode.from(7)))))
        closed <- child.await
        embedder <- reasons.getAndSet(Vector.empty)
        flag <- AtomicRef.init(Option.empty[SignalKind])
        parent = new SignalProbe:
          def read = flag.get
        signalled <- plan(reasons).run(app, (), SignalSource.External(parent))(_ => ())(ctx =>
          flag
            .set(Some(SignalKind.Interrupt))
            .andThen(Sync.defer(while !ctx.stopRequestedNow() do ()))
        )
        interrupted <- reasons.get
      yield
        assert(closed.outcome.reason == StopReason.Embedder && closed.selected.value == 7)
        assert(embedder == Vector.fill(3)(Some(StopReason.Embedder)))
        val signal = StopReason.Signal(SignalKind.Interrupt)
        assert(signalled.outcome.reason == signal && signalled.selected.value == 130)
        assert(interrupted == Vector.fill(3)(Some(signal)))
    }
  }
end PublicControlsTest
