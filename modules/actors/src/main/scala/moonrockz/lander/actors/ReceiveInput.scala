package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

private[actors] enum Read[M, A]:
  case First[M]() extends Read[M, M]
  case Poll[M]() extends Read[M, Maybe[M]]
  case Select[M, A](choose: M => Maybe[A] < (Sync & Abort[Throwable])) extends Read[M, A]

private[actors] enum Reading[+A]:
  case Value(value: A)
  case Closed, Waiting, Expired, Cancelled

/** One driver owns a cursor. Only time parked for input advances spent. */
abstract private[actors] class ReceiveInput[M]:
  private var elapsed = ParkedTime.zero
  final def spent: ParkedTime = elapsed
  final def charge(wait: Duration): Unit = elapsed = ParkedTime.add(elapsed, wait)
  def work[A](body: => A < Receive.Effects): Maybe[A] < Receive.Effects = body.map(Present(_))
  def read[A](request: Read[M, A], due: Option[WaitBudget]): Reading[A] < Receive.Effects

/** A monotonic instant, distinct from the amount of parked time in a program. */
private[actors] opaque type ReadDeadline = Duration
private[actors] object ReadDeadline:
  def after(start: Duration, remaining: WaitRemaining): ReadDeadline =
    start + WaitRemaining.duration(remaining)
  extension (at: ReadDeadline)
    def remaining(now: Duration): Duration = at.minusOrZero(now)
    def reached(now: Duration): Boolean = now >= at

/** An absolute position on the script clock. Only the remaining interval can advance time. */
private[actors] opaque type ScriptDeadline = Duration
private[actors] object ScriptDeadline:
  def after(clock: ActorTestClock, limit: TimeLimit): ScriptDeadline =
    clock.instant + limit.toKyoDuration
  given Ordering[ScriptDeadline] = Ordering.by[ScriptDeadline, Long](_.toNanos)
  extension (due: ScriptDeadline)
    def remaining(clock: ActorTestClock): Duration = due.minusOrZero(clock.instant)

private[actors] opaque type ParkedTime = Duration
private[actors] object ParkedTime:
  val zero: ParkedTime = Duration.Zero
  def add(spent: ParkedTime, wait: Duration): ParkedTime = spent + wait

private[actors] opaque type WaitBudget = Duration
private[actors] object WaitBudget:
  def after(spent: ParkedTime, limit: TimeLimit): WaitBudget =
    spent + limit.toKyoDuration
  extension (due: WaitBudget)
    def noLaterThan(other: WaitBudget): Boolean = due <= other
    def remaining(spent: ParkedTime): Duration = due.minusOrZero(spent)

private[actors] opaque type WaitRemaining = Duration
private[actors] object WaitRemaining:
  def until(due: WaitBudget, spent: ParkedTime): Option[WaitRemaining] =
    Option.when(due > spent)(due.minusOrZero(spent))
  extension (left: WaitRemaining) def duration: Duration = left

final private[actors] case class ReadWindow(
    started: Duration,
    left: WaitRemaining,
    alarm: Option[Alarm]
):
  val deadline: ReadDeadline = ReadDeadline.after(started, left)
