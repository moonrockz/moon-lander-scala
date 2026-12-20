package moonrockz.lander.actors

import kyo.{Admission as _, *}
import scala.collection.immutable.Queue

/** Short synchronized transitions protect the FIFO, wait registrations and shutdown together.
  * Promise notifications are internal scheduler signals. User handlers run outside the lock.
  */
final private class Mailbox[M](
    policy: MailboxPolicy,
    ended: Fiber.Promise[ActorEnd, Any],
    hub: Option[EventHub]
) extends ActorRef[M]:
  val address = new ActorAddress

  private trait Request:
    def abandoned(using AllowUnsafe): Boolean
    def reject(reason: ActorError)(using AllowUnsafe): Unit

  final private class Port[A](val answer: Fiber.Promise[Result[ActorError, A], Any])
      extends Reply[A]
      with Request:
    def send(value: A) = answer.complete(Result.succeed(Result.succeed(value))).map {
      case true => ReplyOutcome.Delivered
      case false => ReplyOutcome.Expired
    }
    def abandoned(using AllowUnsafe) = answer.unsafe.poll().isDefined
    def reject(reason: ActorError)(using AllowUnsafe) =
      answer.unsafe.completeDiscard(Result.succeed(Result.fail(reason)))

  // A generation stays cancellable while a fired tick remains in the FIFO.
  final private class Generation(val remove: Generation => Unit):
    var stale = false
    var queued = 0
    var task = Option.empty[Fiber[Boolean, Any]]
    def retireIfDone(): Unit =
      if queued == 0 && task.isEmpty then remove(this)
    def invalidate()(using AllowUnsafe): Unit =
      stale = true
      task.foreach { f =>
        val _ = f.unsafe.interrupt()
      }
      task = None

  final private case class Entry(
      message: M,
      request: Option[Request],
      timer: Option[Generation] = None,
      marker: Option[AdmissionMarker] = None
  )
  private var stopTimers: AllowUnsafe ?=> Unit = ()
  def timers[K]: ActorTimers[K, M] = new ActorTimers[K, M]:
    private var table = Map.empty[K, Generation]
    private def replace(key: K)(using AllowUnsafe): Unit =
      table.get(key).foreach { old =>
        table -= key
        old.invalidate()
        if old.queued > 0 then
          queue = queue.filterNot(_.timer.contains(old))
          size -= old.queued
          wakeProducers()
      }
    def cancel(key: K) = atomic(replace(key))
    def startRepeated(key: K, schedule: ActorSchedule, message: M) = Sync.defer {
      val generation = new Generation(g => if table.get(key).contains(g) then table -= key)
      Scheduled.prepare(schedule)(_ => admit(Entry(message, None, Some(generation)))).map { run =>
        Fiber.Promise.init[Unit, Any].map { ready =>
          // Installing ownership must run inside ensureMap itself. Returning a deferred
          // registration here would allow interruption to strand a task on ready.
          Sync.Unsafe.defer {
            Fiber.initUnscoped(ready.get.andThen(run())).ensureMap { task =>
              Mailbox.this.synchronized {
                try
                  if phase != Phase.Open then
                    val _ = task.unsafe.interrupt()
                  else
                    replace(key)
                    generation.task = Some(task)
                    table = table.updated(key, generation)
                    stopTimers =
                      table.valuesIterator.foreach(_.invalidate())
                      table = Map.empty
                    task.unsafe.onComplete { _ =>
                      Mailbox.this.synchronized {
                        generation.task = None
                        generation.retireIfDone()
                      }
                    }
                    ready.unsafe.completeUnitDiscard()
                catch
                  case scala.util.control.NonFatal(error) =>
                    val _ = task.unsafe.interrupt()
                    throw error
              }
            }
          }
        }
      }
    }

  private enum Phase:
    case Open, Sealed, Closed, Cancelling, Finishing
    case Ended(outcome: ActorEnd)

  private type Wake = Fiber.Promise[Unit, Any]
  private var phase = Phase.Open
  private var queue = Queue.empty[Entry]
  private var size = 0
  private var requests = Set.empty[Request]
  private var consumer = Option.empty[Wake]
  private var producers = Set.empty[Wake]

  // Keep registration and notification in the same Sync step as the condition change.
  private def atomic[A](op: AllowUnsafe ?=> A): A < Sync =
    Sync.Unsafe.defer(synchronized(op))

  // A cancelled acquisition can reach scope release before the handle was published.
  private var announced = false
  def started: Unit < Sync = atomic {
    if phase == Phase.Open then
      hub.foreach(_.publish(ActorEvent.Started(address)))
      announced = true
  }
  private def missed(reason: Undelivered)(using AllowUnsafe): Unit =
    hub.foreach(_.publish(ActorEvent.Undelivered(address, reason)))
  private def discardQueue()(using AllowUnsafe): Unit =
    if hub.isDefined then queue.foreach(_ => missed(Undelivered.Discarded))
    queue = Queue.empty
    size = 0
    stopTimers

  def queuedCount = atomic(size)
  def waitingSenders = atomic(producers.size)
  def status: ActorStatus < Sync = atomic {
    phase match
      case Phase.Open => ActorStatus.Running
      case Phase.Ended(end) => ActorStatus.Ended(end)
      case _ => ActorStatus.Closing
  }
  def join: ActorEnd < Async = ended.uninterruptible.map(_.get)

  private def wakeConsumer()(using AllowUnsafe): Unit =
    consumer.foreach(_.unsafe.completeUnitDiscard())
    consumer = None

  private def wakeProducers()(using AllowUnsafe): Unit =
    producers.foreach(_.unsafe.completeUnitDiscard())
    producers = Set.empty

  private def offer(entry: Entry)(using AllowUnsafe): Admission =
    if entry.timer.exists(_.stale) || entry.request.exists(_.abandoned) then Admission.Closed
    else if phase != Phase.Open then
      missed(Undelivered.Closed)
      Admission.Closed
    else
      policy match
        case MailboxPolicy.Bounded(bound) if size >= bound.value => Admission.Full
        case _ =>
          queue = queue.enqueue(entry)
          size += 1
          entry.marker.foreach(_.record())
          entry.timer.foreach(_.queued += 1)
          entry.request.foreach(r => requests += r)
          wakeConsumer()
          Admission.Accepted

  def trySend(message: M) = atomic {
    val result = offer(Entry(message, None))
    if result == Admission.Full then missed(Undelivered.Full)
    result
  }
  def send(message: M) = admit(Entry(message, None))
  override private[actors] def sendFinal(message: M, marker: AdmissionMarker) =
    admit(Entry(message, None, marker = Some(marker)))

  private def admit(entry: Entry): Unit < (Async & Abort[ActorError]) =
    atomic(offer(entry)).map {
      case Admission.Accepted => ()
      case Admission.Closed => Abort.fail(ActorError.Closed)
      case Admission.Full =>
        Fiber.Promise.init[Unit, Any].map { gate =>
          Sync
            .ensure(atomic(producers -= gate)) {
              // Check again under the lock to avoid missing space freed before registration.
              atomic {
                offer(entry) match
                  case Admission.Full =>
                    producers += gate
                    Admission.Full
                  case result => result
              }.map {
                case Admission.Accepted => false
                case Admission.Closed => Abort.fail(ActorError.Closed)
                case Admission.Full => gate.get.andThen(true)
              }
            }
            .map(retry => if retry then admit(entry) else ())
        }
    }

  def take: Maybe[M] < Async =
    atomic {
      if queue.nonEmpty then
        val (entry, rest) = queue.dequeue
        queue = rest
        size -= 1
        entry.timer.foreach { g =>
          g.queued -= 1
          g.retireIfDone()
        }
        wakeProducers()
        Right(Present(entry.message))
      else if phase != Phase.Open then Right(Absent)
      else
        val gate = Fiber.Promise.Unsafe.init[Unit, Any]().safe
        consumer = Some(gate)
        Left(gate)
    }.map {
      case Right(message) => message
      case Left(gate) => gate.get.andThen(take)
    }

  def ask[A](build: Reply[A] => M, wait: WaitPolicy): A < (Async & Abort[ActorError]) =
    Fiber.Promise.init[Result[ActorError, A], Any].map { answer =>
      val port = new Port(answer)
      def request =
        Sync.defer(admit(Entry(build(port), Some(port)))).andThen(answer.get).map(r => Abort.get(r))
      // The caller owns abandonment even if the timeout child has yet to unwind.
      Sync.ensure(atomic {
        requests -= port
        port.reject(ActorError.Closed)
      }) {
        wait match
          case WaitPolicy.UntilStopped => request
          case WaitPolicy.Within(limit) =>
            Async.timeoutWithError[ActorError, A, Any](
              limit.toKyoDuration,
              Result.Failure(ActorError.TimedOut(limit))
            )(request)
      }
    }

  def seal: Unit < Sync = atomic {
    if phase == Phase.Open then
      phase = Phase.Sealed
      wakeProducers()
      wakeConsumer()
  }

  def close: Maybe[Vector[M]] < Sync = atomic {
    phase match
      case Phase.Open | Phase.Sealed =>
        phase = Phase.Closed
        stopTimers
        val removed = queue
        queue = Queue.empty
        size = 0
        removed.foreach(_.request.foreach(_.reject(ActorError.Closed)))
        wakeProducers()
        wakeConsumer()
        Present(removed.iterator.map(_.message).toVector)
      case _ => Absent
  }

  // Mark cancellation before waking an idle consumer. It can exit normally between
  // the wakeup and the interrupt, but its observable outcome must still be Cancelled.
  def cancel(worker: Fiber[Unit, Abort[Throwable]]): Unit < Sync = Sync.Unsafe.defer {
    val interrupt = synchronized {
      phase match
        case Phase.Finishing | Phase.Ended(_) | Phase.Cancelling => false
        case _ =>
          phase = Phase.Cancelling
          discardQueue()
          requests.foreach(_.reject(ActorError.Closed))
          wakeProducers()
          wakeConsumer()
          true
    }
    if interrupt then
      val _ = worker.unsafe.interrupt()
  }

  def finish(outcome: ActorEnd, onStop: () => Unit < Sync): Unit < Sync =
    atomic {
      phase match
        case Phase.Finishing | Phase.Ended(_) => None
        case _ =>
          val primary = if phase == Phase.Cancelling then ActorEnd.Cancelled else outcome
          phase = Phase.Finishing
          discardQueue()
          val error = primary match
            case ActorEnd.Failed(cause) => ActorError.Failed(cause)
            case _ => ActorError.Closed
          requests.foreach(_.reject(error))
          requests = Set.empty
          wakeProducers()
          wakeConsumer()
          Some(primary)
    }.map {
      case None => ()
      case Some(primary) =>
        Abort.run[Throwable](Sync.defer(onStop())).map { cleanup =>
          val end = primary match
            case ActorEnd.Failed(_) => primary
            case _ => cleanup.foldError(_ => primary, e => ActorEnd.Failed(e.failureOrPanic))
          atomic {
            phase = Phase.Ended(end)
            if announced then hub.foreach(_.publish(ActorEvent.Ended(address, end)))
          }.andThen(ended.completeDiscard(Result.succeed(end)))
        }
    }
end Mailbox
