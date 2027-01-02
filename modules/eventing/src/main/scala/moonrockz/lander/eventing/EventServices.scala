package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.Logger

enum StartupMode:
  case Background, CatchUpBeforeReady
enum TerminalFailureMode:
  case StopHost, StopServiceOnly
enum StartupFailure:
  case BuildFailed(name: ServiceName, error: EventStoreError)
  case CatchUpFailed(name: ServiceName, error: EventStoreError)

object EventServices:
  def projection[S, E](
      name: ServiceName,
      build: RunContext[S] => CatchUpRunner[E] < (Async & Abort[EventStoreError]),
      options: ProjectionOptions = ProjectionOptions(),
      startup: StartupMode = StartupMode.Background,
      terminal: TerminalFailureMode = TerminalFailureMode.StopHost,
      observer: EventingObserver = EventingObserver.silent,
      logger: Logger = Logger.silent,
      started: RunningProjection => Unit < Sync = _ => (),
      onStartupFailure: StartupFailure => Unit < Sync = _ => ()
  ): Service[S] =
    def start(ctx: RunContext[S]): Work =
      def fail(error: StartupFailure): Operation =
        Sync.defer(onStartupFailure(error)).andThen(Abort.fail(HostedCommandError.Failed()))

      Abort.run[EventStoreError](Async.defer(build(ctx))).map {
        case Result.Failure(error) => fail(StartupFailure.BuildFailed(name, error))
        case Result.Panic(cause) => Abort.panic(cause)
        case Result.Success(runner) =>
          val log = EventingObserver.logging(logger.withProperty("eventing.service", name.value))
          for
            ready <- Fiber.Promise.init[Result[EventStoreError, Unit], Any]
            wait = Option.when(startup == StartupMode.CatchUpBeforeReady)(ready)
            worker <- ProjectionActor.launch(
              runner,
              options,
              observer.combine(log),
              _ => if terminal == TerminalFailureMode.StopHost then ctx.failWorker(name) else (),
              () => ctx.stopRequested,
              wait
            )
            _ <- ctx.on(Lifetime.Stopping)(worker.stop.unit)
            _ <- wait match
              case None => Kyo.unit
              case Some(signal) =>
                Async
                  .raceFirst[Nothing, Option[Result[EventStoreError, Unit]], Any](
                    signal.uninterruptible.map(_.get).map(Some(_)),
                    ctx.awaitStop.andThen(None)
                  )
                  .map {
                    case None => Abort.fail(HostedCommandError.StopRequested)
                    case Some(result) =>
                      result match
                        case Result.Failure(error) =>
                          fail(StartupFailure.CatchUpFailed(name, error))
                        case Result.Panic(cause) => Abort.panic(cause)
                        case Result.Success(_) => ()
                  }
            _ <- ctx.check
            _ <- started(worker)
          yield ()
          end for
      }
    end start
    Service(name, Map(Phase.Start -> start))
  end projection

  def reactor[S, E, C](
      name: ServiceName,
      projectionName: ProjectionName,
      store: EventStore,
      checkpoints: CheckpointStore,
      batchSize: BatchSize,
      reactor: Reactor[E, C],
      options: ProjectionOptions = ProjectionOptions(),
      startup: StartupMode = StartupMode.Background,
      terminal: TerminalFailureMode = TerminalFailureMode.StopHost,
      observer: EventingObserver = EventingObserver.silent,
      logger: Logger = Logger.silent,
      started: RunningProjection => Unit < Sync = _ => ()
  )(dispatch: (RunContext[S], C, EventMetadata) => Unit < (Async & Abort[EventStoreError]))(using
      EventCodec[E]
  ): Service[S] =
    projection[S, E](
      name,
      ctx =>
        CatchUpRunner(
          store,
          checkpoints,
          projectionName,
          batchSize,
          EventBridge.projection(reactor)((c, m) => dispatch(ctx, c, m))
        ),
      options,
      startup,
      terminal,
      observer,
      logger,
      started
    )
end EventServices
