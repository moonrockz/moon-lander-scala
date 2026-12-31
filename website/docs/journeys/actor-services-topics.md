# Build actor services, destinations, topics, and structured scopes (J2.14)

Use `RequestActor` for request/response work without boilerplate message enums,
`ServiceRef` for serialized heterogeneous state methods, `Destination` to adapt
any send-only target without extra queues, `Topic` for scope-bound fan-out, and
`ScopeRuntime.scope` for structured sibling supervision and bounded cleanup.

## Request responders and serialized services

```scala
// example:responder-and-service
final class Account(var balance: Int)
final case class ResponderServiceSummary(
    doubled: Int,
    rejected: Result[String, Int],
    balance: Int,
    summary: String
)

def runResponderAndService(
    runtime: ScopeRuntime
): ResponderServiceSummary < (Async & Abort[StartError | ActorError | Throwable]) =
  runtime.scope { scope =>
    for
      doubler <- scope.respond[Int, Int]()(value => Async.defer(value * 2))
      doubled <- doubler.ask(21)
      validator <- scope.respond[Int, Result[String, Int]]() { value =>
        if value < 0 then Result.fail("negative") else Result.succeed(value)
      }
      rejected <- validator.ask(-1)
      account <- scope.create(new Account(10))
      _ <- account.tell(_.balance += 5)
      balance: Int <- account.ask(_.balance)
      summary: String <- account.ask(a => s"balance=${a.balance}")
    yield ResponderServiceSummary(doubled, rejected, balance, summary)
  }
```

- `scope.respond` creates a `RequestActor[Req, Res]` that answers each caller
  automatically from the handler's return value. Return domain rejections inside
  `Res` (such as `Result[E, A]`) to keep the responder running; uncaught errors
  terminate the responder, fail its owner scope, and wake pending callers with
  `ActorError.Failed(cause)`.
- `scope.create` creates a `ServiceRef[S]` that serializes closures against one
  owned value `S` with heterogeneous per-call return types. An `ask` error is
  returned to its caller while keeping prior state mutations and leaving the
  service running; an uncaught `tell` error terminates the service and fails its
  owner scope.
- Neither `RequestActor` nor `ServiceRef` exposes its underlying `ActorRef`,
  private state, or queued closures on `close`: `close` returns `Unit` and wakes
  queued callers with `ActorError.Closed`.

## Typed message destinations and scoped topics

```scala
// example:destinations-and-topics
enum CounterEvent:
  case Delta(amount: Int)
  case Total(reply: Reply[Int])

final case class TopicFanOutSummary(
    outerTotal: Int,
    innerTotal: Int,
    remainingSubscribers: ActorCount
)

def runDestinationsAndTopics(
    runtime: ScopeRuntime
): TopicFanOutSummary < (Async & Abort[StartError | ActorError | TopicError | Throwable]) =
  runtime.scope { scope =>
    for
      topic <- Topic.create[Int]
      first <- scope.start(0) { (total, msg: CounterEvent) =>
        msg match
          case CounterEvent.Delta(amount) => Next.Continue(total + amount)
          case CounterEvent.Total(reply) => reply.send(total).andThen(Next.Continue(total))
      }
      second <- scope.start(0) { (total, msg: CounterEvent) =>
        msg match
          case CounterEvent.Delta(amount) => Next.Continue(total + amount)
          case CounterEvent.Total(reply) => reply.send(total).andThen(Next.Continue(total))
      }
      firstDest: Destination[Int] = first.ref.toDestination.contramap(CounterEvent.Delta.apply)
      secondDest: Destination[Int] = second.ref.toDestination.contramap(CounterEvent.Delta.apply)
      _ <- scope.subscribe(topic, firstDest)
      _ <- runtime.scope { inner =>
        for
          _ <- inner.subscribe(topic, secondDest)
          _ <- topic.publish(10)
        yield ()
      }
      _ <- topic.publish(5)
      remaining <- topic.subscriberCount
      t1 <- first.ref.ask(CounterEvent.Total.apply)
      t2 <- second.ref.ask(CounterEvent.Total.apply)
    yield TopicFanOutSummary(outerTotal = t1, innerTotal = t2, remainingSubscribers = remaining)
  }
```

- `Destination[-M]` adapts `ActorRef[M]` (`ref.toDestination` or
  `Destination.fromActor`), `Reply[M]` (`Destination.fromReply`), Kyo
  `Channel[M]` (`Destination.fromChannel`), and custom `send`/`trySend`
  callbacks (`Destination.from`).
- `Destination.contramap` maps messages synchronously before admission with zero
  extra queues or fibers, preserving bounded mailbox capacity and `ActorRef.ask`
  lifecycle semantics across actor references and forwarding actors.
- `Topic.create[M]` delivers each published event in subscription order to a
  snapshot of current subscribers, waiting only for mailbox admission.
  `scope.subscribe(topic, destination)` ties subscription lifetime to the
  subscribing `ActorScope`, removes closed destinations automatically during
  delivery, and rejects operations after `topic.close` with
  `TopicError.TopicClosed`.

## Structured ownership, failure boundaries, and bounded cleanup

```scala
// example:structured-ownership-boundary
final case class BoundarySummary(innerFailed: Boolean, outerAnswer: Int)

def runFailureBoundary(
    runtime: ScopeRuntime
): BoundarySummary < (Async & Abort[StartError | ActorError | Throwable]) =
  runtime.scope { outer =>
    for
      survivor <- outer.respond[Int, Int]()(n => n + 1)
      innerFailure <- Abort.run[Throwable] {
        runtime.scope { inner =>
          for
            broken <- inner.start(0)((_, _: Int) => Abort.fail(new RuntimeException("boom")))
            _ <- broken.ref.send(1)
            _ <- Async.never
          yield ()
        }
      }
      answer <- survivor.ask(41)
    yield BoundarySummary(innerFailed = innerFailure.isFailure, outerAnswer = answer)
  }
```

- Use `runtime.scope { scope => ... }` for structured actor ownership: normal
  exit cancels idle actors and joins their cleanup before returning, while any
  uncaught actor failure immediately cancels siblings, interrupts the scope
  body, runs cleanup, and fails `runtime.scope`.
- Wrap a subsystem in a nested `runtime.scope` and catch its `Abort[Throwable]`
  to form an explicit failure boundary without disturbing outer sibling actors.
- Use `runtime.openScope` when attaching an `ActorScope` to an ambient Kyo
  `Scope` without automatic body interruption. Ambient `ActorRuntime` and
  `ReceiveRuntime` starts (`Actors.start`, `Actors.startReceive`) continue to
  preserve actor-local failure isolation (`R80` / `R589`).
- Initializer failures in `scope.startWith` / `scope.beginWith` run registered
  cleanup once and report the failure to the creator without failing the owner
  scope. Running-actor cleanup in `ActorScope` is bounded by one cumulative
  `TimeLimit` (5 seconds by default); timeouts report
  `CleanupTimedOut(limit, primary)` while still releasing acquired resources,
  and cleanup errors report `CleanupFailed(cleanup, primary)`.
- As soon as actor processing ends, pending, queued, and blocked-on-full-mailbox
  `ask` callers wake immediately with `ActorError.Failed(cause)` or
  `ActorError.Closed` before child teardown or actor cleanup finishes.

Extend `moonrockz.lander.actors.tck.ServiceAndTopicContract` with a
`ScopeRuntime & ActorPlatform`. Run the built-in implementation across all three
targets with
`sbt "actorsTckJVM/testFull; actorsTckJS/testFull; actorsTckNative/testFull"`.
