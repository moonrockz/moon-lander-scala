package moonrockz.lander.hosting

import kyo.{ExitCode as _, *}
import moonrockz.lander.config.{KeyPath, Origin}
import moonrockz.lander.core.{AppName, TimeLimit}

/** Shared terminal decisions are serialized. Hooks and handler effects always run outside the lock.
  */
final private class Coordinator[S](
    val state: S,
    wake: Fiber.Promise[Unit, Any],
    val control: RunState
) extends RunContext[S]:
  private var published = Set.empty[Lifetime]
  private var handlers = Map.empty[Lifetime, Vector[() => Operation]]

  def reason = control.reason
  def awaitStop = wake.uninterruptible.map(_.get)
  def failWorker(name: ServiceName) = finish(StopReason.Failed(Fault.Worker(name)))
  def exit(code: ExitCode) = control.exit(code)
  def requestStop = control.requestStop()
  private def finish(cause: StopReason) = control.finish(cause)

  /** Run one step. A wrong use or a wrong configuration value is that fault in each step, and
    * `where` gives the fault of any other failure.
    */
  private def attempt[E](where: Option[PublicText] => Fault, startup: Boolean = false)(
      body: => Unit < (Async & Abort[HostedCommandError] & E)
  ): Boolean < (Async & E) =
    def failed(fault: Fault) =
      finish(if startup then StopReason.StartFailed(fault) else StopReason.Failed(fault)).map(_ =>
        false
      )
    Abort.run[HostedCommandError](Async.defer(body)).map {
      case Result.Success(_) => control.sample.map(_ => true)
      case Result.Failure(HostedCommandError.StopRequested) => requestStop.map(_ => false)
      case Result.Failure(HostedCommandError.Usage(text)) => failed(Fault.Usage(text))
      case Result.Failure(HostedCommandError.Configuration(error)) =>
        failed(Fault.Configuration(error))
      case Result.Failure(HostedCommandError.Failed(text)) => failed(where(text))
      case Result.Panic(_) => failed(where(None))
    }
  end attempt

  def on(event: Lifetime)(handler: => Operation): Unit < Async = Sync.defer {
    val late = synchronized {
      if published(event) then true
      else
        handlers =
          handlers.updated(event, handlers.getOrElse(event, Vector.empty) :+ (() => handler))
        false
    }
    if late then attempt[Any](Fault.Observer(event, _))(handler).unit else ()
  }

  private def publish(event: Lifetime, notify: => Unit < Async): Unit < Async =
    attempt[Any](Fault.Observer(event, _))(notify).map { _ =>
      val pending = synchronized {
        published += event
        val batch = handlers.getOrElse(event, Vector.empty)
        handlers -= event
        batch
      }
      Kyo.foreachDiscard(pending)(f => attempt[Any](Fault.Observer(event, _))(f()).unit)
    }

  def fork(name: ServiceName)(body: => Work): Unit < (Scope & Async & Abort[HostedCommandError]) =
    check.map { _ =>
      Fiber.init(check.map(_ => attempt[Scope](Fault.Worker(name, _))(body).unit)).unit
    }

  // Fiber.init registers its interrupt, join and asynchronous scope drain with the parent.
  // Await the whole work scope here. Joining only the command can race its releases.
  private def supervise(command: RunContext[S] => Work): Unit < Async =
    Scope.run {
      Fiber
        .init {
          attempt[Scope](Fault.Command(_))(check.map(_ => command(this))).map { success =>
            if success then finish(StopReason.Completed) else ()
          }
        }
        .map(_ => wake.get)
    }

  def run(
      app: AppName,
      services: Vector[Service[S]],
      origins: Map[KeyPath, Origin],
      timeout: TimeLimit,
      observe: HostEvent => Unit < Async,
      command: RunContext[S] => Work
  ): Outcome < Async =
    import Phase.*
    val eligible = scala.collection.mutable.BitSet.empty
    def step(index: Int, phase: Phase, startup: Boolean): Boolean < (Async & Scope) =
      val service = services(index)
      service.hooks.get(phase) match
        case None => true
        case Some(hook) => attempt[Scope](Fault.Hook(service.name, phase, _), startup)(hook(this))

    def start: Unit < (Async & Scope) =
      Kyo.foreachDiscard(Vector(Starting, Start, Started)) { phase =>
        Kyo.foreachDiscard(services.indices) { i =>
          cancelled.map { stop =>
            if !stop then
              step(i, phase, true).map { success =>
                if success && (phase == Start || (phase == Starting && !services(i).hooks.contains(
                    Start
                  )))
                then eligible.addOne(i)
                ()
              }
            else ()
          }
        }
      }

    def teardown: Unit < (Async & Scope) =
      publish(Lifetime.Stopping, observe(HostEvent.Stopping(app))).map { _ =>
        val reverse = eligible.toVector.reverse
        Kyo.foreachDiscard(Vector(Stopping, Stop, Stopped)) { phase =>
          Kyo.foreachDiscard(reverse)(i => step(i, phase, false).unit)
        }
      }

    def lifecycle: Unit < (Async & Scope) =
      for
        _ <- Kyo.foreachDiscard(origins.toVector.sortBy(_._1.dotted)) { (key, origin) =>
          attempt[Any](_ => Fault.Source, true)(observe(HostEvent.Source(app, key, origin))).unit
        }
        _ <- start
        pending <- cancelled
        _ <-
          if pending then Kyo.unit else publish(Lifetime.Started, observe(HostEvent.Started(app)))
        stopping <- cancelled
        _ <- if stopping then Kyo.unit else supervise(command)
        _ <- Abort.run[Timeout](Async.timeout(timeout.toKyoDuration)(teardown)).map {
          case Result.Success(_) => ()
          case _ => finish(StopReason.Failed(Fault.Timeout(timeout)))
        }
      yield ()

    Scope
      .run(lifecycle)
      .andThen(publish(Lifetime.Stopped, observe(HostEvent.Stopped(app))))
      .andThen(control.outcome)
  end run
end Coordinator
