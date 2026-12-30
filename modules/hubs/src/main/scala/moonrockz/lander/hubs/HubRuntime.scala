package moonrockz.lander.hubs

import kyo.{Hub as _, *}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.*

/** Configuration for an in-memory Kyo `HubRuntime`.
  *
  * `onConnectedGrace` is the time that an `onConnected` handler gets to finish when its session
  * closes while it runs. Nothing limits the handler while the session is open.
  * `onDisconnectedTimeout` is the time that an `onDisconnected` handler has. A handler that passes
  * its time is cancelled. A stop of the runtime waits for both, so it can take the sum of the two.
  *
  * `parallelCalls` is the number of calls of one connection that run at one time. A call of a
  * method that takes an upload stream is not counted: it starts at once, so the session can read
  * its items. `maxUploadStreams` bounds those calls instead. It is the number of upload streams of
  * one connection that are open, and also the number that calls which have not answered hold. A
  * client that opens more is closed, and a call that would hold more is refused with an error.
  * `maxUploadItems` is the number of items of one upload stream that wait for their handler; a
  * client that sends more waits for room.
  */
final case class HubOptions(
    maxMessageSize: SizeLimit = SizeLimit.DefaultMessageSize,
    maxMessageDepth: DepthLimit = DepthLimit.DefaultMessageDepth,
    outgoingQueueLimit: CountLimit = CountLimit.DefaultOutgoingMessages,
    parallelCalls: CountLimit = CountLimit.DefaultParallelCalls,
    maxUploadStreams: CountLimit = CountLimit.DefaultUploadStreams,
    maxUploadItems: CountLimit = CountLimit.DefaultUploadItems,
    keepAliveInterval: TimeLimit = SignalRTimeDefaults.KeepAlive,
    clientTimeout: TimeLimit = SignalRTimeDefaults.ClientTimeout,
    handshakeTimeout: TimeLimit = SignalRTimeDefaults.HandshakeTimeout,
    onConnectedGrace: TimeLimit = SignalRTimeDefaults.OnConnectedGrace,
    onDisconnectedTimeout: TimeLimit = SignalRTimeDefaults.OnDisconnectedTimeout,
    detailedErrors: Boolean = false
) derives CanEqual

object HubOptions:
  /** Default SignalR hub runtime options matching ASP.NET Core / Moon-Lander defaults. */
  val Default: HubOptions = HubOptions()

/** Result of a graceful drain: the connections that had completed their handshake and were closed,
  * and the invocations that were still open at the drain time limit and were cancelled.
  */
final case class DrainReport(connections: Int, cancelled: Int) derives CanEqual

/** In-memory framed text transport pipe representing one client's side of a hub connection. */
final class FramePipe private[hubs] (
    val connectionId: ConnectionId,
    private val clientToServer: Channel[String],
    private val dequeueFrame: () => Option[HubFrame] < Async,
    private val closedPromise: Fiber.Promise[DisconnectCause, Any],
    private val violate: String => Unit < Async,
    private val transportGone: Unit < Sync
):
  /** Send a raw text chunk (zero, one, or more `0x1E`-framed messages) to the server. */
  def sendChunk(chunk: String): Unit < Async =
    Abort.run[Closed](clientToServer.put(chunk)).unit

  /** Receive the next frame written by the server, draining queued control/Close frames before
    * returning `None`.
    */
  def receiveFrame: Option[HubFrame] < Async =
    dequeueFrame()

  /** Close the client side of the transport pipe. The session ends as closed by the client when it
    * reads the end, also when an upload item waited for its handler until now.
    */
  def closeTransport: Unit < Async =
    // One step for an interrupt: a closed input whose session was not told would leave a reader
    // that waits for room in an upload buffer.
    Sync.ensure(clientToServer.closeDiscard.andThen(transportGone))(())

  /** End the session because the transport saw input that the hub protocol cannot carry, such as a
    * binary WebSocket message on a JSON connection. An open session gets a `Close` message with
    * `detail`, and the hub gets a disconnect with a protocol violation cause.
    */
  def protocolViolation(detail: String): Unit < Async =
    violate(detail)

  /** Wait until the server session finishes and reports its `DisconnectCause`. */
  def awaitClosed: DisconnectCause < Async =
    // The wait goes through a fiber that an interrupt cannot reach: an interrupt of a fiber that
    // waits on the promise itself would complete it for every other waiter.
    closedPromise.uninterruptible.map(_.get)

  /** How many waits for the end of the session were started. A test reads it to know that a waiter
    * reached its wait, where a clock could only guess.
    */
  private[hubs] def closeWaits: Int < Sync = closedPromise.waiters
end FramePipe

/** Scoped in-memory Kyo runtime hosting a compiled `Hub` over `FramePipe` connections. */
final class HubRuntime private (
    val hub: Hub,
    val options: HubOptions,
    private val stateRef: AtomicRef[HubRuntime.RuntimeState],
    private val drainWakeRef: AtomicRef[Fiber.Promise[Unit, Any]]
):
  import HubRuntime.*
  import KeepAliveLoop.updateRef

  private val hubBackend: Backend = new Backend:
    def send(target: Target, method: MethodName, arguments: Vector[HubValue]): Unit < Async =
      for
        state <- stateRef.get
        targets = state.membership.resolve(target)
        _ <- Kyo.foreachDiscard(targets) { cid =>
          state.sessions.get(cid) match
            case Some(session) => session.enqueueHubSend(method, arguments)
            case None => ()
        }
      yield ()

    def invoke[R](
        connectionId: ConnectionId,
        method: MethodName,
        arguments: Vector[HubValue]
    )(read: Outcome => R < Abort[ClientCallError]): R < (Async & Abort[ClientCallError]) =
      stateRef.get.map(_.sessions.get(connectionId)).map {
        case None => Abort.fail(ClientCallError.Disconnected(connectionId))
        case Some(session) =>
          // The session that answered holds the secrets, also after it closed, so no second
          // lookup can miss them.
          session.invokeClient(method, arguments).map { outcome =>
            Abort.run[ClientCallError](read(outcome)).map {
              case Result.Failure(error) => Abort.fail(session.redactCallError(error))
              case other => Abort.get(other)
            }
          }
      }

    def join(connectionId: ConnectionId, group: GroupName): Unit < Async =
      updateRef(stateRef)(s => s.copy(membership = s.membership.join(connectionId, group)))

    def leave(connectionId: ConnectionId, group: GroupName): Unit < Async =
      updateRef(stateRef)(s => s.copy(membership = s.membership.leave(connectionId, group)))

    def readUpload[A](streamId: StreamId)(
        read: HubValue => A < Abort[HubFailure]
    ): Option[A] < (Async & Abort[HubFailure]) =
      Abort.fail(HubFailure.Unexpected("readUpload is only valid within an active session context"))

  /** Wake a waiting drain so it reads the sessions again. A no-op outside a drain. */
  private val notifyDrain: Unit < Sync =
    stateRef.get.map { s =>
      if s.draining then drainWakeRef.get.map(_.completeUnitDiscard) else ()
    }

  /** Hub-wide client addressing proxy usable from outside hub handlers. */
  val clients: Clients = new Clients(hubBackend)

  /** Hub-wide group manager. */
  val groups: GroupManager = new GroupManager(hubBackend)

  /** Number of currently connected active sessions. */
  def connectionCount: Int < Sync = stateRef.get.map(_.membership.connectionCount)

  /** Number of currently non-empty groups. */
  def groupCount: Int < Sync = stateRef.get.map(_.membership.groupCount)

  /** Invocations that sessions accepted and whose handlers have not finished: running, or queued
    * behind a running one, with or without an invocation ID. A drain waits for this to reach zero.
    */
  def openInvocations: Int < Sync =
    stateRef.get.map(s => Kyo.foreach(s.allSessions.toVector)(_.openCalls).map(_.sum))

  /** Sessions whose reader waits for room in an upload buffer. A test reads it to know that a
    * reader reached its wait, where a clock could only guess.
    */
  private[hubs] def waitingReaders: Int < Sync =
    stateRef.get.map(s => Kyo.foreach(s.allSessions.toVector)(_.readerWaits).map(_.count(identity)))

  /** Open a new in-memory framed connection to this hub.
    *
    * If `connectionId` is already reserved by an active or handshaking session, the duplicate pipe
    * closes immediately with `DisconnectCause.ProtocolViolation` without disturbing the live
    * session. While the runtime drains, or after a drain, a new pipe closes immediately with
    * `DisconnectCause.ServerStopped`.
    *
    * `secrets` are the tokens of the connection. Each of them is replaced in a text of the client
    * that reaches the hub program: the error of a Close message, of a client result, or of an
    * upload stream, the error of a client result or an upload item that does not decode, and the
    * detail of a protocol violation.
    */
  def connect(
      connectionId: ConnectionId,
      identity: Identity = Identity.Anonymous,
      secrets: Vector[String] = Vector.empty
  ): FramePipe < Async =
    for
      now <- Clock.now
      c2s <- Channel.initUnscoped[String](256)
      closedPromise <- Fiber.Promise.init[DisconnectCause, Any]
      protoRef <- AtomicRef.init(
        ProtocolState.server(options.maxMessageSize, options.maxMessageDepth)
      )
      keepAliveRef <- AtomicRef.init(
        KeepAlive.create(
          openedAtMillis = now.toJava.toEpochMilli,
          interval = options.keepAliveInterval,
          timeout = options.clientTimeout,
          handshakeTimeout = options.handshakeTimeout
        )
      )
      keepAliveSignal <- KeepAliveSignal.init
      sendQueueRef <- AtomicRef.init(QueueState.Empty)
      sendSignal <- Fiber.Promise.init[Unit, Any]
      sendSignalRef <- AtomicRef.init(sendSignal)
      streamSpace <- Fiber.Promise.init[Unit, Any]
      streamSpaceRef <- AtomicRef.init(streamSpace)
      phaseRef <- AtomicRef.init(SessionPhase.Initial)
      closeRequested <- Fiber.Promise.init[SessionClose, Any]
      uploadsRef <- AtomicRef.init(Map.empty[StreamId, HeldUpload])
      session = new Session(
        connectionId = connectionId,
        identity = identity,
        secrets = secrets,
        hub = hub,
        options = options,
        runtimeStateRef = stateRef,
        hubBackend = hubBackend,
        c2s = c2s,
        closedPromise = closedPromise,
        protoRef = protoRef,
        keepAliveRef = keepAliveRef,
        keepAliveSignal = keepAliveSignal,
        sendQueueRef = sendQueueRef,
        sendSignalRef = sendSignalRef,
        streamSpaceRef = streamSpaceRef,
        phaseRef = phaseRef,
        closeRequested = closeRequested,
        uploadsRef = uploadsRef,
        notifyDrain = notifyDrain
      )
      opened <- Fiber.Promise.init[Unit, Any]
      // The session belongs to its own fiber from the first step. An interrupt of this `connect`
      // cannot leave a reserved ID with nobody to free it. The empty scope around the start cuts
      // the session off from the caller: a Kyo scope also closes each scope that was opened below
      // it, even one on an unscoped fiber, so the end of the caller would tear the session down.
      _ <- Scope.run(Fiber.initUnscoped(session.run(opened)))
      _ <- opened.get
    yield new FramePipe(
      connectionId,
      c2s,
      () => session.receiveOutgoingFrame,
      closedPromise,
      detail =>
        session.requestClose(
          SessionClose(DisconnectCause.ProtocolViolation(detail), Some(detail))
        ),
      session.transportGone
    )

  /** Close all active and pending sessions with `DisconnectCause.ServerStopped` and
    * `allowReconnect = true`, and wait until each of them ended.
    *
    * All sessions close at the same time. A session ends after its running handlers ended and its
    * `onDisconnected` returned, which has `HubOptions.onDisconnectedTimeout`. That also holds for a
    * session that another path began to close. An `onConnected` that still runs has
    * `HubOptions.onConnectedGrace` to finish first. An interrupt of this call ends only the wait.
    * An `onConnected` or an `onDisconnected` that calls `stop` waits for itself, until its time
    * passes.
    */
  def stop: Unit < Async =
    stateRef.get.map(state => closeAll(state.allSessions.toVector))

  /** Refuse new pipes from now on, and end every session. */
  private def shutDown: Unit < Async =
    updateRef(stateRef)(_.copy(draining = true)).andThen(stop)

  private def closeAll(sessions: Vector[Session]): Unit < Async =
    Kyo
      .foreachDiscard(sessions)(
        _.requestClose(SessionClose(DisconnectCause.ServerStopped, allowReconnect = true))
      )
      .andThen(Kyo.foreachDiscard(sessions)(_.awaitClosed.unit))

  /** Stop gracefully: refuse new pipes and new invocations, wait on `Clock` until every session has
    * no open invocation and no queued stream or hub message, or until `limit`, then close every
    * session with a `Close` message that permits a reconnect.
    *
    * An open invocation is one a session accepted whose handler has not finished, running or
    * queued, with or without an invocation ID. A drain that ends before the limit queues each
    * `Close` after every stream item and `Completion`. At the limit the invocations still open are
    * cancelled and counted.
    */
  def drain(limit: TimeLimit): DrainReport < Async =
    def quiet: Boolean < Sync =
      stateRef.get.map { s =>
        Kyo.foreach(s.allSessions.toVector)(_.isQuiet).map(_.forall(identity))
      }

    def awaitQuiet(expired: AtomicBoolean, sleeper: Fiber[Unit, Any]): Boolean < Async =
      for
        fresh <- Fiber.Promise.init[Unit, Any]
        // Install the wake promise before the sessions are read, so no change is lost.
        _ <- drainWakeRef.set(fresh)
        isQuiet <- quiet
        timedOut <- expired.get
        result <- (if isQuiet then true
                   else if timedOut then false
                   else
                     for
                       done <- Fiber.Promise.init[Unit, Any]
                       _ <- fresh.onComplete(_ => done.completeUnitDiscard)
                       _ <- sleeper.onComplete(_ => done.completeUnitDiscard)
                       _ <- done.get
                       again <- awaitQuiet(expired, sleeper)
                     yield again
        ) : Boolean < Async
      yield result

    for
      _ <- updateRef(stateRef)(_.copy(draining = true))
      finished <- Scope.run {
        for
          expired <- AtomicBoolean.init(false)
          sleeper <- Fiber.init(Async.sleep(limit.toKyoDuration).andThen(expired.set(true)))
          result <- awaitQuiet(expired, sleeper)
          _ <- sleeper.interruptAwait
        yield result
      }
      state <- stateRef.get
      sessions = state.allSessions.toVector
      cancelled <- (if finished then 0
                    else Kyo.foreach(sessions)(_.openCalls).map(_.sum)): Int < Sync
      _ <- closeAll(sessions)
    yield DrainReport(state.sessions.size, cancelled)
    end for
  end drain
end HubRuntime

object HubRuntime:
  import KeepAliveLoop.{modifyRef, updateRef}

  /** Completion error of an invocation that arrives while the runtime drains. */
  val StoppingError: String = "The server is stopping and accepts no new invocation."

  /** Failure of a handler that reads an upload stream whose connection ended before the stream. */
  val UploadCutShort: String = "The connection ended before the upload stream did."

  /** Failure of a handler that reads an upload stream that its call does not have. */
  def noUploadStream(stream: StreamId): String =
    s"The call has no upload stream '${stream.value}'."

  /** Completion error of a call whose upload streams the connection has no room for: calls that
    * have not answered hold `limit` streams already.
    */
  def uploadStreamsInUse(limit: CountLimit): String =
    s"Upload streams in use exceed maximum limit of ${limit.toInt}"

  /** Completion error of a call that names an upload stream which a call that has not answered
    * still reads.
    */
  def uploadStreamStillRead(stream: StreamId): String =
    s"The upload stream '${stream.value}' is still read by a call that has not ended."

  final private[hubs] case class RuntimeState(
      membership: Membership,
      sessions: Map[ConnectionId, Session],
      reservedIds: Set[ConnectionId],
      allSessions: Set[Session],
      draining: Boolean = false
  )

  /** What the outgoing queue of a session still takes. */
  private[hubs] enum Intake derives CanEqual:
    /** Every kind of frame. */
    case Open

    /** No more hub messages: the client is too slow, and its session is about to close. */
    case Evicting

    /** Nothing. The frames that are queued can still be read. */
    case Closed

  /** What a read of an outgoing queue found. */
  private[hubs] enum Taken derives CanEqual:
    /** A reply, a `Close`, a Ping or a message from the hub. */
    case Message(frame: HubFrame)

    /** A stream item or the end of a stream. It made room for the next item. */
    case OfStream(frame: HubFrame)

    /** Nothing yet. */
    case Empty

    /** Nothing, and nothing more comes. */
    case Ended

  /** What became of a frame that was offered to an outgoing queue. */
  private[hubs] enum Offer derives CanEqual:
    case Queued, Full, Refused

  final private[hubs] case class QueueState(
      protocolFrames: Vector[HubFrame],
      streamFrames: Vector[HubFrame],
      hubSends: Vector[HubFrame],
      intake: Intake
  ):
    /** Add a reply, a Ping or a `Close`. */
    def reply(frame: HubFrame): QueueState =
      if intake == Intake.Closed then this else copy(protocolFrames = protocolFrames :+ frame)

    /** Add the `Completion` of a stream behind its items. */
    def endStream(frame: HubFrame): QueueState =
      if intake == Intake.Closed then this else copy(streamFrames = streamFrames :+ frame)

    /** Add a stream item when there is room for it. */
    def offerItem(frame: HubFrame): (QueueState, Offer) =
      if intake == Intake.Closed then (this, Offer.Refused)
      else if streamFrames.length < QueueState.StreamBackpressureLimit then
        (copy(streamFrames = streamFrames :+ frame), Offer.Queued)
      else (this, Offer.Full)

    /** Add messages from the hub to the client, all of them or none. */
    def offerSends(frames: Vector[HubFrame], limit: Int): (QueueState, Offer) =
      if intake != Intake.Open then (this, Offer.Refused)
      else if hubSends.length + frames.length > limit then (this, Offer.Full)
      else (copy(hubSends = hubSends ++ frames), Offer.Queued)

    /** Take out the next frame: replies first, then stream items, then messages from the hub. The
      * frames that were queued before the close still come out after it.
      */
    def take: (QueueState, Taken) =
      if protocolFrames.nonEmpty then
        (copy(protocolFrames = protocolFrames.tail), Taken.Message(protocolFrames.head))
      else if streamFrames.nonEmpty then
        (copy(streamFrames = streamFrames.tail), Taken.OfStream(streamFrames.head))
      else if hubSends.nonEmpty then (copy(hubSends = hubSends.tail), Taken.Message(hubSends.head))
      else (this, if intake == Intake.Closed then Taken.Ended else Taken.Empty)

    /** Drop the hub messages of a client that is too slow, and take no more of them. */
    def evict: QueueState =
      if intake == Intake.Open then copy(hubSends = Vector.empty, intake = Intake.Evicting)
      else this

    /** Take nothing more. */
    def close: QueueState = copy(intake = Intake.Closed)
  end QueueState

  private[hubs] object QueueState:
    val Empty: QueueState = QueueState(Vector.empty, Vector.empty, Vector.empty, Intake.Open)
    val StreamBackpressureLimit: Int = 16

  /** The calls of one session that can wait for their turn, as in the source.
    *
    * When more wait, the reader stops until a call starts, so no call is lost and the memory stays
    * bounded. Up to this limit the reader goes on, because a call that runs can need an answer, an
    * upload item or a cancel from the client.
    */
  private val WaitingCalls = 1024

  /** The calls with upload streams that wait for the fiber that starts them. It takes each one at
    * once, so this is only the room for a burst.
    */
  private val WaitingUploadCalls = 16

  /** The calls that wait for their turn on a lane. */
  final private[hubs] class LaneCalls(val queue: Channel[OpenCall])

  /** The calls that read an upload stream and wait for the fiber that starts each one at once. */
  final private[hubs] class UploadCalls(val queue: Channel[OpenCall])

  /** Where the reader of a session puts the calls that it accepted.
    *
    * `inTurn` feeds the lanes, which run at most `HubOptions.parallelCalls` calls at one time.
    * `atOnce` feeds the fiber that starts each call that reads an upload stream.
    */
  final private[hubs] class CallQueues(inTurn: LaneCalls, atOnce: UploadCalls):
    /** A call goes by what it reads, and it reads a stream only when its method takes one. So a
      * client cannot leave the lanes by sending a stream ID to another method.
      */
    def of(open: OpenCall): Channel[OpenCall] =
      if open.uploads.isEmpty then inTurn.queue else atOnce.queue

  final private[hubs] class UploadBuffer(
      val channel: Channel[Either[Option[String], HubValue]]
  )

  /** An upload stream that a call which has not answered holds. The call holds it until it answers,
    * which can be after the stream ended on the wire.
    */
  private[hubs] enum HeldUpload(val buffer: UploadBuffer):
    /** The client still sends the stream, so its items and its end go to the buffer. */
    case Receiving(of: UploadBuffer) extends HeldUpload(of)

    /** The stream ended on the wire, and its end is in the buffer. The client can use the ID for
      * another stream now. That is another stream, so nothing of it goes to this buffer.
      */
    case Ended(of: UploadBuffer) extends HeldUpload(of)

  /** What a session does with the upload streams of a call that arrives. */
  private[hubs] enum UploadHold:
    /** The client has more streams open than the session allows, so the session closes. */
    case TooManyOpen

    /** The call is refused and no handler runs: calls that have not answered hold as many streams
      * as the session allows.
      */
    case NoRoom

    /** The call is refused and no handler runs: a call that has not answered still reads `stream`.
      */
    case StillRead(stream: StreamId)

    /** The call goes on and reads `streams`. It reads none when its method takes none, and when it
      * has another number of streams than its method takes: the check of the contract refuses that
      * call at its turn.
      */
    case Reads(streams: Map[StreamId, UploadBuffer])
  end UploadHold

  /** Start a scoped `HubRuntime`. The end of the `Scope` stops all sessions, waits for them as
    * `HubRuntime.stop` does, and refuses each later pipe.
    */
  def start(hub: Hub, options: HubOptions = HubOptions.Default): HubRuntime < (Scope & Sync) =
    Scope.acquireRelease(
      for
        stateRef <- AtomicRef.init(RuntimeState(Membership.Empty, Map.empty, Set.empty, Set.empty))
        wake <- Fiber.Promise.init[Unit, Any]
        wakeRef <- AtomicRef.init(wake)
      yield new HubRuntime(hub, options, stateRef, wakeRef)
    )(_.shutDown)

  private val TooSlow = SessionClose(
    DisconnectCause.SlowClient,
    Some("Outgoing message queue limit exceeded for slow client.")
  )

  final private[hubs] class Session(
      val connectionId: ConnectionId,
      val identity: Identity,
      val secrets: Vector[String],
      val hub: Hub,
      val options: HubOptions,
      val runtimeStateRef: AtomicRef[RuntimeState],
      val hubBackend: Backend,
      val c2s: Channel[String],
      val closedPromise: Fiber.Promise[DisconnectCause, Any],
      val protoRef: AtomicRef[ProtocolState],
      val keepAliveRef: AtomicRef[KeepAlive],
      val keepAliveSignal: KeepAliveSignal,
      val sendQueueRef: AtomicRef[QueueState],
      val sendSignalRef: AtomicRef[Fiber.Promise[Unit, Any]],
      val streamSpaceRef: AtomicRef[Fiber.Promise[Unit, Any]],
      val phaseRef: AtomicRef[SessionPhase],
      val closeRequested: Fiber.Promise[SessionClose, Any],
      val uploadsRef: AtomicRef[Map[StreamId, HeldUpload]],
      val notifyDrain: Unit < Sync
  ):
    /** Replace each token of the connection in a text that the client sent. */
    private def redact(text: String): String =
      if secrets.isEmpty then text else Redaction.text(text, secrets)

    private def redactCause(cause: DisconnectCause): DisconnectCause =
      cause match
        case DisconnectCause.ClientClosed(error) => DisconnectCause.ClientClosed(error.map(redact))
        case DisconnectCause.ProtocolViolation(detail) =>
          DisconnectCause.ProtocolViolation(redact(detail))
        case DisconnectCause.TransportError(detail) =>
          DisconnectCause.TransportError(redact(detail))
        case other => other

    private def redactOutcome(outcome: Outcome): Outcome =
      outcome match
        case Outcome.Error(text) => Outcome.Error(redact(text))
        case other => other

    private def redactFailure(failure: HubFailure): HubFailure =
      failure match
        case HubFailure.HubError(text) => HubFailure.HubError(redact(text))
        case HubFailure.Unexpected(detail) => HubFailure.Unexpected(redact(detail))

    /** Replace each secret of this connection in the error of a client call that it answered. */
    def redactCallError(error: ClientCallError): ClientCallError =
      error match
        case ClientCallError.ClientFailed(text) => ClientCallError.ClientFailed(redact(text))
        case ClientCallError.DecodeFailed(codec) =>
          ClientCallError.DecodeFailed(Redaction.codecError(codec, secrets))
        case disconnected: ClientCallError.Disconnected => disconnected

    /** The backend of a handler. `own` holds the upload streams of its call. */
    private def backendOf(own: Map[StreamId, UploadBuffer]): Backend = new Backend:
      def send(target: Target, method: MethodName, arguments: Vector[HubValue]): Unit < Async =
        hubBackend.send(target, method, arguments)

      def invoke[R](
          cid: ConnectionId,
          method: MethodName,
          arguments: Vector[HubValue]
      )(read: Outcome => R < Abort[ClientCallError]): R < (Async & Abort[ClientCallError]) =
        hubBackend.invoke(cid, method, arguments)(read)

      def join(cid: ConnectionId, group: GroupName): Unit < Async =
        hubBackend.join(cid, group)

      def leave(cid: ConnectionId, group: GroupName): Unit < Async =
        hubBackend.leave(cid, group)

      def readUpload[A](streamId: StreamId)(
          read: HubValue => A < Abort[HubFailure]
      ): Option[A] < (Async & Abort[HubFailure]) =
        own.get(streamId) match
          // Not a stream of this call. A clean end here would pass for a whole upload.
          case None => Abort.fail(HubFailure.HubError(noUploadStream(streamId)))
          case Some(buf) =>
            Abort.run[Closed](buf.channel.take).map {
              case Result.Success(Right(hv)) =>
                // The uploads of a session are its own, so its secrets are the ones to replace.
                Abort.run[HubFailure](read(hv)).map {
                  case Result.Failure(failure) => Abort.fail(redactFailure(failure))
                  case other => Abort.get(other).map(Some(_))
                }
              case Result.Success(Left(Some(errMsg))) =>
                Abort.fail(HubFailure.HubError(errMsg))
              case Result.Success(Left(None)) => None
              // The buffer closed with no end of the stream in it: the call answered, or the
              // session or its transport ended first. A read after that must not pass for a whole
              // upload.
              case _ => Abort.fail(HubFailure.HubError(UploadCutShort))
            }

    /** The context of the connect and disconnect handlers, which read no upload stream. */
    private def context: HubContext =
      new HubContext(connectionId, identity, backendOf(Map.empty), Vector.empty)

    /** The context of the handler of `open`. */
    private def contextOf(open: OpenCall): HubContext =
      new HubContext(connectionId, identity, backendOf(open.uploads), open.uploadIds)

    /** Invocations that this session accepted and whose handlers have not finished. */
    def openCalls: Int < Sync = phaseRef.get.map(_.openCalls)

    /** True while the reader waits for room in an upload buffer. */
    def readerWaits: Boolean < Sync = keepAliveRef.get.map(_.peer == PeerWatch.Paused)

    /** True when a drain need not wait for this session: it is closing, or it has no open
      * invocation and no queued stream or hub message.
      */
    def isQuiet: Boolean < Sync =
      phaseRef.get.map {
        case SessionPhase.Closing => true
        case SessionPhase.Open(calls, _) =>
          sendQueueRef.get.map(queue =>
            calls.isEmpty && queue.streamFrames.isEmpty && queue.hubSends.isEmpty
          )
      }

    private def wakeReceiver: Unit < Sync =
      sendSignalRef.get.map(_.completeUnitDiscard)

    private def wakeStreamProducer: Unit < Sync =
      streamSpaceRef.get.map(_.completeUnitDiscard)

    /** Dequeue the next outgoing frame directly from `sendQueueRef` with exact queue bounds and
      * lossless draining of queued handshake refusal / `Close` frames after session close.
      */
    def receiveOutgoingFrame: Option[HubFrame] < Async =
      // One read gives the next frame, or says whether the queue is closed. A check for a frame
      // and a later check for the close could miss a frame that the session queued between them,
      // such as a handshake refusal that comes just before the close.
      def next(whenEmpty: => Option[HubFrame] < Async): Option[HubFrame] < Async =
        modifyRef(sendQueueRef)(_.take).map {
          case Taken.Message(frame) => notifyDrain.andThen(Some(frame))
          case Taken.OfStream(frame) =>
            wakeStreamProducer.andThen(notifyDrain).andThen(Some(frame))
          case Taken.Ended => None
          case Taken.Empty => whenEmpty
        }

      def loop: Option[HubFrame] < Async =
        next {
          Fiber.Promise.init[Unit, Any].map { fresh =>
            // The wake promise is in place before the second read, so no frame is missed.
            sendSignalRef.set(fresh).andThen(next(fresh.get.andThen(loop)))
          }
        }
      loop
    end receiveOutgoingFrame

    /** Enqueue a `StreamItem` frame with bounded backpressure (suspends producer if >= 16 queued,
      * never triggers `SlowClient` eviction, and preserves strict FIFO ordering before Completion).
      */
    private def enqueueStreamItemFrame(frame: HubFrame): Unit < Async =
      def attempt: Unit < Async =
        modifyRef(sendQueueRef)(_.offerItem(frame)).map {
          case Offer.Queued =>
            Clock.now
              .map(now => updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli)))
              .andThen(wakeReceiver)
          case Offer.Refused => ()
          case Offer.Full =>
            for
              fresh <- Fiber.Promise.init[Unit, Any]
              // With more than one call at a time, two producers can wait for space. The new
              // promise wakes the one before it, so a wake-up reaches every waiting producer.
              previous <- streamSpaceRef.getAndSet(fresh)
              _ <- fresh.onComplete(_ => previous.completeUnitDiscard)
              recheck <- sendQueueRef.get
              _ <- (if recheck.intake == Intake.Closed then ()
                    else if recheck.streamFrames.length < QueueState.StreamBackpressureLimit then
                      attempt
                    else fresh.get.andThen(attempt)) : Unit < Async
            yield ()
        }
      attempt
    end enqueueStreamItemFrame

    /** Enqueue a stream's terminal `Completion` directly behind any queued `StreamItem`s. */
    private def enqueueStreamCompletionFrame(frame: HubFrame): Unit < Sync =
      for
        now <- Clock.now
        _ <- updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli))
        _ <- updateRef(sendQueueRef)(_.endStream(frame))
        _ <- wakeReceiver
      yield ()

    private def enqueueProtocolFrame(frame: HubFrame): Unit < Sync =
      for
        now <- Clock.now
        _ <- updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli))
        _ <- updateRef(sendQueueRef)(_.reply(frame))
        _ <- wakeReceiver
      yield ()

    /** Drop the messages that a slow client did not read, and end its session. */
    private def evictSlow: Unit < Sync =
      updateRef(sendQueueRef)(_.evict).andThen(requestClose(TooSlow))

    def enqueueHubSend(method: MethodName, arguments: Vector[HubValue]): Unit < Async =
      val frame = HubMessage.Invocation(None, method, arguments).toFrame
      val limit = options.outgoingQueueLimit.toInt
      modifyRef(sendQueueRef)(_.offerSends(Vector(frame), limit)).map {
        case Offer.Queued =>
          Clock.now
            .map(now => updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli)))
            .andThen(wakeReceiver)
        // The request does not wait for the close, so a slow client never delays the others.
        case Offer.Full => evictSlow
        case Offer.Refused => ()
      }

    def invokeClient(
        method: MethodName,
        arguments: Vector[HubValue]
    ): Outcome < (Async & Abort[ClientCallError]) =
      for
        reply <- Fiber.Promise.init[Either[ClientCallError, Outcome], Any]
        callRes <- modifyRef(protoRef) { st =>
          st.call(CallMode.Blocking, method, arguments) match
            case Result.Success((next, invoked, outs)) => (next, Right((invoked, outs)))
            case Result.Failure(err) => (st, Left(err))
            case Result.Panic(_) => (st, Left(UsageError.NotOpen))
        }
        result <- callRes match
          case Left(_) =>
            Abort.fail(ClientCallError.Disconnected(connectionId))
          case Right((invoked, outs)) =>
            invoked.invocationId match
              case None => Abort.fail(ClientCallError.Disconnected(connectionId))
              case Some(invId) =>
                val limit = options.outgoingQueueLimit.toInt
                val sendFrames = outs.collect { case Output.Send(f) => f }
                val disconnected = ClientCallError.Disconnected(connectionId)
                modifyRef(phaseRef)(_.expect(invId, reply)).map {
                  case false => Abort.fail(disconnected)
                  case true =>
                    // The caller owns the wait: when it ends, for any reason, the place is free.
                    Sync.ensure(modifyRef(phaseRef)(_.settle(invId)).unit) {
                      modifyRef(sendQueueRef)(_.offerSends(sendFrames, limit)).map {
                        case Offer.Queued =>
                          Clock.now
                            .map(now => updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli)))
                            .andThen(wakeReceiver)
                            .andThen(reply.get)
                            .map {
                              case Right(outcome) => outcome
                              case Left(error) => Abort.fail(error)
                            }
                        case Offer.Full => evictSlow.andThen(Abort.fail(disconnected))
                        case Offer.Refused => Abort.fail(disconnected)
                      }
                    }
                }
      yield result

    /** The whole life of the session, on a fiber of its own that nobody can interrupt.
      *
      * Every other path only asks for the end with `requestClose`. So the clean-up runs once, in
      * one place, and no caller can stop it halfway. `opened` completes when the connection ID is
      * reserved or refused.
      */
    def run(opened: Fiber.Promise[Unit, Any]): Unit < Async =
      Abort
        .run[DisconnectCause] {
          Scope.run {
            Scope
              .acquireRelease(reserve)(_ => free)
              .andThen(opened.completeUnitDiscard)
              .andThen(serve)
          }
        }
        .map {
          case Result.Success(cause) => cause
          case Result.Failure(refusal) => refusal
          case Result.Panic(_) => DisconnectCause.ClosedByServer
        }
        .map(finish)
        .andThen(opened.completeUnitDiscard)

    /** Ask for the end of the session. The first request wins. The call never waits for the end, so
      * a handler or a loop of the session itself can make it.
      */
    def requestClose(close: SessionClose): Unit < Sync =
      // The cause goes to the hub program. The Close message goes back to the client as it is.
      closeRequested.completeDiscard(Result.succeed(close.copy(cause = redactCause(close.cause))))

    /** Wait until the session ended: its handlers and its `onDisconnected` are done, and its
      * connection ID is free.
      */
    def awaitClosed: DisconnectCause < Async =
      closedPromise.uninterruptible.map(_.get)

    /** Take the connection ID, unless the runtime drains or another session has it. */
    private def reserve: Unit < (Sync & Abort[DisconnectCause]) =
      modifyRef(runtimeStateRef) { rs =>
        if rs.draining then (rs, Some(DisconnectCause.ServerStopped))
        else if rs.reservedIds.contains(connectionId) then
          val msg = s"Connection ID '${connectionId.value}' is already in use."
          (rs, Some(DisconnectCause.ProtocolViolation(redact(msg))))
        else
          (
            rs.copy(
              reservedIds = rs.reservedIds + connectionId,
              allSessions = rs.allSessions + this
            ),
            None
          )
      }.map {
        case Some(refusal) => Abort.fail(refusal)
        case None => ()
      }

    private def free: Unit < Sync =
      updateRef(runtimeStateRef)(rs =>
        rs.copy(reservedIds = rs.reservedIds - connectionId, allSessions = rs.allSessions - this)
      )

    /** Serve the client until a close is asked for.
      *
      * The scope that ends after this releases in reverse order and waits for each step: it begins
      * the close, and then ends the timer, the calls, and last the reader. The reader owns the
      * membership and the pair of `onConnected` and `onDisconnected`, so `onDisconnected` runs when
      * no handler runs any more.
      */
    private def serve: DisconnectCause < (Async & Scope) =
      for
        laneCalls <- Channel.initUnscoped[OpenCall](WaitingCalls).map(new LaneCalls(_))
        uploadCalls <- Channel.initUnscoped[OpenCall](WaitingUploadCalls).map(new UploadCalls(_))
        reader <- Fiber.init(readerLoop(new CallQueues(laneCalls, uploadCalls)))
        // Kyo can interrupt a fiber at any step, also after the last effect of `onConnected` and
        // before its success is seen. So the reader ends by itself when its input is closed, and
        // only a connect handler that takes too long is interrupted.
        _ <- Scope.ensure(
          c2s.close.andThen(
            Deadline.within(options.onConnectedGrace)(
              reader.uninterruptible.map(_.useResult(_ => ()))
            )
          )
        )
        // A lane is not interrupted, because it waits for the end of the handler that it runs. It
        // ends by itself when the queue is closed.
        _ <- Scope.acquireRelease(
          Fiber.initUnscoped(lane(laneCalls, options.parallelCalls.toInt - 1))
        )(lanes => laneCalls.queue.close.andThen(lanes.getResult))
        // The same holds for the calls that read upload streams and for the fiber that starts them.
        _ <- Scope.acquireRelease(
          Fiber.initUnscoped(startUploadCalls(uploadCalls, Vector.empty))
        )(started => uploadCalls.queue.close.andThen(started.getResult))
        _ <- Fiber.init(timerLoop)
        _ <- Scope.ensure(beginClose)
        close <- closeRequested.get
      yield close.cause

    /** Queue the `Close` message, and end all that waits on this session. The message comes first,
      * so the client gets no late error of a call that the close cancels.
      *
      * This is a release, so it also has to work when the session ends with no request, after a
      * defect. Then the server closed it.
      */
    private def beginClose: Unit < Async =
      for
        _ <- requestClose(SessionClose(DisconnectCause.ClosedByServer))
        close <- closeRequested.get
        outs <- modifyRef(protoRef)(_.close(close.closeError, close.allowReconnect))
        _ <- Kyo.foreachDiscard(outs.collect { case Output.Send(f) => f })(enqueueProtocolFrame)
        held <- modifyRef(phaseRef)(_.close)
        _ <- Kyo.foreachDiscard(held.replies)(
          _.completeDiscard(Result.succeed(Left(ClientCallError.Disconnected(connectionId))))
        )
        _ <- Kyo.foreachDiscard(held.calls)(_.cancel.completeUnitDiscard)
        // After the cancel, so a handler that runs is told to stop before its upload ends under it.
        _ <- closeUploads
        _ <- notifyDrain
      yield ()

    /** Close every upload buffer, which ends the wait of a reader that has an item for a full one.
      * A buffer that a call holds later is closed by the answer of its call or by the end of the
      * session.
      */
    private def closeUploads: Unit < Sync =
      uploadsRef.get.map(uploads =>
        Kyo.foreachDiscard(uploads.values.toVector)(_.buffer.channel.closeDiscard)
      )

    /** The transport ended, so no message comes any more. The reader sees that at its next read. A
      * reader that waits for room in an upload buffer reads nothing, so the buffers close and it
      * goes on to that read.
      */
    def transportGone: Unit < Sync = closeUploads

    /** Close the pipe and tell each waiter that the session ended. */
    private def finish(cause: DisconnectCause): Unit < Async =
      for
        _ <- closeUploads
        _ <- uploadsRef.set(Map.empty)
        _ <- updateRef(sendQueueRef)(_.close)
        _ <- wakeReceiver
        _ <- wakeStreamProducer
        _ <- c2s.close.unit
        _ <- notifyDrain
        _ <- closedPromise.completeDiscard(Result.succeed(cause))
      yield ()

    private def join: Unit < Sync =
      updateRef(runtimeStateRef)(rs =>
        rs.copy(
          membership = rs.membership.connect(connectionId, identity.userId),
          sessions = rs.sessions.updated(connectionId, this)
        )
      )

    private def leave: Unit < Sync =
      updateRef(runtimeStateRef)(rs =>
        rs.copy(
          membership = rs.membership.disconnect(connectionId),
          sessions = rs.sessions - connectionId
        )
      )

    /** Run `onDisconnected` within its time. Its failure does not stop the rest of the clean-up. */
    private def disconnected: Unit < Async =
      closeRequested.get.map { close =>
        Abort
          .run[Nothing](
            Deadline.within(options.onDisconnectedTimeout)(hub.disconnected(context, close.cause))
          )
          .unit
      }

    private def timerLoop: Unit < Async =
      def loop: Unit < Async =
        KeepAliveLoop.awaitNext(keepAliveRef.get, keepAliveSignal).map {
          case KeepAliveEvent.SendPing =>
            modifyRef(protoRef) { st =>
              st.ping match
                case Result.Success((next, outs)) => (next, outs)
                case _ => (st, Vector.empty)
            }.map { outs =>
              Kyo.foreachDiscard(outs.collect { case Output.Send(f) => f })(enqueueProtocolFrame)
            }.andThen(loop)
          case KeepAliveEvent.TimedOut =>
            // A client that was only late can connect again, as with ASP.NET Core.
            requestClose(
              SessionClose(
                DisconnectCause.TimedOut,
                Some("Client timeout elapsed without receiving a message."),
                allowReconnect = true
              )
            )
          case KeepAliveEvent.HandshakeTimedOut =>
            requestClose(SessionClose(DisconnectCause.HandshakeTimedOut))
        }
      loop
    end timerLoop

    private def readerLoop(queues: CallQueues): Unit < (Async & Scope) =
      def loop: Unit < (Async & Scope) =
        Abort.run[Closed](c2s.take).map {
          case Result.Success(chunk) =>
            // The next turn is the last step, with nothing mapped over it. A turn inside a `for`
            // that ends in `yield` would keep one continuation for each chunk of the connection.
            (for
              now <- Clock.now
              nowMs = now.toJava.toEpochMilli
              _ <- updateRef(keepAliveRef)(_.received(nowMs))
              outs <- modifyRef(protoRef)(_.receive(chunk))
              keepGoing <- handleOutputs(outs, nowMs, queues)
            yield keepGoing).map(keepGoing => if keepGoing then loop else ())
          case _ =>
            requestClose(SessionClose(DisconnectCause.ClientClosed(None)))
        }
      loop
    end readerLoop

    private def handleOutputs(
        outs: Vector[Output],
        nowMillis: Long,
        queues: CallQueues
    ): Boolean < (Async & Scope) =
      def closeWith(close: SessionClose): Boolean < Sync = requestClose(close).andThen(false)

      def step(idx: Int): Boolean < (Async & Scope) =
        if idx >= outs.length then true
        else
          outs(idx) match
            case Output.Send(frame) =>
              enqueueProtocolFrame(frame).andThen(step(idx + 1))

            case Output.HandshakeCompleted =>
              for
                _ <- updateRef(keepAliveRef)(_.handshakeCompleted(nowMillis))
                _ <- Scope.acquireRelease(join)(_ => leave)
                // The release is registered on the result of the handler itself. A step between the
                // two would let a close lose a success that already happened.
                connResult <- Abort.run[HubFailure](
                  Scope.acquireRelease(hub.connected(context))(_ => disconnected)
                )
                cont <- connResult match
                  case Result.Success(_) => step(idx + 1)
                  case Result.Failure(failure) =>
                    val errText = failure match
                      case HubFailure.HubError(m) => m
                      case HubFailure.Unexpected(d) =>
                        if options.detailedErrors then d
                        else "Connection refused during OnConnected."
                    closeWith(SessionClose(DisconnectCause.ClosedByServer, Some(errText)))
                  case Result.Panic(ex) =>
                    val errText =
                      if options.detailedErrors then
                        Option(ex.getMessage).getOrElse("OnConnected panic")
                      else "Connection refused during OnConnected."
                    closeWith(SessionClose(DisconnectCause.ClosedByServer, Some(errText)))
              yield cont

            case Output.HandshakeFailed(err) =>
              closeWith(SessionClose(DisconnectCause.ProtocolViolation(err)))

            case Output.Dispatch(call) =>
              holdUploads(call).map {
                case UploadHold.TooManyOpen =>
                  val msg =
                    s"Open upload streams exceed maximum limit of ${options.maxUploadStreams.toInt}"
                  closeWith(SessionClose(DisconnectCause.ProtocolViolation(msg), Some(msg)))
                case UploadHold.NoRoom =>
                  refuse(call, uploadStreamsInUse(options.maxUploadStreams))
                    .andThen(step(idx + 1))
                case UploadHold.StillRead(stream) =>
                  refuse(call, uploadStreamStillRead(stream)).andThen(step(idx + 1))
                case UploadHold.Reads(streams) =>
                  // Count the call before the draining flag is read, so a drain that starts now
                  // either sees this call as open or this call sees the drain.
                  Fiber.Promise
                    .init[Unit, Any]
                    .map(cancel => new OpenCall(call, cancel, streams))
                    .map { open =>
                      modifyRef(phaseRef)(_.accept(open)).map {
                        case false => releaseUploads(open).andThen(false)
                        case true =>
                          runtimeStateRef.get
                            .map(_.draining)
                            .map {
                              case true =>
                                releaseUploads(open)
                                  .andThen(refuse(call, StoppingError))
                                  .andThen(callEnded(open))
                              case false => Abort.run[Closed](queues.of(open).put(open)).unit
                            }
                            .andThen(step(idx + 1))
                      }
                    }
              }

            case Output.UploadItem(sid, item) =>
              uploadsRef.get.map(_.get(sid)).map {
                case Some(HeldUpload.Receiving(buf)) =>
                  offer(buf, Right(item)).andThen(step(idx + 1))
                // No call reads this stream: its call was refused, or it has answered.
                case _ => step(idx + 1)
              }

            case Output.UploadEnded(sid, errOpt) =>
              uploadsRef.get.map(_.get(sid)).map {
                case Some(HeldUpload.Receiving(buf)) =>
                  // Enqueue the terminal sentinel without closing the channel early so the
                  // handler drains all buffered items before observing stream end/error.
                  offer(buf, Left(errOpt.map(redact)))
                    .andThen(uploadEnded(sid, buf))
                    .andThen(step(idx + 1))
                case _ => step(idx + 1)
              }

            case Output.Completed(invId, outcome) =>
              modifyRef(phaseRef)(_.settle(invId))
                .map {
                  case Some(p) => p.completeDiscard(Result.succeed(Right(redactOutcome(outcome))))
                  case None => ()
                }
                .andThen(step(idx + 1))

            case Output.CancelRequested(invId) =>
              phaseRef.get
                .map(_.callOf(invId))
                .map {
                  case Some(open) => open.cancel.completeUnitDiscard
                  case None => ()
                }
                .andThen(step(idx + 1))

            case Output.CloseReceived(close) =>
              closeWith(SessionClose(DisconnectCause.ClientClosed(close.error)))

            case Output.Violation(err) =>
              val trailingSends = outs.drop(idx + 1).collect { case Output.Send(f) => f }
              Kyo
                .foreachDiscard(trailingSends)(enqueueProtocolFrame)
                .andThen(closeWith(SessionClose(DisconnectCause.ProtocolViolation(err.message))))

            case Output.Closed =>
              closeWith(SessionClose(DisconnectCause.ClosedByServer))

            case Output.ItemReceived(_, _) =>
              step(idx + 1)
      // The wake makes the timer compute its wait again. The same fiber goes on, so a session never
      // has two timers that sleep.
      val prepareTimer: Unit < Sync =
        if outs.contains(Output.HandshakeCompleted) then
          updateRef(keepAliveRef)(_.handshakeCompleted(nowMillis))
            .andThen(keepAliveSignal.notifyChanged)
        else ()
      prepareTimer.andThen(step(0))
    end handleOutputs

    /** Give an item of an upload stream, or its end, to the handler that reads it.
      *
      * The buffer holds `maxUploadItems` entries. A further one waits in `waitForRoom`, and the
      * session reads no other message meanwhile, so a client that sends faster than the handler
      * reads is slowed and not closed. The official clients send a whole stream at once.
      */
    private def offer(buf: UploadBuffer, entry: Either[Option[String], HubValue]): Unit < Async =
      Abort.run[Closed](buf.channel.offer(entry)).map {
        case Result.Success(false) => waitForRoom(buf, entry)
        // The entry is in the buffer, or the buffer is closed and nobody reads it any more.
        case _ => ()
      }

    /** Wait until the handler read an item, with the client timeout stopped: the messages of the
      * client wait unread because the hub is busy, so the silence is not the one of the client.
      *
      * The wait ends when the buffer closes: at the answer of the call, or at the end of the
      * session or of the transport. The transport can end between the pause and the wait, after
      * `transportGone` closed the buffers that it found, so the wait does not start on an input
      * that is closed. The entry is lost then, so the buffer closes: its handler must not read a
      * later entry as if nothing was missing. After the wait the client has its whole timeout
      * again.
      */
    private def waitForRoom(
        buf: UploadBuffer,
        entry: Either[Option[String], HubValue]
    ): Unit < Async =
      // The clock is read here, because a finalizer runs outside the context that holds it.
      Clock.use { clock =>
        val resume: Unit < Sync =
          clock.now
            .map(now => updateRef(keepAliveRef)(_.resumed(now.toJava.toEpochMilli)))
            .andThen(keepAliveSignal.notifyChanged)
        updateRef(keepAliveRef)(_.paused).andThen(
          Sync.ensure(resume) {
            c2s.closed.map {
              case true => buf.channel.closeDiscard
              case false => Abort.run[Closed](buf.channel.put(entry)).unit
            }
          }
        )
      }

    private def callEnded(open: OpenCall): Unit < Sync =
      updateRef(phaseRef)(_.end(open)).andThen(notifyDrain)

    /** Answer a call that no handler runs for with `error`. A call with no invocation ID gets no
      * answer.
      */
    private def refuse(call: Call, error: String): Unit < Sync =
      call.invocationId match
        case Some(invId) =>
          completeIncoming(invId, Outcome.Error(error), isStream = call.kind == CallKind.Stream)
        case None => ()

    /** The stream `sid` of `buf` ended on the wire. Its call holds the buffer on, and a later
      * stream of the same ID reaches no buffer.
      */
    private def uploadEnded(sid: StreamId, buf: UploadBuffer): Unit < Sync =
      updateRef(uploadsRef) { held =>
        held.get(sid) match
          case Some(HeldUpload.Receiving(of)) if of eq buf =>
            held.updated(sid, HeldUpload.Ended(buf))
          case _ => held
      }

    /** Decide what `call` reads, and hold the buffers of its upload streams.
      *
      * `uploadsRef` holds the streams that calls which have not answered read. Only this fiber adds
      * to it, so the room that it finds is still there when it takes it. The streams that are open
      * on the wire are counted by `ProtocolState`, also after the call of one answered.
      */
    private def holdUploads(call: Call): UploadHold < Sync =
      val limit = options.maxUploadStreams
      if call.streamIds.isEmpty then UploadHold.Reads(Map.empty)
      else
        protoRef.get.map(_.openUploadCount <= limit.toInt).map {
          case false => UploadHold.TooManyOpen
          case true =>
            val taken = hub.contract.hubMethod(call.target).fold(0)(_.uploads.count)
            if taken != call.streamIds.size then UploadHold.Reads(Map.empty)
            else
              Kyo
                .foreach(call.streamIds) { sid =>
                  Channel
                    .initUnscoped[Either[Option[String], HubValue]](options.maxUploadItems.toInt)
                    .map(channel => sid -> new UploadBuffer(channel))
                }
                .map { made =>
                  modifyRef(uploadsRef) { held =>
                    made.collectFirst { case (sid, _) if held.contains(sid) => sid } match
                      case Some(sid) => (held, UploadHold.StillRead(sid))
                      case None =>
                        if held.size + made.size > limit.toInt then (held, UploadHold.NoRoom)
                        else
                          val receiving = made.map((sid, buf) => sid -> HeldUpload.Receiving(buf))
                          (held ++ receiving, UploadHold.Reads(made.toMap))
                  }
                }
            end if
        }
      end if
    end holdUploads

    /** Give back the upload streams of `open`: their room is free for a later call, and a read of
      * its handler after this fails. It runs before each answer of a call goes out, so a client
      * that waits for each answer never finds the room taken by a call that it saw end. It runs
      * again when the call ends, also by a defect, and does nothing then.
      */
    private def releaseUploads(open: OpenCall): Unit < Sync =
      Kyo.foreachDiscard(open.uploads.toVector) { case (sid, buf) =>
        updateRef(uploadsRef) { held =>
          if held.get(sid).exists(_.buffer eq buf) then held - sid else held
        }.andThen(buf.channel.closeDiscard)
      }

    /** Take the queued calls and run them one after another, until the queue is closed.
      *
      * The first call starts the next lane, up to `spare` more. So a session has as many lanes as
      * it had calls, up to its limit, and no more calls than lanes run at one time. A lane ends
      * after the lanes that it started.
      */
    private def lane(calls: LaneCalls, spare: Int): Unit < Async =
      Abort.run[Closed](calls.queue.take).map {
        case Result.Success(open) =>
          if spare == 0 then runCall(open).andThen(lane(calls, 0))
          else
            Fiber.initUnscoped(lane(calls, spare - 1)).map { next =>
              runCall(open).andThen(lane(calls, 0)).andThen(next.getResult.unit)
            }
        case _ => ()
      }

    /** Start each call that reads upload streams at once, on a fiber of its own, until the queue is
      * closed, and end after the calls that it started.
      *
      * Such a call does not wait for its turn on a lane. The reader stops when an upload buffer is
      * full, so a handler that has not started, or one that waits behind it for a message of the
      * same client, would stop the connection for good. ASP.NET Core 10 and 11 do not count a
      * running upload call against their limit of parallel calls either. They make one wait for its
      * start while other calls use up that limit, and read no message meanwhile; this hub reads on,
      * so it starts the call. `holdUploads` bounds how many run: each one holds a stream until it
      * answers, and a session holds at most `HubOptions.maxUploadStreams`. `running` holds the
      * fibers that had not ended at the last start.
      */
    private def startUploadCalls(
        calls: UploadCalls,
        running: Vector[Fiber[Unit, Any]]
    ): Unit < Async =
      Abort.run[Closed](calls.queue.take).map {
        case Result.Success(open) =>
          Kyo.filter(running)(_.done.map(!_)).map { live =>
            Fiber
              .initUnscoped(runCall(open))
              .map(started => startUploadCalls(calls, live.toVector :+ started))
          }
        case _ => Kyo.foreachDiscard(running)(_.getResult.unit)
      }

    /** Run one call to its end. A cancelled call ends too: this returns after its handler released
      * all that it holds.
      */
    private def runCall(open: OpenCall): Unit < Async =
      val call = open.call
      val cancelled: Unit < Sync =
        call.invocationId match
          case None => ()
          case Some(invId) =>
            completeIncoming(
              invId,
              Outcome.Error("Invocation canceled."),
              isStream = call.kind == CallKind.Stream
            )
      Sync
        .ensure(releaseUploads(open).andThen(callEnded(open))) {
          open.cancel.done.map {
            case true => releaseUploads(open).andThen(cancelled)
            case false =>
              Scope
                .run {
                  for
                    handler <- Fiber.init(callBody(open))
                    _ <- open.cancel.onComplete(_ => handler.interrupt)
                    result <- handler.getResult
                  yield result
                }
                .map {
                  case Result.Panic(_) => releaseUploads(open).andThen(cancelled)
                  case _ => ()
                }
          }
        }
    end runCall

    private def callBody(open: OpenCall): Unit < Async =
      val call = open.call
      val ctx = contextOf(open)
      call.kind match
        case CallKind.Single =>
          Abort
            .run[HubFailure](hub.invoke(ctx, call))
            .map(res => releaseUploads(open).andThen(res))
            .map { res =>
              call.invocationId match
                case None => ()
                case Some(invId) =>
                  val outcome = res match
                    case Result.Success(Some(hv)) => Outcome.Result(hv)
                    case Result.Success(None) => Outcome.NoResult
                    case Result.Failure(failure) =>
                      Outcome.Error(Hub.formatError(call.target, failure, options.detailedErrors))
                    case Result.Panic(ex) =>
                      val detail = Option(ex.getMessage).getOrElse("Unexpected server error")
                      Outcome.Error(
                        Hub.formatError(
                          call.target,
                          HubFailure.Unexpected(detail),
                          options.detailedErrors
                        )
                      )
                  completeIncoming(invId, outcome)
            }

        case CallKind.Stream =>
          call.invocationId match
            case None => ()
            case Some(invId) =>
              val emitItem: HubValue => Unit < (Async & Abort[HubFailure]) = hv =>
                modifyRef(protoRef) { st =>
                  st.sendItem(invId, hv) match
                    case Result.Success((next, outs)) => (next, outs)
                    case _ => (st, Vector.empty)
                }.map { outs =>
                  Kyo.foreachDiscard(outs.collect { case Output.Send(f) => f })(
                    enqueueStreamItemFrame
                  )
                }
              // A stream invocation of a method that takes an upload stream holds one, and the
              // contract refuses it. Its room is free before that answer too.
              Abort
                .run[HubFailure](hub.stream(ctx, call, emitItem))
                .map(res => releaseUploads(open).andThen(res))
                .map { res =>
                  val outcome = res match
                    case Result.Success(_) => Outcome.NoResult
                    case Result.Failure(failure) =>
                      Outcome.Error(Hub.formatError(call.target, failure, options.detailedErrors))
                    case Result.Panic(ex) =>
                      val detail = Option(ex.getMessage).getOrElse("Unexpected server error")
                      Outcome.Error(
                        Hub.formatError(
                          call.target,
                          HubFailure.Unexpected(detail),
                          options.detailedErrors
                        )
                      )
                  completeIncoming(invId, outcome, isStream = true)
                }
      end match

    end callBody

    private def completeIncoming(
        invId: InvocationId,
        outcome: Outcome,
        isStream: Boolean = false
    ): Unit < Sync =
      modifyRef(protoRef) { st =>
        st.complete(invId, outcome) match
          case Result.Success((next, outs)) => (next, outs)
          case _ => (st, Vector.empty)
      }.map { outs =>
        val frames = outs.collect { case Output.Send(f) => f }
        if isStream then Kyo.foreachDiscard(frames)(enqueueStreamCompletionFrame)
        else Kyo.foreachDiscard(frames)(enqueueProtocolFrame)
      }

  end Session
end HubRuntime
