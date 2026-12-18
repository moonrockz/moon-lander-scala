package moonrockz.lander.hosting

import kyo.*
import moonrockz.lander.config.{KeyPath, Origin}
import moonrockz.lander.core.{AppName, TimeLimit}

/** Shared terminal decisions are serialized. Hooks and handler effects always run outside the lock.
  */
final private class Coordinator[S](val state: S, wake: Fiber.Promise[Unit, Any])
    extends RunContext[S]:
  private var first = Option.empty[StopReason]
  private var signal = Option.empty[SignalKind]
  private var application = Option.empty[ExitCode]
  private var faults = Vector.empty[Fault]
  private var published = Set.empty[Lifetime]
  private var handlers = Map.empty[Lifetime, Vector[() => Operation]]

  def reason = Sync.defer(synchronized(first))
  def exit(code: ExitCode) = Sync.defer(synchronized {
    if application.isEmpty then application = Some(code)
  })
  def requestStop = finish(StopReason.Requested)

  private def finish(cause: StopReason): Unit < Sync = Sync.defer {
    synchronized {
      if first.isEmpty then first = Some(cause)
      cause match
        case StopReason.Signal(kind) if signal.isEmpty => signal = Some(kind)
        case StopReason.StartFailed(fault) => faults :+= fault
        case StopReason.Failed(fault) => faults :+= fault
        case _ => ()
    }
    wake.completeUnitDiscard
  }

  private def attempt[E](where: Fault, startup: Boolean = false)(
      body: => Unit < (Async & Abort[HostedCommandError] & E)
  ): Boolean < (Async & E) =
    def failed(fault: Fault) =
      finish(if startup then StopReason.StartFailed(fault) else StopReason.Failed(fault)).map(_ =>
        false
      )
    Abort.run[HostedCommandError](Async.defer(body)).map {
      case Result.Success(_) => true
      case Result.Failure(HostedCommandError.StopRequested) => requestStop.map(_ => false)
      case Result.Failure(HostedCommandError.Usage) if where == Fault.Command => failed(Fault.Usage)
      case Result.Failure(HostedCommandError.Configuration(error)) if where == Fault.Command =>
        failed(Fault.Configuration(error))
      case _ => failed(where)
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
    if late then attempt[Any](Fault.Observer(event))(handler).unit else ()
  }

  private def publish(event: Lifetime, notify: => Unit < Async): Unit < Async =
    attempt[Any](Fault.Observer(event))(notify).map { _ =>
      val pending = synchronized {
        published += event
        val batch = handlers.getOrElse(event, Vector.empty)
        handlers -= event
        batch
      }
      Kyo.foreachDiscard(pending)(f => attempt[Any](Fault.Observer(event))(f()).unit)
    }

  def fork(name: ServiceName)(body: => Work): Unit < (Scope & Async & Abort[HostedCommandError]) =
    check.map { _ =>
      Fiber.init(check.map(_ => attempt[Scope](Fault.Worker(name))(body).unit)).unit
    }

  // Fiber.init registers its interrupt, join and asynchronous scope drain with the parent.
  // Await the whole work scope here. Joining only the command can race its releases.
  private def supervise(command: RunContext[S] => Work): Unit < Async =
    Scope.run {
      Fiber
        .init {
          attempt[Scope](Fault.Command)(check.map(_ => command(this))).map { success =>
            if success then finish(StopReason.Completed) else ()
          }
        }
        .map(_ => wake.get)
    }

  def run[A](
      app: AppName,
      services: Vector[Service[S]],
      origins: Map[KeyPath, Origin],
      timeout: TimeLimit,
      signals: Signals,
      observe: HostEvent => Unit < Async,
      command: RunContext[S] => Work,
      after: Vector[Fault] => A < Async
  ): (Outcome, A) < Async =
    import Phase.*
    val eligible = scala.collection.mutable.BitSet.empty
    def step(index: Int, phase: Phase, startup: Boolean): Boolean < Async =
      val service = services(index)
      service.hooks.get(phase) match
        case None => true
        case Some(hook) => attempt[Any](Fault.Hook(service.name, phase), startup)(hook(this))

    def start: Unit < Async =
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

    def teardown: Unit < Async =
      publish(Lifetime.Stopping, observe(HostEvent.Stopping(app))).map { _ =>
        val reverse = eligible.toVector.reverse
        Kyo.foreachDiscard(Vector(Stopping, Stop, Stopped)) { phase =>
          Kyo.foreachDiscard(reverse)(i => step(i, phase, false).unit)
        }
      }

    def lifecycle: Unit < Async =
      for
        _ <- Kyo.foreachDiscard(origins.toVector.sortBy(_._1.dotted)) { (key, origin) =>
          attempt[Any](Fault.Source, true)(observe(HostEvent.Source(app, key, origin))).unit
        }
        _ <- start
        pending <- cancelled
        _ <-
          if pending then Kyo.unit else publish(Lifetime.Started, observe(HostEvent.Started(app)))
        stopping <- cancelled
        _ <- if stopping then Kyo.unit else supervise(command)
        _ <- Abort.run[Timeout](Async.timeout(timeout.toKyoDuration)(teardown)).map {
          case Result.Success(_) => ()
          case _ => finish(StopReason.Failed(Fault.Timeout))
        }
        _ <- publish(Lifetime.Stopped, observe(HostEvent.Stopped(app)))
      yield ()

    Scope
      .run {
        signals
          .install(kind => finish(StopReason.Signal(kind)))
          .map { installed =>
            if installed then lifecycle else finish(StopReason.StartFailed(Fault.SignalOwnership))
          }
          .map(_ => after(this.synchronized(faults)))
      }
      .map(result => (this.synchronized(Outcome(first.get, faults, signal, application)), result))
  end run
end Coordinator
