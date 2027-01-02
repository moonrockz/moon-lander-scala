package moonrockz.lander.eventing

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.eventing.*
import moonrockz.lander.actors.ActorEnd
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

class ProjectionStateLaws extends PropertyTest[Any]:
  private val offline = EventStoreError.StorageError("s3cret")
  private val unknown =
    EventStoreError.CodecError(CodecError.UnknownEventType(must(EventType.parse("placed"))))
  private val backoff = BackoffPolicy.fixed(must(TimeLimit.ofMillis(10)))
  private val forever = ProjectionOptions(failure = FailurePolicy.RetryForever(backoff))
  private val defect = ActorEnd.Failed(IllegalStateException("s3cret"))
  private val ends =
    Vector(ActorEnd.Completed, ActorEnd.MailboxClosed, ActorEnd.Cancelled, defect)
  private val initial = ProjectionState.initial

  private def failures(n: Int) = Vector.iterate(initial, n + 1)(
    _.failed(offline, Stage.Working, forever)._1
  )

  "@j217.project R673 attempts count up and a batch sets them back" - forAll(Gen.int) { seed =>
    val n = (seed & Int.MaxValue) % 20 + 1
    val states = failures(n).tail
    assert(states.map(_.activity).zipWithIndex.forall {
      case (Activity.BackingOff(attempt), i) => attempt.value == i + 1
      case _ => false
    })
    val (after, _) = states.last.batch(CatchUpSummary(n, Absent))
    assert(after.status == ProjectionStatus(ProjectionPhase.Running, Absent, n.toLong))
    assert(
      after.failed(offline, Stage.Working, forever)._1.activity ==
        Activity.BackingOff(AttemptCount.first)
    )
  }

  "@j217.project R673 an empty batch keeps the last position" - forAll(Gen.int) { seed =>
    val position = Present(must(GlobalPosition.parse((seed & Int.MaxValue).max(1))))
    val (one, _) = initial.batch(CatchUpSummary(1, position))
    val (two, step) = one.batch(CatchUpSummary(0, Absent))
    assert(two.last == position && two.processed.value == 1)
    assert(step == ProjectionStep.Processed(EventCount.zero, position))
  }

  "@j217.project R673 a terminal failure is the reason of every end" in {
    val limited = forever.copy(
      failure = FailurePolicy.StopAfter(must(FailureLimit.of(1)), backoff)
    )
    val cases = Vector(
      initial.failed(offline, Stage.Working, limited),
      initial.failed(offline, Stage.Startup, forever),
      initial.failed(unknown, Stage.Working, forever)
    )
    for (state, recovery, _) <- cases do
      assert(recovery == Recovery.Stop)
      val reasons = ends.map(state.conclude(_).reason)
      assert(reasons.distinct.size == 1)
      assert(state.status.phase == ProjectionPhase.Stopped(reasons.head))
      assert(reasons.head match
        case ProjectionEnd.Failed(_) => true
        case _ => false)
    val follows = forever.copy(codec = CodecFailurePolicy.FollowFailurePolicy)
    assert(
      initial.failed(unknown, Stage.Working, follows)._2 == Recovery.Retry(
        must(TimeLimit.ofMillis(10))
      )
    )
  }

  "@j217.project R673 an end without a failure is graceful, cancelled or a defect" in {
    val reasons = Vector(
      ProjectionEnd.Graceful,
      ProjectionEnd.Graceful,
      ProjectionEnd.Cancelled,
      ProjectionEnd.Failed(StoreErrorKind.StorageError)
    )
    for state <- failures(2) do
      assert(ends.map(state.conclude(_).reason) == reasons)
      assert(!ends.map(state.conclude).toString.contains("s3cret"))
  }
end ProjectionStateLaws
