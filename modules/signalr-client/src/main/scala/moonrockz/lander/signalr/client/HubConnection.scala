package moonrockz.lander.signalr.client

import kyo.*
import moonrockz.lander.hubs.{Deadline, KeepAliveEvent, KeepAliveLoop, KeepAliveSignal}
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec

/** Unbounded queue with one reader that waits for the next item. */
final private[client] class Mailbox[A] private (private val ref: AtomicRef[Mailbox.State[A]]):
  /** Add an item and wake the reader. */
  def offer(item: A): Unit < Sync =
    ref.get.map { state =>
      ref.compareAndSet(state, state.copy(items = state.items.enqueue(item))).map {
        case true => state.wake.completeUnitDiscard
        case false => offer(item)
      }
    }

  /** Take the oldest item, or wait for one. */
  def take: A < Async =
    ref.get.map { state =>
      state.items.dequeueOption match
        case Some((head, rest)) =>
          ref.compareAndSet(state, state.copy(items = rest)).map {
            case true => head
            case false => take
          }
        case None =>
          // The fresh promise is installed only while the queue is still empty, so an offer that
          // came in between makes the exchange fail and the item is read on the next turn.
          Fiber.Promise.init[Unit, Any].map { fresh =>
            ref.compareAndSet(state, state.copy(wake = fresh)).map {
              case true => fresh.get.andThen(take)
              case false => take
            }
          }
    }
end Mailbox

private[client] object Mailbox:
  final case class State[A](
      items: scala.collection.immutable.Queue[A],
      wake: Fiber.Promise[Unit, Any]
  )

  def init[A]: Mailbox[A] < Sync =
    for
      wake <- Fiber.Promise.init[Unit, Any]
      ref <- AtomicRef.init(State(scala.collection.immutable.Queue.empty[A], wake))
    yield new Mailbox(ref)

/** One connection of a program to a SignalR hub.
  *
  * A connection is open from the moment `HubConnection.connect` returns until `closed` resolves.
  * Each way a connection ends resolves `closed` once and fails each open call with
  * `ClientError.Disconnected`. Leaving the scope of `connect` stops the connection.
  */
final class HubConnection private (
    /** Connection ID of the negotiate response; `None` when negotiation was skipped. */
    val connectionId: Option[ConnectionId],
    /** The access token and the connection token of the connection. */
    private val secrets: Vector[String],
    private val options: ClientOptions,
    private val handlers: ClientHandlers,
    private val socket: ClientSocket,
    private val stateRef: AtomicRef[ProtocolState],
    private val pendingRef: AtomicRef[Map[InvocationId, HubConnection.Pending]],
    private val keepAliveRef: AtomicRef[KeepAlive],
    private val signal: KeepAliveSignal,
    private val calls: Mailbox[Maybe[Call]],
    private val handshake: Fiber.Promise[Either[String, Unit], Any],
    private val closedInfoRef: AtomicRef[Maybe[CloseInfo]],
    private val closedPromise: Fiber.Promise[CloseInfo, Any]
):
  import HubConnection.*

  private def nowMillis: Long < Sync = Clock.now.map(_.toJava.toEpochMilli)

  // ---- redaction ------------------------------------------------------------------------------

  /** Replace each token of the connection in a text that the server sent. A server can put a token
    * of the connection into an error text, and that text goes on to the program.
    */
  private def redact(text: String): String = Redaction.text(text, secrets)

  private def redactOutcome(outcome: Outcome): Outcome =
    outcome match
      case Outcome.Error(text) => Outcome.Error(redact(text))
      case other => other

  /** Replace each token in the part of a decode error that holds text of the received value. */
  private def redactDecode(error: CodecError): CodecError =
    error match
      case CodecError.IntegerOutOfRange(path, value, min, max) =>
        CodecError.IntegerOutOfRange(path, redact(value), min, max)
      case CodecError.UnknownEnumValue(path, value) =>
        CodecError.UnknownEnumValue(path, redact(value))
      case CodecError.InvalidText(path, format, text) =>
        CodecError.InvalidText(path, format, redact(text))
      case CodecError.Rejected(path, detail, cause) =>
        CodecError.Rejected(path, redact(detail), cause)
      case other => other

  /** How the connection ends once `output` is applied: the information of `output` when it ends the
    * connection, and `ended` otherwise. Each text of the server has the tokens replaced.
    */
  private def closing(output: Output, ended: Maybe[CloseInfo]): Maybe[CloseInfo] =
    output match
      case Output.HandshakeFailed(error) =>
        Present(CloseInfo(CloseCause.ServerClosed, Some(redact(error)), false))
      case Output.CloseReceived(close) =>
        Present(CloseInfo(CloseCause.ServerClosed, close.error.map(redact), close.allowReconnect))
      case Output.Violation(error) =>
        val detail = redact(error.message)
        Present(CloseInfo(CloseCause.ProtocolViolation(detail), Some(detail), false))
      case Output.Closed => ended.orElse(Present(CloseInfo(CloseCause.ServerClosed, None, false)))
      case _ => ended

  private def decodeValue[R](
      codec: Codec[R],
      value: HubValue,
      name: String
  ): R < Abort[ClientError] =
    codec.decode(value, ValuePath.named(name)) match
      case Result.Success(decoded) => decoded
      case Result.Failure(error) => Abort.fail(ClientError.DecodeFailed(redactDecode(error)))
      case Result.Panic(error) => Abort.panic(error)

  /** Write each frame of `outputs`. Gives `false` once the socket refused a frame. */
  private def transmit(outputs: Vector[Output]): Boolean < Async =
    def loop(index: Int): Boolean < Async =
      if index >= outputs.length then true
      else
        outputs(index) match
          case Output.Send(frame) =>
            socket.send(frame.text).map {
              case true =>
                nowMillis
                  .map(now => keepAliveRef.updateAndGet(_.sent(now)))
                  .andThen(loop(index + 1))
              case false => false
            }
          case _ => loop(index + 1)
    loop(0)
  end transmit

  // ---- incoming -------------------------------------------------------------------------------

  private def receiveLoop: Unit < Async =
    socket.receive.map {
      case ClientSocketEvent.Text(text) =>
        // The next turn is the last step, with nothing mapped over it. A turn inside a `for` that
        // ends in `yield` would keep one continuation for each message of the connection.
        (for
          now <- nowMillis
          _ <- keepAliveRef.updateAndGet(_.received(now))
          outputs <- modify(stateRef)(_.receive(text))
          // As in `stop`, the cause is recorded before a Close message is written. A server that
          // does not read that message then cannot hold the cause back: the keep-alive fiber ends
          // the connection with it.
          _ <- (outputs.foldLeft(Maybe.empty[CloseInfo])((ended, output) =>
            closing(output, ended)
          ) match
            case Present(info) => record(info).unit
            case Absent => ()
          ): Unit < Sync
          ended <- react(outputs, 0, Absent)
        yield ended).map {
          case Present(info) => finish(info)
          case Absent => receiveLoop
        }
      case ClientSocketEvent.Closed(_) =>
        finish(CloseInfo(CloseCause.TransportLost(TransportLostText), None, false))
    }

  /** Apply the outputs of one received text. Gives the close information once the state closed. */
  private def react(
      outputs: Vector[Output],
      index: Int,
      ended: Maybe[CloseInfo]
  ): Maybe[CloseInfo] < Async =
    if index >= outputs.length then ended
    else
      val next: Maybe[CloseInfo] < Async = outputs(index) match
        case Output.Send(_) => transmit(Vector(outputs(index))).andThen(ended)
        case Output.HandshakeCompleted =>
          for
            now <- nowMillis
            _ <- keepAliveRef.updateAndGet(_.handshakeCompleted(now))
            _ <- signal.notifyChanged
            _ <- handshake.completeDiscard(Result.succeed(Right(())))
          yield ended
        case Output.Dispatch(call) => calls.offer(Present(call)).andThen(ended)
        case Output.ItemReceived(id, item) =>
          pendingRef.get.map(_.get(id)).map {
            case Some(Pending.Items(mailbox)) =>
              mailbox.offer(StreamEvent.Item(item)).andThen(ended)
            case _ => ended
          }
        case Output.Completed(id, outcome) =>
          modify(pendingRef)(entries => (entries - id, entries.get(id))).map {
            case Some(entry) => entry.complete(redactOutcome(outcome)).andThen(ended)
            case None => ended
          }
        case Output.HandshakeFailed(_) | Output.CloseReceived(_) | Output.Violation(_) |
            Output.Closed =>
          closing(outputs(index), ended)
        case Output.UploadItem(_, _) | Output.UploadEnded(_, _) | Output.CancelRequested(_) => ended
      next.map(react(outputs, index + 1, _))

  // ---- client methods -------------------------------------------------------------------------

  private def handlerLoop: Unit < Async =
    calls.take.map {
      case Absent => ()
      case Present(call) => runHandler(call).andThen(handlerLoop)
    }

  private def runHandler(call: Call): Unit < Async =
    val outcome: Outcome < Async = handlers.bound.get(call.target) match
      case None =>
        Abort
          .run[Nothing](Sync.defer(options.onUnhandled(call.target)))
          .andThen(Outcome.Error(s"The client has no handler for '${call.target.value}'."))
      case Some(run) =>
        Abort.run[String](Async.defer(run(call.arguments))).map {
          case Result.Success(Some(value)) => Outcome.Result(value)
          case Result.Success(None) => Outcome.Error(NoResultText)
          case Result.Failure(text) => Outcome.Error(text)
          case Result.Panic(_) =>
            Outcome.Error(s"The client handler of '${call.target.value}' failed.")
        }
    outcome.map { result =>
      call.invocationId match
        case None => ()
        case Some(id) =>
          modify(stateRef) { state =>
            state.complete(id, result) match
              case Result.Success((next, outputs)) => (next, outputs)
              case _ => (state, Vector.empty[Output])
          }.map(transmit).unit
    }
  end runHandler

  // ---- keep-alive -----------------------------------------------------------------------------

  private def keepAliveLoop: Unit < Async =
    closedInfoRef.get.map {
      // A cause is recorded before the Close message is written. When that write was interrupted,
      // or waits for a server that does not read, this fiber ends the connection.
      case Present(info) => settle(info)
      case Absent =>
        KeepAliveLoop.awaitNext(keepAliveRef.get, signal).map {
          case KeepAliveEvent.SendPing =>
            (for
              now <- nowMillis
              // The time is recorded before the write, and the write runs on its own fiber, so a
              // server that stopped reading cannot hold back the server timeout.
              _ <- keepAliveRef.updateAndGet(_.sent(now))
              frames <- modify(stateRef) { state =>
                state.ping match
                  case Result.Success((next, outputs)) => (next, outputs)
                  case _ => (state, Vector.empty[Output])
              }
              _ <- (if frames.isEmpty then ()
                    else Fiber.initUnscoped(transmit(frames)).unit): Unit < Async
            yield ())
              // The loop goes on also when the state is closed and gave no Ping, so a connection
              // that is closing never loses its timer.
              .andThen(keepAliveLoop)
          case KeepAliveEvent.TimedOut =>
            finish(CloseInfo(CloseCause.TimedOut, Some(ServerTimeoutText), false))
          case KeepAliveEvent.HandshakeTimedOut =>
            finish(CloseInfo(CloseCause.TimedOut, Some(HandshakeTimeoutText), false))
        }
    }

  // ---- end of the connection ------------------------------------------------------------------

  /** Record how the connection ended, unless that is already recorded. Gives what is recorded. */
  private def record(info: CloseInfo): CloseInfo < Sync =
    modify(closedInfoRef) {
      case Absent => (Present(info), info)
      case current @ Present(first) => (current, first)
    }

  /** Record how the connection ended, unless that is already recorded, and settle everything. */
  private def finish(info: CloseInfo): Unit < Async = record(info).map(settle)

  /** Free everything that waits on the connection. Every step is safe to repeat, so a second caller
    * completes what an interrupted first caller left.
    */
  private def settle(info: CloseInfo): Unit < Async =
    for
      _ <- stateRef.updateAndGet(_.close()._1)
      pending <- pendingRef.getAndSet(Map.empty)
      _ <- Kyo.foreachDiscard(pending.values.toVector)(_.fail(ClientError.Disconnected(info)))
      _ <- calls.offer(Absent)
      _ <- handshake.completeDiscard(Result.succeed(Left(startFailureText(info))))
      _ <- closedPromise.completeDiscard(Result.succeed(info))
      // An expired timer state makes the keep-alive wait return at once, so its fiber ends.
      _ <- keepAliveRef.updateAndGet(_.handshakeCompleted(ExpiredMillis))
      _ <- signal.notifyChanged
      _ <- socket.close
    yield ()

  /** Stop the connection: send a Close message, end the WebSocket, and fail each open call. The
    * Close message is written within the handshake timeout; after that the WebSocket ends without
    * it. A second call does nothing more. When the fiber that calls `stop` is interrupted while the
    * Close message is written, the connection ends at its next keep-alive time.
    *
    * The cause is recorded before the Close message is written. A server ends the WebSocket when it
    * reads that message, and that end must not replace the cause.
    */
  def stop: Unit < Async =
    for
      info <- record(CloseInfo(CloseCause.Stopped, None, false))
      frames <- modify(stateRef)(_.close())
      _ <- (if frames.isEmpty then ()
            else Deadline.within(options.handshakeTimeout)(transmit(frames)).unit): Unit < Async
      _ <- settle(info)
    yield ()

  /** Wait until the connection ended, and say how. */
  def closed: CloseInfo < Async = awaitClosed

  // An interrupt of a fiber that waits on a promise completes the promise with the interrupt. The
  // wait goes through a fiber that an interrupt cannot reach, so one interrupted waiter does not
  // take the close information from every other one.
  private def awaitClosed: CloseInfo < Async = closedPromise.uninterruptible.map(_.get)

  // ---- calls ----------------------------------------------------------------------------------

  private def disconnected: Nothing < (Async & Abort[ClientError]) =
    awaitClosed.map(info => Abort.fail(ClientError.Disconnected(info)))

  /** Start a call: reserve its invocation ID, register what waits for it, then write the message.
    * The entry is registered before the write, so no answer can pass it.
    */
  private def begin(
      mode: CallMode,
      name: MethodName,
      arguments: Vector[HubValue],
      entry: Maybe[Pending],
      idRef: AtomicRef[Maybe[InvocationId]]
  ): Unit < (Async & Abort[ClientError]) =
    modify(stateRef) { state =>
      state.call(mode, name, arguments) match
        case Result.Success((next, invoked, outputs)) =>
          (next, Maybe((invoked, outputs)))
        case _ => (state, Maybe.empty[(Invoked, Vector[Output])])
    }.map {
      case Absent => disconnected
      case Present((invoked, outputs)) =>
        val registered: Unit < Sync = (invoked.invocationId, entry) match
          case (Some(id), Present(waiting)) =>
            for
              _ <- idRef.set(Present(id))
              _ <- pendingRef.updateAndGet(_.updated(id, waiting))
              ended <- closedInfoRef.get
              // The connection can end between the reservation and the registration. Its sweep
              // then missed this entry, so the entry is failed here.
              _ <- (ended match
                case Present(info) =>
                  pendingRef
                    .updateAndGet(_ - id)
                    .andThen(waiting.fail(ClientError.Disconnected(info)))
                case Absent => ()
              ): Unit < Sync
            yield ()
          case _ => ()
        registered.andThen(transmit(outputs)).map {
          case true => ()
          case false => disconnected
        }
    }

  /** Run a call with the cleanup that an interrupt of the calling fiber needs: the entry of the
    * call is removed, and the hub is told to cancel where the declared server accepts that.
    */
  private def tracked[A, S](kind: CallKind)(
      body: AtomicRef[Maybe[InvocationId]] => A < S
  ): A < (S & Sync) =
    AtomicRef.init(Maybe.empty[InvocationId]).map { idRef =>
      Sync.ensure(idRef.get.map {
        case Present(id) => abandon(id, kind)
        case Absent => ()
      })(body(idRef))
    }

  /** Drop the entry of a call that nobody waits for any more. An entry that is still present means
    * the call did not complete, so the hub gets a CancelInvocation where it accepts one.
    */
  private def abandon(id: InvocationId, kind: CallKind): Unit < Sync =
    modify(pendingRef)(entries => (entries - id, entries.contains(id))).map {
      case true if options.server.acceptsCancel(kind) =>
        Fiber.initUnscoped {
          modify(stateRef) { state =>
            state.cancel(id) match
              case Result.Success((next, outputs)) => (next, outputs)
              case _ => (state, Vector.empty[Output])
          }.map(transmit)
        }.unit
      case _ => ()
    }

  /** Invoke a hub method and wait for its typed result.
    *
    * When the calling fiber is interrupted, the client sends a CancelInvocation if the declared
    * server accepts one for a non-streaming invocation, and it ignores a later Completion.
    */
  def invoke[A, R](method: HubMethod[A, R], arguments: A): R < (Async & Abort[ClientError]) =
    encode(method.arguments, arguments).map { values =>
      Fiber.Promise.init[Either[ClientError, Outcome], Any].map { promise =>
        tracked(CallKind.Single) { idRef =>
          begin(CallMode.Blocking, method.name, values, Present(Pending.Single(promise)), idRef)
            .andThen(promise.get)
            .map {
              case Left(error) => Abort.fail(error)
              case Right(Outcome.Error(text)) => Abort.fail(ClientError.HubError(text))
              case Right(Outcome.NoResult) => decodeValue(method.result, HubValue.Null, "result")
              case Right(Outcome.Result(value)) => decodeValue(method.result, value, "result")
            }
        }
      }
    }

  /** Send a non-blocking invocation. It returns when the message is written; the hub sends no
    * answer.
    */
  def send[A, R](method: HubMethod[A, R], arguments: A): Unit < (Async & Abort[ClientError]) =
    encode(method.arguments, arguments).map { values =>
      AtomicRef.init(Maybe.empty[InvocationId]).map { idRef =>
        begin(CallMode.NonBlocking, method.name, values, Absent, idRef)
      }
    }

  /** Start a stream of a hub method. The invocation is sent when the stream is run.
    *
    * Items that arrive before the program reads them wait in memory without a bound. When the fiber
    * that reads the stream is interrupted, the client sends a CancelInvocation for the stream and
    * ignores later items.
    */
  def stream[A, R](method: HubMethod[A, R], arguments: A)(using
      Tag[Emit[Chunk[R]]]
  ): Stream[R, Async & Abort[ClientError]] =
    Stream {
      encode(method.arguments, arguments).map { values =>
        Mailbox.init[StreamEvent].map { mailbox =>
          tracked(CallKind.Stream) { idRef =>
            def pull: Unit < (Emit[Chunk[R]] & Async & Abort[ClientError]) =
              mailbox.take.map {
                case StreamEvent.Item(value) =>
                  decodeValue(method.result, value, "item").map { item =>
                    Emit.value(Chunk(item)).andThen(pull)
                  }
                case StreamEvent.End(Right(())) => ()
                case StreamEvent.End(Left(error)) => Abort.fail(error)
              }
            begin(CallMode.Streaming, method.name, values, Present(Pending.Items(mailbox)), idRef)
              .andThen(pull)
          }
        }
      }
    }
end HubConnection

object HubConnection:
  /** The most negotiate redirects a start follows. */
  val MaxRedirects: Int = 100

  private[client] enum StreamEvent:
    case Item(value: HubValue)
    case End(outcome: Either[ClientError, Unit])

  /** What waits for the answer to one open call. */
  private[client] enum Pending:
    case Single(promise: Fiber.Promise[Either[ClientError, Outcome], Any])
    case Items(mailbox: Mailbox[StreamEvent])

    def complete(outcome: Outcome): Unit < Sync = this match
      case Single(promise) => promise.completeDiscard(Result.succeed(Right(outcome)))
      case Items(mailbox) =>
        outcome match
          case Outcome.Error(text) =>
            mailbox.offer(StreamEvent.End(Left(ClientError.HubError(text))))
          case _ => mailbox.offer(StreamEvent.End(Right(())))

    def fail(error: ClientError): Unit < Sync = this match
      case Single(promise) => promise.completeDiscard(Result.succeed(Left(error)))
      case Items(mailbox) => mailbox.offer(StreamEvent.End(Left(error)))
  end Pending

  /** Where the WebSocket opens: the URL after redirects, the negotiated connection unless
    * negotiation was skipped, and the access token of a redirect.
    */
  final private case class Target(
      url: HubUrl,
      connection: Option[NegotiatedConnection],
      redirectToken: Option[AccessToken]
  )

  private val ExpiredMillis: Long = Long.MinValue / 2
  private val TimedOutSuffix = "the step timed out."
  private val NegotiateTimeoutText =
    s"The server sent no negotiate response within the handshake timeout: $TimedOutSuffix"
  private val OpenTimeoutText =
    s"The WebSocket did not open within the handshake timeout: $TimedOutSuffix"
  private val HandshakeTimeoutText =
    s"The server sent no handshake response within the handshake timeout: $TimedOutSuffix"
  private val ServerTimeoutText = "The server sent no message within the server timeout."
  private val TransportLostText = "The WebSocket ended without a Close message."
  private val NoResultText = "The client handler gave no result."
  private val NoWebSocketText = "The server offers no WebSocket transport with the text format."

  private def modify[A, B](ref: AtomicRef[A])(f: A => (A, B)): B < Sync =
    def loop: B < Sync =
      ref.get.map { current =>
        val (next, out) = f(current)
        ref.compareAndSet(current, next).map {
          case true => out
          case false => loop
        }
      }
    loop

  private def describe(error: Throwable): String =
    Option(error.getMessage).getOrElse(error.getClass.getName)

  private def startFailureText(info: CloseInfo): String =
    info.error.getOrElse(info.cause match
      case CloseCause.TransportLost(_) => "The WebSocket ended before the handshake response."
      case CloseCause.ProtocolViolation(detail) => detail
      case CloseCause.Stopped => "The connection was stopped before the handshake response."
      case _ => "The connection ended before the handshake response.")

  private def encode[A](arguments: Arguments[A], value: A): Vector[HubValue] < Abort[ClientError] =
    arguments.encode(value) match
      case Result.Success(values) => values
      case Result.Failure(error) => Abort.fail(ClientError.EncodeFailed(error))
      case Result.Panic(error) => Abort.panic(error)

  private def offersWebSocketText(connection: NegotiatedConnection): Boolean =
    connection.transports.exists { offered =>
      offered.transport == TransportKind.WebSockets && offered.formats.contains(TransferFormat.Text)
    }

  /** The access token of the next request: the token of a redirect once there is one, and the token
    * function of the program before that.
    */
  private def tokenFor(
      options: ClientOptions,
      redirectToken: Option[AccessToken]
  ): Option[AccessToken] < Async =
    redirectToken match
      case Some(token) => Some(token)
      case None =>
        options.accessToken match
          case Some(ask) => ask()
          case None => None

  private def describeFailure(failure: TransportFailure, secrets: Vector[String]): String =
    failure match
      case TransportFailure.Unreachable(detail) => Redaction.text(detail, secrets)
      case TransportFailure.Rejected(Some(status)) =>
        s"The server answered with the status $status."
      case TransportFailure.Rejected(None) => "The server refused the request."
      case TransportFailure.Malformed(detail) => Redaction.text(detail, secrets)

  /** Negotiate, following redirects. Each request runs under the handshake timeout. */
  private def negotiate(
      url: HubUrl,
      options: ClientOptions,
      transport: ClientTransport
  ): Target < (Async & Abort[ClientError]) =
    def failed(detail: String): Nothing < Abort[ClientError] =
      Abort.fail(ClientError.NegotiateFailed(detail))

    def step(
        current: HubUrl,
        redirectToken: Option[AccessToken],
        followed: Int
    ): Target < (Async & Abort[ClientError]) =
      tokenFor(options, redirectToken).map { token =>
        val secrets = token.map(_.expose).toVector
        Deadline
          .within(options.handshakeTimeout)(
            Abort.run[TransportFailure](Async.defer(transport.negotiate(current.negotiate, token)))
          )
          .map {
            case Absent => failed(NegotiateTimeoutText)
            case Present(Result.Failure(failure)) => failed(describeFailure(failure, secrets))
            case Present(Result.Panic(error)) => failed(Redaction.text(describe(error), secrets))
            case Present(Result.Success(response)) =>
              if response.status != 200 then
                failed(s"The server answered with the status ${response.status}.")
              else
                NegotiateResponse.parse(response.body, options.maxMessageDepth) match
                  case Result.Success(NegotiateResponse.Refused(error)) =>
                    failed(Redaction.text(error, secrets))
                  case Result.Success(NegotiateResponse.Redirect(next, nextToken)) =>
                    if followed >= MaxRedirects then
                      Abort.fail(ClientError.TooManyRedirects(MaxRedirects))
                    else
                      HubUrl.parse(next) match
                        case Result.Success(nextUrl) =>
                          step(nextUrl, nextToken.orElse(redirectToken), followed + 1)
                        case Result.Failure(error) =>
                          failed(s"The redirect URL is not valid. ${error.message}")
                        case Result.Panic(error) => Abort.panic(error)
                  case Result.Success(NegotiateResponse.Connection(connection)) =>
                    if offersWebSocketText(connection) then
                      Target(current, Some(connection), redirectToken)
                    else failed(NoWebSocketText)
                  case Result.Failure(error) => failed(Redaction.text(error.message, secrets))
                  case Result.Panic(error) => Abort.panic(error)
          }
      }
    step(url, None, 0)
  end negotiate

  /** Open the WebSocket and complete the handshake. The open and the handshake response share one
    * handshake timeout, which starts before the open.
    */
  private def open(
      target: Target,
      handlers: ClientHandlers,
      options: ClientOptions,
      transport: ClientTransport
  ): HubConnection < (Scope & Async & Abort[ClientError]) =
    tokenFor(options, target.redirectToken).map { token =>
      val transportId = target.connection.map(_.transportId)
      val secrets = token.map(_.expose).toVector ++ transportId.toVector
      val byHeader = transport.headerAuthorization
      val url = target.url.connect(transportId, if byHeader then None else token)
      def failed(status: Option[Int], detail: String): Nothing < Abort[ClientError] =
        Abort.fail(ClientError.WebSocketFailed(status, detail))
      for
        opened <- Clock.now.map(_.toJava.toEpochMilli)
        attempt <- Deadline.within(options.handshakeTimeout)(
          Abort.run[TransportFailure](
            Async.defer(transport.open(url, if byHeader then token else None))
          )
        )
        socket <- (attempt match
          case Absent => failed(None, OpenTimeoutText)
          case Present(Result.Success(socket)) => socket
          case Present(Result.Failure(TransportFailure.Rejected(status))) =>
            failed(status, describeFailure(TransportFailure.Rejected(status), secrets))
          case Present(Result.Failure(failure)) => failed(None, describeFailure(failure, secrets))
          case Present(Result.Panic(error)) =>
            failed(None, Redaction.text(describe(error), secrets))
        ): ClientSocket < Abort[ClientError]
        (state, first) = ProtocolState.client(options.maxMessageSize, options.maxMessageDepth)
        stateRef <- AtomicRef.init(state)
        pendingRef <- AtomicRef.init(Map.empty[InvocationId, Pending])
        keepAliveRef <- AtomicRef.init(
          KeepAlive.create(
            opened,
            options.keepAliveInterval,
            options.serverTimeout,
            options.handshakeTimeout
          )
        )
        signal <- KeepAliveSignal.init
        calls <- Mailbox.init[Maybe[Call]]
        handshake <- Fiber.Promise.init[Either[String, Unit], Any]
        closedInfoRef <- AtomicRef.init(Maybe.empty[CloseInfo])
        closedPromise <- Fiber.Promise.init[CloseInfo, Any]
        connection = new HubConnection(
          target.connection.map(_.connectionId),
          secrets,
          options,
          handlers,
          socket,
          stateRef,
          pendingRef,
          keepAliveRef,
          signal,
          calls,
          handshake,
          closedInfoRef,
          closedPromise
        )
        _ <- Scope.ensure(connection.stop)
        _ <- Fiber.init(connection.receiveLoop)
        _ <- Fiber.init(connection.handlerLoop)
        _ <- Fiber.init(connection.keepAliveLoop)
        _ <- connection.transmit(first)
        outcome <- handshake.get
        _ <- (outcome match
          case Right(()) => ()
          case Left(detail) =>
            connection.stop.andThen(
              Abort.fail(ClientError.HandshakeFailed(Redaction.text(detail, secrets)))
            )
        ): Unit < (Async & Abort[ClientError])
      yield connection
      end for
    }

  /** Start a connection to the hub at `url`.
    *
    * Unless `options.skipNegotiation` is set, the client negotiates first and follows up to
    * `MaxRedirects` redirects. It then opens the WebSocket and completes the JSON handshake. Each
    * negotiate request, and the open together with the handshake response, must end within
    * `options.handshakeTimeout`. A failure names the step that failed. The connection stops when
    * the scope ends.
    */
  def connect(
      url: HubUrl,
      handlers: ClientHandlers = ClientHandlers.empty,
      options: ClientOptions = ClientOptions()
  )(using transport: ClientTransport): HubConnection < (Scope & Async & Abort[ClientError]) =
    val target: Target < (Async & Abort[ClientError]) =
      if options.skipNegotiation then Target(url, None, None)
      else negotiate(url, options, transport)
    target.map(open(_, handlers, options, transport))
end HubConnection
