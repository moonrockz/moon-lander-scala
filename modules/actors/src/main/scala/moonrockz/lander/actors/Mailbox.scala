package moonrockz.lander.actors

import kyo.{Admission as _, *}
import scala.collection.immutable.Queue
import moonrockz.lander.core.TimeLimit

/** Short synchronized transitions protect the FIFO, wait registrations and shutdown together.
  * Promise notifications are internal scheduler signals. User handlers run outside the lock.
  */
final private class Mailbox[M](
    policy: MailboxPolicy,
    ended: Fiber.Promise[ActorEnd, Any],
    hub: Option[EventHub],
    payload: PayloadPolicy[M],
    clock: ActorClock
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
    var state: TimerState = TimerState.Inactive
    def completed(): Unit =
      state = state.completed
      if state == TimerState.Inactive then remove(this)
    def taken(): Unit =
      state = state.taken
      if state == TimerState.Inactive then remove(this)
    def invalidate()(using AllowUnsafe): Unit =
      val previous = state
      state = TimerState.Inactive
      previous match
        case TimerState.Running(stop, _) => stop()
        case _ => ()

  private enum Origin:
    case Application, Observation
    case Asked(port: Request)
    case Tick(generation: Generation)
    case LastTick(marker: AdmissionMarker)

  final private class Entry(val message: M, val origin: Origin = Origin.Application):
    def request: Option[Request] = origin match
      case Origin.Asked(port) => Some(port)
      case _ => None
    def timer: Option[Generation] = origin match
      case Origin.Tick(generation) => Some(generation)
      case _ => None
    def expired(using AllowUnsafe): Boolean =
      timer.exists(_.state == TimerState.Inactive) || request.exists(_.abandoned)

  private var stopTimers: AllowUnsafe ?=> Unit = ()
  def timers[K]: ActorTimers[K, M] = new ActorTimers[K, M]:
    private var table = Map.empty[K, Generation]
    private def replace(key: K)(using AllowUnsafe): Unit =
      table.get(key).foreach { old =>
        table -= key
        val count = old.state.queued.fold(0)(_.value)
        old.invalidate()
        if count > 0 then
          queue = queue.filterNot(_.timer.contains(old))
          size -= count
          wakeProducers()
      }
    def cancel(key: K) = atomic(replace(key))
    def keyCount = atomic(ActorCount.sizeOf(table))
    def tryStartRepeated(key: K, schedule: ActorSchedule, message: M) = Sync.defer {
      val generation = new Generation(g => if table.get(key).contains(g) then table -= key)
      Scheduled
        .prepare(clock, schedule)((_, alarm) =>
          admit(Entry(message, Origin.Tick(generation)), alarm)
        )
        .map { plan =>
          Sync.Unsafe.defer {
            Fiber.initUnscoped(plan.run).ensureMap { task =>
              Mailbox.this.synchronized {
                try
                  if phase != Phase.Open then
                    val _ = task.unsafe.interrupt()
                    TimerStart.Closed
                  else
                    replace(key)
                    generation.state = TimerState.Running(
                      () =>
                        plan.stop();
                        val _ = task.unsafe.interrupt()
                      ,
                      None
                    )
                    table = table.updated(key, generation)
                    stopTimers =
                      table.valuesIterator.foreach(_.invalidate())
                      table = Map.empty
                    task.unsafe.onComplete { _ =>
                      Mailbox.this.synchronized(generation.completed())
                    }
                    plan.activate(task)
                    TimerStart.Started
                catch
                  case scala.util.control.NonFatal(error) =>
                    val _ = task.unsafe.interrupt()
                    throw error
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
  private enum Consumer:
    case Waiting(gate: Wake)
    case Timed(port: Fiber.Promise[Delivery[M], Any], alarm: Option[Alarm])

  private var consumer = Option.empty[Consumer]
  private var producers = Set.empty[Wake]

  // Keep registration and notification in the same Sync step as the condition change.
  private def atomic[A](op: AllowUnsafe ?=> A): A < Sync =
    Sync.Unsafe.defer(synchronized(op))

  // A publishing transition takes the channel first. Release this mailbox before offering
  // to a destination, even when two observed actors subscribe to one another.
  private def observed[A](
      change: AllowUnsafe ?=> A
  )(report: AllowUnsafe ?=> (EventHub, A) => Unit): A < Sync =
    Sync.Unsafe.defer {
      hub match
        case None => synchronized(change)
        case Some(events) =>
          events.synchronized {
            val result = synchronized(change)
            report(events, result)
            result
          }
    }

  def started()(using AllowUnsafe): Unit =
    hub.foreach(_.publish(ActorEvent.Started(address)))

  def eventTarget(wrap: ActorEvent => M): EventTarget = new EventTarget:
    private[actors] def offer(event: ActorEvent)(using AllowUnsafe): Admission =
      val entry = Entry(wrap(event), Origin.Observation)
      Mailbox.this.synchronized(Mailbox.this.offer(entry))

  private def discarded(events: EventHub, removed: Queue[Entry])(using AllowUnsafe): Unit =
    removed.foreach { entry =>
      if entry.origin != Origin.Observation then
        events.publish(
          ActorEvent.Undelivered(address, Undelivered.Discarded, payload(entry.message))
        )
    }

  private def discardQueue()(using AllowUnsafe): Queue[Entry] =
    val removed = queue
    queue = Queue.empty
    size = 0
    stopTimers
    removed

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
    val waiting = consumer
    consumer = None
    waiting.foreach {
      case Consumer.Waiting(gate) => gate.unsafe.completeUnitDiscard()
      case Consumer.Timed(port, alarm) =>
        // Admission transfers the tick to this waiting reader in the same transition.
        // A later cancellation cannot retract a message that has already been claimed.
        val delivery = if queue.nonEmpty then Delivery.Message(dequeue()) else Delivery.Closed
        port.unsafe.completeDiscard(Result.succeed(delivery))
        alarm.foreach(_.release())
    }

  private def wakeProducers()(using AllowUnsafe): Unit =
    producers.foreach(_.unsafe.completeUnitDiscard())
    producers = Set.empty

  private def offer(entry: Entry)(using AllowUnsafe): Admission =
    if phase != Phase.Open then Admission.Closed
    else
      policy match
        case MailboxPolicy.Bounded(bound) if size >= bound.value => Admission.Full
        case _ =>
          queue = queue.enqueue(entry)
          size += 1
          entry.origin match
            case Origin.LastTick(marker) => marker.record()
            case _ => ()
          entry.timer.foreach(g => g.state = g.state.admitted)
          entry.request.foreach(r => requests += r)
          wakeConsumer()
          Admission.Accepted

  def trySend(message: M) = observed(offer(Entry(message))) { (events, result) =>
    result match
      case Admission.Accepted => ()
      case Admission.Full =>
        events.publish(ActorEvent.Undelivered(address, Undelivered.Full, payload(message)))
      case Admission.Closed =>
        events.publish(ActorEvent.Undelivered(address, Undelivered.Closed, payload(message)))
  }

  private enum Attempt:
    case Expired, Enqueued, Waiting, Rejected

  // Decide once under the mailbox lock. Abandonment after this point cannot
  // erase a rejection that has already occurred.
  private def attempt(entry: Entry, gate: Option[Wake]): Admission < Sync =
    observed {
      if entry.expired then Attempt.Expired
      else
        offer(entry) match
          case Admission.Accepted => Attempt.Enqueued
          case Admission.Closed => Attempt.Rejected
          case Admission.Full =>
            gate.foreach(g => producers += g)
            Attempt.Waiting
    } { (events, result) =>
      if result == Attempt.Rejected then
        events.publish(ActorEvent.Undelivered(address, Undelivered.Closed, payload(entry.message)))
    }.map {
      case Attempt.Expired | Attempt.Rejected => Admission.Closed
      case Attempt.Enqueued => Admission.Accepted
      case Attempt.Waiting => Admission.Full
    }

  def send(message: M) = admit(Entry(message))
  def sendTick(message: M, admission: TimerAdmission) =
    admit(
      Entry(message, admission.marker.fold[Origin](Origin.Application)(Origin.LastTick(_))),
      admission.alarm
    )

  private def admit(entry: Entry, alarm: Option[Alarm] = None): Unit < (Async & Abort[ActorError]) =
    attempt(entry, None).map {
      case Admission.Accepted => ()
      case Admission.Closed => Abort.fail(ActorError.Closed)
      case Admission.Full =>
        Fiber.Promise.init[Unit, Any].map { gate =>
          Sync
            .ensure(atomic(producers -= gate)) {
              // Check again under the lock to avoid missing space freed before registration.
              attempt(entry, Some(gate)).map {
                case Admission.Accepted => false
                case Admission.Closed => Abort.fail(ActorError.Closed)
                case Admission.Full =>
                  Sync.defer(alarm.foreach(_.release())).andThen(gate.get).andThen(true)
              }
            }
            .map(retry => if retry then admit(entry, alarm) else ())
        }
    }

  private def consumed(entry: Entry)(using AllowUnsafe): Unit =
    size -= 1
    entry.timer.foreach(_.taken())
    wakeProducers()

  /** Recheck the predicate under the lock so a send between inspection and parking cannot be lost.
    * Install the release in the same step as the conditional park.
    */
  private def waitForChange(stillWaiting: => Boolean): Unit < Async =
    Sync.acquireReleaseWith(atomic {
      if phase != Phase.Open || !stillWaiting then None
      else
        require(consumer.isEmpty, "one reader per actor")
        val gate = Fiber.Promise.Unsafe.init[Unit, Any]().safe
        consumer = Some(Consumer.Waiting(gate))
        Some(gate)
    })(gate =>
      atomic {
        gate.foreach(g => if consumer.contains(Consumer.Waiting(g)) then consumer = None)
      }
    )[Unit, Nothing, Async] {
      case None => ()
      case Some(gate) => gate.get
    }

  private def dequeue()(using AllowUnsafe): M =
    val (entry, rest) = queue.dequeue
    queue = rest
    consumed(entry)
    entry.message

  private def timed(limit: TimeLimit): Delivery[M] < Async =
    Fiber.Promise.init[Delivery[M], Any].map { port =>
      def expire: Unit < Sync = atomic {
        consumer match
          case Some(Consumer.Timed(current, _)) if current == port =>
            consumer = None
            port.unsafe.completeDiscard(Result.succeed(Delivery.TimedOut(limit)))
          case _ => ()
      }
      def install: Either[Delivery[M], Consumer.Timed] < Sync = atomic {
        require(consumer.isEmpty, "one reader per actor")
        if queue.nonEmpty then Left(Delivery.Message(dequeue()))
        else if phase != Phase.Open then Left(Delivery.Closed)
        else
          val registration: Consumer.Timed =
            Consumer.Timed(port, clock.control.map(_.register(limit)))
          consumer = Some(registration)
          Right(registration)
      }
      Sync.acquireReleaseWith(install) {
        case Right(registration) =>
          atomic {
            if consumer.contains(registration) then consumer = None
            registration.alarm.foreach(_.release())
          }
        case Left(_) => ()
      }[Delivery[M], Nothing, Async] {
        case Left(outcome) => outcome
        case Right(registration) =>
          def received = port.uninterruptible.map(_.get)
          registration.alarm match
            case Some(alarm) =>
              Async.raceFirst[Nothing, Delivery[M], Any](
                received,
                alarm.await.andThen(expire).andThen(received)
              )
            case None =>
              Abort
                .run[Delivery.TimedOut](
                  clock.within[Delivery.TimedOut, Delivery[M]](limit, Delivery.TimedOut(limit))(
                    received
                  )
                )
                .map {
                  case Result.Failure(_) => expire.andThen(received)
                  case Result.Panic(error) => throw error
                  case Result.Success(value) => value
                }
          end match
      }
    }

  def reader[K]: ActorInbox[M, K] = new ActorInbox[M, K]:
    val timers = Mailbox.this.timers[K]
    def queuedCount = atomic(ActorCount.sizeOf(queue))
    def receive = take
    def within(limit: TimeLimit) = timed(limit)

    def select(matches: M => Boolean < (Sync & Abort[Throwable])) =
      def scan(skipped: Set[Entry]): Maybe[M] < (Async & Abort[Throwable]) =
        atomic {
          val candidates = queue.filterNot(skipped)
          if candidates.nonEmpty then Right((candidates, skipped.intersect(queue.toSet)))
          else if phase != Phase.Open then Left(None)
          else Left(Some(queue.toSet))
        }.map {
          case Left(Some(seen)) => waitForChange(queue.forall(seen)).andThen(scan(seen))
          case Left(None) => Absent
          case Right((candidates, seen)) => visit(candidates, seen)
        }

      def visit(batch: Queue[Entry], seen: Set[Entry]): Maybe[M] < (Async & Abort[Throwable]) =
        batch.dequeueOption match
          case None => scan(seen)
          case Some((entry, rest)) =>
            atomic(
              !entry.timer.exists(
                _.state == TimerState.Inactive
              ) && phase != Phase.Closed && phase != Phase.Cancelling
            ).map {
              case false => scan(seen)
              case true =>
                matches(entry.message).map {
                  case false => visit(rest, seen + entry)
                  case true =>
                    atomic {
                      if queue.contains(entry) then
                        queue = queue.filterNot(_ eq entry)
                        consumed(entry)
                        true
                      else false
                    }.map(ok => if ok then Present(entry.message) else scan(seen))
                }
            }
      scan(Set.empty)
    end select

  def take: Maybe[M] < Async =
    atomic {
      if queue.nonEmpty then Right(Present(dequeue()))
      else if phase != Phase.Open then Right(Absent)
      else Left(())
    }.map {
      case Right(message) => message
      case Left(_) => waitForChange(queue.isEmpty).andThen(take)
    }

  def ask[A](build: Reply[A] => M, wait: WaitPolicy): A < (Async & Abort[ActorError]) =
    Fiber.Promise.init[Result[ActorError, A], Any].map { answer =>
      val port = new Port(answer)
      def request =
        Sync
          .defer(admit(Entry(build(port), Origin.Asked(port))))
          .andThen(answer.get)
          .map(r => Abort.get(r))
      // The caller owns abandonment even if the timeout child has yet to unwind. The type is named,
      // so the request is gone before the caller has a typed failure.
      Sync.ensure[A, ActorError, Async](_ =>
        atomic {
          requests -= port
          port.reject(ActorError.Closed)
        }
      ) {
        wait match
          case WaitPolicy.UntilStopped => request
          case WaitPolicy.Within(limit) =>
            clock.within[ActorError, A](limit, ActorError.TimedOut(limit))(request)
      }
    }

  def finishReading: Unit < Sync = seal.andThen(atomic(stopTimers))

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
  def cancel(task: ActorTask): Unit < Sync =
    observed {
      phase match
        case Phase.Finishing | Phase.Ended(_) | Phase.Cancelling => None
        case _ =>
          phase = Phase.Cancelling
          val removed = discardQueue()
          requests.foreach(_.reject(ActorError.Closed))
          wakeProducers()
          wakeConsumer()
          Some(removed)
    }((events, removed) => removed.foreach(discarded(events, _))).ensureMap { removed =>
      import kyo.AllowUnsafe.embrace.danger
      if removed.isDefined then task.stop
    }.unit

  def finish(outcome: ActorEnd, onStop: () => Unit < Sync): Unit < Sync =
    observed {
      phase match
        case Phase.Finishing | Phase.Ended(_) => None
        case _ =>
          val primary = outcome match
            case ActorEnd.Completed if phase == Phase.Cancelling => ActorEnd.Cancelled
            case _ => outcome
          phase = Phase.Finishing
          val removed = discardQueue()
          val error = primary match
            case ActorEnd.Failed(cause) => ActorError.Failed(cause)
            case _ => ActorError.Closed
          requests.foreach(_.reject(error))
          requests = Set.empty
          wakeProducers()
          wakeConsumer()
          Some((primary, removed))
    }((events, completion) => completion.foreach(pair => discarded(events, pair._2))).map {
      case None => ()
      case Some((primary, _)) =>
        Abort.run[Throwable](Sync.defer(onStop())).map { cleanup =>
          val end = primary match
            case ActorEnd.Failed(_) => primary
            case _ => cleanup.foldError(_ => primary, e => ActorEnd.Failed(e.failureOrPanic))
          observed { phase = Phase.Ended(end) } { (events, _) =>
            events.publish(ActorEvent.Ended(address, end))
          }.andThen(ended.completeDiscard(Result.succeed(end)))
        }
    }
end Mailbox
