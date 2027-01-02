package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.{Arg, Logger}

enum StartupMode:
  case Background, CatchUpBeforeReady
enum TerminalFailureMode:
  case StopHost, StopServiceOnly
enum StartupFailure:
  case BuildFailed(name: ServiceName, error: EventStoreError)
  case CatchUpFailed(name: ServiceName, error: EventStoreError)

/** The records of a hosted worker, with the texts and the levels of the source. */
final private class HostedLog(logger: Logger, service: ServiceName, name: ProjectionName):
  private val scoped =
    EventLog.projection(logger.withProperty("eventing.service", service.value), name)
  private val names = Seq(Arg(service.value), Arg(name.value))
  private def kind(error: EventStoreError) = Arg(StoreErrorKind.classify(error).label)

  def started: Unit < Sync = scoped.info("{Service} started projection {Projection}", names*)

  def step(step: ProjectionStep): Unit < Sync = step match
    case ProjectionStep.Failed(error, attempt, Recovery.Retry(_)) =>
      EventLog
        .failure(scoped, error)
        .warn(
          "{Service} projection {Projection} batch failed with {ErrorKind} on consecutive failure {ConsecutiveFailures}",
          names :+ kind(error) :+ Arg(attempt.value)*
        )
    case ProjectionStep.Ended(Conclusion.Failed(error), Stage.Startup) =>
      EventLog
        .failure(scoped, error)
        .error(
          "{Service} failed startup catch-up for projection {Projection} ({ErrorKind})",
          names :+ kind(error)*
        )
    case ProjectionStep.Ended(Conclusion.Failed(error), Stage.Working) =>
      EventLog
        .failure(scoped, error)
        .error(
          "{Service} projection {Projection} stopped after terminal failure {ErrorKind}",
          names :+ kind(error)*
        )
    case ProjectionStep.Ended(Conclusion.Graceful, _) =>
      scoped.info("{Service} stopped projection {Projection}", names*)
    case ProjectionStep.Ended(Conclusion.Cancelled, _) =>
      scoped.info("{Service} cancelled projection {Projection}", names*)
    case ProjectionStep.Processed(_, _) | ProjectionStep.Failed(_, _, Recovery.Stop) => ()
end HostedLog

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
          val log = HostedLog(logger, name, runner.projectionName)
          for
            ready <- Fiber.Promise.init[StartupEnd, Any]
            wait = Option.when(startup == StartupMode.CatchUpBeforeReady)(ready)
            // Before the launch, so that no record of a batch comes ahead of this one.
            _ <- if wait.isEmpty then log.started else Kyo.unit
            worker <- ProjectionActor.launch(
              runner,
              options,
              observer,
              _ => if terminal == TerminalFailureMode.StopHost then ctx.failWorker(name) else (),
              log.step,
              () => ctx.stopRequested,
              wait
            )
            _ <- ctx.on(Lifetime.Stopping)(worker.stop.unit)
            _ <- wait match
              case None => Kyo.unit
              case Some(signal) =>
                val answered = signal.uninterruptible.map(_.get)
                Async
                  .raceFirst[Nothing, Unit, Any](
                    answered.unit,
                    // From here a failure of the catch-up goes to the host and not to this hook.
                    ctx.awaitStop
                      .andThen(signal.completeDiscard(Result.succeed(StartupEnd.LeftToHost)))
                  )
                  .andThen(answered)
                  .map {
                    case StartupEnd.CaughtUp => ()
                    case StartupEnd.LeftToHost => Abort.fail(HostedCommandError.StopRequested)
                    case StartupEnd.Failed(error) =>
                      fail(StartupFailure.CatchUpFailed(name, error))
                  }
            _ <- if wait.nonEmpty then log.started else Kyo.unit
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
      started: RunningProjection => Unit < Sync = _ => (),
      onStartupFailure: StartupFailure => Unit < Sync = _ => (),
      upcaster: Maybe[Upcaster] = Absent,
      streamType: Maybe[StreamType] = Absent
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
          Reactions.projection(reactor)((c, m) => dispatch(ctx, c, m)),
          upcaster,
          streamType
        ),
      options,
      startup,
      terminal,
      observer,
      logger,
      started,
      onStartupFailure
    )
end EventServices
