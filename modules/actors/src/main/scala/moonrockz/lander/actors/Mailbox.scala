package moonrockz.lander.actors

import kyo.{Admission as _, *}
import scala.collection.immutable.Queue
import moonrockz.lander.core.TimeLimit

/** Short synchronized transitions protect the FIFO, wait registrations and shutdown together.
  * Promise notifications are internal scheduler signals. User handlers run outside the lock.
  */
final private class Mailbox[M, Value](
    policy: MailboxPolicy,
    ended: SharedSignal[ReceiveEnd[Value]],
    hub: Option[EventHub],
    payload: PayloadPolicy[M],
    clock: ActorClock,
    val address: ActorAddress = ActorAddress.next(),
    onFailure: ReceiveEnd[Value] => Unit < Sync = (_: ReceiveEnd[Value]) => (),
    onRelease: () => Unit < Sync = () => (),
    onSettled: ReceiveEnd[Value] => Unit < Sync = (_: ReceiveEnd[Value]) => (),
    initialAnnouncement: Announcement = Announcement.Announced
) extends ActorRef[M]:
  private var announcement: Announcement = initialAnnouncement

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
    case Open, Sealed, Closed, Cancelling
    case ProcessingEnded(outcome: ReceiveEnd[Value])
    case Finishing(outcome: ReceiveEnd[Value])
    case Ended(outcome: ReceiveEnd[Value])

  private type Wake = Fiber.Promise[Unit, Any]
  private var phase = Phase.Open
  private var queue = Queue.empty[Entry]
  private var size = 0
  private var requests = Set.empty[Request]
  private enum Wakeup[+A]:
    case Rescan(elapsed: Duration)
    case Claimed(value: Reading[A], elapsed: Duration)
    case Expired

  /** Installed and removed only under this mailbox's lock. The port conveys the winning transition.
    */
  final private class Park[A](claim: Option[M => Reading[A]], left: WaitRemaining)(using
      AllowUnsafe
  ):
    val port = Fiber.Promise.Unsafe.init[Wakeup[A], Any]().safe
    private val window = clock.beginRead(left)
    import window.deadline
    def alarm = window.alarm

    def notifyReader(): Unit =
      val now = clock.readTime
      val elapsed = now.minusOrZero(window.started)
      val result =
        if deadline.reached(now) then Wakeup.Expired
        else
          claim match
            case Some(transfer) if queue.nonEmpty => Wakeup.Claimed(transfer(dequeue()), elapsed)
            case _ => Wakeup.Rescan(elapsed)
      port.unsafe.completeDiscard(Result.succeed(result))
      alarm.foreach(_.release())

    def await: Wakeup[A] < Async =
      def result = port.uninterruptible.map(_.get)
      def expire = atomic {
        if consumer.contains(Consumer.Program(this)) then
          consumer = None
          port.unsafe.completeDiscard(Result.succeed(Wakeup.Expired))
          alarm.foreach(_.release())
      }
      val delay = alarm match
        case Some(signal) => signal.await.andThen(expire)
        case None => clock.awaitReadExpiry(deadline)(expire)
      Async.raceFirst[Nothing, Wakeup[A], Any](result, delay.andThen(result))
  end Park

  private def park[A](
      input: ReceiveInput[M],
      due: WaitBudget,
      stillWaiting: => Boolean,
      claim: Option[M => Reading[A]]
  )(resume: => Reading[A] < Receive.Effects): Reading[A] < Receive.Effects =
    WaitRemaining.until(due, input.spent) match
      case None => Reading.Expired
      case Some(left) =>
        Sync
          .acquireReleaseWith(atomic {
            if phase != Phase.Open || !stillWaiting then None
            else
              require(consumer.isEmpty, "one reader per actor")
              val waiting = new Park(claim, left)
              consumer = Some(Consumer.Program(waiting))
              Some(waiting)
          })(slot =>
            atomic {
              slot.foreach { waiting =>
                if consumer.contains(Consumer.Program(waiting)) then
                  consumer = None
                  waiting.alarm.foreach(_.release())
              }
            }
          )[Wakeup[A], Nothing, Async] {
            case None => Wakeup.Rescan(Duration.Zero)
            case Some(waiting) => waiting.await
          }
          .map {
            case Wakeup.Expired =>
              input.charge(left.duration)
              Reading.Expired
            case Wakeup.Rescan(elapsed) =>
              input.charge(elapsed)
              resume
            case Wakeup.Claimed(m, elapsed) =>
              input.charge(elapsed)
              m
          }

  private enum Consumer:
    case Program(park: Park[?])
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
    val _ = commitStartInternal(None)

  /** Atomically commit handoff, publish `Started`, and complete `ready` under `EventHub -> Mailbox`
    * if and only if startup is still `Starting` and the mailbox is `Open`.
    */
  def commitHandoff(
      ready: SharedSignal[Result[StartError | Throwable, Unit]]
  )(using AllowUnsafe): Boolean =
    commitStartInternal(Some(ready))

  private def commitStartInternal(
      ready: Option[SharedSignal[Result[StartError | Throwable, Unit]]]
  )(using AllowUnsafe): Boolean =
    def transition(): Boolean =
      if phase == Phase.Open then
        val (next, action) = announcement.commitStart
        announcement = next
        if action == EventAction.EmitStarted then
          ready.foreach { r =>
            val _ = r.complete(Result.succeed(()))
          }
          true
        else false
      else
        val (next, _) = announcement.abort(AbortOrigin.CallerCancelled)
        announcement = next
        false

    hub match
      case None => synchronized(transition())
      case Some(events) =>
        events.synchronized {
          val emit = synchronized(transition())
          if emit then events.publish(ActorEvent.Started(address))
          emit
        }
  end commitStartInternal

  /** Atomically abort startup or cancel a live actor under `EventHub -> Mailbox`. */
  def abortStartup(origin: AbortOrigin, policy: CancelPolicy)(using AllowUnsafe): AbortResult =
    def cancelLocked(): Option[Queue[Entry]] =
      phase match
        case Phase.ProcessingEnded(_) | Phase.Finishing(_) | Phase.Ended(_) | Phase.Cancelling =>
          None
        case _ =>
          phase = Phase.Cancelling
          val removed = discardQueue()
          requests.foreach(_.reject(ActorError.Closed))
          wakeProducers()
          wakeConsumer()
          Some(removed)

    def shouldCancel(res: AbortResult): Boolean =
      res == AbortResult.AbortedBeforeStart ||
        (res == AbortResult.AlreadyAnnounced && policy == CancelPolicy.Always)

    hub match
      case None =>
        synchronized {
          val (next, result) = announcement.abort(origin)
          announcement = next
          if shouldCancel(result) then
            val _ = cancelLocked()
          result
        }
      case Some(events) =>
        events.synchronized {
          val (result, removed) = synchronized {
            val (next, res) = announcement.abort(origin)
            announcement = next
            val rem = if shouldCancel(res) then cancelLocked() else None
            (res, rem)
          }
          removed.foreach(discarded(events, _))
          result
        }
    end match
  end abortStartup

  def currentAnnouncement(using AllowUnsafe): Announcement = synchronized(announcement)

  /** Rollback an entry whose worker never installed. Never publishes events. */
  def abortUnlaunched(end: ReceiveEnd[Value], origin: AbortOrigin = AbortOrigin.CallerCancelled)(
      using AllowUnsafe
  ): Unit < Sync =
    observed {
      val (next, _) = announcement.abort(origin)
      announcement = next
      phase = Phase.Ended(end)
      val _ = ended.complete(end)
    }((_, _) => ())
      .andThen(onRelease())
      .andThen(onSettled(end))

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
      case Phase.Ended(end) => ActorStatus.Ended(end.lifecycle)
      case _ => ActorStatus.Closing
  }
  def join: ReceiveEnd[Value] < Async = ended.await
  private[actors] def joinWaiterCount: ActorCount = ended.waiterCount

  private def wakeConsumer()(using AllowUnsafe): Unit =
    val waiting = consumer
    consumer = None
    waiting.foreach {
      case Consumer.Program(park) => park.notifyReader()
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
    case Expired, Enqueued, Waiting
    case Rejected(error: ActorError)

  private def closedAskError(using AllowUnsafe): ActorError = phase match
    case Phase.ProcessingEnded(ReceiveEnd.Failed(cause)) => ActorError.Failed(cause)
    case Phase.Finishing(ReceiveEnd.Failed(cause)) => ActorError.Failed(cause)
    case Phase.Ended(ReceiveEnd.Failed(cause)) => ActorError.Failed(cause)
    case _ => ActorError.Closed

  // Decide once under the mailbox lock. Abandonment after this point cannot
  // erase a rejection that has already occurred.
  private def attempt(entry: Entry, gate: Option[Wake]): Attempt < Sync =
    observed {
      if entry.expired then Attempt.Expired
      else
        offer(entry) match
          case Admission.Accepted => Attempt.Enqueued
          case Admission.Closed =>
            val err = entry.request match
              case Some(_) => closedAskError
              case None => ActorError.Closed
            Attempt.Rejected(err)
          case Admission.Full =>
            gate.foreach(g => producers += g)
            Attempt.Waiting
    } { (events, result) =>
      result match
        case Attempt.Rejected(_) =>
          events.publish(
            ActorEvent.Undelivered(address, Undelivered.Closed, payload(entry.message))
          )
        case _ => ()
    }

  def send(message: M) = admit(Entry(message))
  def sendTick(message: M, admission: TimerAdmission) =
    admit(
      Entry(message, admission.marker.fold[Origin](Origin.Application)(Origin.LastTick(_))),
      admission.alarm
    )

  private def admit(entry: Entry, alarm: Option[Alarm] = None): Unit < (Async & Abort[ActorError]) =
    attempt(entry, None).map {
      case Attempt.Enqueued => ()
      case Attempt.Expired => Abort.fail(ActorError.Closed)
      case Attempt.Rejected(err) => Abort.fail(err)
      case Attempt.Waiting =>
        Fiber.Promise.init[Unit, Any].map { gate =>
          Sync
            .ensure(atomic(producers -= gate)) {
              // Check again under the lock to avoid missing space freed before registration.
              attempt(entry, Some(gate)).map {
                case Attempt.Enqueued => false
                case Attempt.Expired => Abort.fail(ActorError.Closed)
                case Attempt.Rejected(err) => Abort.fail(err)
                case Attempt.Waiting =>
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
      project(m => matches(m).map(ok => if ok then Present(m) else Absent), None).map {
        case Reading.Value(m) => Present(m)
        case _ => Absent
      }

  def input: ReceiveInput[M] = new ReceiveInput[M]:
    private var budget = LocalActorScope.BatchBudget.full

    def read[A](request: Read[M, A], due: Option[WaitBudget]): Reading[A] < Receive.Effects =
      readOpen(request, due).map {
        case terminal @ (Reading.Closed | Reading.Expired) =>
          atomic(if phase == Phase.Cancelling then Reading.Cancelled else terminal)
        case value @ Reading.Value(_) =>
          LocalActorScope.BatchBudget.decrement(budget) match
            case Some(rem) =>
              budget = rem
              value
            case None =>
              budget = LocalActorScope.BatchBudget.full
              Fiber.use(Async.defer(()))(_.get).andThen(value)
        case other => other
      }

    private def readOpen[A](
        request: Read[M, A],
        due: Option[WaitBudget]
    ): Reading[A] < Receive.Effects =
      request match
        case Read.First() if due.nonEmpty =>
          def first: Reading[M] < Receive.Effects = atomic {
            if queue.nonEmpty then Some(Reading.Value(dequeue()))
            else if phase != Phase.Open then Some(Reading.Closed)
            else None
          }.map {
            case Some(result) => result
            case None =>
              budget = LocalActorScope.BatchBudget.full
              park[M](this, due.get, queue.isEmpty, Some(Reading.Value(_)))(first)
          }
          first
        case Read.First() =>
          take.map {
            case Present(m) => Reading.Value(m)
            case Absent => Reading.Closed
          }
        case Read.Poll() =>
          atomic {
            if queue.nonEmpty then Reading.Value(Present(dequeue()))
            else if phase == Phase.Open then Reading.Value(Absent)
            else Reading.Closed
          }
        case Read.Select(choose) => project(choose, due.map((this, _)))

  private def project[A](
      choose: M => Maybe[A] < (Sync & Abort[Throwable]),
      budget: Option[(ReceiveInput[M], WaitBudget)]
  ): Reading[A] < Receive.Effects =
    def scan(skipped: Set[Entry]): Reading[A] < Receive.Effects =
      atomic {
        val candidates = queue.filterNot(skipped)
        if candidates.nonEmpty then Right((candidates, skipped.intersect(queue.toSet)))
        else if phase != Phase.Open then Left(None)
        else Left(Some(queue.toSet))
      }.map {
        case Left(Some(seen)) =>
          budget match
            case None => waitForChange(queue.forall(seen)).andThen(scan(seen))
            case Some((input, due)) => park[A](input, due, queue.forall(seen), None)(scan(seen))
        case Left(None) => Reading.Closed
        case Right((candidates, seen)) => visit(candidates, seen)
      }

    def visit(batch: Queue[Entry], seen: Set[Entry]): Reading[A] < Receive.Effects =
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
              choose(entry.message).map {
                case Absent => visit(rest, seen + entry)
                case Present(value) =>
                  atomic {
                    if queue.contains(entry) then
                      queue = queue.filterNot(_ eq entry)
                      consumed(entry)
                      true
                    else false
                  }.map(ok => if ok then Reading.Value(value) else scan(seen))
              }
          }
    scan(Set.empty)
  end project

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

  /** Commit processing termination and its primary cause BEFORE child teardown and actor cleanup
    * start so active, queued, and blocked-on-full-mailbox asks wake immediately with
    * `Failed(cause)` or `Closed` while plain sends stay `Closed` (J214-3 / R610).
    */
  def stopProcessing(outcome: ReceiveEnd[Value]): ReceiveEnd[Value] < Sync =
    observed {
      phase match
        case Phase.ProcessingEnded(committed) => (committed, None)
        case Phase.Finishing(committed) => (committed, None)
        case Phase.Ended(committed) => (committed, None)
        case _ =>
          val primary = if phase == Phase.Cancelling then ReceiveEnd.Cancelled else outcome
          phase = Phase.ProcessingEnded(primary)
          stopTimers
          val removed = discardQueue()
          val error = primary match
            case ReceiveEnd.Failed(cause) => ActorError.Failed(cause)
            case _ => ActorError.Closed
          requests.foreach(_.reject(error))
          requests = Set.empty
          wakeProducers()
          wakeConsumer()
          (primary, Some(removed))
    }((events, res) => res._2.foreach(discarded(events, _))).map(_._1)

  // Mark cancellation before waking an idle consumer. It can exit normally between
  // the wakeup and the interrupt, but its observable outcome must still be Cancelled.
  def cancel(task: ActorTask[Value]): Unit < Sync =
    observed {
      phase match
        case Phase.ProcessingEnded(_) | Phase.Finishing(_) | Phase.Ended(_) | Phase.Cancelling =>
          None
        case _ =>
          phase = Phase.Cancelling
          val removed = discardQueue()
          requests.foreach(_.reject(ActorError.Closed))
          requests = Set.empty
          wakeProducers()
          wakeConsumer()
          Some(removed)
    }((events, removed) => removed.foreach(discarded(events, _))).ensureMap { removed =>
      import kyo.AllowUnsafe.embrace.danger
      if removed.isDefined then task.stop
    }.unit

  def finish(outcome: ReceiveEnd[Value], onStop: () => Unit < Sync): Unit < Sync =
    observed {
      phase match
        case Phase.Finishing(_) | Phase.Ended(_) => None
        case Phase.ProcessingEnded(_) =>
          phase = Phase.Finishing(outcome)
          Some((outcome, Queue.empty[Entry]))
        case _ =>
          val primary = if phase == Phase.Cancelling then outcome.cancelled else outcome
          phase = Phase.Finishing(primary)
          val removed = discardQueue()
          val error = primary match
            case ReceiveEnd.Failed(cause) => ActorError.Failed(cause)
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
          val end = primary.afterCleanup(cleanup)
          observed {
            phase = Phase.Ended(end)
            val (nextAnn, action) = announcement.complete
            announcement = nextAnn
            val _ = ended.complete(end)
            action
          } { (events, action) =>
            if action == EventAction.EmitEnded then
              events.publish(ActorEvent.Ended(address, end.lifecycle))
          }.andThen(onFailure(end))
            .andThen(onRelease())
            .andThen(onSettled(end))
            .unit
        }
    }
end Mailbox
