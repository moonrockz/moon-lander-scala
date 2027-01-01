package moonrockz.lander.actors

import kyo.*

/** The committed result after the scoped program and its cleanup have ended. */
enum ReceiveEnd[+A]:
  case Finished(value: A)
  case MailboxClosed, Cancelled
  case Failed(cause: Throwable)

  private[actors] def lifecycle: ActorEnd = this match
    case Finished(_) => ActorEnd.Completed
    case MailboxClosed => ActorEnd.MailboxClosed
    case Cancelled => ActorEnd.Cancelled
    case Failed(cause) => ActorEnd.Failed(cause)

  private[actors] def cancelled: ReceiveEnd[A] = this match
    case Failed(_) => this
    case _ => Cancelled

  private[actors] def afterCleanup(cleanup: Result[Throwable, Unit]): ReceiveEnd[A] = this match
    case Failed(_) => this
    case _ => cleanup.foldError(_ => this, error => Failed(error.failureOrPanic))
end ReceiveEnd

trait ReceiveRuntime:
  def startReceive[M, A](
      program: Receive[M, A],
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None
  ): ReceiveActor[M, A] < (Scope & Sync)

trait ReceiveActor[M, A]:
  def ref: ActorRef[M]
  final def address: ActorAddress = ref.address
  def status: ActorStatus < Sync
  def join: ReceiveEnd[A] < Async
  def close: Maybe[Vector[M]] < Sync
  def drain: ReceiveEnd[A] < Async
  def cancel: ReceiveEnd[A] < Async

  final private[actors] def plain: Actor[M] =
    val owner = this
    new Actor[M]:
      def ref = owner.ref
      def status = owner.status
      def join = owner.join.map(_.lifecycle)
      def close = owner.close
      def drain = owner.drain.map(_.lifecycle)
      def cancel = owner.cancel.map(_.lifecycle)
end ReceiveActor
