package moonrockz.lander.actors

import java.util.concurrent.atomic.AtomicReference
import kyo.*

/** Handle to one scoped subscription on a `Topic[M]`. Calling `unsubscribe` ends the subscription
  * idempotently; exiting its owner `ActorScope` also ends it automatically.
  */
trait TopicSubscription:
  def unsubscribe: Unit < Sync

/** Typed in-process pub/sub topic delivering ordered snapshots to subscribed `Destination[M]`
  * values. `publish` waits for admission (not processing), prunes closed destinations, and rejects
  * operations after `close` with `TopicError.TopicClosed`.
  */
final class Topic[M] private ():
  private var state: TopicState[Destination[M]] = TopicState.empty

  /** Current number of live subscriptions on this topic. */
  def subscriberCount: ActorCount < Sync = Sync.defer(synchronized(state.count))

  /** Atomically transition `SubLink` `Pending -> Attached` and insert `entry` under `Topic`'s lock
    * so concurrent `ActorScope.close` can never leave an orphan subscription. Never invokes
    * `ActorScope` callbacks while holding `Topic`'s lock.
    */
  private[actors] def attach(
      id: SubscriptionId,
      link: AtomicReference[SubLink],
      destination: Destination[M],
      detachScopeHook: () => Unit
  ): Either[TopicError, TopicSubscription] < Sync =
    Sync.defer {
      synchronized {
        state match
          case TopicState.Closed() =>
            Left(TopicError.TopicClosed)
          case TopicState.Open(_) =>
            if link.compareAndSet(SubLink.Pending, SubLink.Attached) then
              state.attach(TopicEntry(id, destination, detachScopeHook)) match
                case Right(next) =>
                  state = next
                  Right(new TopicSubscription:
                    def unsubscribe: Unit < Sync = remove(id))
                case Left(err) => Left(err)
            else Left(TopicError.ScopeClosed)
      }
    }

  private[actors] def remove(id: SubscriptionId): Unit < Sync =
    Sync.defer {
      val hookOpt = synchronized {
        val (next, hook) = state.remove(id)
        state = next
        hook
      }
      hookOpt.foreach(detach => detach())
    }

  private[actors] def removeDetached(id: SubscriptionId): Unit < Sync =
    Sync.defer {
      synchronized {
        val (next, _) = state.remove(id)
        state = next
      }
    }

  /** Deliver `event` in subscription order to the snapshot of current subscribers, waiting only for
    * admission and pruning closed destinations automatically.
    */
  def publish(event: M): Unit < (Async & Abort[TopicError | Throwable]) =
    Sync
      .defer(synchronized(state.snapshot))
      .map {
        case Left(err) => Abort.fail(err)
        case Right(snapshot) =>
          def deliver(
              remaining: List[TopicEntry[Destination[M]]]
          ): Unit < (Async & Abort[TopicError | Throwable]) =
            remaining match
              case Nil => ()
              case entry :: rest =>
                Abort.run[ActorError | Throwable](entry.target.send(event)).map {
                  case Result.Success(()) =>
                    deliver(rest)
                  case Result.Failure(ActorError.Closed | ActorError.DestinationClosed) =>
                    remove(entry.id).andThen(deliver(rest))
                  case Result.Failure(ActorError.Failed(cause)) =>
                    Abort.fail(cause)
                  case Result.Failure(ActorError.TimedOut(limit)) =>
                    Abort.fail(new IllegalStateException(s"Destination timed out after $limit"))
                  case Result.Failure(other: Throwable) =>
                    Abort.fail(other)
                  case Result.Panic(err) =>
                    throw err
                }
          deliver(snapshot.toList)
      }

  /** Close this topic, detaching all subscriptions and rejecting future calls with `TopicClosed`.
    */
  def close: Unit < Sync =
    Sync.defer {
      val hooks = synchronized {
        val (next, detached) = state.close
        state = next
        detached
      }
      hooks.foreach(detach => detach())
    }
end Topic

object Topic:
  /** Create a new open typed pub/sub topic. */
  def create[M]: Topic[M] < Sync = Sync.defer(new Topic[M]())
