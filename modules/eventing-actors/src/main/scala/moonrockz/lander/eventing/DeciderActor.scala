package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.actors.*

enum TerminalBehavior:
  case KeepAlive, StopAfterReply

/** What a decider actor understands. Use it with `DeciderActor.receive`, for example in a test that
  * runs a list of messages with no actor.
  */
enum DeciderMessage[C, S, E, R]:
  case Execute(
      command: C,
      metadata: EventMetadata,
      reply: Reply[Result[EventStoreError, CommandOutcome[S, E, R]]]
  )
  case Query(reply: Reply[S])

  /** End now. The messages that wait behind this one do not run. */
  case Stop()

/** The mailbox owns one stream. An expired ask cannot roll back an admitted command. */
trait DeciderActor[C, S, E, R]:
  def streamId: StreamId
  def execute(
      command: C,
      metadata: EventMetadata = EventMetadata.empty,
      wait: WaitPolicy = WaitPolicy.default
  ): CommandOutcome[S, E, R] < (Async & Abort[ActorError | EventStoreError])
  def state: S < (Async & Abort[ActorError])

  /** Run the commands that wait, and then end. */
  def stop: ActorEnd < Async
  def join: ActorEnd < Async

object DeciderActor:
  /** What a fan-out can do. `topic.publish` and `destination.send` have this type. */
  type FanOut = Async & Abort[ActorError | TopicError | Throwable]

  /** The program of a decider actor as a value. Each run reads the stream first and ends with the
    * last state, or with the store error that made the state unknown.
    *
    * After a commit the order is: telemetry, `fanOut`, snapshot, reply. A failure of the second or
    * the third keeps the commit and its reply, and goes to the `observer`.
    */
  def receive[C, S, E, R](
      id: StreamId,
      store: EventStore,
      decider: Decider[C, S, E, R],
      ids: IdGenerator,
      retry: RetryPolicy = RetryPolicy.default,
      terminal: TerminalBehavior = TerminalBehavior.KeepAlive,
      streamType: Maybe[StreamType] = Absent,
      observer: EventingObserver = EventingObserver.silent,
      fanOut: StoredEvent[E] => Unit < FanOut = (_: StoredEvent[E]) => (),
      snapshots: Maybe[SnapshotConfig[S]] = Absent,
      upcaster: Maybe[Upcaster] = Absent,
      readBatchSize: Maybe[BatchSize] = Absent
  )(using
      codec: EventCodec[E]
  ): Receive[DeciderMessage[C, S, E, R], Result[EventStoreError, S]] =
    DeciderProgram(
      id,
      store,
      decider,
      ids,
      retry,
      terminal,
      streamType,
      observer,
      fanOut,
      snapshots,
      upcaster.fold(codec)(codec.withUpcaster),
      readBatchSize
    ).run

  /** Read the stream, so that the caller gets a failure of the store, and then start the program of
    * `receive` in a mailbox that the scope owns.
    */
  def spawn[C, S, E, R](
      id: StreamId,
      store: EventStore,
      decider: Decider[C, S, E, R],
      ids: IdGenerator,
      retry: RetryPolicy = RetryPolicy.default,
      terminal: TerminalBehavior = TerminalBehavior.KeepAlive,
      streamType: Maybe[StreamType] = Absent,
      observer: EventingObserver = EventingObserver.silent,
      fanOut: StoredEvent[E] => Unit < FanOut = (_: StoredEvent[E]) => (),
      mailbox: MailboxPolicy = MailboxPolicy.default,
      snapshots: Maybe[SnapshotConfig[S]] = Absent,
      upcaster: Maybe[Upcaster] = Absent,
      readBatchSize: Maybe[BatchSize] = Absent
  )(using
      codec: EventCodec[E]
  ): DeciderActor[C, S, E, R] < (Scope & Async & Abort[EventStoreError]) =
    val program = DeciderProgram(
      id,
      store,
      decider,
      ids,
      retry,
      terminal,
      streamType,
      observer,
      fanOut,
      snapshots,
      upcaster.fold(codec)(codec.withUpcaster),
      readBatchSize
    )
    program.hydrate.map(memory => Actors.startReceive(program.loop(memory), mailbox)).map { actor =>
      new DeciderActor[C, S, E, R]:
        val streamId = id
        def execute(command: C, metadata: EventMetadata, wait: WaitPolicy) =
          actor.ref
            .ask[Result[EventStoreError, CommandOutcome[S, E, R]]](
              DeciderMessage.Execute(command, metadata, _),
              wait
            )
            .map(Abort.get(_))
        def state = actor.ref.ask[S](DeciderMessage.Query(_))
        def stop = actor.drain.map(ended)
        def join = actor.join.map(ended)
    }
  end spawn

  // A program that ends with a store error gave that error to its caller, so the actor completes.
  private def ended(end: ReceiveEnd[?]): ActorEnd = end match
    case ReceiveEnd.Finished(_) => ActorEnd.Completed
    case ReceiveEnd.MailboxClosed => ActorEnd.MailboxClosed
    case ReceiveEnd.Cancelled => ActorEnd.Cancelled
    case ReceiveEnd.Failed(cause) => ActorEnd.Failed(cause)
end DeciderActor
