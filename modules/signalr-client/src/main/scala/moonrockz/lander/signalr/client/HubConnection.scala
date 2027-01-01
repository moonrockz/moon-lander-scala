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
  def take: A < Async = takeKeeping(_ => false)

  /** Give the oldest item, or wait for one. An item that `stays` holds for is given and stays the
    * oldest, in the same step: each later read gives it again, and no interrupt can lose it.
    */
  def takeKeeping(stays: A => Boolean): A < Async =
    ref.get.map { state =>
      state.items.dequeueOption match
        case Some((head, rest)) =>
          val next = if stays(head) then state else state.copy(items = rest)
          ref.compareAndSet(state, next).map {
            case true => head
            case false => takeKeeping(stays)
          }
        case None =>
          // The fresh promise is installed only while the queue is still empty, so an offer that
          // came in between makes the exchange fail and the item is read on the next turn.
          Fiber.Promise.init[Unit, Any].map { fresh =>
            ref.compareAndSet(state, state.copy(wake = fresh)).map {
              case true => fresh.get.andThen(takeKeeping(stays))
              case false => takeKeeping(stays)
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

/** One connection of a program to a SignalR hub.
  *
  * A connection is open from the moment `HubConnection.connect` returns until `closed` resolves.
  * Each way a connection ends resolves `closed` once and fails each open call with
  * `ClientError.Disconnected`. Leaving the scope of `connect` stops the connection.
  *
  * One fiber owns the connection. The reader, the keep-alive timer and `stop` only ask for the end;
  * the owner writes the Close message, and closes the WebSocket after that.
  */
final class HubConnection private (
    /** Connection ID of the negotiate response; `None` when negotiation was skipped. */
    val connectionId: Option[ConnectionId],
    /** The access token and the connection token of the connection. */
    private val secrets: Vector[String],
    private val options: ClientOptions,
    private val handlers: ClientHandlers,
    private val socket: ClientSocket,
    private val phaseRef: AtomicRef[ConnectionPhase],
    private val timesRef: AtomicRef[ConnectionTimes],
    private val signal: KeepAliveSignal,
    private val calls: Mailbox[Maybe[Call]],
    private val handshake: Fiber.Promise[Either[String, Unit], Any],
    private val closeRequested: Fiber.Promise[CloseInfo, Any],
    private val closedPromise: Fiber.Promise[CloseInfo, Any]
):
  import HubConnection.*

  // ---- redaction ------------------------------------------------------------------------------

  /** Replace each token of the connection in a text that the server sent. A server can put a token
    * of the connection into an error text, and that text goes on to the program.
    */
  private def redact(text: String): String = Redaction.text(text, secrets)

  private def redactOutcome(outcome: Outcome): Outcome =
    outcome match
      case Outcome.Error(text) => Outcome.Error(redact(text))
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
    val path = ValuePath.named(name)
    val decoded =
      try codec.decode(value, path)
      catch case scala.util.control.NonFatal(error) => Result.panic(error)
    decoded match
      case Result.Success(found) => found
      case Result.Failure(error) =>
        Abort.fail(ClientError.DecodeFailed(Redaction.codecError(error, secrets)))
      // A codec that throws, or that gives a panic, fails this one value like any other decode
      // failure. Its text can hold what the server sent, so the tokens are replaced in it.
      case Result.Panic(error) =>
        Abort.fail(
          ClientError.DecodeFailed(
            CodecError.Rejected(path, redact(HubConnection.describe(error)))
          )
        )
  end decodeValue

  /** Write each message of `outputs`. Gives `false` once the socket refused one. */
  private def transmit(outputs: Vector[Output]): Boolean < Async =
    write(ConnectionPhase.frames(outputs))

  private def write(frames: Vector[HubFrame]): Boolean < Async =
    def loop(index: Int): Boolean < Async =
      if index >= frames.length then true
      else
        socket.send(frames(index).text).map {
          case true =>
            Clock.now
              .map(now => timesRef.updateAndGet(_.sent(now)))
              .andThen(loop(index + 1))
          case false => false
        }
    loop(0)

  // ---- incoming -------------------------------------------------------------------------------

  private def receiveLoop: Unit < Async =
    socket.receive.map {
      case ClientSocketEvent.Text(text) =>
        // The next turn is the last step, with nothing mapped over it. A turn inside a `for` that
        // ends in `yield` would keep one continuation for each message of the connection.
        (for
          now <- Clock.now
          _ <- timesRef.updateAndGet(_.received(now))
          outputs <- modify(phaseRef)(_.receive(text))
          ended <- react(outputs, 0, Absent)
        yield ended).map {
          case Present(info) => requestClose(info).andThen(readOut)
          case Absent => receiveLoop
        }
      case ClientSocketEvent.Closed(_) =>
        requestClose(CloseInfo(CloseCause.TransportLost(TransportLostText), None, false))
    }

  /** Read on until the WebSocket ends, and drop each text. The connection is over, but the close of
    * the WebSocket waits for the Close frame of the server, and only a reader sees that frame.
    */
  private def readOut: Unit < Async =
    socket.receive.map {
      case ClientSocketEvent.Text(_) => readOut
      case ClientSocketEvent.Closed(_) => ()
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
          signal.notifyChanged
            .andThen(handshake.completeDiscard(Result.succeed(Right(()))))
            .andThen(ended)
        case Output.Dispatch(call) => calls.offer(Present(call)).andThen(ended)
        case Output.ItemReceived(id, item) =>
          phaseRef.get.map(_.waiting(id)).map {
            case Some(Pending.Items(mailbox)) =>
              mailbox.offer(StreamEvent.Item(item)).andThen(ended)
            case _ => ended
          }
        case Output.Completed(id, outcome) =>
          modify(phaseRef)(_.settle(id)).map {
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
          modify(phaseRef)(_.advance(_.complete(id, result))).map(transmit).unit
    }
  end runHandler

  // ---- keep-alive -----------------------------------------------------------------------------

  /** The deadlines of now. The phase is read first, as `ConnectionTimes.keepAlive` asks. */
  private def keepAlive: KeepAlive < Sync =
    phaseRef.get.map(phase => timesRef.get.map(phase.keepAlive))

  private def keepAliveLoop: Unit < Async =
    KeepAliveLoop.awaitNext(keepAlive, signal).map {
      case KeepAliveEvent.SendPing =>
        (for
          now <- Clock.now
          // The time is recorded before the write, and the write runs on its own fiber, so a
          // server that stopped reading cannot hold back the server timeout.
          _ <- timesRef.updateAndGet(_.sent(now))
          frames <- modify(phaseRef)(_.advance(_.ping))
          _ <- (if frames.isEmpty then ()
                else Fiber.initUnscoped(transmit(frames)).unit): Unit < Async
        yield ()).andThen(keepAliveLoop)
      case KeepAliveEvent.TimedOut =>
        requestClose(CloseInfo(CloseCause.TimedOut, Some(ServerTimeoutText), false))
      case KeepAliveEvent.HandshakeTimedOut =>
        requestClose(CloseInfo(CloseCause.TimedOut, Some(HandshakeTimeoutText), false))
    }

  // ---- life of the connection -----------------------------------------------------------------

  /** The whole life of the connection, on a fiber of its own that nobody can interrupt.
    *
    * Every other path only asks for the end with `requestClose`. So the clean-up runs once, in one
    * place, and no caller can stop it halfway.
    *
    * The scope releases in reverse order and waits for each step: it says goodbye while the
    * WebSocket is open and still read, and then ends the timer, the WebSocket, and last the reader.
    * The handler loop is not a part of it, because a handler can call `stop` and wait for this end.
    */
  private def run: Unit < Async =
    Abort
      .run[Nothing] {
        Scope.run {
          for
            _ <- Fiber.init(receiveLoop)
            _ <- Scope.ensure(socket.close)
            _ <- Fiber.init(keepAliveLoop)
            _ <- Scope.ensure(sayGoodbye)
            _ <- closeRequested.get
          yield ()
        }
      }
      .andThen(finish)

  /** Ask for the end of the connection. The first request wins. A server ends the WebSocket when it
    * reads a Close message, so that later end does not replace the cause.
    */
  private def requestClose(info: CloseInfo): Unit < Sync =
    closeRequested.completeDiscard(Result.succeed(info))

  /** How the connection ends. The clean-up also has to work when the connection ends with no
    * request, after a defect. Then the client stopped it.
    */
  private def ending: CloseInfo < Async =
    requestClose(StoppedInfo).andThen(closeRequested.get)

  /** Fail each open call, and write the Close message within the handshake timeout. The calls come
    * first: they get no answer any more, and the server can be slow to read.
    */
  private def sayGoodbye: Unit < Async =
    for
      info <- ending
      held <- modify(phaseRef)(_.close(info.cause))
      _ <- Kyo.foreachDiscard(held.calls)(_.fail(ClientError.Disconnected(info)))
      _ <- (if held.farewell.isEmpty then ()
            else Deadline.within(options.handshakeTimeout)(write(held.farewell)).unit): Unit < Async
    yield ()

  /** Tell each waiter that the connection ended. */
  private def finish: Unit < Async =
    for
      info <- ending
      _ <- calls.offer(Absent)
      _ <- handshake.completeDiscard(Result.succeed(Left(startFailureText(info))))
      _ <- closedPromise.completeDiscard(Result.succeed(info))
    yield ()

  /** Stop the connection: fail each open call, send a Close message, and end the WebSocket. The
    * Close message is written within the handshake timeout; after that the WebSocket ends without
    * it. A second call only waits for the same end. An interrupt of a fiber that waits here does
    * not take the stop back.
    */
  def stop: Unit < Async = requestClose(StoppedInfo).andThen(awaitClosed).unit

  /** Wait until the connection ended, and say how. */
  def closed: CloseInfo < Async = awaitClosed

  // An interrupt of a fiber that waits on a promise completes the promise with the interrupt. The
  // wait goes through a fiber that an interrupt cannot reach, so one interrupted waiter does not
  // take the close information from every other one.
  private def awaitClosed: CloseInfo < Async = closedPromise.uninterruptible.map(_.get)

  /** How many waits for the end of the connection were started. A test reads it to know that a
    * waiter reached its wait, where a clock could only guess.
    */
  private[client] def closeWaits: Int < Sync = closedPromise.waiters

  // ---- calls ----------------------------------------------------------------------------------

  /** Number of calls that wait for an answer. */
  private[client] def openCalls: Int < Sync = phaseRef.get.map(_.openCalls)

  private def disconnected: Nothing < (Async & Abort[ClientError]) =
    awaitClosed.map(info => Abort.fail(ClientError.Disconnected(info)))

  /** Reserve the invocation ID of a call together with the place for its answer. Gives `Absent`
    * when the connection takes no call any more.
    *
    * This is one step of the fiber. Kyo can interrupt a fiber between two steps, so with a second
    * step after the exchange, a call could be registered with nobody who knows its ID.
    */
  private def reserve(
      mode: CallMode,
      name: MethodName,
      arguments: Vector[HubValue],
      entry: Maybe[Pending],
      uploads: UploadStreams = UploadStreams.NoStream
  ): Maybe[Started] < Sync =
    Sync.Unsafe.defer {
      @scala.annotation.tailrec
      def loop(): Maybe[Started] =
        val current = phaseRef.unsafe.get()
        val (next, started) = current.call(mode, name, arguments, entry, uploads)
        if phaseRef.unsafe.compareAndSet(current, next) then started else loop()
      loop()
    }

  /** Write the message of a call. */
  private def begin(started: Maybe[Started]): Unit < (Async & Abort[ClientError]) =
    started match
      case Absent => disconnected
      case Present((_, outputs)) =>
        transmit(outputs).map {
          case true => ()
          case false => disconnected
        }

  /** Hold a call with an answer while `body` waits for it. However the wait ends, the call is
    * released: its place is free, and the hub is told to cancel where the declared server accepts
    * that.
    */
  private def tracked[A, S](
      kind: CallKind,
      name: MethodName,
      arguments: Vector[HubValue],
      entry: Pending
  )(body: => A < (Async & Abort[ClientError] & S)): A < (Async & Abort[ClientError] & S) =
    val mode = kind match
      case CallKind.Single => CallMode.Blocking
      case CallKind.Stream => CallMode.Streaming
    Sync.acquireReleaseWith(reserve(mode, name, arguments, Present(entry)))(started =>
      Kyo.foreachDiscard(started.toList.flatMap(_._1.invocationId))(abandon(_, kind))
    )(started => begin(started).andThen(body))

  /** Drop the entry of a call that nobody waits for any more. An entry that is still present means
    * the call did not complete, so the hub gets a CancelInvocation where it accepts one.
    */
  private def abandon(id: InvocationId, kind: CallKind): Unit < Sync =
    modify(phaseRef)(_.settle(id)).map {
      case Some(_) if options.server.acceptsCancel(kind) =>
        Fiber.initUnscoped(modify(phaseRef)(_.advance(_.cancel(id))).map(transmit)).unit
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
        tracked(CallKind.Single, method.name, values, Pending.Single(promise)) {
          promise.get.map {
            case Left(error) => Abort.fail(error)
            case Right(Outcome.Error(text)) => Abort.fail(ClientError.HubError(text))
            case Right(Outcome.NoResult) => decodeValue(method.result, HubValue.Null, "result")
            case Right(Outcome.Result(value)) => decodeValue(method.result, value, "result")
          }
        }
      }
    }

  /** Invoke a hub method that takes an upload stream, send the items of `items` to it, and wait for
    * its typed result.
    *
    * The items go out one after another: the next item is taken from `items` only when the socket
    * took the one before, so a slow server slows the producer. When the invocation ends before the
    * stream, by its result, by an error of the hub or by an interrupt of the calling fiber, the
    * client takes no further item and ends the stream with an error, so the hub can forget it.
    * After the end of the connection the client takes no further item and sends nothing.
    */
  def invoke[A, U, R](method: UploadMethod[A, U, R], arguments: A, items: Stream[U, Async])(using
      Tag[Emit[Chunk[U]]]
  ): R < (Async & Abort[ClientError]) =
    encode(method.method.arguments, arguments).map { values =>
      for
        answer <- Fiber.Promise.init[Either[ClientError, Outcome], Any]
        left <- Fiber.Promise.init[Unit, Any]
        // The call runs on a fiber of its own, and this fiber only waits for the answer. An
        // interrupt can come between any two steps of this fiber. It then finds either no call, or
        // a call whose fiber learns from `left` that nobody waits any more.
        ended <- Sync.ensure(left.completeUnitDiscard) {
          Fiber
            .initUnscoped(uploadCall(method.name, values, answer, left, method.item, items))
            // A defect on that fiber is one of this call: without it the caller would wait for an
            // answer that cannot come.
            .map(_.onComplete {
              case Result.Panic(defect) => answer.completeDiscard(Result.panic(defect))
              case _ => ()
            })
            .andThen(answer.uninterruptible.map(_.get))
        }
        result <- ended match
          case Left(error) => Abort.fail(error)
          case Right(Outcome.Error(text)) => Abort.fail(ClientError.HubError(text))
          case Right(Outcome.NoResult) =>
            decodeValue(method.method.result, HubValue.Null, "result")
          case Right(Outcome.Result(value)) =>
            decodeValue(method.method.result, value, "result")
      yield result
    }

  /** Run a call with an upload stream on the wire: its invocation, the items of the stream, and the
    * end of the stream.
    *
    * No interrupt reaches the fiber that runs this, so it owns the call from the invocation to the
    * end of the stream, and a caller that leaves at any step leaves neither half done. It ends when
    * the hub answered or when the caller left, whichever comes first. A call that the hub did not
    * answer is then given up, and the producer of the items is stopped.
    */
  private def uploadCall[U](
      name: MethodName,
      arguments: Vector[HubValue],
      answer: Fiber.Promise[Either[ClientError, Outcome], Any],
      left: Fiber.Promise[Unit, Any],
      codec: Codec[U],
      items: Stream[U, Async]
  )(using Tag[Emit[Chunk[U]]]): Unit < Async =
    val entry = Pending.Single(answer)
    // The connection takes no call, or took no message of this one: the caller gets its end.
    val refused: Unit < Async =
      awaitClosed.map(info => entry.fail(ClientError.Disconnected(info)))
    val over: Unit < Async =
      Async.raceFirst[Nothing, Unit, Any](
        answer.uninterruptible.map(_.getResult).unit,
        left.uninterruptible.map(_.get)
      )
    left.done.map {
      case true => ()
      case false =>
        reserve(CallMode.Blocking, name, arguments, Present(entry), UploadStreams.OneStream).map {
          case Absent => refused
          case Present((invoked, outputs)) =>
            // An entry that is still there at the end means that the caller left.
            Sync.ensure(
              Kyo.foreachDiscard(invoked.invocationId.toList)(abandon(_, CallKind.Single))
            ) {
              transmit(outputs).map {
                case false => refused
                case true =>
                  invoked.streamIds.headOption match
                    case None => over
                    case Some(stream) =>
                      // A defect of a write on one of the two fibers below is one of this call.
                      // An interrupt of the producer comes after the answer or after the caller
                      // left, and changes nothing then.
                      val told: Result[Any, Any] => Unit < Sync =
                        case Result.Panic(defect) => answer.completeDiscard(Result.panic(defect))
                        case _ => ()
                      for
                        source <- Fiber.initUnscoped(produce(stream, codec, items))
                        // The end is written after the producer ended. A fiber gives its result
                        // when it released all that it held, so no item can follow the end.
                        ender <- Fiber.initUnscoped(
                          source.getResult.map(produced =>
                            endUpload(stream, produced).andThen(told(produced))
                          )
                        )
                        _ <- ender.onComplete(told)
                        _ <- over
                        _ <- source.interrupt
                      yield ()
              }
            }
        }
    }
  end uploadCall

  /** Send each item of `items` on the upload stream, and say how the stream has to end. An item
    * that does not encode, or a source that fails, gives an end with an error text that holds no
    * value of an item.
    *
    * It writes no end itself. An interrupt reaches this fiber, and an end that an interrupt cut
    * between the state and the socket would never reach the hub.
    */
  private def produce[U](stream: StreamId, codec: Codec[U], items: Stream[U, Async])(using
      Tag[Emit[Chunk[U]]]
  ): UploadEnd < Async =
    val sent = items.foreach { item =>
      codec.encode(item, ValuePath.named("item")) match
        case Result.Success(value) =>
          val written = modify(phaseRef)(_.advance(_.uploadItem(stream, value))).map { outputs =>
            // No output means that the stream takes no item any more: the invocation or the
            // connection ended.
            if outputs.isEmpty then false else transmit(outputs)
          }
          Abort.run[Throwable](written).map {
            case Result.Success(true) => ()
            case Result.Success(false) => Abort.fail(UploadCut.Abandoned)
            // A write that throws is a defect of the socket and no fault of the source.
            case Result.Failure(thrown) => Abort.fail(new WriteDefect(thrown))
            case Result.Panic(thrown) => Abort.fail(new WriteDefect(thrown))
          }
        case _ => Abort.fail(UploadCut.NotEncoded)
    }
    Abort.run[UploadCut](Abort.run[WriteDefect](sent)).map {
      case Result.Success(Result.Success(_)) => UploadEnd.Whole
      case Result.Success(Result.Failure(defect)) => Abort.panic(defect.thrown)
      // The text of what the source threw can hold a value of an item, so it stays here.
      case Result.Success(Result.Panic(_)) => UploadEnd.Cut(UploadCut.SourceFailed)
      case Result.Failure(cut) => UploadEnd.Cut(cut)
      case Result.Panic(_) => UploadEnd.Cut(UploadCut.SourceFailed)
    }
  end produce

  /** Write the end of an upload stream whose producer ended with `produced`. A producer that was
    * interrupted gave no end: its stream was abandoned. The fiber that runs this is not
    * interrupted, so the end is in the state and on the socket, or in neither. A stream ends once,
    * and a connection that ended takes no end.
    */
  private def endUpload(stream: StreamId, produced: Result[Any, UploadEnd]): Unit < Async =
    val end = produced.getOrElse(UploadEnd.Cut(UploadCut.Abandoned))
    modify(phaseRef)(_.advance(_.endUpload(stream, end.error))).map(transmit).unit

  /** Send a non-blocking invocation. It returns when the message is written; the hub sends no
    * answer.
    */
  def send[A, R](method: HubMethod[A, R], arguments: A): Unit < (Async & Abort[ClientError]) =
    encode(method.arguments, arguments).map { values =>
      reserve(CallMode.NonBlocking, method.name, values, Absent).map(begin)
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
          tracked(CallKind.Stream, method.name, values, Pending.Items(mailbox)) {
            def pull: Unit < (Emit[Chunk[R]] & Async & Abort[ClientError]) =
              mailbox.take.map {
                case StreamEvent.Item(value) =>
                  decodeValue(method.result, value, "item").map { item =>
                    Emit.value(Chunk(item)).andThen(pull)
                  }
                case StreamEvent.End(Right(())) => ()
                case StreamEvent.End(Left(error)) => Abort.fail(error)
              }
            pull
          }
        }
      }
    }
end HubConnection

object HubConnection:
  /** A call that has its invocation ID, and the messages that start it. */
  private type Started = (Invoked, Vector[Output])

  /** The most negotiate redirects a start follows. */
  val MaxRedirects: Int = 100

  /** Where the WebSocket opens: the URL after redirects, the negotiated connection unless
    * negotiation was skipped, and the access token of a redirect.
    */
  final private case class Target(
      url: HubUrl,
      connection: Option[NegotiatedConnection],
      redirectToken: Option[AccessToken]
  )

  private val StoppedInfo = CloseInfo(CloseCause.Stopped, None, false)
  private val TimedOutSuffix = "the step timed out."
  private val NegotiateTimeoutText =
    s"The server sent no negotiate response within the handshake timeout: $TimedOutSuffix"
  private val OpenTimeoutText =
    s"The WebSocket did not open within the handshake timeout: $TimedOutSuffix"

  /** Error text of an upload stream whose item did not encode. It holds nothing of the item. */
  private[client] val UploadEncodeFailedText = "An item of the upload stream could not be encoded."

  /** Error text of an upload stream whose source failed. It holds nothing of the failure. */
  private[client] val UploadSourceFailedText = "The source of the upload stream failed."

  /** Error text of an upload stream whose invocation ended, or was given up, before the stream. */
  private[client] val UploadAbandonedText =
    "The client ended the upload stream before its last item."

  /** A write of an upload item that threw `thrown`. The producer ends with it as its own defect.
    */
  final private class WriteDefect(val thrown: Throwable)

  /** Why an upload stream ends before the last item of its source. A producer stops with one of
    * these, so it cannot stop with a clean end.
    */
  private enum UploadCut(val text: String) derives CanEqual:
    /** An item did not encode. */
    case NotEncoded extends UploadCut(UploadEncodeFailedText)

    /** The source failed. */
    case SourceFailed extends UploadCut(UploadSourceFailedText)

    /** The invocation or the connection ended, or the caller left, before the last item. */
    case Abandoned extends UploadCut(UploadAbandonedText)

  /** How an upload stream ends on the wire. */
  private enum UploadEnd derives CanEqual:
    /** The source gave its last item. */
    case Whole

    /** The stream ends with the error text of `why`. */
    case Cut(why: UploadCut)

    def error: Option[String] = this match
      case Whole => None
      case Cut(why) => Some(why.text)

  private val HandshakeTimeoutText =
    s"The server sent no handshake response within the handshake timeout: $TimedOutSuffix"
  private val TokenTimeoutText =
    s"The access token function gave no answer within the handshake timeout: $TimedOutSuffix"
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
    *
    * Each call of the token function must end within the handshake timeout. `failed` makes the
    * failure of the step from its text, when the function gives no answer in that time or fails.
    * The text of a failed function names only the type of its error, because the error text can
    * hold the token that the function could not give.
    */
  private def tokenFor(
      options: ClientOptions,
      redirectToken: Option[AccessToken]
  )(failed: String => Nothing < Abort[ClientError]): Option[AccessToken] <
    (Async &
      Abort[
        ClientError
      ]) =
    redirectToken match
      case Some(token) => Some(token)
      case None =>
        options.accessToken match
          case None => None
          case Some(ask) =>
            Deadline
              .within(options.handshakeTimeout)(Abort.run[Nothing](Async.defer(ask())))
              .map {
                case Absent => failed(TokenTimeoutText)
                case Present(Result.Success(token)) => token
                case Present(Result.Panic(error)) =>
                  failed(s"The access token function failed with ${typeName(error)}.")
              }

  /** The type of an error without its package, for a text that must not hold the error text. */
  private def typeName(error: Throwable): String =
    val name = error.getClass.getName
    name.substring(name.lastIndexOf('.') + 1)

  private def describeFailure(failure: TransportFailure, secrets: Vector[String]): String =
    failure match
      case TransportFailure.Unreachable(detail) => Redaction.text(detail, secrets)
      case TransportFailure.Rejected(Some(status)) =>
        s"The server answered with the status $status."
      case TransportFailure.Rejected(None) => "The server refused the request."
      case TransportFailure.Malformed(detail) => Redaction.text(detail, secrets)
      case TransportFailure.NotOpened => "The WebSocket did not open."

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
      tokenFor(options, redirectToken)(failed).map { token =>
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
    def tokenFailed(detail: String): Nothing < Abort[ClientError] =
      Abort.fail(ClientError.WebSocketFailed(None, detail))
    tokenFor(options, target.redirectToken)(tokenFailed).map { token =>
      val transportId = target.connection.map(_.transportId)
      val secrets = token.map(_.expose).toVector ++ transportId.toVector
      val byHeader = transport.headerAuthorization
      val url = target.url.connect(transportId, if byHeader then None else token)
      def failed(status: Option[Int], detail: String): Nothing < Abort[ClientError] =
        Abort.fail(ClientError.WebSocketFailed(status, detail))
      // The socket belongs to the scope of the caller from the step that opens it. So a timeout or an
      // interrupt that comes before the connection owns the socket still ends it.
      def opening: Result[TransportFailure, ClientSocket] < (Scope & Async) =
        Abort.run[TransportFailure](
          Sync.defer(transport.open(url, if byHeader then token else None))
        )
      for
        opened <- Clock.now
        attempt <- Deadline.withinScope(options.handshakeTimeout)(opening)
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
        phaseRef <- AtomicRef.init[ConnectionPhase](ConnectionPhase.Live(state, Map.empty))
        timesRef <- AtomicRef.init(
          ConnectionTimes.opened(
            opened,
            options.keepAliveInterval,
            options.serverTimeout,
            options.handshakeTimeout
          )
        )
        signal <- KeepAliveSignal.init
        calls <- Mailbox.init[Maybe[Call]]
        handshake <- Fiber.Promise.init[Either[String, Unit], Any]
        closeRequested <- Fiber.Promise.init[CloseInfo, Any]
        closedPromise <- Fiber.Promise.init[CloseInfo, Any]
        connection = new HubConnection(
          target.connection.map(_.connectionId),
          secrets,
          options,
          handlers,
          socket,
          phaseRef,
          timesRef,
          signal,
          calls,
          handshake,
          closeRequested,
          closedPromise
        )
        _ <- Scope.acquireRelease(Fiber.initUnscoped(connection.run))(_ => connection.stop)
        _ <- Fiber.init(connection.handlerLoop)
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
  end open

  /** Start a connection to the hub at `url`.
    *
    * Unless `options.skipNegotiation` is set, the client negotiates first and follows up to
    * `MaxRedirects` redirects. It then opens the WebSocket and completes the JSON handshake. Each
    * negotiate request, each call of the access token function, and the open together with the
    * handshake response, must end within `options.handshakeTimeout`. A failure names the step that
    * failed. The connection stops when the scope ends.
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
