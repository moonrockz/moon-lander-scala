package moonrockz.lander.actors

import java.util.concurrent.atomic.AtomicLong

/** Typed error for scoped `Topic[M]` operations. */
enum TopicError derives CanEqual:
  case TopicClosed
  case ScopeClosed

/** Process-unique monotonic identifier for one topic subscription or scope exit hook. */
private[actors] opaque type SubscriptionId = Long

private[actors] object SubscriptionId:
  private val counter = new AtomicLong(0L)

  given CanEqual[SubscriptionId, SubscriptionId] = CanEqual.derived

  def next(): SubscriptionId = counter.incrementAndGet()

/** Lock-free link state coordinating `ActorScope.subscribe` against concurrent `ActorScope.close`.
  * `Pending -> Attached` executes atomically under `Topic`'s lock alongside entry insertion so an
  * exit hook observing `Attached` is always serialized after insertion.
  */
private[actors] enum SubLink derives CanEqual:
  case Pending, Attached, Cancelled

/** Immutable entry held inside `TopicState.Open`. */
final private[actors] case class TopicEntry[+Target](
    id: SubscriptionId,
    target: Target,
    detachScopeHook: () => Unit
)

/** Single authoritative state machine for `Topic[M]`. A closed topic holds no entries. */
private[actors] enum TopicState[Target]:
  case Open(entries: Vector[TopicEntry[Target]])
  case Closed[Target]() extends TopicState[Target]

  def count: ActorCount = this match
    case Open(entries) => ActorCount.sizeOf(entries)
    case Closed() => ActorCount.zero

  def attach(entry: TopicEntry[Target]): Either[TopicError, TopicState[Target]] = this match
    case Open(entries) => Right(Open(entries :+ entry))
    case Closed() => Left(TopicError.TopicClosed)

  def remove(id: SubscriptionId): (TopicState[Target], Option[() => Unit]) = this match
    case Open(entries) =>
      val idx = entries.indexWhere(_.id == id)
      if idx < 0 then (this, None)
      else
        val removed = entries(idx)
        (Open(entries.patch(idx, Nil, 1)), Some(removed.detachScopeHook))
    case Closed() => (this, None)

  def snapshot: Either[TopicError, Vector[TopicEntry[Target]]] = this match
    case Open(entries) => Right(entries)
    case Closed() => Left(TopicError.TopicClosed)

  def close: (TopicState[Target], Vector[() => Unit]) = this match
    case Open(entries) => (Closed(), entries.map(_.detachScopeHook))
    case Closed() => (this, Vector.empty)
end TopicState

private[actors] object TopicState:
  def empty[Target]: TopicState[Target] = Open(Vector.empty)
