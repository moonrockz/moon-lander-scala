package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit

enum CatchUpMode:
  case SingleBatch, DrainAll
enum CodecFailurePolicy:
  case StopImmediately, FollowFailurePolicy
enum ProjectionPhase:
  case Running
  case BackingOff(attempt: AttemptCount)
  case Stopped(reason: ProjectionEnd)
final case class ProjectionStatus(
    phase: ProjectionPhase,
    lastPosition: Maybe[GlobalPosition],
    processed: Long
)

final case class ProjectionOptions(
    poll: TimeLimit = ProjectionOptions.interval,
    mode: CatchUpMode = CatchUpMode.DrainAll,
    failure: FailurePolicy = FailurePolicy.RetryForever(BackoffPolicy.default),
    codec: CodecFailurePolicy = CodecFailurePolicy.StopImmediately
)
object ProjectionOptions:
  private val interval = TimeLimit.ofSeconds(1).getOrElse(sys.error("invalid interval"))

trait RunningProjection:
  /** Nonblocking. At most one wake waits behind an active batch. */
  def wake: Unit < Sync
  def status: ProjectionStatus < Sync
  def join: ProjectionEnd < Async
  def stop: ProjectionEnd < Async

object ProjectionActor:
  private enum Tick:
    case Start, Wake, Poll

  def start[E](
      runner: CatchUpRunner[E],
      options: ProjectionOptions = ProjectionOptions(),
      observer: EventingObserver = EventingObserver.silent,
      onFailure: EventStoreError => Unit < Sync = _ => ()
  ): RunningProjection < (Scope & Sync) =
    launch(runner, options, observer, onFailure, () => false, None)

  private[eventing] type Ready = Fiber.Promise[Result[EventStoreError, Unit], Any]
  private[eventing] def launch[E](
      runner: CatchUpRunner[E],
      options: ProjectionOptions,
      observer: EventingObserver,
      onFailure: EventStoreError => Unit < Sync,
      hostStopping: () => Boolean < Sync,
      ready: Option[Ready]
  ): RunningProjection < (Scope & Sync) =
    val capacity = MailboxCapacity.of(1).getOrElse(sys.error("invalid capacity"))
    val name = runner.projectionName
    val initial = ProjectionStatus(ProjectionPhase.Running, Absent, 0L)
    for
      statusRef <- AtomicRef.init(initial)
      // two-state: a stop was asked for, or not yet. It is a request to the actor, and `statusRef`
      // says what the projection did, so the two cannot contradict each other.
      stopping <- AtomicRef.init(false)
      actor <- Actors.startTimed[Unit, Tick, Unit]((), MailboxPolicy.Bounded(capacity)) {
        (timers, _, tick) =>
          val starting = tick == Tick.Start && ready.nonEmpty
          def signal(result: Result[EventStoreError, Unit]): Unit < Sync =
            if starting then ready.fold[Unit < Sync](())(_.completeDiscard(Result.succeed(result)))
            else ()

          def failed(status: ProjectionStatus, error: EventStoreError): Next[Unit] < Sync =
            val kind = StoreErrorKind.classify(error)
            val attempt = status.phase match
              case ProjectionPhase.BackingOff(previous) => previous.next
              case _ => AttemptCount.first
            val action =
              if starting || (kind == StoreErrorKind.CodecError && options.codec == CodecFailurePolicy.StopImmediately)
              then Recovery.Stop
              else options.failure.decide(attempt)
            observer.record(Telemetry.BatchFailed(name, kind, attempt)).andThen {
              action match
                case Recovery.Stop =>
                  val end = ProjectionEnd.Failed(kind)
                  statusRef
                    .set(status.copy(phase = ProjectionPhase.Stopped(end)))
                    .andThen(observer.record(Telemetry.ProjectionStopped(name, end)))
                    .andThen {
                      // A readiness failure belongs to Start. Later failures must reach the host
                      // before the actor ends, even when the host is already draining.
                      if starting then ()
                      else Abort.run[Throwable](Sync.defer(onFailure(error))).unit
                    }
                    .andThen(signal(Result.fail(error)))
                    .andThen(Next.Stop)
                case Recovery.Retry(delay) =>
                  statusRef
                    .set(status.copy(phase = ProjectionPhase.BackingOff(attempt)))
                    .andThen(timers.startSingle((), delay, Tick.Poll))
                    .andThen(Next.Continue(()))
            }
          end failed

          def pass(status: ProjectionStatus): Next[Unit] < Async =
            stopping.get.map(stop => if stop then true else hostStopping()).map { stop =>
              if stop then Next.Stop
              else
                Abort.run[EventStoreError](Async.defer(runner.catchUpOnce)).map {
                  case Result.Failure(error) => failed(status, error)
                  case Result.Panic(_) =>
                    failed(status, EventStoreError.StorageError("projection handler failed"))
                  case Result.Success(batch) =>
                    val n = batch.eventsProcessed
                    val count = EventCount.of(n).getOrElse(EventCount.zero)
                    val next = ProjectionStatus(
                      ProjectionPhase.Running,
                      batch.lastPosition,
                      status.processed + n
                    )
                    statusRef
                      .set(next)
                      .andThen(
                        observer.record(Telemetry.BatchProcessed(name, count, batch.lastPosition))
                      )
                      .andThen {
                        if (starting || options.mode == CatchUpMode.DrainAll) && n == runner.batchSize.toInt
                        then pass(next)
                        else
                          timers
                            .startSingle((), options.poll, Tick.Poll)
                            .andThen(signal(Result.succeed(())))
                            .andThen(Next.Continue(()))
                      }
                }
            }
          statusRef.get.map { status =>
            (tick, status.phase) match
              case (Tick.Wake, ProjectionPhase.BackingOff(_)) => Next.Continue(())
              case _ => timers.cancel(()).andThen(pass(status))
          }
      }
      _ <- actor.ref.trySend(Tick.Start)
    yield new RunningProjection:
      def wake = statusRef.get.map { status =>
        if status.phase == ProjectionPhase.Running then actor.ref.trySend(Tick.Wake).unit else ()
      }
      def status = actor.status.map { lifecycle =>
        statusRef.get.map { current =>
          lifecycle match
            case ActorStatus.Ended(end) =>
              current.copy(phase = ProjectionPhase.Stopped(reason(current, end)))
            case _ => current
        }
      }
      private def reason(current: ProjectionStatus, end: ActorEnd): ProjectionEnd =
        current.phase match
          case ProjectionPhase.Stopped(why) => why
          case _ if end == ActorEnd.Completed => ProjectionEnd.Graceful
          case _ => ProjectionEnd.Cancelled
      def join = actor.join.map(end => statusRef.get.map(reason(_, end)))
      def stop = stopping.getAndSet(true).map { alreadyStopping =>
        actor.close.andThen(join).map { end =>
          if !alreadyStopping && end == ProjectionEnd.Graceful then
            observer.record(Telemetry.ProjectionStopped(name, end)).andThen(end)
          else end
        }
      }
    end for
  end launch
end ProjectionActor
