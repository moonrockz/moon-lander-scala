package moonrockz.lander.actors

import kyo.*
import scala.collection.immutable.Queue

/** One driver fiber owns the session. The lock covers queue transitions and answers only. */
final private class WorkerSlot[Q, A](
    capacity: MailboxCapacity,
    wake: Channel[Unit],
    create: () => WorkerSession[Q, A]
):
  private enum Phase:
    case Queued, Starting, Running, Done
  final private class Job(
      val request: Q,
      val deadline: Option[Clock.Deadline],
      val answer: Fiber.Promise[Result[WorkerError, A], Any]
  ):
    var phase = Phase.Queued
    var task = Option.empty[Fiber[Option[A], Abort[Throwable]]]
    def expired(using AllowUnsafe): Boolean = deadline.exists(_.unsafe.timeLeft() == Duration.Zero)
    def timeout: WorkerError =
      if phase == Phase.Running then WorkerError.TimedOut else WorkerError.Expired
    def complete(result: Result[WorkerError, A])(using AllowUnsafe): Unit =
      phase = Phase.Done
      answer.unsafe.completeDiscard(Result.succeed(result))

  /** The jobs that wait, in the order of their turn. `size` is kept, because a `Queue` counts its
    * elements one by one.
    */
  final private case class Waiting(interactive: Queue[Job], batch: Queue[Job], size: Int):
    def add(job: Job, priority: CallPriority): Waiting = priority match
      case CallPriority.Interactive => Waiting(interactive.enqueue(job), batch, size + 1)
      case CallPriority.Batch => Waiting(interactive, batch.enqueue(job), size + 1)
    def without(job: Job): Waiting =
      Waiting(interactive.filterNot(_ eq job), batch.filterNot(_ eq job), size - 1)
    def next: Option[(Job, Waiting)] =
      interactive.dequeueOption match
        case Some((job, rest)) => Some((job, Waiting(rest, batch, size - 1)))
        case None =>
          batch.dequeueOption.map((job, rest) => (job, Waiting(interactive, rest, size - 1)))
    def jobs: Iterator[Job] = interactive.iterator ++ batch.iterator

  /** A slot that stopped has no place for a job that waits. */
  private enum Intake:
    case Open(waiting: Waiting)
    case Stopped

  private var intake: Intake = Intake.Open(Waiting(Queue.empty, Queue.empty, 0))
  private var active = Option.empty[Job]
  private var session = Option.empty[WorkerSession[Q, A]]

  private def atomic[B](op: AllowUnsafe ?=> B): B < Sync = Sync.Unsafe.defer(synchronized(op))
  def pendingCount = atomic(intake match
    case Intake.Open(waiting) => waiting.size
    case Intake.Stopped => 0)
  private def signal()(using AllowUnsafe): Unit =
    val _ = wake.unsafe.offer(())

  private def abort(job: Job, error: WorkerError)(using AllowUnsafe): Unit =
    if job.phase != Phase.Done then
      intake match
        case Intake.Open(waiting) if job.phase == Phase.Queued =>
          intake = Intake.Open(waiting.without(job))
        case _ => ()
      job.complete(Result.fail(error))
      job.task.foreach { task =>
        val _ = task.unsafe.interrupt()
      }

  private def enqueue(job: Job, priority: CallPriority): Unit < Sync = atomic {
    intake match
      case Intake.Stopped => job.complete(Result.fail(WorkerError.Stopping))
      case Intake.Open(waiting) =>
        if job.expired then job.complete(Result.fail(WorkerError.Expired))
        else if waiting.size >= capacity.value then job.complete(Result.fail(WorkerError.Busy))
        else
          intake = Intake.Open(waiting.add(job, priority))
          signal()
  }

  def submit(
      request: Q,
      priority: CallPriority,
      deadline: Option[Clock.Deadline]
  ): A < (Async & Abort[WorkerError]) =
    Fiber.Promise.init[Result[WorkerError, A], Any].map { answer =>
      val job = new Job(request, deadline, answer)
      enqueue(job, priority).ensureMap { _ =>
        // The type is named, so the job is gone before the caller has a typed failure.
        Sync.ensure[A, WorkerError, Async](_ => atomic(abort(job, WorkerError.Stopping))) {
          val wait = deadline match
            case None => answer.get
            case Some(d) =>
              Fiber.use(
                d.timeLeft.map(left => Async.sleep(left).andThen(atomic(abort(job, job.timeout))))
              )(_ => answer.get)
          wait.map(r => Abort.get(r))
        }
      }
    }

  def stop: Unit < Sync = atomic {
    intake match
      case Intake.Stopped => ()
      case Intake.Open(waiting) =>
        intake = Intake.Stopped
        active.foreach(abort(_, WorkerError.Stopping))
        waiting.jobs.foreach(_.complete(Result.fail(WorkerError.Stopping)))
        signal()
  }

  private def next: Option[Job] < Async =
    atomic {
      intake match
        case Intake.Stopped => Some(None)
        case Intake.Open(waiting) =>
          waiting.next.map { (job, rest) =>
            intake = Intake.Open(rest)
            job.phase = Phase.Starting
            active = Some(job)
            Some(job)
          }
    }.map {
      case Some(selected) => selected
      case None => Abort.run[Closed](wake.take).map(r => if r.isSuccess then next else None)
    }

  private def retire: Unit < Sync = Sync.defer {
    val old = session
    session = None
    old.fold[Unit < Sync](())(s => Abort.run[Throwable](Sync.defer(s.release())).unit)
  }

  private def execute(job: Job): Option[A] < (Async & Abort[Throwable]) = Sync.defer {
    val open: WorkerSession[Q, A] < (Async & Abort[Throwable]) = session match
      case Some(current) => current
      case None =>
        val fresh = create()
        session = Some(fresh)
        fresh.initialize().andThen(fresh)
    open.map { current =>
      atomic {
        if job.phase == Phase.Done then false
        else if job.expired then
          job.complete(Result.fail(WorkerError.Expired))
          false
        else
          job.phase = Phase.Running
          true
      }.map(live => if live then current.invoke(job.request).map(Some(_)) else None)
    }
  }

  private def dispatch(job: Job): Unit < Async =
    Fiber.Promise.init[Unit, Any].map { ready =>
      Fiber.use[Throwable, Option[A], Any, Any](ready.get.andThen(execute(job))) { task =>
        atomic {
          job.task = Some(task)
          if job.phase == Phase.Done || job.expired then
            abort(job, job.timeout)
            val _ = task.unsafe.interrupt()
          else ready.unsafe.completeUnitDiscard()
        }.andThen(task.getResult).map { result =>
          atomic {
            active = None
            val expired = job.expired
            val interrupted = job.phase == Phase.Done
            if !interrupted then
              if expired then job.complete(Result.fail(job.timeout))
              else
                job.complete(
                  result.foldError(
                    a =>
                      a.fold[Result[WorkerError, A]](Result.fail(WorkerError.Expired))(v =>
                        Result.succeed(v)
                      ),
                    e => Result.fail(WorkerError.Failed(e.failureOrPanic))
                  )
                )
            interrupted || expired || result.isError
          }.map(reset => if reset then retire else ())
        }
      }
    }

  def run: Unit < Async =
    def loop: Unit < Async = next.map {
      case None => ()
      case Some(job) => dispatch(job).andThen(loop)
    }
    Sync.ensure(retire)(loop)
end WorkerSlot
