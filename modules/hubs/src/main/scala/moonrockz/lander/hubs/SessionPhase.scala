package moonrockz.lander.hubs

import kyo.Fiber
import moonrockz.lander.signalr.*

/** Why a session ends, and what its `Close` message tells the client. */
final private[hubs] case class SessionClose(
    cause: DisconnectCause,
    closeError: Option[String] = None,
    allowReconnect: Boolean = false
) derives CanEqual

/** An invocation that a session accepted and whose handler has not finished.
  *
  * `cancel` ends it at any time. A call that still waits for its turn never starts, and a handler
  * that runs is interrupted. So nobody has to know which of the two it is.
  *
  * `uploads` holds the upload streams that the call reads, each with the buffer of its items. Only
  * this call reads them, so a stream ID that a later call uses again never leads its handler to the
  * items of another call.
  */
final private[hubs] class OpenCall(
    val call: Call,
    val cancel: Fiber.Promise[Unit, Any],
    val uploads: Map[StreamId, HubRuntime.UploadBuffer]
):
  /** The upload streams that the call reads, in the order of its invocation. */
  def uploadIds: Vector[StreamId] = call.streamIds.filter(uploads.contains)

/** The place where a call from the hub to the client gets its answer. */
private[hubs] type ClientReply = Fiber.Promise[Either[ClientCallError, Outcome], Any]

/** What a hub session can hold now.
  *
  * Only an open session holds calls and awaited replies. A closing session has no place for them,
  * so nothing can be added after the close released what was there. The steps are pure and total;
  * one atomic reference holds the value, and only the fiber that owns the session takes the `close`
  * step.
  */
private[hubs] enum SessionPhase:
  case Open(calls: Set[OpenCall], replies: Map[InvocationId, ClientReply])
  case Closing

  /** Accept a call, or answer `false` when the session closes. */
  def accept(call: OpenCall): (SessionPhase, Boolean) =
    this match
      case Open(calls, replies) => (Open(calls + call, replies), true)
      case Closing => (Closing, false)

  /** Forget a call whose handler finished. */
  def end(call: OpenCall): SessionPhase =
    this match
      case Open(calls, replies) => Open(calls - call, replies)
      case Closing => Closing

  /** Wait for the client's answer to `id`, or answer `false` when the session closes. */
  def expect(id: InvocationId, reply: ClientReply): (SessionPhase, Boolean) =
    this match
      case Open(calls, replies) => (Open(calls, replies.updated(id, reply)), true)
      case Closing => (Closing, false)

  /** Take out the reply that waits for `id`. */
  def settle(id: InvocationId): (SessionPhase, Option[ClientReply]) =
    this match
      case Open(calls, replies) => (Open(calls, replies - id), replies.get(id))
      case Closing => (Closing, None)

  /** Begin the close, and give back all that the session held. A second close gives nothing. */
  def close: (SessionPhase, SessionPhase.Held) =
    this match
      case Open(calls, replies) =>
        (Closing, SessionPhase.Held(calls.toVector, replies.values.toVector))
      case Closing => (Closing, SessionPhase.Held(Vector.empty, Vector.empty))

  /** The open call that the client named `id`. */
  def callOf(id: InvocationId): Option[OpenCall] =
    this match
      case Open(calls, _) => calls.find(_.call.invocationId.contains(id))
      case Closing => None

  /** Number of accepted calls that have not finished. A closing session counts none. */
  def openCalls: Int =
    this match
      case Open(calls, _) => calls.size
      case Closing => 0
end SessionPhase

private[hubs] object SessionPhase:
  /** What a session held when its close began. */
  final case class Held(calls: Vector[OpenCall], replies: Vector[ClientReply])

  val Initial: SessionPhase = Open(Set.empty, Map.empty)
