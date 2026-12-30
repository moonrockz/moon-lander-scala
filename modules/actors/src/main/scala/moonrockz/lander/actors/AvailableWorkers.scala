package moonrockz.lander.actors

import kyo.*
import scala.collection.mutable.LinkedHashSet

private[actors] object AvailableWorkers:
  def scoped[Q, A](
      size: PoolSize,
      limits: QueueLimits,
      create: Int => WorkerSession[Q, A]
  ): AvailablePool[Q, A] < (Scope & Sync) =
    for
      wakes <- Kyo.foreach(Vector.range(0, size.value))(_ => Channel.init[Unit](1))
      pool = new AvailableWorkers(limits, create, wakes.toVector)
      drivers <- Kyo.foreach(pool.slots) { slot =>
        Scope.acquireRelease(Fiber.initUnscoped(slot.run))(task =>
          pool.stop.andThen(task.getResult)
        )
      }
      result <- Scope.acquireRelease(Sync.defer {
        new AvailablePool[Q, A]:
          def submit(
              request: Q,
              admission: AdmissionPolicy,
              priority: CallPriority,
              deadline: Option[Clock.Deadline]
          ) =
            pool.submit(request, admission, priority, deadline)
          def pendingCount = pool.atomic(pool.pending)
          def waitingCount = pool.atomic(pool.blocked.size)
          def shutdown =
            pool.stop.andThen(Kyo.foreachDiscard(drivers)(_.uninterruptible.map(_.getResult.unit)))
      })(_.shutdown)
    yield result
end AvailableWorkers

/** All membership changes, including promotion and claim, are one monitor transition. The
  * insertion-ordered sets support cancellation by identity without queue scans. Each slot driver
  * owns its user session outside the monitor.
  */
final private class AvailableWorkers[Q, A](
    limits: QueueLimits,
    create: Int => WorkerSession[Q, A],
    wakes: Vector[Channel[Unit]]
):
  private def atomic[B](op: AllowUnsafe ?=> B): B < Sync = Sync.Unsafe.defer(synchronized(op))
  private enum Phase:
    case Waiting, Pending, Done
    case Running(slot: Slot)

  final private class Job(
      val request: Q,
      val priority: CallPriority,
      val admission: AdmissionPolicy,
      val deadline: Option[Clock.Deadline],
      answer: Fiber.Promise[Result[WorkerError, A], Any]
  ):
    var phase = Phase.Waiting
    var alarm = Option.empty[Fiber[Unit, Any]]
    val cutoff = admission match
      case AdmissionPolicy.WaitUntil(limit) => Some(limit)
      case _ => None

    def remaining(using AllowUnsafe): Duration =
      val requestLeft = deadline.fold(Duration.Infinity)(_.unsafe.timeLeft())
      if phase == Phase.Waiting then
        cutoff.fold(requestLeft)(d => requestLeft.min(d.unsafe.timeLeft()))
      else requestLeft

    def finish(result: Result[WorkerError, A])(using AllowUnsafe): Unit =
      if phase != Phase.Done then
        phase = Phase.Done
        alarm.foreach { t =>
          val _ = t.unsafe.interrupt()
        }
        answer.unsafe.completeDiscard(Result.succeed(result))

    def fail(error: WorkerError)(using AllowUnsafe): Unit = finish(Result.fail(error))
  end Job

  private val interactive = LinkedHashSet.empty[Job]
  private val batch = LinkedHashSet.empty[Job]
  private val blocked = LinkedHashSet.empty[Job]
  private def queue(job: Job) =
    if job.priority == CallPriority.Interactive then interactive else batch
  private def pending = interactive.size + batch.size
  private var stopping = false

  private val slots = wakes.zipWithIndex.map((wake, i) => new Slot(i, wake))
  private val cold = LinkedHashSet.from(slots)
  private val starting = LinkedHashSet.empty[Slot]
  private val ready = LinkedHashSet.empty[Slot]

  private def admit(job: Job): Unit =
    job.phase = Phase.Pending
    queue(job) += job

  private def schedule()(using AllowUnsafe): Unit =
    if !stopping then
      while pending < limits.pending && blocked.nonEmpty do
        val head = blocked.head
        blocked -= head
        if head.remaining == Duration.Zero then head.fail(WorkerError.AdmissionTimedOut)
        else admit(head)
      if pending > 0 then ready.headOption.foreach(_.signal())
      while pending > ready.size + starting.size && cold.nonEmpty do
        val slot = cold.head
        cold -= slot
        starting += slot
        slot.signal()

  private def enqueue(job: Job)(using AllowUnsafe): Unit =
    if stopping then job.fail(WorkerError.Stopping)
    else if job.remaining == Duration.Zero then job.fail(WorkerError.AdmissionTimedOut)
    else if pending < limits.pending then
      admit(job)
      schedule()
    else if job.admission == AdmissionPolicy.Reject || blocked.size >= limits.waiters then
      job.fail(WorkerError.Busy)
    else blocked += job

  private def remove(job: Job, expired: Boolean)(using AllowUnsafe): Unit =
    job.phase match
      case Phase.Waiting =>
        blocked -= job
        job.fail(if expired then WorkerError.AdmissionTimedOut else WorkerError.Stopping)
      case Phase.Pending =>
        queue(job) -= job
        job.fail(if expired then WorkerError.Expired else WorkerError.Stopping)
        schedule()
      case Phase.Running(slot) if expired =>
        job.fail(WorkerError.TimedOut)
        slot.interrupt()
      case _ => () // Caller interruption alone does not stop an invocation.

  // The pool owns the alarm even if the caller detaches. Recalculate on wake because
  // promotion drops the admission cutoff without resetting the request budget.
  private def watch(job: Job): Unit < Async =
    atomic {
      if job.phase == Phase.Done then Duration.Infinity
      else
        val left = job.remaining
        if left == Duration.Zero then
          job.alarm = None
          remove(job, expired = true)
        left
    }.map(left =>
      if left != Duration.Infinity && left > Duration.Zero then
        Async.sleep(left).andThen(watch(job))
      else ()
    )

  private def register(job: Job): Unit < Sync =
    if job.deadline.isEmpty && job.cutoff.isEmpty then atomic(enqueue(job))
    else
      Fiber.Promise.init[Unit, Any].map { gate =>
        Sync.Unsafe.defer {
          Fiber.initUnscoped(gate.get.andThen(watch(job))).ensureMap { alarm =>
            synchronized {
              job.alarm = Some(alarm)
              enqueue(job)
              gate.unsafe.completeUnitDiscard()
            }
          }
        }
      }

  private def submit(
      request: Q,
      admission: AdmissionPolicy,
      priority: CallPriority,
      deadline: Option[Clock.Deadline]
  ): A < (Async & Abort[WorkerError]) =
    Fiber.Promise.init[Result[WorkerError, A], Any].map { answer =>
      val job = new Job(request, priority, admission, deadline, answer)
      Sync.ensure(atomic(remove(job, expired = false))) {
        register(job).andThen(answer.get).map(r => Abort.get(r))
      }
    }

  private def stop: Unit < Sync = atomic {
    if !stopping then
      stopping = true
      List(blocked, interactive, batch).foreach { jobs =>
        jobs.foreach(_.fail(WorkerError.Stopping))
        jobs.clear()
      }
      slots.foreach(_.stop())
  }

  /** Drop expired heads even if the timer fiber has not yet run. */
  private def takeLive()(using AllowUnsafe): Option[Job] =
    while pending > 0 do
      val tier = if interactive.nonEmpty then interactive else batch
      val job = tier.head
      tier -= job
      if job.remaining == Duration.Zero then job.fail(WorkerError.Expired)
      else return Some(job)
    None

  private enum Action:
    case Initialize, Dispatch, Ignore, Stop

  final private class Slot(index: Int, wake: Channel[Unit]):
    private var session = Option.empty[WorkerSession[Q, A]]
    private var task = Option.empty[Fiber[Option[A], Abort[Throwable]]]
    private var active = Option.empty[Job]

    def signal()(using AllowUnsafe): Unit =
      val _ = wake.unsafe.offer(())
    def interrupt()(using AllowUnsafe): Unit = task.foreach { t =>
      val _ = t.unsafe.interrupt()
    }
    def stop()(using AllowUnsafe): Unit =
      active.foreach(_.fail(WorkerError.Stopping))
      interrupt()
      signal()

    private def retire: Unit < Sync = Sync.defer {
      val old = session
      session = None
      old.fold[Unit < Sync](())(s => Abort.run[Throwable](Sync.defer(s.release())).unit)
    }

    private def claim: Option[Job] < Sync = atomic {
      if !stopping && ready.headOption.contains(this) then
        active = takeLive()
        active.foreach { job =>
          ready -= this
          job.phase = Phase.Running(this)
        }
        schedule()
      active
    }

    private def execute(open: Boolean): Option[A] < (Async & Abort[Throwable]) = Sync.defer {
      if open then
        val fresh = create(index)
        session = Some(fresh)
        fresh.initialize().andThen(None)
      else
        claim.map {
          case Some(job) => session.get.invoke(job.request).map(Some(_))
          case None => None
        }
    }

    private def complete(result: Result[Throwable, Option[A]]): Unit < Async =
      atomic {
        task = None
        val opened = starting.remove(this)
        val expired = active.exists(j => j.phase == Phase.Done || j.remaining == Duration.Zero)
        val reset = stopping || result.isError || expired
        if !stopping then
          if opened && result.isError then
            result.failureOrPanic.foreach(error =>
              takeLive().foreach(_.fail(WorkerError.Failed(error)))
            )
          active.foreach { job =>
            if expired then job.fail(WorkerError.TimedOut)
            else
              job.finish(
                result.foldError(
                  a => Result.succeed(a.get),
                  e => Result.fail(WorkerError.Failed(e.failureOrPanic))
                )
              )
          }
          if !reset && (opened || active.isDefined) then ready += this
          schedule()
        end if
        active = None
        reset
      }.map { reset =>
        if reset then
          retire.andThen(atomic {
            cold += this
            schedule()
          })
        else ()
      }

    private def step(open: Boolean): Unit < Async =
      Fiber.Promise.init[Unit, Any].map { gate =>
        Fiber.use[Throwable, Option[A], Any, Any](gate.get.andThen(execute(open))) { child =>
          atomic {
            task = Some(child)
            if stopping then interrupt() else gate.unsafe.completeUnitDiscard()
          }.andThen(child.getResult).map(complete)
        }
      }

    def run: Unit < Async =
      def loop: Unit < Async =
        Abort
          .run[Closed](wake.take)
          .andThen(atomic {
            if stopping then Action.Stop
            else if starting.contains(this) then Action.Initialize
            else if pending > 0 && ready.headOption.contains(this) then Action.Dispatch
            else Action.Ignore // A signal may outlive the demand or the session.
          })
          .map {
            case Action.Stop => ()
            case Action.Ignore => loop
            case action => step(action == Action.Initialize).andThen(loop)
          }
      Sync.ensure(retire)(loop)
    end run
  end Slot
end AvailableWorkers
