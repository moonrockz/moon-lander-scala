package moonrockz.lander.hosting

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.AppName

class LifecycleLaws extends PropertyTest[Async]:
  private val app = AppName.parse("worker").getOrElse(sys.error("app"))
  private val forward = Vector(Phase.Starting, Phase.Start, Phase.Started)
  private val reverse = Vector(Phase.Stopping, Phase.Stop, Phase.Stopped)

  "R36 R37 rollback matches the completed start prefix for every interruption" - forAll(Gen.int) {
    seed =>
      val size = 1 + ((seed >>> 1) % 5)
      val request = (seed & 1) == 0
      val order = for phase <- forward; i <- 0 until size yield (phase, i)
      val target = (seed >>> 8) % order.size
      val interrupted = order(target)
      val names = Vector.tabulate(size)(i => ServiceName.parse("s" + i).getOrElse(fail("name")))
      val accepted =
        order.take(target + (if request then 1 else 0)).collect { case (Phase.Start, i) => i }
      val cleanup = for phase <- reverse; i <- accepted.reverse yield (phase, i)
      val trace = Vector.newBuilder[(Phase, Int)]
      val p = names.zipWithIndex.foldLeft(ServicePlan.empty[Unit]) { case (plan, (name, i)) =>
        val hooks = Phase.values.map { phase =>
          val hook: Hook[Unit] = ctx =>
            Sync.defer {
              trace += ((phase, i))
              if (phase, i) != interrupted then ()
              else if request then ctx.requestStop
              else Abort.fail(HostedCommandError.Failed)
            }
          phase -> hook
        }.toMap
        plan.add(Service(name, hooks)).getOrElse(fail("duplicate"))
      }
      val events = Vector.newBuilder[String]
      p.run(app, ())(e => Sync.defer { events += e.productPrefix; () })(_ =>
        Sync.defer { events += "command"; () }
      ).map { out =>
        assert(trace.result() == order.take(target + 1) ++ cleanup)
        assert(events.result() == Vector("Stopping", "Stopped"))
        val fault = Fault.Hook(names(interrupted._2), interrupted._1)
        assert(out.reason == (if request then StopReason.Requested
                              else StopReason.StartFailed(fault)))
        assert(out.status == (if request then 0 else 1))
      }
  }
end LifecycleLaws

class OutcomeLaws extends PropertyTest[Async]:
  private val app = AppName.parse("worker").getOrElse(sys.error("app"))
  "R39 R42 repeated requests and command return preserve first status and reason" - forAll(
    Gen.int
  ) { seed =>
    val code = seed & 255
    val first = ExitCode.from(code).getOrElse(fail("code"))
    val other = ExitCode.from(255 - code).getOrElse(fail("code"))
    val request = (seed & 256) != 0
    ServicePlan
      .empty[Unit]
      .run(app, ())(_ => ()) { ctx =>
        ctx
          .exit(first)
          .map(_ => ctx.exit(other))
          .map(_ => if request then ctx.requestStop.map(_ => ctx.requestStop) else ())
      }
      .map { out =>
        assert(out.status == code && out.faults.isEmpty)
        assert(out.reason == (if request then StopReason.Requested else StopReason.Completed))
      }
  }
end OutcomeLaws
