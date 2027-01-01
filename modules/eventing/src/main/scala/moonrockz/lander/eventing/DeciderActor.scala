package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.actors.{RetryPolicy as _, *}

enum TerminalBehavior:
  case KeepAlive, StopAfterReply

/** The mailbox owns one stream. An expired ask cannot roll back an admitted command. */
trait DeciderActor[C, S, E, R]:
  def streamId: StreamId
  def execute(
      command: C,
      metadata: EventMetadata = EventMetadata.empty,
      wait: WaitPolicy = WaitPolicy.default
  ): CommandOutcome[S, E, R] < (Async & Abort[ActorError | EventStoreError])
  def state: S < (Async & Abort[ActorError])
  def stop: ActorEnd < Async
  def join: ActorEnd < Async

object DeciderActor:
  final private case class Cursor[S](state: S, version: Maybe[StreamVersion])
  private enum Message[C, S, E, R]:
    case Query(reply: Reply[S])
    case Execute(
        command: C,
        metadata: EventMetadata,
        reply: Reply[Result[EventStoreError, CommandOutcome[S, E, R]]]
    )

  def spawn[C, S, E, R](
      id: StreamId,
      store: EventStore,
      decider: Decider[C, S, E, R],
      ids: IdGenerator,
      retry: RetryPolicy = RetryPolicy.default,
      terminal: TerminalBehavior = TerminalBehavior.KeepAlive,
      streamType: Maybe[StreamType] = Absent,
      observer: EventingObserver = EventingObserver.silent,
      fanOut: StoredEvent[E] => Unit < (Async & Abort[ActorError]) = (_: StoredEvent[E]) => (),
      mailbox: MailboxPolicy = MailboxPolicy.default
  )(using
      codec: EventCodec[E]
  ): DeciderActor[C, S, E, R] < (Scope & Async & Abort[EventStoreError]) =
    type Outcome = CommandOutcome[S, E, R]
    type Answer = Result[EventStoreError, Outcome]
    type Transition = (Option[Cursor[S]], Answer)
    def decode(rows: Chunk[StoredEvent[Payload]]) =
      Kyo.foreach(rows)(row =>
        Abort.get(codec.decodeStored(row).mapFailure(EventStoreError.CodecError(_)))
      )
    def hydrate: Cursor[S] < (Async & Abort[EventStoreError]) =
      store
        .readStream(id)
        .map(rows =>
          decode(rows).map(events =>
            Cursor(
              decider.fold(events.map(_.data)),
              Maybe.fromOption(events.lastOption.map(_.streamVersion))
            )
          )
        )

    def attempt(cursor: Cursor[S], command: C, metadata: EventMetadata, left: Int): Transition <
      Async =
      decider.decide(command, cursor.state) match
        case Result.Failure(reason) =>
          (Some(cursor), Result.succeed(CommandOutcome.Rejected(reason)))
        case Result.Panic(cause) => Abort.panic(cause)
        case Result.Success(events) if events.isEmpty =>
          (Some(cursor), Result.succeed(CommandOutcome.NoOp(cursor.state)))
        case Result.Success(events) =>
          val expected =
            cursor.version.fold[ExpectedVersion](ExpectedVersion.NoStream)(ExpectedVersion.Exact(_))
          Abort
            .run[EventStoreError] {
              Kyo
                .foreach(events) { event =>
                  Abort.get(codec.encode(event).mapFailure(EventStoreError.CodecError(_))).map {
                    encoded =>
                      ids.next.map(key => encoded.toProposedEvent(key, metadata))
                  }
                }
                .map(batch => store.append(id, expected, batch, streamType))
            }
            .map {
              case Result.Failure(conflict: EventStoreError.ConcurrencyConflict) =>
                Abort.run[EventStoreError](hydrate).map {
                  case Result.Success(fresh) if left > 1 =>
                    attempt(fresh, command, metadata, left - 1)
                  case Result.Success(fresh) => (Some(fresh), Result.fail(conflict))
                  case Result.Failure(e) => (None, Result.fail(e))
                  case Result.Panic(e) => Abort.panic(e)
                }
              case Result.Failure(e) => (Some(cursor), Result.fail(e))
              case Result.Panic(e) => Abort.panic(e)
              case Result.Success(commit) =>
                Abort.run[EventStoreError](decode(commit.recordedEvents)).map {
                  case Result.Failure(e) => (None, Result.fail(e))
                  case Result.Panic(e) => Abort.panic(e)
                  case Result.Success(rows) =>
                    val state = decider.foldFrom(cursor.state, rows.map(_.data))
                    val next = Cursor(state, commit.nextExpectedVersion)
                    (Some(next), Result.succeed(CommandOutcome.Accepted(state, rows)))
                }
            }

    def publish(rows: Chunk[StoredEvent[E]]): Unit < Async =
      Kyo.foreachDiscard(rows.indices) { i =>
        Abort.run[ActorError](Async.defer(fanOut(rows(i)))).map {
          case Result.Success(_) => ()
          case _ => observer.record(Telemetry.PublishFailed(id, new PublishPosition(rows.size, i)))
        }
      }

    hydrate.map { initial =>
      Actors
        .start[Cursor[S], Message[C, S, E, R]](initial, mailbox) { (cursor, message) =>
          message match
            case Message.Query(reply) => reply.send(cursor.state).andThen(Next.Continue(cursor))
            case Message.Execute(command, metadata, reply) =>
              attempt(cursor, command, metadata, retry.maxAttempts).map { (fresh, result) =>
                val rows = result.foldError(_.events, _ => Chunk.empty)
                EventBridge
                  .observe(id, result, observer)
                  .andThen(publish(rows))
                  .andThen(reply.send(result))
                  .map { _ =>
                    fresh match
                      case None => Next.Stop
                      case Some(next)
                          if rows.nonEmpty && terminal == TerminalBehavior.StopAfterReply && decider
                            .isTerminal(next.state) =>
                        Next.Stop
                      case Some(next) => Next.Continue(next)
                  }
              }
        }
        .map { actor =>
          new DeciderActor[C, S, E, R]:
            val streamId = id
            def execute(command: C, metadata: EventMetadata, wait: WaitPolicy) =
              actor.ref
                .ask[Answer](reply => Message.Execute(command, metadata, reply), wait)
                .map(Abort.get(_))
            def state = actor.ref.ask[S](Message.Query(_))
            def stop = actor.drain
            def join = actor.join
        }
    }
  end spawn
end DeciderActor
