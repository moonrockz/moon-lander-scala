# Design

## Context

[The greeting journey](proposal.md) crosses a typed request and several event consumers.
The pin splits immediate and async APIs. Scala values already lift into Kyo computations.

## Goals / Non-Goals

Keep type checking at registration and preserve application error identity. Leave retries,
durability, actor scheduling, embedded MoonBit runtime behavior and registry discovery outside J2.1.

## Decisions

### API-1. Typed values (Owner)

Provide one mediator module and a public TCK on the three Scala targets. The public factory
returns a sender or a nonempty topic. No runtime routing table or reflection is needed.
For example, a Greet request supplies a name, a context supplies a greeting service and
a String reply becomes the event. Use an explicit error type E for application failures.

```scala
final case class Greet(name: String)
type Dispatch[E, A] = A < (Async & Abort[E | MediatorError])
// Sender[C, Q, R, E]
def send(context: C, request: Q): Dispatch[E, R]
// Topic[C, A, E]
def publish(context: C, event: A): Dispatch[E, Unit]
def publishConcurrent(context: C, event: A): Dispatch[E, Unit]
```

### MID-1. Enclose the call (Call)

A step receives the context, input and a continuation accepting only a replacement input.
The continuation captures the original context. Attach in immutable order, defer invocation
and enclose the complete publish once. Use before, success-only after, synchronous
finally via Sync.ensure, and a Logger adapter with fixed messages. See
[Greeting order](#greeting-order). A cache hit may bypass all inner steps. Custom steps
must call next at most once and consume its effect at most once inline. Neither the continuation
nor its result may be retained, forked or replayed. Each hook belongs to its invocation.
The logger keeps a local outcome initialized to cancellation. A completed result records
success or failure before release. This distinguishes abandonment of a suspended Kyo
continuation from a handler defect without inspecting exception text.

#### Greeting order

```mermaid
sequenceDiagram
    Caller->>Logger: send Greet
    Logger->>Policy: next
    Policy->>Handler: normalized request
    Handler-->>Policy: greeting
    Policy-->>Logger: decorated reply
    Logger-->>Caller: reply after cleanup
```

### ERR-1. Derive reports (Call)

Use a MediatorError enum with Rejected(reason), TimedOut(after) using core's opaque
TimeLimit, and PublishFailed(report). A private report constructor derives one-based
failure positions and count from immutable outcome slots. Keep original typed failures
or panics as Kyo Result errors and render counts and positions only. Rejection reasons
are caller-supplied public text. Preserve send errors. Avoid fail-fast fan-out by
capturing each handler result before traversing the next. Capture ConcreteTag[E | MediatorError]
at topic construction and wherever generic middleware inspects typed aborts. Use Async.foreach with concurrency one for Kyo’s
sequential traversal or the subscriber count for concurrent publish. Both preserve slot order.
Storage is linear in subscribers, dispatch linear in steps plus subscribers.
Direct send requires no handler scan. Adding an immediate handler uses the same topic,
so there is no separate wrapped-core state or implicit nested report. To reproduce the pin’s
add-after-wrap grouping, explicitly register the original publish as the first handler of a new topic.

### ASY-1. Bound suspended work (Call)

Use Async.timeoutWithError on the next computation and the active Kyo clock. A local
handler timeout is an ordinary failure. Cancellation interrupts work through Kyo,
outside the typed error channel. Preserve interruption and avoid detached work.
A finally hook runs synchronously and cannot abort. Contain hook defects so the
original outcome survives. Callers may scope resources around dispatch.

### TCK-1. Black-box evidence (Call)

An abstract kyo-test suite accepts a public Mediator factory. Verify the
[send and topic contract](specs/mediator/spec.md) and
[async contract](specs/mediator-async/spec.md) with promises, atomic traces,
interrupted fibers and controlled time at 49/50 ms. Compile-time negatives and
generated report laws live with mediator. Run the greeting through JVM Cucumber.
The portable suite does not qualify Wasm or reproduce upstream embedded drivers.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Parallel work scales with subscriber count | Default to sequential delivery and make concurrency explicit. |
| Cancellation races with completion | Gate active handlers with promises and observe their cleanup separately from the caller result. |
| A blocking function ignores cancellation | Require cooperative Kyo handlers and document the limit. |
| Logger leaks payloads | Assert fixed log entries using a memory logger and secret input. |
