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

final case class CleanupTimedOut(limit: TimeLimit)
    extends Exception(s"Actor cleanup exceeded $limit")

enum ActorCleanup:
  case None
  case Within(limit: TimeLimit, run: () => Unit < (Async & Abort[Throwable]))

object ActorCleanup:
  val defaultLimit: TimeLimit =
    TimeLimit.ofSeconds(5).getOrElse(sys.error("invalid default cleanup limit"))
