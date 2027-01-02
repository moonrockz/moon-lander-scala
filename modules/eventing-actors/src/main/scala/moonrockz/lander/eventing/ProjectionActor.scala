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

  /** Return after the end was reported. */
  def join: ProjectionEnd < Async

  /** Let a batch that runs save its checkpoint, start no other one, and return as `join` does. */
  def stop: ProjectionEnd < Async

  /** For a test that must act after `stop` was called and before it returns. */
  private[eventing] def stopAsked: Boolean < Sync = false

object ProjectionActor:
  private enum Tick:
    case Start, Wake, Poll

  def start[E](
      runner: CatchUpRunner[E],
      options: ProjectionOptions = ProjectionOptions(),
      observer: EventingObserver = EventingObserver.silent,
      onFailure: EventStoreError => Unit < Sync = _ => ()
  ): RunningProjection < (Scope & Sync) =
    launch(runner, options, observer, onFailure, _ => (), () => false, None)

  private[eventing] type Ready = Fiber.Promise[StartupEnd, Any]

  /** `watch` gets each step with its full error, after the observer got its telemetry. */
  private[eventing] def launch[E](
      runner: CatchUpRunner[E],
      options: ProjectionOptions,
      observer: EventingObserver,
      onFailure: EventStoreError => Unit < Sync,
      watch: ProjectionStep => Unit < Sync,
      hostStopping: () => Boolean < Sync,
      ready: Option[Ready]
  ): RunningProjection < (Scope & Sync) =
    val capacity = MailboxCapacity.of(1).getOrElse(sys.error("invalid capacity"))
    val name = runner.projectionName
    def isolated(call: => Unit < Sync): Unit < Sync = Abort.run[Throwable](Sync.defer(call)).unit
    def record(step: ProjectionStep): Unit < Sync =
      observer.record(step.telemetry(name)).andThen(isolated(watch(step)))
    // The promise of the start hook is the only record of the first catch-up.
    def stage: Stage < Sync = ready.fold[Stage < Sync](Stage.Working)(
      _.done.map(answered => if answered then Stage.Working else Stage.Startup)
    )

    /** True when a start hook takes this end. */
    def answer(end: StartupEnd): Boolean < Sync =
      ready.fold[Boolean < Sync](false)(_.complete(Result.succeed(end)))

    for
      state <- AtomicRef.init(ProjectionState.initial)
      // two-state: a stop was asked for, or not yet. It is a request to the actor, and `state`
      // says what the projection did, so the two cannot contradict each other.
      stopping <- AtomicRef.init(false)
      ended <- Fiber.Promise.init[ProjectionEnd, Any]

      // Only this function reports the end, and only its own fiber calls it, one time.
      report = (end: ActorEnd) =>
        for
          last <- state.get
          moment <- stage
          conclusion = last.conclude(end)
          _ <- state.set(last.stopped(conclusion))
          _ <- record(ProjectionStep.Ended(conclusion, moment))
          _ <- (conclusion, moment) match
            // A failure of the first catch-up belongs to the start hook. A later one must reach
            // the host before the end, also when the host drains already. The same holds for a
            // first one whose hook left because the host stops.
            case (Conclusion.Failed(error), Stage.Startup) =>
              answer(StartupEnd.Failed(error)).map(if _ then () else isolated(onFailure(error)))
            case (Conclusion.Failed(error), Stage.Working) => isolated(onFailure(error))
            case _ => Kyo.unit
          _ <- ended.completeDiscard(Result.succeed(conclusion.reason))
        yield ()

      handle = (timers: ActorTimers[Unit, Tick], tick: Tick) =>
        def failed(current: ProjectionState, error: EventStoreError): Next[Unit] < Sync =
          stage.map { moment =>
            val (next, recovery, step) = current.failed(error, moment, options)
            state.set(next).andThen(record(step)).andThen {
              recovery match
                case Recovery.Stop => Next.Stop
                case Recovery.Retry(delay) =>
                  timers.startSingle((), delay, Tick.Poll).andThen(Next.Continue(()))
            }
          }

        def pass(current: ProjectionState): Next[Unit] < Async =
          stopping.get.map(stop => if stop then true else hostStopping()).map { stop =>
            if stop then Next.Stop
            else
              Abort.run[EventStoreError](Async.defer(runner.catchUpOnce)).map {
                case Result.Failure(error) => failed(current, error)
                case Result.Panic(_) =>
                  failed(current, EventStoreError.StorageError("projection handler failed"))
                case Result.Success(batch) =>
                  val (next, step) = current.batch(batch)
                  state.set(next).andThen(record(step)).andThen(stage).map { moment =>
                    val drain = moment == Stage.Startup || options.mode == CatchUpMode.DrainAll
                    if drain && batch.eventsProcessed == runner.batchSize.toInt then pass(next)
                    else
                      timers
                        .startSingle((), options.poll, Tick.Poll)
                        .andThen(answer(StartupEnd.CaughtUp))
                        .andThen(Next.Continue(()))
                  }
              }
          }

        state.get.map { current =>
          (tick, current.activity) match
            case (Tick.Wake, Activity.BackingOff(_)) => Next.Continue(())
            case _ => timers.cancel(()).andThen(pass(current))
        }

      // No scope owns the reporter, and no handle to it leaves this block, so nobody can interrupt
      // it. It ends when the actor ends. The actor gets its first message after this block, so an
      // actor without a reporter has done nothing.
      actor <- Scope.acquireRelease(
        Actors
          .startTimed[Unit, Tick, Unit]((), MailboxPolicy.Bounded(capacity))((timers, _, tick) =>
            handle(timers, tick)
          )
          .ensureMap(actor => Fiber.initUnscoped(actor.join.map(report)).map(_ => actor))
      )(actor => actor.cancel.andThen(ended.uninterruptible.map(_.get)))
      _ <- actor.ref.trySend(Tick.Start)
    yield new RunningProjection:
      // The actor decides what a wake means when it reads it. Before that, a retry can run, and
      // its state still says that it waits.
      def wake = actor.ref.trySend(Tick.Wake).unit
      def status = state.get.map(_.status)
      // A waiter that is interrupted must not complete the shared promise.
      def join = ended.uninterruptible.map(_.get)
      override private[eventing] def stopAsked = stopping.get
      def stop = stopping.set(true).andThen(actor.close).andThen(join)
    end for
  end launch
end ProjectionActor
