package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

/** A single consumer's view. Only the owning program may read. Timer keys may be shared. */
trait ActorInbox[M, K]:
  def timers: ActorTimers[K, M]
  def queuedCount: ActorCount < Sync
  def receive: Maybe[M] < Async
  def within(limit: TimeLimit): Delivery[M] < Async
  def select(
      matches: M => Boolean < (Sync & Abort[Throwable])
  ): Maybe[M] < (Async & Abort[Throwable])

enum Delivery[+M]:
  case Message(value: M)
  case Closed
  case TimedOut(limit: TimeLimit) extends Delivery[Nothing]

/** Actor cleanup exceeded its time limit, preserving any primary actor failure. Keeps the
  * one-argument `new CleanupTimedOut(limit)`, `CleanupTimedOut(limit)`, `.copy(...)`, and
  * `case CleanupTimedOut(limit)` extractor source-compatible.
  */
final class CleanupTimedOut private (
    val limit: TimeLimit,
    val primary: Option[Throwable]
) extends Exception(
      primary.fold(s"Actor cleanup exceeded $limit")(p =>
        s"Actor cleanup exceeded $limit after ${p.getMessage}"
      ),
      primary.orNull
    ) derives CanEqual:
  def this(limit: TimeLimit) = this(limit, None)

  def copy(
      limit: TimeLimit = this.limit,
      primary: Option[Throwable] = this.primary
  ): CleanupTimedOut = new CleanupTimedOut(limit, primary)

  override def equals(other: Any): Boolean = other match
    case that: CleanupTimedOut => this.limit == that.limit && this.primary == that.primary
    case _ => false

  override def hashCode(): Int = 31 * limit.hashCode + primary.hashCode

  override def toString: String =
    primary.fold(s"CleanupTimedOut($limit)")(p => s"CleanupTimedOut($limit, $p)")
end CleanupTimedOut

object CleanupTimedOut:
  def apply(limit: TimeLimit, primary: Option[Throwable] = None): CleanupTimedOut =
    new CleanupTimedOut(limit, primary)

  def unapply(error: CleanupTimedOut): Some[TimeLimit] = Some(error.limit)

/** Internal sentinel used only by runtime cleanup deadline timers so an application cleanup hook
  * throwing `CleanupTimedOut` is classified as a cleanup failure rather than owner budget expiry.
  */
private[actors] case object CleanupBudgetExpired
    extends Exception("Internal cleanup budget expired")

/** Actor cleanup threw an error, preserving any primary actor failure. */
final case class CleanupFailed(
    cleanup: Throwable,
    primary: Option[Throwable] = None
) extends Exception(
      primary.fold(s"Actor cleanup failed: ${cleanup.getMessage}")(p =>
        s"Actor cleanup failed (${cleanup.getMessage}) after ${p.getMessage}"
      ),
      primary.getOrElse(cleanup)
    ) derives CanEqual

enum ActorCleanup:
  case None
  case Within(limit: TimeLimit, run: () => Unit < (Async & Abort[Throwable]))

object ActorCleanup:
  val defaultLimit: TimeLimit =
    TimeLimit.ofSeconds(5).getOrElse(sys.error("invalid default cleanup limit"))
