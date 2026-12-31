package moonrockz.lander.actors

import kyo.Duration
import moonrockz.lander.core.TimeLimit
import scala.collection.immutable.TreeMap

/** All transitions return a new clock position and pending registrations together. */
final private[actors] class Timeline[A <: AnyRef] private (
    val now: Duration,
    entries: TreeMap[Duration, Vector[A]],
    deadlines: Map[A, Duration]
):
  def this() =
    this(Duration.Zero, TreeMap.empty(using Ordering.by[Duration, Long](_.toNanos)), Map.empty)
  def pending = ActorCount.sizeOf(deadlines)
  def add(delay: TimeLimit, alarm: A): Timeline[A] =
    addAfter(delay.toKyoDuration, alarm)
  def addAfter(delay: Duration, alarm: A): Timeline[A] =
    val due = now + delay
    new Timeline(
      now,
      entries.updated(due, entries.getOrElse(due, Vector.empty) :+ alarm),
      deadlines.updated(alarm, due)
    )
  def remove(alarm: A): Timeline[A] =
    deadlines.get(alarm) match
      case None => this
      case Some(due) =>
        val left = entries(due).filterNot(_ eq alarm)
        val updated = if left.isEmpty then entries.removed(due) else entries.updated(due, left)
        new Timeline(now, updated, deadlines.removed(alarm))

  /** Commit time and retain the head until its owner acknowledges or cancels it. If the advancing
    * fiber is interrupted, the next turn can resume this handshake.
    */
  def step(target: Duration): (Timeline[A], Option[A]) =
    entries.headOption match
      case Some((due, batch)) if due <= target =>
        (new Timeline(due, entries, deadlines), Some(batch.head))
      case _ => (new Timeline(target.max(now), entries, deadlines), None)
end Timeline
