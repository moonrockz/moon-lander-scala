# Design

## Context

J2.3 contains a private decision loop. The pinned coordination package also exposes immutable transitions. J2.8 lets a board use four interchangeable sessions with independent queue and producer limits.

## Goals / Non-Goals

Reproduce all ten source scenarios and the package and acceptance rows on the supported Scala targets. Do not change the pool, qualify WebAssembly or update the shared kit.

## Decisions

### API-1. Call — One immutable policy engine

```scala
def create[E,A](ids: Vector[BranchId], policy: CompletionPolicy, limit: FanOutLimit):
  Result[CoordinationError, GatherState[E,A]]
def step(event: GatherEvent[E,A]): (GatherState[E,A], Vector[GatherAction])
def report: GatherReport[E,A]
```

Expose enum events for start, typed branch outcomes, deadline and cancellation. Actions are Launch, CancelActive and Complete. A private constructor protects the validated state. Opaque IDs and positive counts remain checked. Reject the first repeat while indexing, retaining the exact control character for invalid inputs. Default the driver limit to all rows. Keep Scala's explicit defect outcome for thrown exceptions and malformed Unicode error for isolated surrogates.

A cursor separates started from pending rows. Store completed outcomes by identity with shared immutable maps and track successes and remember expiry and failure independently of event order. Build ordered vectors for cancellation and reports only when needed. This avoids a full scan on every step. Input and final output take linear space. Duplicate events cannot free capacity.

### RUN-1. Call — Scope owns cleanup

```scala
def gather[Q,E,A](branches: Vector[Branch[Q]], limit: FanOutLimit,
    policy: CompletionPolicy, deadline: Option[Clock.Deadline])(
    invoke: (Branch[Q], Option[Clock.Deadline]) => Result[E,A] < Async
): GatherReport[E,A] < (Async & Abort[CoordinationError])
```

Drive events over a Kyo Channel with one consumer, scoped branch fibers and an optional deadline alarm. Check the same budget before starting and accepting a reply. A synchronous release around the single consumer requests interruption of all active fibers before the inner scope joins them. This prevents one cleanup waiting on an uninterruptible sibling in a sequential drain. Test both policy and external exits with interdependent finalizers. External interruption remains a Kyo interruption. Test cleanup immediately after the enclosing Scope.run exits, matching MoonBit's task group boundary. A raw interrupted fiber result alone gives no guarantee about detached asynchronous drains. An explicit CancelRequested step yields the pure Cancelled report.

### TCK-1. Call — Prove the board journey

The public ActorPlatformContract tests six bounded calls, short circuiting with active siblings, virtual deadline boundaries, external cleanup and a reverse-order reducer. For the worker path use limit four, pending eight, four producers, and gate low partitions on later reads. Expect 100 through 103 in order. Pair exact package action vectors with generated laws for settlement and bounds. Use JVM Cucumber and a Docusaurus walkthrough. Compare against the pinned tests by inspection and keep the shared case score separate.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Scheduling makes completion order accidental | Use gates and controlled time, including a completion signal before advancing |
| A scope could release after the owning group returns | Assert cleanup counts without waiting on extra releases after scope exit |
| Case matches change | Document new error payload and status with migration examples |

## Migration Plan

Handle ControlCharacter(c) and Cancelled in matches. Existing calls with explicit limits retain their argument order.
