package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.mediator.*

final case class StreamCommand[C](
    streamId: StreamId,
    command: C,
    metadata: EventMetadata = EventMetadata.empty
)
final case class Decision[S, E](before: S, after: S, events: Chunk[E], terminal: Boolean)
enum DispatchMode:
  case Sequential, Concurrent
enum PublishFailurePolicy:
  case PropagateError, RecordAndContinue

/** Positions can only come from traversing a nonempty committed batch. */
final class PublishPosition private[eventing] (val count: Int, val index: Int)
final class PostCommitFailure private[eventing] (
    val streamId: StreamId,
    val position: PublishPosition,
    val lastVersion: StreamVersion,
    val cause: Result.Error[?]
):
  override def toString: String =
    s"Post-commit failure at index ${position.index} of ${position.count}"

type SendError = EventStoreError | PostCommitFailure

final class EventPublisher[X, E] private (
    deliver: (X, Chunk[StoredEvent[E]], EventingObserver) => Unit <
      (Async & Abort[PostCommitFailure])
):
  private[eventing] def publish(ctx: X, rows: Chunk[StoredEvent[E]], observer: EventingObserver) =
    deliver(ctx, rows, observer)

object EventPublisher:
  def silent[X, E]: EventPublisher[X, E] = new EventPublisher((_, _, _) => ())
  def perEvent[X, E, F](
      topic: Topic[X, StoredEvent[E], F],
      mode: DispatchMode = DispatchMode.Sequential,
      failure: PublishFailurePolicy = PublishFailurePolicy.PropagateError
  )(using ConcreteTag[F | MediatorError]): EventPublisher[X, E] =
    new EventPublisher((ctx, rows, observer) =>
      Kyo.foreachDiscard(rows.indices)(i =>
        notify(topic, ctx, rows(i), mode, failure, rows, i, observer)
      )
    )
  def batch[X, E, F](
      topic: Topic[X, Chunk[StoredEvent[E]], F],
      mode: DispatchMode = DispatchMode.Sequential,
      failure: PublishFailurePolicy = PublishFailurePolicy.PropagateError
  )(using ConcreteTag[F | MediatorError]): EventPublisher[X, E] =
    new EventPublisher((ctx, rows, observer) =>
      if rows.isEmpty then () else notify(topic, ctx, rows, mode, failure, rows, 0, observer)
    )

  private def notify[X, A, F, E](
      topic: Topic[X, A, F],
      ctx: X,
      value: A,
      mode: DispatchMode,
      failure: PublishFailurePolicy,
      rows: Chunk[StoredEvent[E]],
      index: Int,
      observer: EventingObserver
  )(using ConcreteTag[F | MediatorError]): Unit < (Async & Abort[PostCommitFailure]) =
    Abort
      .run[F | MediatorError](Async.defer {
        mode match
          case DispatchMode.Sequential => topic.publish(ctx, value)
          case DispatchMode.Concurrent => topic.publishConcurrent(ctx, value)
      })
      .map {
        case Result.Success(_) => ()
        case error: Result.Error[?] =>
          val last = rows.last
          val pos = new PublishPosition(rows.size, index)
          observer.record(Telemetry.PublishFailed(last.streamId, pos)).andThen {
            failure match
              case PublishFailurePolicy.RecordAndContinue => ()
              case PublishFailurePolicy.PropagateError =>
                Abort.fail(new PostCommitFailure(last.streamId, pos, last.streamVersion, error))
          }
      }
end EventPublisher

object EventBridge:
  def step[C, S, E, R](
      decider: Decider[C, S, E, R],
      state: S,
      command: C
  ): Result[R, Decision[S, E]] =
    decider.decide(command, state).map { events =>
      val after = decider.foldFrom(state, events)
      Decision(state, after, events, decider.isTerminal(after))
    }

  def preview[X, C, S, E, R](
      decider: Decider[C, S, E, R]
  ): Sender[X, (S, C), Result[R, Decision[S, E]], Nothing] =
    Mediator.sender((_, input) => step(decider, input._1, input._2))

  def sender[X, C, S, E, R](
      runner: DeciderRunner[C, S, E, R],
      publisher: EventPublisher[X, E] = EventPublisher.silent[X, E],
      observer: EventingObserver = EventingObserver.silent,
      metadata: (X, StreamCommand[C]) => EventMetadata = (_: X, q: StreamCommand[C]) => q.metadata
  ): Sender[X, StreamCommand[C], CommandOutcome[S, E, R], SendError] =
    Mediator.sender { (ctx, q) =>
      Abort.run[EventStoreError](runner.execute(q.streamId, q.command, metadata(ctx, q))).map {
        result =>
          observe(q.streamId, result, observer).andThen(Abort.get(result)).map {
            case accepted @ CommandOutcome.Accepted(_, events) =>
              publisher.publish(ctx, events, observer).andThen(accepted)
            case other => other
          }
      }
    }

  private[eventing] def observe[S, E, R](
      id: StreamId,
      result: Result[EventStoreError, CommandOutcome[S, E, R]],
      observer: EventingObserver
  ): Unit < Sync =
    result match
      case Result.Success(outcome) =>
        val kind = outcome match
          case CommandOutcome.Accepted(_, _) => CommandResult.Accepted
          case CommandOutcome.NoOp(_) => CommandResult.NoOp
          case CommandOutcome.Rejected(_) => CommandResult.Rejected
        observer.record(Telemetry.CommandExecuted(id, kind))
      case Result.Failure(error) =>
        observer.record(Telemetry.CommandFailed(id, StoreErrorKind.classify(error)))
      case Result.Panic(_) => ()

  def reject[X, C, S, E, R](
      format: R => String
  ): Middleware[X, StreamCommand[C], CommandOutcome[S, E, R], SendError] =
    (_, q, next) =>
      next(q).map {
        case CommandOutcome.Rejected(reason) => Abort.fail(MediatorError.Rejected(format(reason)))
        case other => other
      }

  def react[E, C, S](reactor: Reactor[E, C], event: StoredEvent[E])(
      dispatch: (C, EventMetadata) => Unit < S
  ): Unit < S =
    val metadata =
      EventMetadata(event.metadata.correlationId, CausationId.parse(event.eventId.value).toMaybe)
    Kyo.foreachDiscard(reactor.react(event.data))(c => dispatch(c, metadata))

  def handler[X, E, C, A, F](
      reactor: Reactor[E, C],
      route: (StoredEvent[E], C) => StreamId,
      target: Sender[X, StreamCommand[C], A, F]
  ): (X, StoredEvent[E]) => Dispatch[F, Unit] =
    (ctx, event) =>
      react(reactor, event)((c, m) => target.send(ctx, StreamCommand(route(event, c), c, m)).unit)

  def projection[E, C](reactor: Reactor[E, C])(
      dispatch: (C, EventMetadata) => Unit < (Async & Abort[EventStoreError])
  ): ProjectionHandler[E] =
    ProjectionHandler(batch => Kyo.foreachDiscard(batch)(event => react(reactor, event)(dispatch)))
end EventBridge
