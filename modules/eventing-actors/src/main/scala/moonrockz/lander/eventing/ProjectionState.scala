package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.actors.ActorEnd

/** What a projection does now. After `Failing` the only next case is `Stopped`. */
private[eventing] enum Activity:
  case Running
  case BackingOff(attempt: AttemptCount)
  case Failing(error: EventStoreError)
  case Stopped(reason: ProjectionEnd)

/** Before the first catch-up that a start hook waits for has ended, or after it. */
private[eventing] enum Stage:
  case Startup, Working

/** How the wait of a start hook ended. The first one counts, so a failure of the first catch-up
  * goes to the hook or to the host, and never to nobody.
  */
private[eventing] enum StartupEnd:
  case CaughtUp
  case Failed(error: EventStoreError)

  /** The host stops, so the hook does not wait any more. */
  case LeftToHost

/** The one reason that a projection ended. A failure keeps its full error. */
private[eventing] enum Conclusion:
  case Graceful, Cancelled
  case Failed(error: EventStoreError)

  def reason: ProjectionEnd = this match
    case Graceful => ProjectionEnd.Graceful
    case Cancelled => ProjectionEnd.Cancelled
    case Failed(error) => ProjectionEnd.Failed(StoreErrorKind.classify(error))

/** One thing that happened, with the full error. Telemetry and the hosted log both come from it. */
private[eventing] enum ProjectionStep:
  case Processed(count: EventCount, last: Maybe[GlobalPosition])
  case Failed(error: EventStoreError, attempt: AttemptCount, recovery: Recovery)
  case Ended(conclusion: Conclusion, stage: Stage)

  def telemetry(name: ProjectionName): Telemetry = this match
    case Processed(count, last) => Telemetry.BatchProcessed(name, count, last)
    case Failed(error, attempt, _) =>
      Telemetry.BatchFailed(name, StoreErrorKind.classify(error), attempt)
    case Ended(conclusion, _) => Telemetry.ProjectionStopped(name, conclusion.reason)

/** The number of events since the start: zero or more. It stays at its largest value. */
private[eventing] opaque type ProcessedCount = Long
private[eventing] object ProcessedCount:
  val zero: ProcessedCount = 0L
  extension (n: ProcessedCount)
    def value: Long = n
    def add(count: EventCount): ProcessedCount =
      if n > Long.MaxValue - count.value then Long.MaxValue else n + count.value

final private[eventing] case class ProjectionState(
    last: Maybe[GlobalPosition],
    processed: ProcessedCount,
    activity: Activity
):
  def batch(summary: CatchUpSummary): (ProjectionState, ProjectionStep) =
    val count = EventCount.of(summary.eventsProcessed).getOrElse(EventCount.zero)
    val next =
      ProjectionState(summary.lastPosition.orElse(last), processed.add(count), Activity.Running)
    (next, ProjectionStep.Processed(count, next.last))

  def failed(
      error: EventStoreError,
      stage: Stage,
      options: ProjectionOptions
  ): (ProjectionState, Recovery, ProjectionStep) =
    val attempt = activity match
      case Activity.BackingOff(previous) => previous.next
      case _ => AttemptCount.first
    val immediate = stage == Stage.Startup ||
      (StoreErrorKind.classify(error) == StoreErrorKind.CodecError &&
        options.codec == CodecFailurePolicy.StopImmediately)
    val recovery = if immediate then Recovery.Stop else options.failure.decide(attempt)
    val now = recovery match
      case Recovery.Stop => Activity.Failing(error)
      case Recovery.Retry(_) => Activity.BackingOff(attempt)
    (copy(activity = now), recovery, ProjectionStep.Failed(error, attempt, recovery))
  end failed

  /** A terminal failure keeps its reason, also when its actor was cancelled or closed after it. */
  def conclude(end: ActorEnd): Conclusion = (activity, end) match
    case (Activity.Failing(error), _) => Conclusion.Failed(error)
    case (_, ActorEnd.Completed | ActorEnd.MailboxClosed) => Conclusion.Graceful
    case (_, ActorEnd.Cancelled) => Conclusion.Cancelled
    // A defect of the program is not a normal end. Its text can hold a secret.
    case (_, ActorEnd.Failed(_)) =>
      Conclusion.Failed(EventStoreError.StorageError("projection failed"))

  def stopped(conclusion: Conclusion): ProjectionState =
    copy(activity = Activity.Stopped(conclusion.reason))

  def status: ProjectionStatus =
    val phase = activity match
      case Activity.Running => ProjectionPhase.Running
      case Activity.BackingOff(attempt) => ProjectionPhase.BackingOff(attempt)
      // The decision is final, and its report follows.
      case Activity.Failing(error) => ProjectionPhase.Stopped(Conclusion.Failed(error).reason)
      case Activity.Stopped(reason) => ProjectionPhase.Stopped(reason)
    ProjectionStatus(phase, last, processed.value)
end ProjectionState

private[eventing] object ProjectionState:
  val initial: ProjectionState = ProjectionState(Absent, ProcessedCount.zero, Activity.Running)
