package moonrockz.lander.actors

import kyo.{Admission as _, *}
import scala.collection.immutable.Queue

/** Short synchronized transitions protect the FIFO, wait registrations and shutdown together.
  * Promise notifications are internal scheduler signals. User handlers run outside the lock.
  */
final private class Mailbox[M](policy: MailboxPolicy, ended: Fiber.Promise[ActorEnd, Any])
    extends ActorRef[M]:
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

  final private case class Entry(message: M, request: Option[Request])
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
    if phase != Phase.Open || entry.request.exists(_.abandoned) then Admission.Closed
    else
      policy match
        case MailboxPolicy.Bounded(bound) if size >= bound.value => Admission.Full
        case _ =>
          queue = queue.enqueue(entry)
          size += 1
          entry.request.foreach(r => requests += r)
          wakeConsumer()
          Admission.Accepted

  def trySend(message: M) = atomic(offer(Entry(message, None)))
  def send(message: M) = admit(Entry(message, None))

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
          queue = Queue.empty
          size = 0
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
          queue = Queue.empty
          size = 0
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
          atomic { phase = Phase.Ended(end) }.andThen(ended.completeDiscard(Result.succeed(end)))
        }
    }
end Mailbox
