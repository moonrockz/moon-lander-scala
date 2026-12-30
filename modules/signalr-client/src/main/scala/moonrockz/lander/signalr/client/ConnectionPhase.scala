package moonrockz.lander.signalr.client

import kyo.{Absent, Maybe, Present, Result}
import moonrockz.lander.signalr.*

/** The upload streams that a call of the client opens. The client declares methods with at most
  * one.
  */
private[client] enum UploadStreams(val count: Int) derives CanEqual:
  case NoStream extends UploadStreams(0)
  case OneStream extends UploadStreams(1)

/** What a client connection can hold now.
  *
  * Only a live connection has a protocol state, so no message can be made once the protocol ended.
  * A closing connection has no place for a call either, so no call can be added after the close
  * failed the ones that were there. The steps are pure and total; one atomic reference holds the
  * value, and only the fiber that owns the connection takes the `close` step.
  */
private[client] enum ConnectionPhase:
  /** The protocol runs, from the handshake on. A protocol state that closed is never kept here. */
  case Live(protocol: ProtocolState, pending: Map[InvocationId, Pending])

  /** A message of the server ended the protocol, and the close has not begun. `farewell` is the
    * Close message that answers a message that breaks the protocol.
    */
  case Ended(farewell: Vector[HubFrame], pending: Map[InvocationId, Pending])

  /** The close has begun. */
  case Closing

  /** Read one text of the server. The answer to a text that ends the protocol is not in the
    * outputs: it stays here for the close, which is the only writer of it.
    */
  def receive(text: String): (ConnectionPhase, Vector[Output]) =
    this match
      case Live(protocol, pending) =>
        val (next, outputs) = protocol.receive(text)
        if next.isClosed then
          (Ended(ConnectionPhase.frames(outputs), pending), outputs.filterNot(isFrame))
        else (Live(next, pending), outputs)
      case Ended(_, _) | Closing => (this, Vector.empty)

  /** Start a call to the hub. The place for its answer is there in the same step, so no answer and
    * no close can come between. Gives `Absent` when the connection takes no call any more.
    */
  def call(
      mode: CallMode,
      name: MethodName,
      arguments: Vector[HubValue],
      entry: Maybe[Pending],
      uploads: UploadStreams = UploadStreams.NoStream
  ): (ConnectionPhase, Maybe[(Invoked, Vector[Output])]) =
    this match
      case Live(protocol, pending) =>
        protocol.call(mode, name, arguments, uploads.count) match
          case Result.Success((next, invoked, outputs)) =>
            val waiting = (invoked.invocationId, entry) match
              case (Some(id), Present(waits)) => pending.updated(id, waits)
              case _ => pending
            (Live(next, waiting), Present((invoked, outputs)))
          case _ => (this, Absent)
      case Ended(_, _) | Closing => (this, Absent)

  /** Take a protocol step that writes a message. A step that the protocol refuses changes nothing
    * and gives no output.
    */
  def advance(
      step: ProtocolState => Result[UsageError, (ProtocolState, Vector[Output])]
  ): (ConnectionPhase, Vector[Output]) =
    this match
      case Live(protocol, pending) =>
        step(protocol) match
          case Result.Success((next, outputs)) => (Live(next, pending), outputs)
          case _ => (this, Vector.empty)
      case Ended(_, _) | Closing => (this, Vector.empty)

  /** What waits for the answer to the call `id`. */
  def waiting(id: InvocationId): Option[Pending] =
    this match
      case Live(_, pending) => pending.get(id)
      case Ended(_, pending) => pending.get(id)
      case Closing => None

  /** Number of calls that wait for an answer. */
  def openCalls: Int =
    this match
      case Live(_, pending) => pending.size
      case Ended(_, pending) => pending.size
      case Closing => 0

  /** Take out what waits for the answer to the call `id`. */
  def settle(id: InvocationId): (ConnectionPhase, Option[Pending]) =
    this match
      case Live(protocol, pending) => (Live(protocol, pending - id), pending.get(id))
      case Ended(farewell, pending) => (Ended(farewell, pending - id), pending.get(id))
      case Closing => (Closing, None)

  /** Begin the close, and give back all that the connection held. A second close gives nothing.
    *
    * A server that went silent, or whose WebSocket is gone, gets no Close message.
    */
  def close(cause: CloseCause): (ConnectionPhase, ConnectionPhase.Held) =
    def held(farewell: => Vector[HubFrame], pending: Map[InvocationId, Pending]) =
      val message = cause match
        case CloseCause.TimedOut | CloseCause.TransportLost(_) => Vector.empty
        case CloseCause.Stopped | CloseCause.ServerClosed | CloseCause.ProtocolViolation(_) =>
          farewell
      ConnectionPhase.Held(message, pending.values.toVector)
    this match
      case Live(protocol, pending) =>
        (Closing, held(ConnectionPhase.frames(protocol.close()._2), pending))
      case Ended(farewell, pending) => (Closing, held(farewell, pending))
      case Closing => (Closing, ConnectionPhase.Held(Vector.empty, Vector.empty))

  private def isFrame(output: Output): Boolean =
    output match
      case Output.Send(_) => true
      case _ => false
end ConnectionPhase

private[client] object ConnectionPhase:
  /** What a connection held when its close began: the Close message to write, and the open calls.
    */
  final case class Held(farewell: Vector[HubFrame], calls: Vector[Pending])

  /** The messages to write among `outputs`, in their order. */
  def frames(outputs: Vector[Output]): Vector[HubFrame] =
    outputs.collect { case Output.Send(frame) => frame }
