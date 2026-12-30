package moonrockz.lander.actors

import kyo.{Admission as _, *}

final case class InvalidPoolSize(input: Int)
opaque type PoolSize = Int
object PoolSize:
  def of(n: Int): Result[InvalidPoolSize, PoolSize] =
    if n >= 1 && n <= 64 then Result.succeed(n) else Result.fail(InvalidPoolSize(n))
  extension (size: PoolSize)
    def value: Int = size
    def slot(hash: Long): Int = java.lang.Long.remainderUnsigned(hash, size.toLong).toInt

enum Routing[-Q]:
  case RoundRobin
  case Keyed(hash: Q => Long)

enum CallPriority:
  case Interactive, Batch

enum WorkerError:
  case Stopping, Busy, Expired, TimedOut, AdmissionTimedOut
  case Failed(cause: Throwable)

trait Router[M]:
  /** Wait for admission to the chosen actor only. */
  def send(message: M): Unit < (Async & Abort[ActorError])

  /** Return the selected admission outcome immediately without redirecting on rejection. */
  def trySend(message: M): Admission < Sync

  /** Build one message and ask the selected member with its ordinary reply policy. */
  def ask[A](
      build: Reply[A] => M,
      wait: WaitPolicy = WaitPolicy.default
  ): A < (Async & Abort[ActorError])

/** A slot creates an in-memory session on demand. Each release is synchronous. */
final case class WorkerSession[Q, A](
    invoke: Q => A < (Async & Abort[Throwable]),
    initialize: () => Unit < (Async & Abort[Throwable]) = () => (),
    release: () => Unit < Sync = () => ()
)

trait WorkerPool[Q, A]:
  /** Submit once. An absolute deadline covers queueing, session startup and the invocation. */
  def call(
      request: Q,
      priority: CallPriority = CallPriority.Batch,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[WorkerError])

  /** Count waiting jobs across all slots, excluding work already selected. */
  def pendingCount: Int < Sync

  /** Stop admission, release outstanding callers and await session cleanup. */
  def shutdown: Unit < Async

private[actors] object LocalWorkers:
  private def selector[M](size: PoolSize, routing: Routing[M]): (M => Int < Sync) < Sync =
    AtomicInt.init(0).map { cursor => (m: M) =>
      routing match
        case Routing.RoundRobin => cursor.getAndUpdate(i => (i + 1) % size.value)
        case Routing.Keyed(hash) => Sync.defer(size.slot(hash(m)))
    }

  // Select on the fully built message, then bind its reply to the chosen actor's ask.
  final private class Forward[A] extends Reply[A]:
    private var port = Option.empty[Reply[A]]
    def bind(reply: Reply[A]): Unit = synchronized { port = Some(reply) }
    def send(value: A) =
      Sync.defer(synchronized(port).fold[ReplyOutcome < Sync](ReplyOutcome.Expired)(_.send(value)))

  def router[M](
      members: Vector[ActorRef[M]],
      routing: Routing[M]
  ): Router[M] < (Sync & Abort[InvalidPoolSize]) =
    Abort.get(PoolSize.of(members.size)).map { size =>
      selector(size, routing).map { select =>
        new Router[M]:
          def send(message: M) = select(message).map(i => members(i).send(message))
          def trySend(message: M) = select(message).map(i => members(i).trySend(message))
          def ask[A](build: Reply[A] => M, wait: WaitPolicy) = Sync.defer {
            val port = new Forward[A]
            val message = build(port)
            select(message).map(i =>
              members(i).ask[A](
                reply =>
                  port.bind(reply);
                  message
                ,
                wait
              )
            )
          }
      }
    }

  def pool[Q, A](size: PoolSize, pending: MailboxCapacity, routing: Routing[Q])(
      create: Int => WorkerSession[Q, A]
  ): WorkerPool[Q, A] < (Scope & Sync) =
    for
      select <- selector(size, routing)
      slots <- Kyo.foreach(Vector.tabulate(size.value)(identity)) { index =>
        Channel.init[Unit](1).map { wake =>
          val slot = new WorkerSlot[Q, A](pending, wake, () => create(index))
          Scope
            .acquireRelease(Fiber.initUnscoped(slot.run))(task => slot.stop.andThen(task.getResult))
            .map(task => slot -> task)
        }
      }
      result <- Scope.acquireRelease(Sync.defer {
        new WorkerPool[Q, A]:
          def call(request: Q, priority: CallPriority, deadline: Option[Clock.Deadline]) =
            select(request).map(i => slots(i)._1.submit(request, priority, deadline))
          def pendingCount = Kyo.foreach(slots)(_._1.pendingCount).map(_.sum)
          def shutdown = Kyo
            .foreachDiscard(slots)(_._1.stop)
            .andThen(Kyo.foreachDiscard(slots)(_._2.uninterruptible.map(_.getResult.unit)))
      })(_.shutdown)
    yield result
end LocalWorkers
