package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.actors.*

/** The one program of a decider actor. `DeciderActor.spawn` runs it in a mailbox, and
  * `DeciderActor.receive` gives it to a caller.
  */
final private[eventing] class DeciderProgram[C, S, E, R](
    id: StreamId,
    store: EventStore,
    decider: Decider[C, S, E, R],
    ids: IdGenerator,
    retry: RetryPolicy,
    terminal: TerminalBehavior,
    streamType: Maybe[StreamType],
    observer: EventingObserver,
    fanOut: StoredEvent[E] => Unit < DeciderActor.FanOut,
    snapshots: Maybe[SnapshotConfig[S]],
    codec: EventCodec[E],
    readBatchSize: Maybe[BatchSize]
):
  private type Message = DeciderMessage[C, S, E, R]
  private type Memory = DeciderMemory[S]
  private type Answer = Result[EventStoreError, CommandOutcome[S, E, R]]
  private type End = Result[EventStoreError, S]

  def run: Receive[Message, End] =
    Receive.eval[Message, Result[EventStoreError, Memory]](Abort.run(hydrate)).flatMap {
      case Result.Success(memory) => loop(memory)
      case Result.Failure(error) => Receive.done(Result.fail(error))
      case Result.Panic(cause) => Receive.eval(Abort.panic(cause))
    }

  // The handler of a closed mailbox is only around one read. Around the loop, each message would
  // keep the context of the message before it.
  private val read: Receive[Message, Maybe[Message]] =
    Receive.next[Message].map(Present(_)).onClosed(Receive.done(Absent))

  def loop(memory: Memory): Receive[Message, End] =
    read.flatMap {
      case Absent => Receive.done(Result.succeed(memory.state))
      case Present(message) =>
        Receive.eval[Message, DeciderTurn[S]](handle(memory, message)).flatMap {
          case DeciderTurn.Warm(next) => loop(next)
          case DeciderTurn.Ended(result) => Receive.done(result)
        }
    }

  private def handle(memory: Memory, message: Message): DeciderTurn[S] < Async =
    message match
      case DeciderMessage.Stop() => DeciderTurn.Ended(Result.succeed(memory.state))
      case DeciderMessage.Query(reply) =>
        reply.send(memory.state).andThen(DeciderTurn.Warm(memory))
      case DeciderMessage.Execute(command, metadata, reply) =>
        attempt(memory, command, metadata, retry).map { (turn, answer) =>
          observer.outcome(id, streamType, answer).andThen {
            val rows = answer.foldError(_.events, _ => Chunk.empty)
            val settled: DeciderTurn[S] < Async = turn match
              case DeciderTurn.Warm(next) if rows.nonEmpty =>
                publish(rows)
                  .andThen(save(next))
                  .map(DeciderTurn.afterCommit(_, decider, terminal))
              case _ => turn
            settled.map(next => reply.send(answer).andThen(next))
          }
        }

  def hydrate: Memory < (Async & Abort[EventStoreError]) =
    restore.map(_.fold(page(DeciderMemory.empty(decider.initial), Absent))(following))

  private def restore: Maybe[Memory] < (Async & Abort[EventStoreError]) =
    snapshots.fold[Maybe[Memory] < (Async & Abort[EventStoreError])](Absent) { config =>
      config.toSource.store.load(id).map {
        case Present(snapshot) if snapshot.streamId == id =>
          config.toSource.codec.decodeSnapshot(snapshot) match
            case Result.Success(Present(state)) =>
              store
                .streamVersion(id)
                .map(DeciderMemory.restored(state, snapshot.streamVersion, _))
            case Result.Success(Absent) | Result.Failure(_) => Absent
            case Result.Panic(cause) => Abort.panic(cause)
        case _ => Absent
      }
    }

  private def following(memory: Memory): Memory < (Async & Abort[EventStoreError]) =
    memory.version match
      case Absent => memory
      case Present(version) => version.next.foldError(n => page(memory, Present(n)), _ => memory)

  private def page(
      memory: Memory,
      from: Maybe[StreamVersion]
  ): Memory < (Async & Abort[EventStoreError]) =
    store
      .readStream(id, ReadStreamOptions(fromVersion = from, batchSize = readBatchSize))
      .map(decode)
      .map { rows =>
        val next = memory.evolve(decider, rows)
        if readBatchSize.exists(_.toInt <= rows.size) then following(next) else next
      }

  private def decode(rows: Chunk[StoredEvent[Payload]]) =
    Kyo.foreach(rows)(row =>
      Abort.get(codec.decodeStored(row).mapFailure(EventStoreError.CodecError(_)))
    )

  private def attempt(
      memory: Memory,
      command: C,
      metadata: EventMetadata,
      left: RetryPolicy
  ): (DeciderTurn[S], Answer) < Async =
    def warm(next: Memory, answer: Answer) = (DeciderTurn.Warm(next), answer)
    def ended(error: EventStoreError): (DeciderTurn[S], Answer) =
      (DeciderTurn.Ended(Result.fail(error)), Result.fail(error))
    decider.decide(command, memory.state) match
      case Result.Failure(reason) => warm(memory, Result.succeed(CommandOutcome.Rejected(reason)))
      case Result.Panic(cause) => Abort.panic(cause)
      case Result.Success(events) if events.isEmpty =>
        warm(memory, Result.succeed(CommandOutcome.NoOp(memory.state)))
      case Result.Success(events) =>
        Abort.run[EventStoreError](append(memory, events, metadata)).map {
          case Result.Failure(conflict: EventStoreError.ConcurrencyConflict) =>
            Abort.run[EventStoreError](hydrate).map {
              case Result.Success(fresh) =>
                RetryPolicy
                  .parse(left.maxAttempts - 1)
                  .foldError(
                    attempt(fresh, command, metadata, _),
                    _ => warm(fresh, Result.fail(conflict))
                  )
              case Result.Failure(error) => ended(error)
              case Result.Panic(cause) => Abort.panic(cause)
            }
          case Result.Failure(error) => warm(memory, Result.fail(error))
          case Result.Panic(cause) => Abort.panic(cause)
          case Result.Success(commit) =>
            // The store has the events. If they do not decode, the state is not known.
            Abort.run[EventStoreError](decode(commit.recordedEvents)).map {
              case Result.Success(rows) =>
                val next = memory.evolve(decider, rows)
                warm(next, Result.succeed(CommandOutcome.Accepted(next.state, rows)))
              case Result.Failure(error) => ended(error)
              case Result.Panic(cause) => Abort.panic(cause)
            }
        }
    end match
  end attempt

  private def append(memory: Memory, events: Chunk[E], metadata: EventMetadata) =
    Kyo
      .foreach(events) { event =>
        Abort.get(codec.encode(event).mapFailure(EventStoreError.CodecError(_))).map { encoded =>
          ids.next.map(key => encoded.toProposedEvent(key, metadata))
        }
      }
      .map(batch => store.append(id, memory.expected, batch, streamType))

  private def publish(rows: Chunk[StoredEvent[E]]): Unit < Async =
    Kyo.foreachDiscard(PublishPosition.each(rows)) { position =>
      Abort
        .run[ActorError | TopicError | Throwable](Async.defer(fanOut(rows(position.index))))
        .map {
          case Result.Success(_) => ()
          case _ => observer.record(Telemetry.PublishFailed(id, position))
        }
    }

  /** Save a snapshot when the policy asks for one. The commit is stored, so a failure goes to the
    * observer and not to the caller, and the next commit tries again.
    */
  private def save(memory: Memory): Memory < Async =
    (snapshots, memory.version) match
      case (Present(config), Present(version)) =>
        config.writeMode match
          case SnapshotWriteMode.ReadWrite(clock, policy)
              if policy.shouldSnapshot(memory.snapshot, version) =>
            val source = config.toSource
            // Deferred, so that an exception of the clock, the codec or the store ends in the
            // result too, and the caller keeps its reply.
            val write = Async.defer {
              for
                at <- clock.now
                encoded = source.codec.encodeSnapshot(id, version, memory.state, at)
                snapshot <- Abort.get(encoded.mapFailure(EventStoreError.CodecError(_)))
                _ <- source.store.save(snapshot)
              yield ()
            }
            Abort.run[EventStoreError](write).map { result =>
              def failed(kind: StoreErrorKind) =
                observer.record(Telemetry.SnapshotFailed(id, kind)).andThen(memory)
              result match
                case Result.Success(_) => memory.saved
                case Result.Failure(error) => failed(StoreErrorKind.classify(error))
                case Result.Panic(_) => failed(StoreErrorKind.StorageError)
            }
          case _ => memory
      case _ => memory
end DeciderProgram
