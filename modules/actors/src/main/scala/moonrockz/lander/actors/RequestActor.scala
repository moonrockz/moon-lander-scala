package moonrockz.lander.actors

import kyo.*

final private[actors] case class RequestEnvelope[Req, Res](
    request: Req,
    reply: Reply[Res]
)

/** An actor that answers each typed request with the result of one async handler without exposing
  * protocol enums, reply plumbing, or queued requests on `close`.
  */
trait RequestActor[Req, Res]:
  /** Unique identity of the underlying responder actor. */
  def address: ActorAddress

  /** Current lifecycle status of the responder actor. */
  def status: ActorStatus < Sync

  /** Send a request and await the responder's typed reply under `wait`. */
  def ask(
      request: Req,
      wait: WaitPolicy = WaitPolicy.default
  ): Res < (Async & Abort[ActorError])

  /** Absence means the deadline expired. Closure and handler failure stay typed. */
  final def tryAsk(
      request: Req,
      wait: WaitPolicy = WaitPolicy.default
  ): Maybe[Res] < (Async & Abort[ActorError]) =
    Abort.run[ActorError](ask(request, wait)).map {
      case Result.Failure(ActorError.TimedOut(_)) => Absent
      case result => Abort.get(result).map(Present(_))
    }

  /** Immediately close the responder's mailbox without exposing queued requests or replies. */
  def close: Unit < Sync

  /** Seal the mailbox, process admitted requests, and await terminal completion. */
  def drain: ActorEnd < Async

  /** Cancel the responder, discard pending requests, and await cleanup and termination. */
  def cancel: ActorEnd < Async

  /** Wait for the responder to reach its terminal `ActorEnd` outcome. */
  def join: ActorEnd < Async
end RequestActor

private[actors] object RequestActor:
  def fromActor[Req, Res](actor: Actor[RequestEnvelope[Req, Res]]): RequestActor[Req, Res] =
    new RequestActor[Req, Res]:
      def address: ActorAddress = actor.address
      def status: ActorStatus < Sync = actor.status
      def ask(request: Req, wait: WaitPolicy): Res < (Async & Abort[ActorError]) =
        actor.ref.ask[Res](reply => RequestEnvelope(request, reply), wait)
      def close: Unit < Sync = actor.close.unit
      def drain: ActorEnd < Async = actor.drain
      def cancel: ActorEnd < Async = actor.cancel
      def join: ActorEnd < Async = actor.join
