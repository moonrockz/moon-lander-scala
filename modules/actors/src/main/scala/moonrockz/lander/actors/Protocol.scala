package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Capacity must be positive. Preserve the rejected value for diagnostics. */
final case class InvalidCapacity(input: Int)
opaque type MailboxCapacity = Int
object MailboxCapacity:
  val default: MailboxCapacity = 128
  def of(input: Int): Result[InvalidCapacity, MailboxCapacity] =
    if input > 0 then Result.succeed(input) else Result.fail(InvalidCapacity(input))
  extension (capacity: MailboxCapacity) def value: Int = capacity

enum MailboxPolicy:
  case Bounded(capacity: MailboxCapacity)
  case Unbounded

object MailboxPolicy:
  val default: MailboxPolicy = Bounded(MailboxCapacity.default)

enum Admission:
  case Accepted, Full, Closed

enum WaitPolicy:
  case Within(limit: TimeLimit)
  case UntilStopped

object WaitPolicy:
  val default: WaitPolicy = Within(
    TimeLimit.ofSeconds(30).getOrElse(sys.error("invalid default wait"))
  )

enum ActorError:
  case Closed
  case DestinationClosed
  case TimedOut(limit: TimeLimit)
  case Failed(cause: Throwable)

enum ActorEnd:
  case Completed, MailboxClosed, Cancelled
  case Failed(cause: Throwable)

/** Typed outcome of a waiting send on a custom `Destination`. */
enum SendOutcome derives CanEqual:
  case Admitted, Rejected

enum ActorStatus:
  case Running, Closing
  case Ended(outcome: ActorEnd)

enum Next[+S]:
  case Continue(state: S)
  case Stop

enum ReplyOutcome:
  case Delivered, Expired

/** One-shot destination, suitable for a case of a message enum. */
trait Reply[-A]:
  def send(value: A): ReplyOutcome < Sync

trait ActorRef[M]:
  /** Wrap events in a protocol case. Use a pure, non-blocking constructor. */
  def eventTarget(wrap: ActorEvent => M): EventTarget

  /** Adapt this mailbox reference into a zero-queue contravariant `Destination[M]`. */
  final def toDestination: Destination[M] = Destination.fromActor(this)
  def address: ActorAddress
  def queuedCount: Int < Sync
  def waitingSenders: Int < Sync
  def trySend(message: M): Admission < Sync
  def send(message: M): Unit < (Async & Abort[ActorError])

  /** Forward both arguments when wrapping a reference. A custom mailbox signals when it parks and
    * records admission in the same step as accepting the message.
    */
  def sendTick(message: M, admission: TimerAdmission): Unit < (Async & Abort[ActorError])
  def ask[A](
      build: Reply[A] => M,
      wait: WaitPolicy = WaitPolicy.default
  ): A < (Async & Abort[ActorError])

  /** Absence means the deadline expired. Closure and failure stay typed. */
  final def tryAsk[A](
      build: Reply[A] => M,
      wait: WaitPolicy = WaitPolicy.default
  ): Maybe[A] < (Async & Abort[ActorError]) =
    Abort.run[ActorError](ask(build, wait)).map {
      case Result.Failure(ActorError.TimedOut(_)) => Absent
      case result => Abort.get(result).map(Present(_))
    }
end ActorRef

/** Keep lifecycle authority with the owner. Share only ref with producers. */
trait Actor[M]:
  def ref: ActorRef[M]
  final def address: ActorAddress = ref.address
  def status: ActorStatus < Sync
  def join: ActorEnd < Async
  def close: Maybe[Vector[M]] < Sync
  def drain: ActorEnd < Async
  def cancel: ActorEnd < Async

/** Operations available to a contextual receive loop. */
trait ActorContext[M]:
  /** Starts in the handler's Scope inherit the parent channel. */
  def runtime: ActorRuntime

  /** Child owner scope tied to this actor's lifetime. Exiting or failing the actor cancels and
    * joins every child started in this scope before parent `join` returns.
    */
  def scope: ActorScope

  /** Send-only reference to this actor itself. */
  def self: ActorRef[M]

  /** Try the tail of this mailbox without waiting for room. Rejections follow the payload policy.
    */
  def reenqueue(message: M): Admission < Sync
end ActorContext

trait ActorRuntime:
  /** Start a scoped program with one consumer and one timer table. */
  def receive[M, K](
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None
  )(
      program: ActorInbox[M, K] => Unit < (Scope & Async & Abort[Throwable])
  ): Actor[M] < (Scope & Sync)

  /** Start an actor with one typed timer table bound to its lifetime. */
  def startTimed[S, M, K](initial: S, mailbox: MailboxPolicy = MailboxPolicy.default)(
      handle: (ActorTimers[K, M], S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Sync & Scope)

  def start[S, M](
      initial: S,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      onStop: () => Unit < Sync = () => (),
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Scope & Sync)

  /** Initialize before announcement. The handler's scope spans the entire receive loop. */
  def startWith[S, M](
      initial: => S < (Async & Abort[Throwable]),
      mailbox: MailboxPolicy = MailboxPolicy.default,
      onStop: () => Unit < Sync = () => (),
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
  ): Actor[M] < (Scope & Async & Abort[Throwable])

  /** Serialize state transformations. A service never encodes closures. */
  final def create[S](initial: S): Actor[S => S] < (Scope & Sync) =
    start[S, S => S](initial)((state, update) => Next.Continue(update(state)))

  /** Only the protocol request can be disclosed, never its reply port. */
  final def respond[Q, A](payload: PayloadPolicy[Q] = PayloadPolicy.default)(
      answer: Q => A < (Async & Abort[Throwable])
  ): Actor[ActorRequest[Q, A]] < (Scope & Sync) =
    start[Unit, ActorRequest[Q, A]]((), payload = payload.contramap(_.value)) { (_, request) =>
      answer(request.value).map(request.reply.send).andThen(Next.Continue(()))
    }
end ActorRuntime

/** A responder's request and its one-shot reply destination. */
final case class ActorRequest[Q, A](value: Q, reply: Reply[A])
