package moonrockz.lander.hubs

import kyo.{Hub as _, *}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.*

/** Configuration for an in-memory Kyo `HubRuntime`. */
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
    private val dequeueFrame: () => Option[String] < Async,
    private val closedPromise: Fiber.Promise[DisconnectCause, Any],
    private val violate: String => Unit < Async
):
  /** Send a raw text chunk (zero, one, or more `0x1E`-framed messages) to the server. */
  def sendChunk(chunk: String): Unit < Async =
    Abort.run[Closed](clientToServer.put(chunk)).unit

  /** Receive the next raw text frame written by the server, draining queued control/Close frames
    * before returning `None`.
    */
  def receiveFrame: Option[String] < Async =
    dequeueFrame()

  /** Close the client side of the transport pipe. */
  def closeTransport: Unit < Async =
    clientToServer.close.unit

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
end FramePipe

/** Scoped in-memory Kyo runtime hosting a compiled `Hub` over `FramePipe` connections. */
final class HubRuntime private (
    val hub: Hub,
    val options: HubOptions,
    private val stateRef: AtomicRef[HubRuntime.RuntimeState],
    private val drainWakeRef: AtomicRef[Fiber.Promise[Unit, Any]]
):
  import HubRuntime.*
  import KeepAliveLoop.{modifyRef, updateRef}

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

    def invoke(
        connectionId: ConnectionId,
        method: MethodName,
        arguments: Vector[HubValue]
    ): Outcome < (Async & Abort[ClientCallError]) =
      stateRef.get.map(_.sessions.get(connectionId)).map {
        case None => Abort.fail(ClientCallError.Disconnected(connectionId))
        case Some(session) => session.invokeClient(method, arguments)
      }

    def join(connectionId: ConnectionId, group: GroupName): Unit < Async =
      updateRef(stateRef)(s => s.copy(membership = s.membership.join(connectionId, group)))

    def leave(connectionId: ConnectionId, group: GroupName): Unit < Async =
      updateRef(stateRef)(s => s.copy(membership = s.membership.leave(connectionId, group)))

    def readUpload(streamId: StreamId): Option[HubValue] < (Async & Abort[HubFailure]) =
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

  /** Open a new in-memory framed connection to this hub.
    *
    * If `connectionId` is already reserved by an active or handshaking session, the duplicate pipe
    * closes immediately with `DisconnectCause.ProtocolViolation` without disturbing the live
    * session. While the runtime drains, or after a drain, a new pipe closes immediately with
    * `DisconnectCause.ServerStopped`.
    *
    * `secrets` are the tokens of the connection. Each of them is replaced in a text of the client
    * that reaches the hub program: the error of a Close message, of a client result, or of an
    * upload stream, and the detail of a protocol violation.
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
      timerFiberRef <- AtomicRef.init(Option.empty[Fiber[Unit, Any]])
      sendQueueRef <- AtomicRef.init(QueueState.Empty)
      sendSignal <- Fiber.Promise.init[Unit, Any]
      sendSignalRef <- AtomicRef.init(sendSignal)
      streamSpace <- Fiber.Promise.init[Unit, Any]
      streamSpaceRef <- AtomicRef.init(streamSpace)
      pendingClientCallsRef <- AtomicRef.init(
        Map.empty[InvocationId, Fiber.Promise[Either[ClientCallError, Outcome], Any]]
      )
      activeInvocationsRef <- AtomicRef.init(Map.empty[InvocationId, Fiber[Unit, Any]])
      parallelWorkersRef <- AtomicRef.init(Set.empty[Fiber[Unit, Any]])
      cancelledIdsRef <- AtomicRef.init(Set.empty[InvocationId])
      uploadsRef <- AtomicRef.init(Map.empty[StreamId, UploadBuffer])
      bgFibersRef <- AtomicRef.init(Vector.empty[Fiber[Unit, Any]])
      openCallsRef <- AtomicInt.init(0)
      connectedFlag <- AtomicBoolean.init(false)
      closingFlag <- AtomicBoolean.init(false)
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
        timerFiberRef = timerFiberRef,
        sendQueueRef = sendQueueRef,
        sendSignalRef = sendSignalRef,
        streamSpaceRef = streamSpaceRef,
        pendingClientCallsRef = pendingClientCallsRef,
        activeInvocationsRef = activeInvocationsRef,
        parallelWorkersRef = parallelWorkersRef,
        cancelledIdsRef = cancelledIdsRef,
        uploadsRef = uploadsRef,
        bgFibersRef = bgFibersRef,
        openCallsRef = openCallsRef,
        notifyDrain = notifyDrain,
        connectedFlag = connectedFlag,
        closingFlag = closingFlag
      )
      refusal <- modifyRef(stateRef) { s =>
        if s.draining then (s, Some(DisconnectCause.ServerStopped))
        else if s.reservedIds.contains(connectionId) then
          val msg = s"Connection ID '${connectionId.value}' is already in use."
          (s, Some(DisconnectCause.ProtocolViolation(Redaction.text(msg, secrets))))
        else
          (
            s.copy(
              reservedIds = s.reservedIds + connectionId,
              allSessions = s.allSessions + session
            ),
            None
          )
      }
      _ <- (refusal match
        case None => session.start
        case Some(cause) =>
          updateRef(sendQueueRef)(_.copy(closed = true))
            .andThen(c2s.close.unit)
            .andThen(closedPromise.completeDiscard(Result.succeed(cause)))
      ): Unit < Async
    yield new FramePipe(
      connectionId,
      c2s,
      () => session.receiveOutgoingFrame,
      closedPromise,
      detail =>
        if refusal.isEmpty then
          session.closeSession(
            DisconnectCause.ProtocolViolation(detail),
            Some(detail),
            allowReconnect = false
          )
        else ()
    )

  /** Gracefully close all active and pending sessions with `DisconnectCause.ServerStopped` and
    * `allowReconnect = true`.
    */
  def stop: Unit < Async =
    for
      sessions <- stateRef.get.map(_.allSessions.toVector)
      _ <- Kyo.foreachDiscard(sessions)(
        _.closeSession(DisconnectCause.ServerStopped, None, allowReconnect = true)
      )
    yield ()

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
      _ <- Kyo.foreachDiscard(sessions)(
        _.closeSession(DisconnectCause.ServerStopped, None, allowReconnect = true)
      )
    yield DrainReport(state.sessions.size, cancelled)
    end for
  end drain
end HubRuntime

object HubRuntime:
  import KeepAliveLoop.{modifyRef, updateRef}

  /** Completion error of an invocation that arrives while the runtime drains. */
  val StoppingError: String = "The server is stopping and accepts no new invocation."

  final private[hubs] case class RuntimeState(
      membership: Membership,
      sessions: Map[ConnectionId, Session],
      reservedIds: Set[ConnectionId],
      allSessions: Set[Session],
      draining: Boolean = false
  )

  final private[hubs] case class QueueState(
      protocolFrames: Vector[String],
      streamFrames: Vector[String],
      hubSends: Vector[String],
      closed: Boolean,
      evicting: Boolean = false
  )
  private[hubs] object QueueState:
    val Empty: QueueState =
      QueueState(Vector.empty, Vector.empty, Vector.empty, closed = false, evicting = false)
    val StreamBackpressureLimit: Int = 16

  final private[hubs] class UploadBuffer(
      val channel: Channel[Either[Option[String], HubValue]],
      val maxItems: Int,
      val bufferedCount: AtomicInt
  )

  /** Start a scoped `HubRuntime` that gracefully stops all sessions on `Scope` exit. */
  def start(hub: Hub, options: HubOptions = HubOptions.Default): HubRuntime < (Scope & Sync) =
    Scope.acquireRelease(
      for
        stateRef <- AtomicRef.init(RuntimeState(Membership.Empty, Map.empty, Set.empty, Set.empty))
        wake <- Fiber.Promise.init[Unit, Any]
        wakeRef <- AtomicRef.init(wake)
      yield new HubRuntime(hub, options, stateRef, wakeRef)
    )(_.stop)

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
      val timerFiberRef: AtomicRef[Option[Fiber[Unit, Any]]],
      val sendQueueRef: AtomicRef[QueueState],
      val sendSignalRef: AtomicRef[Fiber.Promise[Unit, Any]],
      val streamSpaceRef: AtomicRef[Fiber.Promise[Unit, Any]],
      val pendingClientCallsRef: AtomicRef[
        Map[InvocationId, Fiber.Promise[Either[ClientCallError, Outcome], Any]]
      ],
      val activeInvocationsRef: AtomicRef[Map[InvocationId, Fiber[Unit, Any]]],
      val parallelWorkersRef: AtomicRef[Set[Fiber[Unit, Any]]],
      val cancelledIdsRef: AtomicRef[Set[InvocationId]],
      val uploadsRef: AtomicRef[Map[StreamId, UploadBuffer]],
      val bgFibersRef: AtomicRef[Vector[Fiber[Unit, Any]]],
      val openCallsRef: AtomicInt,
      val notifyDrain: Unit < Sync,
      val connectedFlag: AtomicBoolean,
      val closingFlag: AtomicBoolean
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

    private val sessionBackend: Backend = new Backend:
      def send(target: Target, method: MethodName, arguments: Vector[HubValue]): Unit < Async =
        hubBackend.send(target, method, arguments)

      def invoke(
          cid: ConnectionId,
          method: MethodName,
          arguments: Vector[HubValue]
      ): Outcome < (Async & Abort[ClientCallError]) =
        hubBackend.invoke(cid, method, arguments)

      def join(cid: ConnectionId, group: GroupName): Unit < Async =
        hubBackend.join(cid, group)

      def leave(cid: ConnectionId, group: GroupName): Unit < Async =
        hubBackend.leave(cid, group)

      def readUpload(streamId: StreamId): Option[HubValue] < (Async & Abort[HubFailure]) =
        uploadsRef.get.map(_.get(streamId)).map {
          case None => None
          case Some(buf) =>
            Abort.run[Closed](buf.channel.take).map {
              case Result.Success(Right(hv)) =>
                buf.bufferedCount.decrementAndGet.andThen(Some(hv))
              case Result.Success(Left(Some(errMsg))) =>
                Abort.fail(HubFailure.HubError(errMsg))
              case _ => None
            }
        }

    private def context(uploads: Vector[StreamId] = Vector.empty): HubContext =
      new HubContext(connectionId, identity, sessionBackend, uploads)

    /** Invocations that this session accepted and whose handlers have not finished. */
    def openCalls: Int < Sync =
      closingFlag.get.map(closing => if closing then 0 else openCallsRef.get)

    /** True when a drain need not wait for this session: it is closing, or it has no open
      * invocation and no queued stream or hub message.
      */
    def isQuiet: Boolean < Sync =
      closingFlag.get.map {
        case true => true
        case false =>
          for
            open <- openCallsRef.get
            queue <- sendQueueRef.get
          yield open == 0 && queue.streamFrames.isEmpty && queue.hubSends.isEmpty
      }

    private def wakeReceiver: Unit < Sync =
      sendSignalRef.get.map(_.completeUnitDiscard)

    private def wakeStreamProducer: Unit < Sync =
      streamSpaceRef.get.map(_.completeUnitDiscard)

    /** Dequeue the next outgoing frame directly from `sendQueueRef` with exact queue bounds and
      * lossless draining of queued handshake refusal / `Close` frames after session close.
      */
    def receiveOutgoingFrame: Option[String] < Async =
      // One read gives the next frame, or says whether the queue is closed. A check for a frame
      // and a later check for the close could miss a frame that the session queued between them,
      // such as a handshake refusal that comes just before the close.
      def pollNext: Maybe[Option[(String, Boolean)]] < Sync =
        modifyRef(sendQueueRef) { q =>
          if q.protocolFrames.nonEmpty then
            (
              q.copy(protocolFrames = q.protocolFrames.tail),
              Present(Some((q.protocolFrames.head, false)))
            )
          else if q.streamFrames.nonEmpty then
            (q.copy(streamFrames = q.streamFrames.tail), Present(Some((q.streamFrames.head, true))))
          else if q.hubSends.nonEmpty then
            (q.copy(hubSends = q.hubSends.tail), Present(Some((q.hubSends.head, false))))
          else if q.closed then (q, Present(None))
          else (q, Absent)
        }

      def taken(frame: String, wasStream: Boolean): Option[String] < Sync =
        (if wasStream then wakeStreamProducer else (): Unit < Sync)
          .andThen(notifyDrain)
          .andThen(Some(frame))

      def settled(polled: Option[(String, Boolean)]): Option[String] < Sync =
        polled match
          case Some((frame, wasStream)) => taken(frame, wasStream)
          case None => None

      def loop: Option[String] < Async =
        pollNext.map {
          case Present(polled) => settled(polled)
          case Absent =>
            Fiber.Promise.init[Unit, Any].map { fresh =>
              // The wake promise is in place before the second read, so no frame is missed.
              sendSignalRef.set(fresh).andThen(pollNext).map {
                case Present(polled) => settled(polled)
                case Absent => fresh.get.andThen(loop)
              }
            }
        }
      loop
    end receiveOutgoingFrame

    /** Enqueue a `StreamItem` frame with bounded backpressure (suspends producer if >= 16 queued,
      * never triggers `SlowClient` eviction, and preserves strict FIFO ordering before Completion).
      */
    private def enqueueStreamItemFrame(frame: String): Unit < Async =
      def attempt: Unit < Async =
        modifyRef(sendQueueRef) { q =>
          if q.closed then (q, 0)
          else if q.streamFrames.length < QueueState.StreamBackpressureLimit then
            (q.copy(streamFrames = q.streamFrames :+ frame), 1)
          else (q, -1)
        }.map {
          case 1 =>
            Clock.now
              .map(now => updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli)))
              .andThen(wakeReceiver)
          case 0 => ()
          case _ =>
            for
              fresh <- Fiber.Promise.init[Unit, Any]
              // With more than one call at a time, two producers can wait for space. The new
              // promise wakes the one before it, so a wake-up reaches every waiting producer.
              previous <- streamSpaceRef.getAndSet(fresh)
              _ <- fresh.onComplete(_ => previous.completeUnitDiscard)
              recheck <- sendQueueRef.get
              _ <- (if recheck.closed then ()
                    else if recheck.streamFrames.length < QueueState.StreamBackpressureLimit then
                      attempt
                    else fresh.get.andThen(attempt)) : Unit < Async
            yield ()
        }
      attempt
    end enqueueStreamItemFrame

    /** Enqueue a stream's terminal `Completion` directly behind any queued `StreamItem`s. */
    private def enqueueStreamCompletionFrame(frame: String): Unit < Sync =
      for
        now <- Clock.now
        _ <- updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli))
        _ <- updateRef(sendQueueRef) { q =>
          if q.closed then q else q.copy(streamFrames = q.streamFrames :+ frame)
        }
        _ <- wakeReceiver
      yield ()

    private def enqueueProtocolFrame(frame: String): Unit < Sync =
      for
        now <- Clock.now
        _ <- updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli))
        _ <- updateRef(sendQueueRef) { q =>
          if q.closed then q else q.copy(protocolFrames = q.protocolFrames :+ frame)
        }
        _ <- wakeReceiver
      yield ()

    def enqueueHubSend(method: MethodName, arguments: Vector[HubValue]): Unit < Async =
      val frame = HubMessage.Invocation(None, method, arguments).toFrame
      val limit = options.outgoingQueueLimit.toInt
      modifyRef(sendQueueRef) { q =>
        if q.closed || q.evicting then (q, 0)
        else if q.hubSends.length >= limit then
          (q.copy(hubSends = Vector.empty, evicting = true), -1)
        else (q.copy(hubSends = q.hubSends :+ frame), 1)
      }.map {
        case 1 =>
          Clock.now
            .map(now => updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli)))
            .andThen(wakeReceiver)
        case -1 =>
          // Schedule slow-client teardown asynchronously so a suspended onDisconnected handler
          // never blocks broadcast delivery to subsequently visited healthy peers.
          Fiber
            .initUnscoped(
              closeSession(
                DisconnectCause.SlowClient,
                Some("Outgoing message queue limit exceeded for slow client."),
                allowReconnect = false
              )
            )
            .unit
        case _ => ()
      }
    end enqueueHubSend

    def invokeClient(
        method: MethodName,
        arguments: Vector[HubValue]
    ): Outcome < (Async & Abort[ClientCallError]) =
      for
        promise <- Fiber.Promise.init[Either[ClientCallError, Outcome], Any]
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
                for
                  _ <- updateRef(pendingClientCallsRef)(_.updated(invId, promise))
                  enqueued <- modifyRef(sendQueueRef) { q =>
                    if q.closed || q.evicting then (q, 0)
                    else if q.hubSends.length + sendFrames.length > limit then (q, -1)
                    else (q.copy(hubSends = q.hubSends ++ sendFrames), 1)
                  }
                  outcome <- enqueued match
                    case 1 =>
                      Clock.now
                        .map(now => updateRef(keepAliveRef)(_.sent(now.toJava.toEpochMilli)))
                        .andThen(wakeReceiver)
                        .andThen(promise.get)
                        .map {
                          case Right(out) => out
                          case Left(err) => Abort.fail(err)
                        }
                    case -1 =>
                      updateRef(pendingClientCallsRef)(_ - invId)
                        .andThen(
                          closeSession(
                            DisconnectCause.SlowClient,
                            Some("Outgoing message queue limit exceeded for slow client."),
                            allowReconnect = false
                          )
                        )
                        .andThen(Abort.fail(ClientCallError.Disconnected(connectionId)))
                    case _ =>
                      updateRef(pendingClientCallsRef)(_ - invId)
                        .andThen(Abort.fail(ClientCallError.Disconnected(connectionId)))
                yield outcome
                end for
      yield result

    def start: Unit < Async =
      for
        callQueue <- Channel.initUnscoped[Call](256)
        timerFiber <- Fiber.initUnscoped(timerLoop)
        _ <- timerFiberRef.set(Some(timerFiber))
        dispatchFiber <- Fiber.initUnscoped(dispatchLoop(callQueue))
        readerFiber <- Fiber.initUnscoped(readerLoop(callQueue))
        _ <- bgFibersRef.set(Vector(readerFiber, dispatchFiber))
      yield ()

    private def restartTimer: Unit < Async =
      for
        oldOpt <- timerFiberRef.getAndSet(None)
        _ <- (oldOpt match
          case Some(old) => old.interruptAwait.unit
          case None => ()
        ): Unit < Async
        closed <- closingFlag.get
        _ <- (if closed then ()
              else
                for
                  fresh <- Fiber.initUnscoped(timerLoop)
                  _ <- timerFiberRef.set(Some(fresh))
                  closedNow <- closingFlag.get
                  _ <- (if closedNow then timerFiberRef.set(None).andThen(fresh.interrupt.unit)
                        else ()): Unit < Async
                yield ()
        ): Unit < Async
      yield ()

    private def timerLoop: Unit < Async =
      def loop: Unit < Async =
        closingFlag.get.map {
          case true => ()
          case false =>
            KeepAliveLoop.awaitNext(keepAliveRef.get, keepAliveSignal).map {
              case KeepAliveEvent.SendPing =>
                modifyRef(protoRef) { st =>
                  st.ping match
                    case Result.Success((next, outs)) => (next, outs)
                    case _ => (st, Vector.empty)
                }.map { outs =>
                  Kyo.foreachDiscard(outs.collect { case Output.Send(f) => f })(
                    enqueueProtocolFrame
                  )
                }.andThen(loop)
              case KeepAliveEvent.TimedOut =>
                closeSession(
                  DisconnectCause.TimedOut,
                  Some("Client timeout elapsed without receiving a message."),
                  allowReconnect = false
                )
              case KeepAliveEvent.HandshakeTimedOut =>
                closeSession(
                  DisconnectCause.HandshakeTimedOut,
                  None,
                  allowReconnect = false
                )
            }
        }
      loop
    end timerLoop

    private def readerLoop(callQueue: Channel[Call]): Unit < Async =
      def loop: Unit < Async =
        Abort.run[Closed](c2s.take).map {
          case Result.Success(chunk) =>
            // The next turn is the last step, with nothing mapped over it. A turn inside a `for`
            // that ends in `yield` would keep one continuation for each chunk of the connection.
            (for
              now <- Clock.now
              nowMs = now.toJava.toEpochMilli
              _ <- updateRef(keepAliveRef)(_.received(nowMs))
              outs <- modifyRef(protoRef)(_.receive(chunk))
              keepGoing <- handleOutputs(outs, nowMs, callQueue)
            yield keepGoing).map(keepGoing => if keepGoing then loop else ())
          case _ =>
            closeSession(DisconnectCause.ClientClosed(None), None, allowReconnect = false)
        }
      loop
    end readerLoop

    private def handleOutputs(
        outs: Vector[Output],
        nowMillis: Long,
        callQueue: Channel[Call]
    ): Boolean < Async =
      def step(idx: Int): Boolean < Async =
        if idx >= outs.length then true
        else
          outs(idx) match
            case Output.Send(frame) =>
              enqueueProtocolFrame(frame).andThen(step(idx + 1))

            case Output.HandshakeCompleted =>
              for
                _ <- updateRef(keepAliveRef)(_.handshakeCompleted(nowMillis))
                _ <- updateRef(runtimeStateRef) { rs =>
                  rs.copy(
                    membership = rs.membership.connect(connectionId, identity.userId),
                    sessions = rs.sessions.updated(connectionId, this)
                  )
                }
                connResult <- Abort.run[HubFailure](Sync.defer(hub.connected(context())))
                cont <- connResult match
                  case Result.Success(_) =>
                    connectedFlag.set(true).andThen(step(idx + 1))
                  case Result.Failure(failure) =>
                    val errText = failure match
                      case HubFailure.HubError(m) => m
                      case HubFailure.Unexpected(d) =>
                        if options.detailedErrors then d
                        else "Connection refused during OnConnected."
                    closeSession(
                      DisconnectCause.ClosedByServer,
                      Some(errText),
                      allowReconnect = false
                    ).andThen(false)
                  case Result.Panic(ex) =>
                    val detail = Option(ex.getMessage).getOrElse("OnConnected panic")
                    val errText =
                      if options.detailedErrors then detail
                      else "Connection refused during OnConnected."
                    closeSession(
                      DisconnectCause.ClosedByServer,
                      Some(errText),
                      allowReconnect = false
                    ).andThen(false)
              yield cont

            case Output.HandshakeFailed(err) =>
              closeSession(DisconnectCause.ProtocolViolation(err), None, allowReconnect = false)
                .andThen(false)

            case Output.Dispatch(call) =>
              registerUploads(call.streamIds).map {
                case false =>
                  val lim = options.maxUploadStreams.toInt
                  closeSession(
                    DisconnectCause.ProtocolViolation(
                      s"Open upload streams exceed maximum limit of $lim"
                    ),
                    Some(s"Open upload streams exceed maximum limit of $lim"),
                    allowReconnect = false
                  ).andThen(false)
                case true =>
                  // Count the call before the draining flag is read, so a drain that starts now
                  // either sees this call as open or this call sees the drain.
                  openCallsRef.incrementAndGet
                    .andThen(runtimeStateRef.get.map(_.draining))
                    .map {
                      case true => refuseWhileDraining(call).andThen(callEnded)
                      case false => Abort.run[Closed](callQueue.put(call)).unit
                    }
                    .andThen(step(idx + 1))
              }

            case Output.UploadItem(sid, item) =>
              uploadsRef.get.map(_.get(sid)).map {
                case None => step(idx + 1)
                case Some(buf) =>
                  buf.bufferedCount.incrementAndGet.map { count =>
                    if count > buf.maxItems then
                      val msg =
                        s"Upload stream '${sid.value}' exceeded buffer limit of ${buf.maxItems} items"
                      closeSession(
                        DisconnectCause.ProtocolViolation(msg),
                        Some(msg),
                        allowReconnect = false
                      ).andThen(false)
                    else Abort.run[Closed](buf.channel.put(Right(item))).andThen(step(idx + 1))
                  }
              }

            case Output.UploadEnded(sid, errOpt) =>
              uploadsRef.get.map(_.get(sid)).map {
                case None => step(idx + 1)
                case Some(buf) =>
                  // Enqueue the terminal sentinel without closing the channel early so the
                  // handler drains all buffered items before observing stream end/error.
                  Abort
                    .run[Closed](buf.channel.put(Left(errOpt.map(redact))))
                    .andThen(step(idx + 1))
              }

            case Output.Completed(invId, outcome) =>
              modifyRef(pendingClientCallsRef)(m => (m - invId, m.get(invId)))
                .map {
                  case Some(p) => p.completeDiscard(Result.succeed(Right(redactOutcome(outcome))))
                  case None => ()
                }
                .andThen(step(idx + 1))

            case Output.CancelRequested(invId) =>
              // Record cancellation for queued calls not yet running AND interrupt if already running.
              updateRef(cancelledIdsRef)(_ + invId)
                .andThen(activeInvocationsRef.get.map(_.get(invId)))
                .map {
                  case Some(fiber) => fiber.interrupt.unit
                  case None => ()
                }
                .andThen(step(idx + 1))

            case Output.CloseReceived(close) =>
              closeSession(
                DisconnectCause.ClientClosed(close.error),
                None,
                allowReconnect = false
              ).andThen(false)

            case Output.Violation(err) =>
              val trailingSends = outs.drop(idx + 1).collect { case Output.Send(f) => f }
              Kyo
                .foreachDiscard(trailingSends)(enqueueProtocolFrame)
                .andThen(
                  closeSession(
                    DisconnectCause.ProtocolViolation(err.message),
                    None,
                    allowReconnect = false
                  )
                )
                .andThen(false)

            case Output.Closed =>
              closeSession(DisconnectCause.ClosedByServer, None, allowReconnect = false)
                .andThen(false)

            case Output.ItemReceived(_, _) =>
              step(idx + 1)
      val prepareTimer: Unit < Async =
        if outs.contains(Output.HandshakeCompleted) then
          updateRef(keepAliveRef)(_.handshakeCompleted(nowMillis))
            .andThen(keepAliveSignal.notifyChanged)
            .andThen(restartTimer)
        else ()
      prepareTimer.andThen(step(0))
    end handleOutputs

    private def callEnded: Unit < Sync =
      openCallsRef.decrementAndGet.andThen(notifyDrain)

    private def refuseWhileDraining(call: Call): Unit < Async =
      val refused: Unit < Sync = call.invocationId match
        case Some(invId) =>
          completeIncoming(
            invId,
            Outcome.Error(StoppingError),
            isStream = call.kind == CallKind.Stream
          )
        case None => ()
      refused.andThen(cleanupUploads(call.streamIds))

    private def registerUploads(ids: Vector[StreamId]): Boolean < Sync =
      if ids.isEmpty then true
      else
        // Check ProtocolState's authoritative openUploadCount (which includes uncompleted wire
        // upload streams even after a handler returns early) in addition to registering buffers.
        protoRef.get
          .map(_.openUploadCount <= options.maxUploadStreams.toInt)
          .map {
            case false => false
            case true =>
              Kyo
                .foreachDiscard(ids) { sid =>
                  for
                    ch <- Channel.initUnscoped[Either[Option[String], HubValue]](
                      options.maxUploadItems.toInt + 2
                    )
                    cnt <- AtomicInt.init(0)
                    _ <- updateRef(uploadsRef)(
                      _.updated(sid, new UploadBuffer(ch, options.maxUploadItems.toInt, cnt))
                    )
                  yield ()
                }
                .andThen(true)
          }

    private def cleanupUploads(ids: Vector[StreamId]): Unit < Async =
      if ids.isEmpty then ()
      else
        Kyo.foreachDiscard(ids) { sid =>
          modifyRef(uploadsRef)(m => (m - sid, m.get(sid))).map {
            case Some(buf) => buf.channel.close.unit
            case None => ()
          }
        }

    private def dispatchLoop(callQueue: Channel[Call]): Unit < Async =
      val maxParallel = options.parallelCalls.toInt
      Scope.run {
        for
          permits <- Meter.initSemaphore(maxParallel)
          _ <-
            def loop: Unit < Async =
              closingFlag.get.map {
                case true => ()
                case false =>
                  Abort.run[Closed](callQueue.take).map {
                    case Result.Success(call) =>
                      val counted = Sync.ensure(callEnded)(executeCall(call))
                      if maxParallel == 1 then counted.andThen(loop)
                      else
                        // As in the reader loop, the next turn is the last step.
                        (for
                          wFiber <- Fiber.initUnscoped(
                            Abort.run[Closed](permits.run(counted)).unit
                          )
                          _ <- updateRef(parallelWorkersRef)(_ + wFiber)
                          _ <- wFiber.onComplete(_ => updateRef(parallelWorkersRef)(_ - wFiber))
                        yield ()).andThen(loop)
                    case _ => ()
                  }
              }
            loop
        yield ()
      }
    end dispatchLoop

    private def executeCall(call: Call): Unit < Async =
      closingFlag.get.map {
        case true => cleanupUploads(call.streamIds)
        case false =>
          call.invocationId match
            case Some(invId) =>
              modifyRef(cancelledIdsRef)(s => (s - invId, s.contains(invId))).map {
                case true =>
                  completeIncoming(
                    invId,
                    Outcome.Error("Invocation canceled."),
                    isStream = call.kind == CallKind.Stream
                  ).andThen(cleanupUploads(call.streamIds))
                case false =>
                  runCallBody(call)
              }
            case None =>
              runCallBody(call)
      }

    private def runCallBody(call: Call): Unit < Async =
      val ctx = context(call.streamIds)
      val body: Unit < Async = call.kind match
        case CallKind.Single =>
          Abort.run[HubFailure](hub.invoke(ctx, call)).map { res =>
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
              Abort.run[HubFailure](hub.stream(ctx, call, emitItem)).map { res =>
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

      call.invocationId match
        case None =>
          body.andThen(cleanupUploads(call.streamIds))
        case Some(invId) =>
          for
            fiber <- Fiber.initUnscoped(body)
            _ <- updateRef(activeInvocationsRef)(_.updated(invId, fiber))
            // Handle cancel arriving concurrently between check and activeInvocationsRef registration.
            alreadyCancelled <- modifyRef(cancelledIdsRef)(s => (s - invId, s.contains(invId)))
            _ <- (if alreadyCancelled then fiber.interrupt.unit else ()): Unit < Sync
            res <- fiber.getResult
            _ <- updateRef(activeInvocationsRef)(_ - invId)
            _ <- (res match
              case Result.Panic(_) =>
                completeIncoming(
                  invId,
                  Outcome.Error("Invocation canceled."),
                  isStream = call.kind == CallKind.Stream
                )
              case _ => ()
            ): Unit < Sync
            _ <- cleanupUploads(call.streamIds)
          yield ()
      end match
    end runCallBody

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

    def closeSession(
        reason: DisconnectCause,
        closeError: Option[String],
        allowReconnect: Boolean
    ): Unit < Async =
      // The cause goes to the hub program. The Close message goes back to the client as it is.
      val cause = redactCause(reason)
      closingFlag.compareAndSet(false, true).map {
        case false => ()
        case true =>
          for
            // Interrupt active invocations and parallel workers so no handler starts after disconnect.
            active <- activeInvocationsRef.getAndSet(Map.empty)
            _ <- Kyo.foreachDiscard(active.values.toVector)(_.interrupt.unit)
            workers <- parallelWorkersRef.getAndSet(Set.empty)
            _ <- Kyo.foreachDiscard(workers.toVector)(_.interrupt.unit)
            // Enqueue Close frame if protocol is still open; retain protocolFrames so FramePipe
            // drains HandshakeResponse.Refused / Close before returning None.
            closeOuts <- modifyRef(protoRef)(_.close(closeError, allowReconnect))
            _ <- Kyo.foreachDiscard(closeOuts.collect { case Output.Send(f) => f })(
              enqueueProtocolFrame
            )
            // Fail all pending server-to-client calls immediately with Disconnected.
            pending <- pendingClientCallsRef.getAndSet(Map.empty)
            _ <- Kyo.foreachDiscard(pending.values.toVector)(
              _.completeDiscard(Result.succeed(Left(ClientCallError.Disconnected(connectionId))))
            )
            // Close all upload channels.
            upMap <- uploadsRef.getAndSet(Map.empty)
            _ <- Kyo.foreachDiscard(upMap.values.toVector)(_.channel.close.unit)
            // Run onDisconnected once iff onConnected succeeded, BEFORE Membership.disconnect.
            // Contain any callback failure/panic so remaining teardown is guaranteed to run.
            wasConnected <- connectedFlag.get
            _ <- (if wasConnected then
                    Abort.run[Nothing](Sync.defer(hub.disconnected(context(), cause))).unit
                  else ()): Unit < Async
            _ <- updateRef(runtimeStateRef) { rs =>
              val ownsConnection = rs.sessions.get(connectionId).contains(this)
              rs.copy(
                membership =
                  if ownsConnection then rs.membership.disconnect(connectionId) else rs.membership,
                sessions = if ownsConnection then rs.sessions - connectionId else rs.sessions,
                reservedIds = rs.reservedIds - connectionId,
                allSessions = rs.allSessions - this
              )
            }
            // On SlowClient, clear stale broadcast backlog while retaining queued Close/protocol frames.
            _ <- updateRef(sendQueueRef) { q =>
              if cause == DisconnectCause.SlowClient then
                q.copy(hubSends = Vector.empty, closed = true)
              else q.copy(closed = true)
            }
            _ <- wakeReceiver
            _ <- wakeStreamProducer
            _ <- notifyDrain
            _ <- c2s.close.unit
            _ <- closedPromise.completeDiscard(Result.succeed(cause))
            fibers <- bgFibersRef.getAndSet(Vector.empty)
            timerOpt <- timerFiberRef.getAndSet(None)
            _ <- Fiber.initUnscoped(
              Kyo.foreachDiscard(fibers ++ timerOpt.toVector)(_.interrupt.unit)
            )
          yield ()
      }
    end closeSession
  end Session
end HubRuntime
