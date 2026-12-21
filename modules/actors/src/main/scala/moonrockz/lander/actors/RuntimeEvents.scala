package moonrockz.lander.actors

import kyo.*

enum Undelivered:
  case Full, Closed, Discarded

enum ActorEvent:
  case Started(address: ActorAddress)
  case Ended(address: ActorAddress, end: ActorEnd)
  case Undelivered(address: ActorAddress, reason: moonrockz.lander.actors.Undelivered)

enum EventError:
  case Closed

trait EventSubscription:
  /** Wait for the next event or fail when the subscription closes. */
  def take: ActorEvent < (Async & Abort[EventError])

  /** Read one available event without waiting. */
  def poll: Maybe[ActorEvent] < Sync

  /** Count deliveries that overflowed this subscription alone. */
  def dropped: Long < Sync

  /** Detach immediately and stop waiting readers. */
  def unsubscribe: Unit < Sync

trait RuntimeEvents:
  /** Use this factory to explicitly share observations across actor scopes. */
  def runtime: ActorRuntime

  /** Attach a bounded read-only queue until unsubscribe or subscriber scope exit. */
  def subscribe(
      capacity: MailboxCapacity = MailboxCapacity.default
  ): EventSubscription < (Scope & Sync & Abort[EventError])

  /** Snapshot the number of attached queues. */
  def subscriberCount: Int < Sync

  /** End all subscriptions and prevent new ones. */
  def close: Unit < Sync

/** Only mailbox transitions can publish. Subscribers never run user code on this path. */
final private[actors] class EventHub extends RuntimeEvents:
  private var closed = false
  private var subscribers = Set.empty[Subscriber]
  val runtime: ActorRuntime = new ActorRuntime:
    def start[S, M](initial: S, mailbox: MailboxPolicy, onStop: () => Unit < Sync)(
        handle: (S, M) => Next[S] < (Async & Abort[Throwable])
    ) = Actors.spawn(initial, mailbox, onStop, Some(EventHub.this))(_ => handle)

  final private class Subscriber(capacity: MailboxCapacity, queue: Channel[ActorEvent])
      extends EventSubscription:
    private var lost = 0L
    def offer(event: ActorEvent)(using AllowUnsafe): Unit =
      if queue.unsafe
          .size()
          .exists(_ >= capacity.value) || !queue.unsafe.offer(event).contains(true)
      then lost += 1
    def stop()(using AllowUnsafe): Unit =
      val _ = queue.unsafe.close()
    def dropped = Sync.defer(EventHub.this.synchronized(lost))
    def take =
      Abort.run[Closed](queue.take).map(r => Abort.get(r.mapFailure(_ => EventError.Closed)))
    def poll = Abort.run[Closed](queue.poll).map(_.getOrElse(Absent))
    def unsubscribe = Sync.Unsafe.defer {
      EventHub.this.synchronized {
        subscribers -= this
        stop()
      }
    }
  end Subscriber

  def subscriberCount = Sync.defer(synchronized(subscribers.size))

  def subscribe(capacity: MailboxCapacity) =
    Scope.acquireRelease(
      Channel.initUnscoped[ActorEvent](Int.MaxValue).map { queue =>
        val sub = new Subscriber(capacity, queue)
        Sync.defer {
          synchronized {
            if closed then Abort.fail(EventError.Closed)
            else
              subscribers += sub
              sub
          }
        }
      }
    )(_.unsubscribe)

  def close = Sync.Unsafe.defer {
    synchronized {
      closed = true
      subscribers.foreach(_.stop())
      subscribers = Set.empty
    }
  }

  def publish(event: ActorEvent)(using AllowUnsafe): Unit = synchronized {
    subscribers.foreach(_.offer(event))
  }
end EventHub
