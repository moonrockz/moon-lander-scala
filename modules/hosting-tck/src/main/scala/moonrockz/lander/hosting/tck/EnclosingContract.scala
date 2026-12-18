package moonrockz.lander.hosting.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*

abstract class EnclosingContract extends Test[Async]:
  def runner(plan: ServicePlan[Unit], timeout: TimeLimit): Enclosing[Unit]
  private val app = AppName.parse("child").getOrElse(sys.error("app"))
  private def code(n: Int) = ExitCode.from(n).getOrElse(sys.error("code"))
  private def service(id: String, hooks: (Phase, Hook[Unit])*) =
    Service(ServiceName.parse(id).getOrElse(sys.error("name")), hooks.toMap)
  private def plan(entries: Service[Unit]*) =
    runner(
      entries.foldLeft(ServicePlan.empty[Unit])((p, s) =>
        p.add(s).getOrElse(sys.error("duplicate"))
      ),
      TimeLimit.ofMillis(100).getOrElse(sys.error("timeout"))
    )
  private def never: Unit < Async = Fiber.never.map(_.get)
  private type Trace = AtomicRef[Vector[String]]
  private def note(t: Trace, s: String) = t.updateAndGet(_ :+ s).unit
  private def events(t: Trace)(event: HostEvent) = note(t, event.productPrefix)

  "R43 first requests consume the slot even without a code" in
    Kyo
      .foreach(List(None, Some(0), Some(255))) { choice =>
        plan(service("one", Phase.Stop -> (ctx => ctx.control.requestStop(Some(code(9))))))
          .run(app, ())(_ => ())(ctx => ctx.control.stopFromEmbedder(choice.map(code)))
          .map { r =>
            assert(r.outcome.reason == StopReason.Embedder)
            assert(
              r.outcome.application.map(_.value) == choice && r.selected.value == choice
                .getOrElse(0)
            )
          }
      }
      .map(results => assert(results.size == 3))

  "R43 application writes follow chronology while older causes survive cleanup" in
    Kyo
      .foreachDiscard(List(true, false)) { owner =>
        Kyo.foreachDiscard(List(true, false)) { cleanup =>
          val stop: Hook[Unit] = ctx =>
            val write: Unit < Sync = if cleanup then ctx.exit(code(5)) else ()
            write.andThen(ctx.control.stopFromEmbedder(Some(code(9))))
          plan(service("one", Phase.Stop -> stop))
            .run(app, ())(_ => ()) { ctx =>
              ctx
                .exit(code(3))
                .andThen(if owner then ctx.control.stopFromEmbedder(Some(code(4)))
                else ctx.control.requestStop(Some(code(4))))
            }
            .map { r =>
              assert(r.selected.value == (if cleanup then 5 else 4))
              assert(r.outcome.reason == (if owner then StopReason.Embedder
                                          else StopReason.Requested))
            }
        }
      }
      .andThen {
        plan(service("one", Phase.Stop -> (_.control.stopFromEmbedder(Some(code(9))))))
          .run(app, ())(_ => ())(_ => Abort.fail(HostedCommandError.Failed))
          .map { r =>
            assert(
              r.outcome.reason == StopReason
                .Failed(Fault.Command) && r.outcome.application.isEmpty && r.selected.value == 1
            )
          }
      }

  "R44 admission gates, stale controls and cancellation of a subordinate task" in Scope.run {
    for
      t <- AtomicRef.init(Vector.empty[String])
      captured <- Fiber.Promise.init[RunControl, Any]
      first <- plan(
        service(
          "one",
          Phase.Start -> (ctx =>
            captured
              .completeDiscard(Result.succeed(ctx.control))
              .andThen(ctx.control.stopFromEmbedder())
          )
        )
      ).run(app, ())(events(t))(_ => note(t, "unexpected"))
      stale <- captured.get
      second <- plan().run(app, ())(events(t)) { ctx =>
        for
          task <- Fiber.init(never)
          _ <- task.interrupt
          _ <- task.getResult
          _ <- stale.requestStop(Some(code(9)))
          stopping <- ctx.control.token.stopRequested
          _ <- if stopping then note(t, "unexpected") else Kyo.unit
        yield ()
      }
      old <- stale.reason
      trace <- t.get
    yield
      assert(old.contains(StopReason.Embedder) && first.selected.value == 0)
      assert(second.outcome.reason == StopReason.Completed && second.selected.value == 0)
      assert(trace == Vector("Stopping", "Stopped", "Started", "Stopping", "Stopped"))
  }
end EnclosingContract
