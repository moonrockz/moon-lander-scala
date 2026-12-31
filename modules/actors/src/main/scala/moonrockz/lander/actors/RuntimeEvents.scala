package moonrockz.lander.actors

import kyo.{Admission as _, *}
import scala.util.control.NonFatal

enum Undelivered:
  case Full, Closed, Discarded

enum ActorEvent:
  case Started(address: ActorAddress)
  case Ended(address: ActorAddress, end: ActorEnd)
  case Undelivered(
      address: ActorAddress,
      reason: moonrockz.lander.actors.Undelivered,
      payload: Option[IonValue] = None
  )

enum EventError:
  case Closed

/** An actor's non-reporting ingress. Only a runtime can use it. */
trait EventTarget:
  private[actors] def offer(event: ActorEvent)(using AllowUnsafe): Admission

/** Scope-owned control of one delivery destination. */
trait EventRegistration:
  /** Count deliveries that overflowed this subscription alone. */
  def dropped: Long < Sync

  /** Detach immediately. Borrowed actors retain their own lifetime. */
  def unsubscribe: Unit < Sync

trait EventSubscription extends EventRegistration:
  /** Wait for the next event or fail when the subscription closes. */
  def take: ActorEvent < (Async & Abort[EventError])

  /** Read one available event without waiting. */
  def poll: Maybe[ActorEvent] < Sync

trait RuntimeEvents:
  /** Use this factory to explicitly share observations across actor scopes. */
  def runtime: ActorRuntime & ReceiveRuntime & ScopeRuntime

  /** Attach a bounded read-only queue until unsubscribe or subscriber scope exit. */
  def subscribe(
      capacity: MailboxCapacity = MailboxCapacity.default
  ): EventSubscription < (Scope & Sync & Abort[EventError])

  /** Observe through a typed actor destination without waiting for its handler. */
  def subscribe(target: EventTarget): EventRegistration < (Scope & Sync & Abort[EventError])

  /** Count attached queues and actor destinations. */
  def subscriberCount: Int < Sync

  /** Detach every subscription and reject further registrations. */
  def close: Unit < Sync
end RuntimeEvents

/** Order publications on this channel. Quiet offers take only a destination mailbox lock. */
final private[actors] class EventHub extends RuntimeEvents:
  private var registry: Subscriptions[Registration] = Subscriptions.Open(Vector.empty)
  val runtime: ActorRuntime & ReceiveRuntime & ScopeRuntime = new LocalRuntime:
    def observation = Some(EventHub.this)

  abstract private class Registration extends EventRegistration:
    private var lost = 0L
    def dropped = Sync.defer(EventHub.this.synchronized(lost))
    def offer(event: ActorEvent)(using AllowUnsafe): Admission
    def stop()(using AllowUnsafe): Unit = ()
    def detach()(using AllowUnsafe): Unit =
      if registry.snapshot.contains(this) then
        registry = registry.detach(this)
        stop()
    def unsubscribe = Sync.Unsafe.defer(EventHub.this.synchronized(detach()))
    def deliver(event: ActorEvent)(using AllowUnsafe): Unit =
      val result =
        try offer(event)
        catch case NonFatal(_) => Admission.Closed
      result match
        case Admission.Full => lost += 1
        case Admission.Closed => detach()
        case Admission.Accepted => ()
  end Registration

  final private class Reader(capacity: MailboxCapacity, queue: Channel[ActorEvent])
      extends Registration
      with EventSubscription:
    def offer(event: ActorEvent)(using AllowUnsafe): Admission =
      if queue.unsafe.size().exists(_ >= capacity.value) then Admission.Full
      else if queue.unsafe.offer(event).contains(true) then Admission.Accepted
      else Admission.Closed
    override def stop()(using AllowUnsafe): Unit =
      val _ = queue.unsafe.close()
    def take =
      Abort.run[Closed](queue.take).map(r => Abort.get(r.mapFailure(_ => EventError.Closed)))
    def poll = Abort.run[Closed](queue.poll).map(_.getOrElse(Absent))

  def subscriberCount = Sync.defer(synchronized(registry.snapshot.size))

  private def attach[A <: Registration](
      make: AllowUnsafe ?=> A
  ): A < (Scope & Sync & Abort[EventError]) =
    Scope.acquireRelease(Sync.Unsafe.defer {
      synchronized {
        lazy val sub = make
        registry.attach(sub) match
          case Left(error) => Abort.fail(error)
          case Right(next) =>
            registry = next
            sub
      }
    })(_.unsubscribe)

  def subscribe(capacity: MailboxCapacity) =
    attach(new Reader(capacity, Channel.Unsafe.init[ActorEvent](Int.MaxValue).safe))

  def subscribe(target: EventTarget) =
    attach(new Registration:
      def offer(event: ActorEvent)(using AllowUnsafe) = target.offer(event))

  def close = Sync.Unsafe.defer {
    synchronized {
      val previous = registry.snapshot
      registry = Subscriptions.Closed
      previous.foreach(_.stop())
    }
  }

  def publish(event: => ActorEvent)(using AllowUnsafe): Unit = synchronized {
    val targets = registry.snapshot
    if targets.nonEmpty then
      val value = event
      targets.foreach(_.deliver(value))
  }
end EventHub
