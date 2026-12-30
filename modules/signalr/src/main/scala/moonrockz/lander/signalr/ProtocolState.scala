package moonrockz.lander.signalr

import kyo.Result

/** Endpoint role in a SignalR connection. */
enum Role derives CanEqual:
  case Client
  case Server

/** Kind of a SignalR call: single-result invocation or server-streaming invocation. */
enum CallKind derives CanEqual:
  case Single
  case Stream

/** Local call mode when initiating an outgoing call from an endpoint. */
enum CallMode derives CanEqual:
  case Blocking
  case NonBlocking
  case Streaming

/** An incoming call dispatched by the protocol state machine to a hub or client handler. */
final case class Call(
    invocationId: Option[InvocationId],
    kind: CallKind,
    target: MethodName,
    arguments: Vector[HubValue],
    streamIds: Vector[StreamId],
    headers: Headers
) derives CanEqual

/** Identifiers allocated for an outgoing local call. */
final case class Invoked(
    invocationId: Option[InvocationId],
    streamIds: Vector[StreamId]
) derives CanEqual

/** Pure step output emitted by `ProtocolState`. */
enum Output derives CanEqual:
  case Send(frame: HubFrame)
  case HandshakeCompleted
  case HandshakeFailed(error: String)
  case Dispatch(call: Call)
  case ItemReceived(invocationId: InvocationId, item: HubValue)
  case Completed(invocationId: InvocationId, outcome: Outcome)
  case UploadItem(streamId: StreamId, item: HubValue)
  case UploadEnded(streamId: StreamId, error: Option[String])
  case CancelRequested(invocationId: InvocationId)
  case CloseReceived(close: HubMessage.Close)
  case Violation(error: ProtocolError)
  case Closed

/** Target server profile governing `.NET 10` vs `.NET 11` / `MoonLander` cancel behavior. */
enum PeerProfile derives CanEqual:
  case MoonLander
  case DotNet10
  case DotNet11

  /** True when the peer accepts `CancelInvocation` for the given `CallKind`. */
  def acceptsCancel(kind: CallKind): Boolean = (this, kind) match
    case (DotNet10, CallKind.Single) => false
    case _ => true

/** Pure, immutable SignalR Hub Protocol v1 endpoint state machine.
  *
  * Client and server call IDs remain independent across opposite call directions (`started` vs
  * `received`). Within a single wire direction, incoming `streamIds` are enforced disjoint from
  * each other, open incoming `received` invocations, and open outgoing `started` invocations so
  * `StreamItem` and `Completion` messages can never be misrouted.
  */
final class ProtocolState private (
    val role: Role,
    private[signalr] val phase: ProtocolState.Phase,
    private val frames: FrameBuffer,
    private val nextCounter: Long,
    private val started: Map[InvocationId, CallKind],
    private val received: Map[InvocationId, ProtocolState.ReceivedCall],
    private val uploadsIn: Set[StreamId],
    // Each outgoing upload stream that has not sent its end.
    private val uploadsOut: Map[StreamId, ProtocolState.UploadOut],
    private val maxMessageSize: Option[SizeLimit],
    private val maxMessageDepth: DepthLimit
):
  import ProtocolState.*

  /** True when the handshake succeeded and the connection has not closed. */
  def isOpen: Boolean = phase == Phase.Open

  /** True when the connection has ended. */
  def isClosed: Boolean = phase == Phase.Closed

  /** Count of open incoming peer calls awaiting our `Completion`. */
  def openCalls: Int = received.size

  /** Count of open outgoing calls awaiting the peer's `Completion`. */
  def pendingCalls: Int = started.size

  /** Count of open incoming peer upload streams awaiting `Completion`. */
  def openUploadCount: Int = uploadsIn.size

  private def copyState(
      phase: Phase = this.phase,
      frames: FrameBuffer = this.frames,
      nextCounter: Long = this.nextCounter,
      started: Map[InvocationId, CallKind] = this.started,
      received: Map[InvocationId, ReceivedCall] = this.received,
      uploadsIn: Set[StreamId] = this.uploadsIn,
      uploadsOut: Map[StreamId, UploadOut] = this.uploadsOut
  ): ProtocolState =
    new ProtocolState(
      role = role,
      phase = phase,
      frames = frames,
      nextCounter = nextCounter,
      started = started,
      received = received,
      uploadsIn = uploadsIn,
      uploadsOut = uploadsOut,
      maxMessageSize = maxMessageSize,
      maxMessageDepth = maxMessageDepth
    )

  /** Feed an incoming transport text chunk into the state machine.
    *
    * A closed state ignores further input. Per-message `SizeLimit` applies to each individual
    * unframed message (excluding `0x1E`) and immediately to any incomplete trailing fragment.
    */
  def receive(chunk: String): (ProtocolState, Vector[Output]) =
    if phase == Phase.Closed then (this, Vector.empty)
    else
      val outputs = Vector.newBuilder[Output]
      val (nextFrames, messages) = frames.push(chunk)
      var state = copyState(frames = nextFrames)
      var i = 0
      while i < messages.length && state.phase != Phase.Closed do
        val msg = messages(i)
        val sizeExceeded = state.maxMessageSize.exists { limit =>
          val size = Utf8.byteLength(msg)
          if size > limit.toBytes then
            state = state.violation(ProtocolError.MessageTooLarge(limit.toBytes, size), outputs)
            true
          else false
        }
        if !sizeExceeded then
          state =
            if state.phase == Phase.Handshake then state.receiveHandshake(msg, outputs)
            else state.receiveMessage(msg, outputs)
        i += 1
      if state.phase != Phase.Closed then
        state.maxMessageSize.foreach { limit =>
          val pendingSize = state.frames.pendingUtf8Length
          if pendingSize > limit.toBytes then
            state =
              state.violation(ProtocolError.MessageTooLarge(limit.toBytes, pendingSize), outputs)
        }
      (state, outputs.result())

  private def violation(
      error: ProtocolError,
      outputs: scala.collection.mutable.Builder[Output, Vector[Output]]
  ): ProtocolState =
    outputs += Output.Violation(error)
    if phase == Phase.Open then
      outputs += Output.Send(
        HubMessage.Close(error = Some(error.message), allowReconnect = false).toFrame
      )
    outputs += Output.Closed
    copyState(phase = Phase.Closed)

  private def receiveHandshake(
      text: String,
      outputs: scala.collection.mutable.Builder[Output, Vector[Output]]
  ): ProtocolState =
    role match
      case Role.Server =>
        HandshakeRequest.parse(text, maxMessageDepth) match
          case Result.Success(req) =>
            val response = HandshakeResponse.forRequest(req)
            outputs += Output.Send(response.toFrame)
            response match
              case HandshakeResponse.Accepted =>
                outputs += Output.HandshakeCompleted
                copyState(phase = Phase.Open)
              case HandshakeResponse.Refused(_) =>
                outputs += Output.Closed
                copyState(phase = Phase.Closed)
          case Result.Failure(err) =>
            val reported =
              if HubMessage.parse(text, maxMessageDepth).isSuccess then
                ProtocolError.MessageBeforeHandshake
              else err
            outputs += Output.Violation(reported)
            outputs += Output.Closed
            copyState(phase = Phase.Closed)
          case Result.Panic(_) =>
            outputs += Output.Violation(ProtocolError.InvalidJson("handshake parse panic", 0))
            outputs += Output.Closed
            copyState(phase = Phase.Closed)
      case Role.Client =>
        HandshakeResponse.parse(text, maxMessageDepth) match
          case Result.Success(HandshakeResponse.Accepted) =>
            outputs += Output.HandshakeCompleted
            copyState(phase = Phase.Open)
          case Result.Success(HandshakeResponse.Refused(errText)) =>
            outputs += Output.HandshakeFailed(errText)
            outputs += Output.Closed
            copyState(phase = Phase.Closed)
          case Result.Failure(err) =>
            outputs += Output.Violation(err)
            outputs += Output.Closed
            copyState(phase = Phase.Closed)
          case Result.Panic(_) =>
            outputs += Output.Violation(ProtocolError.InvalidJson("handshake parse panic", 0))
            outputs += Output.Closed
            copyState(phase = Phase.Closed)
  end receiveHandshake

  private def openIncomingUploads(
      ids: Vector[StreamId],
      incomingInvId: Option[InvocationId]
  ): Result[ProtocolError, ProtocolState] =
    var uploads = uploadsIn
    var i = 0
    while i < ids.length do
      val sid = ids(i)
      val asInv = InvocationId.fromStreamId(sid)
      // Must be disjoint from existing uploadsIn, incoming received IDs (including this call's ID),
      // and open outgoing started IDs (same wire direction for StreamItem/Completion).
      if uploads.contains(sid) || received.contains(asInv) || incomingInvId.contains(asInv) ||
        started.contains(asInv)
      then return Result.fail(ProtocolError.StreamIdInUse(sid))
      uploads = uploads + sid
      i += 1
    Result.succeed(copyState(uploadsIn = uploads))
  end openIncomingUploads

  private def receiveMessage(
      text: String,
      outputs: scala.collection.mutable.Builder[Output, Vector[Output]]
  ): ProtocolState =
    applyMessage(text, outputs) match
      case Result.Success(next) => next
      case Result.Failure(err) => violation(err, outputs)
      case Result.Panic(_) =>
        violation(ProtocolError.InvalidJson("message parse panic", 0), outputs)

  private def applyMessage(
      text: String,
      outputs: scala.collection.mutable.Builder[Output, Vector[Output]]
  ): Result[ProtocolError, ProtocolState] =
    HubMessage.parse(text, maxMessageDepth).flatMap {
      case HubMessage.Invocation(idOpt, target, args, streamIds, headers) =>
        val withRec: Result[ProtocolError, ProtocolState] = idOpt match
          case None => Result.succeed(this)
          case Some(id) =>
            if received.contains(id) || uploadsIn.contains(StreamId.fromInvocationId(id)) then
              Result.fail(ProtocolError.InvocationIdInUse(id))
            else
              Result.succeed(
                copyState(received = received.updated(id, ReceivedCall(CallKind.Single, false)))
              )
        withRec.flatMap(_.openIncomingUploads(streamIds, idOpt)).map { next =>
          outputs += Output.Dispatch(Call(idOpt, CallKind.Single, target, args, streamIds, headers))
          next
        }

      case HubMessage.StreamInvocation(id, target, args, streamIds, headers) =>
        if role != Role.Server then Result.fail(ProtocolError.UnexpectedMessage(4))
        else if received.contains(id) || uploadsIn.contains(StreamId.fromInvocationId(id)) then
          Result.fail(ProtocolError.InvocationIdInUse(id))
        else
          copyState(received = received.updated(id, ReceivedCall(CallKind.Stream, false)))
            .openIncomingUploads(streamIds, Some(id))
            .map { next =>
              outputs += Output.Dispatch(
                Call(Some(id), CallKind.Stream, target, args, streamIds, headers)
              )
              next
            }

      case HubMessage.StreamItem(id, item, _) =>
        val sid = StreamId.fromInvocationId(id)
        if uploadsIn.contains(sid) then
          outputs += Output.UploadItem(sid, item)
          Result.succeed(this)
        else
          started.get(id) match
            case None => Result.fail(ProtocolError.UnknownInvocation(id))
            case Some(CallKind.Single) => Result.fail(ProtocolError.StreamItemForInvocation(id))
            case Some(CallKind.Stream) =>
              outputs += Output.ItemReceived(id, item)
              Result.succeed(this)

      case HubMessage.Completion(id, outcome, _) =>
        val sid = StreamId.fromInvocationId(id)
        if uploadsIn.contains(sid) then
          outcome match
            case Outcome.Result(_) =>
              Result.fail(ProtocolError.ResultAfterStreamItems(id))
            case Outcome.Error(msg) =>
              outputs += Output.UploadEnded(sid, Some(msg))
              Result.succeed(copyState(uploadsIn = uploadsIn - sid))
            case Outcome.NoResult =>
              outputs += Output.UploadEnded(sid, None)
              Result.succeed(copyState(uploadsIn = uploadsIn - sid))
        else
          started.get(id) match
            case None => Result.fail(ProtocolError.UnknownInvocation(id))
            case Some(CallKind.Stream) if outcome.isInstanceOf[Outcome.Result] =>
              Result.fail(ProtocolError.ResultAfterStreamItems(id))
            case Some(_) =>
              outputs += Output.Completed(id, outcome)
              // The hub reads no item of the uploads of the invocation any more. Their ends are
              // still owed, so the hub can forget the streams.
              Result.succeed(
                copyState(
                  started = started - id,
                  uploadsOut = uploadsOut.map {
                    case (stream, UploadOut.Sending(Some(owner))) if owner == id =>
                      stream -> UploadOut.Ending
                    case kept => kept
                  }
                )
              )
        end if

      case HubMessage.CancelInvocation(id, _) =>
        received.get(id) match
          case Some(call) if !call.cancelled =>
            outputs += Output.CancelRequested(id)
            Result.succeed(copyState(received = received.updated(id, call.copy(cancelled = true))))
          case _ =>
            // Unknown, finished, or duplicate cancel: ignore per SignalR spec.
            Result.succeed(this)

      case HubMessage.Ping =>
        Result.succeed(this)

      case close: HubMessage.Close =>
        outputs += Output.CloseReceived(close)
        outputs += Output.Closed
        Result.succeed(copyState(phase = Phase.Closed))
    }

  private def sendFrame(msg: HubMessage): Result[UsageError, (ProtocolState, Vector[Output])] =
    if phase != Phase.Open then Result.fail(UsageError.NotOpen)
    else Result.succeed((this, Vector(Output.Send(msg.toFrame))))

  private def nextAvailableCallId(counter0: Long): (InvocationId, Long) =
    var c = counter0
    while true do
      val id = role match
        case Role.Client => InvocationId.fromCounter(c)
        case Role.Server => InvocationId.fromServerCounter(c)
      c += 1L
      val sid = StreamId.fromInvocationId(id)
      if !started.contains(id) && !uploadsOut.contains(sid) && !uploadsIn.contains(sid) then
        return (id, c)
    (InvocationId.fromCounter(c), c + 1L)

  private def nextAvailableStreamId(
      counter0: Long,
      taken: Set[StreamId]
  ): (StreamId, Long) =
    var c = counter0
    while true do
      val sid = StreamId.fromCounter(c)
      c += 1L
      val inv = InvocationId.fromStreamId(sid)
      if !started.contains(inv) && !uploadsOut.contains(sid) && !uploadsIn.contains(sid) &&
        !taken.contains(sid)
      then return (sid, c)
    (StreamId.fromCounter(c), c + 1L)

  /** Initiate an outgoing call to the peer. */
  def call(
      mode: CallMode,
      target: MethodName,
      arguments: Vector[HubValue],
      uploads: Int = 0,
      headers: Headers = Headers.Empty
  ): Result[UsageError, (ProtocolState, Invoked, Vector[Output])] =
    if phase != Phase.Open then Result.fail(UsageError.NotOpen)
    else if mode == CallMode.Streaming && role != Role.Client then
      Result.fail(UsageError.StreamFromServer)
    else
      var counter = nextCounter
      val invIdOpt: Option[InvocationId] =
        if mode == CallMode.NonBlocking then None
        else
          val (id, nextC) = nextAvailableCallId(counter)
          counter = nextC
          Some(id)

      val uploadCount = math.max(0, uploads)
      val sidsBuilder = Vector.newBuilder[StreamId]
      var nextUploadsOut = uploadsOut
      var newlyAllocated = Set.empty[StreamId]
      invIdOpt.foreach(id => newlyAllocated += StreamId.fromInvocationId(id))
      var i = 0
      while i < uploadCount do
        val (sid, nextC) = nextAvailableStreamId(counter, newlyAllocated)
        counter = nextC
        newlyAllocated += sid
        nextUploadsOut += (sid -> UploadOut.Sending(invIdOpt))
        sidsBuilder += sid
        i += 1
      val sids = sidsBuilder.result()

      val built: (HubMessage, Map[InvocationId, CallKind]) = (mode, invIdOpt) match
        case (CallMode.Streaming, Some(id)) =>
          (
            HubMessage.StreamInvocation(id, target, arguments, sids, headers),
            started.updated(id, CallKind.Stream)
          )
        case (_, Some(id)) =>
          (
            HubMessage.Invocation(Some(id), target, arguments, sids, headers),
            started.updated(id, CallKind.Single)
          )
        case (_, None) =>
          (
            HubMessage.Invocation(None, target, arguments, sids, headers),
            started
          )
      val (msg, nextStarted) = built

      val nextState =
        copyState(nextCounter = counter, started = nextStarted, uploadsOut = nextUploadsOut)
      Result.succeed((nextState, Invoked(invIdOpt, sids), Vector(Output.Send(msg.toFrame))))

  /** Send a `CancelInvocation` for an open outgoing invocation. */
  def cancel(invocationId: InvocationId): Result[UsageError, (ProtocolState, Vector[Output])] =
    if phase != Phase.Open then Result.fail(UsageError.NotOpen)
    else if !started.contains(invocationId) then
      Result.fail(UsageError.UnknownInvocation(invocationId))
    else sendFrame(HubMessage.CancelInvocation(invocationId))

  /** Send one `StreamItem` for an open incoming streaming call (dropped silently if cancelled). */
  def sendItem(
      invocationId: InvocationId,
      item: HubValue
  ): Result[UsageError, (ProtocolState, Vector[Output])] =
    if phase != Phase.Open then Result.fail(UsageError.NotOpen)
    else
      received.get(invocationId) match
        case None => Result.fail(UsageError.UnknownCall(invocationId))
        case Some(call) if call.kind != CallKind.Stream =>
          Result.fail(UsageError.NotAStream(invocationId))
        case Some(call) if call.cancelled =>
          Result.succeed((this, Vector.empty))
        case Some(_) =>
          sendFrame(HubMessage.StreamItem(invocationId, item))

  /** Send the final `Completion` for an open incoming call (including cancelled calls). */
  def complete(
      invocationId: InvocationId,
      outcome: Outcome
  ): Result[UsageError, (ProtocolState, Vector[Output])] =
    if phase != Phase.Open then Result.fail(UsageError.NotOpen)
    else
      received.get(invocationId) match
        case None => Result.fail(UsageError.UnknownCall(invocationId))
        case Some(call) if call.kind == CallKind.Stream && outcome.isInstanceOf[Outcome.Result] =>
          Result.fail(UsageError.ResultForStream(invocationId))
        case Some(_) =>
          copyState(received = received - invocationId)
            .sendFrame(HubMessage.Completion(invocationId, outcome))

  /** Send one item on an open outgoing upload stream. A stream whose invocation completed takes no
    * item any more.
    */
  def uploadItem(
      streamId: StreamId,
      item: HubValue
  ): Result[UsageError, (ProtocolState, Vector[Output])] =
    if phase != Phase.Open then Result.fail(UsageError.NotOpen)
    else
      uploadsOut.get(streamId) match
        case Some(UploadOut.Sending(_)) =>
          sendFrame(HubMessage.StreamItem(InvocationId.fromStreamId(streamId), item))
        case Some(UploadOut.Ending) | None => Result.fail(UsageError.UnknownStream(streamId))

  /** End an outgoing upload stream with optional error text. A stream whose invocation completed
    * first is ended this way too, once.
    */
  def endUpload(
      streamId: StreamId,
      error: Option[String] = None
  ): Result[UsageError, (ProtocolState, Vector[Output])] =
    if phase != Phase.Open then Result.fail(UsageError.NotOpen)
    else if !uploadsOut.contains(streamId) then Result.fail(UsageError.UnknownStream(streamId))
    else
      val outcome = error.fold[Outcome](Outcome.NoResult)(Outcome.Error(_))
      copyState(uploadsOut = uploadsOut - streamId)
        .sendFrame(HubMessage.Completion(InvocationId.fromStreamId(streamId), outcome))

  /** Send a `Ping` frame. */
  def ping: Result[UsageError, (ProtocolState, Vector[Output])] =
    sendFrame(HubMessage.Ping)

  /** Send a `Close` frame (if open) and transition to `Closed`. Idempotent when already closed. */
  def close(
      error: Option[String] = None,
      allowReconnect: Boolean = false
  ): (ProtocolState, Vector[Output]) =
    if phase == Phase.Closed then (this, Vector.empty)
    else
      val out = Vector.newBuilder[Output]
      if phase == Phase.Open then
        out += Output.Send(HubMessage.Close(error, allowReconnect).toFrame)
      out += Output.Closed
      (copyState(phase = Phase.Closed), out.result())
end ProtocolState

object ProtocolState:
  private[signalr] enum Phase derives CanEqual:
    case Handshake
    case Open
    case Closed

  final private[signalr] case class ReceivedCall(kind: CallKind, cancelled: Boolean)

  /** An outgoing upload stream that has not sent its end. */
  private[signalr] enum UploadOut derives CanEqual:
    /** Items go out. `owner` is the invocation of the stream. A non-blocking invocation has no ID,
      * so its uploads have no owner and no completion that stops their items.
      */
    case Sending(owner: Option[InvocationId])

    /** The invocation of the stream completed. No item goes out any more, only the end. */
    case Ending

  /** Create a server-side `ProtocolState` waiting for the client handshake request. */
  def server(
      maxMessageSize: SizeLimit = SizeLimit.DefaultMessageSize,
      maxMessageDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): ProtocolState =
    new ProtocolState(
      role = Role.Server,
      phase = Phase.Handshake,
      frames = FrameBuffer.Empty,
      nextCounter = 0L,
      started = Map.empty,
      received = Map.empty,
      uploadsIn = Set.empty,
      uploadsOut = Map.empty,
      maxMessageSize = Some(maxMessageSize),
      maxMessageDepth = maxMessageDepth
    )

  /** Create a client-side `ProtocolState` along with the initial JSON v1 handshake frame. */
  def client(
      maxMessageSize: Option[SizeLimit] = None,
      maxMessageDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): (ProtocolState, Vector[Output]) =
    val state = new ProtocolState(
      role = Role.Client,
      phase = Phase.Handshake,
      frames = FrameBuffer.Empty,
      nextCounter = 0L,
      started = Map.empty,
      received = Map.empty,
      uploadsIn = Set.empty,
      uploadsOut = Map.empty,
      maxMessageSize = maxMessageSize,
      maxMessageDepth = maxMessageDepth
    )
    (state, Vector(Output.Send(HandshakeRequest.JsonV1.toFrame)))
  end client
end ProtocolState

/** An event produced by one side of a `MemoryPair`. */
final case class PairEvent(role: Role, output: Output) derives CanEqual

/** Pure in-memory client/server `ProtocolState` pair for deterministic protocol testing. */
final case class MemoryPair(clientState: ProtocolState, serverState: ProtocolState):
  /** Run an action on the client state and deliver all emitted frames back and forth. */
  def onClient[E](
      step: ProtocolState => Result[E, (ProtocolState, Vector[Output])]
  ): Result[E, (MemoryPair, Vector[PairEvent])] =
    step(clientState).map { case (nextClient, outputs) =>
      MemoryPair.deliver(MemoryPair(nextClient, serverState), Role.Client, outputs)
    }

  /** Run an action on the server state and deliver all emitted frames back and forth. */
  def onServer[E](
      step: ProtocolState => Result[E, (ProtocolState, Vector[Output])]
  ): Result[E, (MemoryPair, Vector[PairEvent])] =
    step(serverState).map { case (nextServer, outputs) =>
      MemoryPair.deliver(MemoryPair(clientState, nextServer), Role.Server, outputs)
    }

  /** Convenience helper to start a client call and deliver its wire frame to the server. */
  def clientCall(
      mode: CallMode,
      target: MethodName,
      arguments: Vector[HubValue],
      uploads: Int = 0,
      headers: Headers = Headers.Empty
  ): Result[UsageError, (MemoryPair, Invoked, Vector[PairEvent])] =
    clientState.call(mode, target, arguments, uploads, headers).map {
      case (nextClient, invoked, outputs) =>
        val (nextPair, events) =
          MemoryPair.deliver(MemoryPair(nextClient, serverState), Role.Client, outputs)
        (nextPair, invoked, events)
    }
end MemoryPair

object MemoryPair:
  /** Connect a fresh client and server pair through the JSON v1 handshake. */
  def connect(
      serverMaxSize: SizeLimit = SizeLimit.DefaultMessageSize,
      serverMaxDepth: DepthLimit = DepthLimit.DefaultMessageDepth,
      clientMaxSize: Option[SizeLimit] = None,
      clientMaxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): (MemoryPair, Vector[PairEvent]) =
    val (c, cOut) = ProtocolState.client(clientMaxSize, clientMaxDepth)
    val s = ProtocolState.server(serverMaxSize, serverMaxDepth)
    deliver(MemoryPair(c, s), Role.Client, cOut)

  private def deliver(
      initial: MemoryPair,
      sender: Role,
      initialOutputs: Vector[Output]
  ): (MemoryPair, Vector[PairEvent]) =
    val events = Vector.newBuilder[PairEvent]
    val queue = scala.collection.mutable.Queue.empty[(Role, HubFrame)]
    var pair = initial

    def enqueueOutputs(from: Role, outs: Vector[Output]): Unit =
      outs.foreach { out =>
        events += PairEvent(from, out)
        out match
          case Output.Send(frame) => queue.enqueue((from, frame))
          case _ => ()
      }

    enqueueOutputs(sender, initialOutputs)
    while queue.nonEmpty do
      val (from, frame) = queue.dequeue()
      from match
        case Role.Client =>
          val (nextS, sOut) = pair.serverState.receive(frame.text)
          pair = pair.copy(serverState = nextS)
          enqueueOutputs(Role.Server, sOut)
        case Role.Server =>
          val (nextC, cOut) = pair.clientState.receive(frame.text)
          pair = pair.copy(clientState = nextC)
          enqueueOutputs(Role.Client, cOut)
    (pair, events.result())
  end deliver
end MemoryPair
