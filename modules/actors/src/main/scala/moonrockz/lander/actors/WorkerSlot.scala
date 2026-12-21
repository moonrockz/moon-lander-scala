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

  private var interactive = Queue.empty[Job]
  private var batch = Queue.empty[Job]
  private var waiting = 0
  private var active = Option.empty[Job]
  private var stopping = false
  private var session = Option.empty[WorkerSession[Q, A]]

  private def atomic[B](op: AllowUnsafe ?=> B): B < Sync = Sync.Unsafe.defer(synchronized(op))
  def pendingCount = atomic(waiting)
  private def signal()(using AllowUnsafe): Unit =
    val _ = wake.unsafe.offer(())

  private def abort(job: Job, error: WorkerError)(using AllowUnsafe): Unit =
    if job.phase != Phase.Done then
      if job.phase == Phase.Queued then
        interactive = interactive.filterNot(_ eq job)
        batch = batch.filterNot(_ eq job)
        waiting -= 1
      job.complete(Result.fail(error))
      job.task.foreach { task =>
        val _ = task.unsafe.interrupt()
      }

  private def enqueue(job: Job, priority: CallPriority): Unit < Sync = atomic {
    if stopping then job.complete(Result.fail(WorkerError.Stopping))
    else if job.expired then job.complete(Result.fail(WorkerError.Expired))
    else if waiting >= capacity.value then job.complete(Result.fail(WorkerError.Busy))
    else
      priority match
        case CallPriority.Interactive => interactive = interactive.enqueue(job)
        case CallPriority.Batch => batch = batch.enqueue(job)
      waiting += 1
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
        Sync.ensure(atomic(abort(job, WorkerError.Stopping))) {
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
    if !stopping then
      stopping = true
      active.foreach(abort(_, WorkerError.Stopping))
      (interactive.iterator ++ batch.iterator).foreach(
        _.complete(Result.fail(WorkerError.Stopping))
      )
      interactive = Queue.empty
      batch = Queue.empty
      waiting = 0
      signal()
  }

  private def next: Option[Job] < Async =
    atomic {
      if stopping then Some(None)
      else if waiting == 0 then None
      else
        val job = if interactive.nonEmpty then
          val (head, rest) = interactive.dequeue
          interactive = rest
          head
        else
          val (head, rest) = batch.dequeue
          batch = rest
          head
        waiting -= 1
        job.phase = Phase.Starting
        active = Some(job)
        Some(Some(job))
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
