package moonrockz.lander.actors

import kyo.*

/** The first nonpositive queue bound, with the rejected input. */
enum InvalidQueueLimits:
  case Pending(input: Int)
  case Waiters(input: Int)

/** Independent pool-wide bounds. Running jobs occupy neither. */
opaque type QueueLimits = (Int, Int)
object QueueLimits:
  /** Accept two positive bounds without reserving storage for unused places. */
  def of(pending: Int, waiters: Int): Result[InvalidQueueLimits, QueueLimits] =
    if pending <= 0 then Result.fail(InvalidQueueLimits.Pending(pending))
    else if waiters <= 0 then Result.fail(InvalidQueueLimits.Waiters(waiters))
    else Result.succeed((pending, waiters))

  extension (limits: QueueLimits)
    def pending: Int = limits._1
    def waiters: Int = limits._2

/** What a producer may do when the shared pending queue is full. */
enum AdmissionPolicy:
  /** Return Busy immediately. */
  case Reject

  /** Wait in producer order, or return Busy if the waiter limit is reached. */
  case Suspend

  /** Suspend until admitted or either absolute deadline is reached. */
  case WaitUntil(limit: Clock.Deadline)

/** A fixed pool of interchangeable sessions. The oldest idle session takes the next interactive
  * job, or a batch job when no interactive work is pending.
  */
trait AvailablePool[Q, A] extends WorkerPool[Q, A]:
  /** Count blocked producers separately from admitted work waiting for a session. */
  def waitingCount: Int < Sync

  /** The admission limit ends on promotion. The request deadline covers every phase. Cancelling a
    * caller after dispatch leaves the invocation running on its slot.
    */
  def submit(
      request: Q,
      admission: AdmissionPolicy,
      priority: CallPriority = CallPriority.Batch,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[WorkerError])

  /** Use Reject admission. Only accepted work waits for a session and its answer. */
  final def call(request: Q, priority: CallPriority, deadline: Option[Clock.Deadline]) =
    submit(request, AdmissionPolicy.Reject, priority, deadline)
end AvailablePool
