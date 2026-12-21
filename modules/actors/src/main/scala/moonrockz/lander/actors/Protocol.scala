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
  case TimedOut(limit: TimeLimit)
  case Failed(cause: Throwable)

enum ActorEnd:
  case Completed, Cancelled
  case Failed(cause: Throwable)

enum ActorStatus:
  case Running, Closing
  case Ended(outcome: ActorEnd)

enum Next[+S]:
  case Continue(state: S)
  case Stop

enum ReplyOutcome:
  case Delivered, Expired

/** Local identity only. Holding an address gives no send or lifecycle authority. */
final class ActorAddress

/** One-shot destination, suitable for a case of a message enum. */
trait Reply[-A]:
  def send(value: A): ReplyOutcome < Sync

trait ActorRef[M]:
  def address: ActorAddress
  def queuedCount: Int < Sync
  def waitingSenders: Int < Sync
  def trySend(message: M): Admission < Sync
  def send(message: M): Unit < (Async & Abort[ActorError])
  // Record a final timer admission independently of the sender fiber's completion.
  private[actors] def sendFinal(
      message: M,
      marker: AdmissionMarker
  ): Unit < (Async & Abort[ActorError]) =
    send(message).ensureMap(_ => marker.record())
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

trait ActorRuntime:
  def start[S, M](
      initial: S,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      onStop: () => Unit < Sync = () => ()
  )(
      handle: (S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Scope & Sync)
