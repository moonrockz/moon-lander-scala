package moonrockz.lander

import kyo.{ExitCode as _, *}
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*

object Parent:
  private val app = AppName.parse("child").getOrElse(sys.error("child"))
  private val name = ServiceName.parse("example").getOrElse(sys.error("example"))

  private def program: Unit < Async = Scope.run {
    for
      captured <- Fiber.Promise.init[RunControl, Any]
      ready <- Fiber.Promise.init[Unit, Any]
      service = Service[Unit](
        name,
        Map(
          Phase.Start -> (ctx => captured.completeDiscard(Result.succeed(ctx.control))),
          Phase.Stop -> (ctx => ctx.reason.map(reason => println(s"Stopping ${reason.get}")))
        )
      )
      runner = ServicePlan.empty[Unit].add(service).getOrElse(sys.error("registration")).enclosing()
      child <- runner.start(app, ())(_ => ())(_ =>
        ready.completeUnitDiscard.andThen(Fiber.never.map(_.get))
      )
      control <- captured.get
      _ <- ready.get
      _ <- control.stopFromEmbedder(Some(ExitCode.from(7).getOrElse(sys.error("code"))))
      first <- child.await
      _ = println(s"First ${first.outcome.reason} ${first.selected.value}")
      second <- runner.run(app, ())(_ => ())(_ => ())
    yield
      println(s"Second ${second.outcome.reason} ${second.selected.value}")
      println("Parent alive")
  }

  def main(args: Array[String]): Unit =
    import kyo.AllowUnsafe.embrace.danger
    Sync.Unsafe
      .evalOrThrow(Fiber.initUnscoped(program).map(_.block(Duration.Infinity)))
      .getOrElse(sys.error("parent failed"))
end Parent
