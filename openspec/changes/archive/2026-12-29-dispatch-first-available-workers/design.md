# Design

## Context

J2.3 binds a call to a slot before enqueue. The pinned workers admission gate and first-available scenarios require an independent call to stay eligible for any ready worker. A key still belongs to its chosen owner.

## Goals / Non-Goals

Deliver fixed local independent dispatch across all Scala targets. Preserve the existing keyed and round-robin paths. Keep scaling, remote workers, retries, coalescing and map/reduce changes separate.

## Decisions

### API-1. Call — Choose the pool at construction

Use a separate factory so callers cannot combine a keyed owner with availability routing. Extend WorkerPool to retain its default rejecting call. Parse both positive Int bounds in an immutable QueueLimits value, rejecting nonpositive fields independently without allocating to maximum size.

```scala
enum AdmissionPolicy:
  case Reject, Suspend
  case WaitUntil(limit: Clock.Deadline)
def firstAvailable[Q,A](size: PoolSize, limits: QueueLimits)(
    create: Int => WorkerSession[Q,A]
): AvailablePool[Q,A] < (Scope & Sync)
// AvailablePool
def submit(request: Q, admission: AdmissionPolicy, priority: CallPriority = CallPriority.Batch,
    deadline: Option[Clock.Deadline] = None): A < (Async & Abort[WorkerError])
def waitingCount: Int < Sync
```

### RUN-1. Call — Claim at invocation

Two exports start two cold sessions. The third export stays in a shared queue. The first reusable session to finish joins the tail of ready slots. Only the head may claim, atomically selecting the oldest interactive or batch request and releasing one place. One driver per slot and a unique ready set make stale wakeups harmless. There is no fallible mailbox transfer or separate reservation to lose. A session in cleanup has no credit. User functions and waits run outside the monitor.

```mermaid
stateDiagram-v2
    Cold --> Starting: pending demand
    Starting --> Ready: initialized
    Ready --> Running: atomic claim
    Running --> Ready: reusable completion
    Starting --> Retiring: fault or shutdown
    Running --> Retiring: fault or interruption
    Retiring --> Cold: released
```

### ADM-1. Call — Bound producer memory and keep one request budget

Serialize admission, FIFO promotion, expiry and removal with claim. Use insertion-ordered sets for expected constant time removal by identity and no cancelled tombstones. Readiness and startup work is bounded by the pool size (64). Allocate one reply per call and timers only for supplied budgets. Use Kyo clock deadlines at transitions as well as timers. An admission cutoff applies only before promotion. Map the upstream phase-tagged expiry into typed WorkerError cases, using AdmissionTimedOut for either cutoff before admission, Expired while queued and TimedOut during execution. Cancellation removes a waiting caller. After claim it detaches the caller while the task and request deadline stay live, as in managed_first_available. Initialization belongs to the pool and survives queued expiry as in managed_slow_start. Stop interrupts running tasks, drains both queues and joins scoped drivers. Retire failed sessions once, including partial initialization. A failed start fails just the first live pending request in dispatch order, if one remains.

### TCK-1. Call — Drive the public contract

Extend ActorPlatformContract with gates controlling which export completes, a recorded invocation log and Clock.withTimeControl boundaries. Cover warm order, shared priority, waiter FIFO, overload, cancellation, startup, fault recovery, expiration and shutdown. Pair QueueLimits boundary examples with generated laws. Exercise all four steps through JVM Cucumber.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Interactive traffic can starve batches | Document strict priority and use separate pools for isolation |
| Cancellation races a wake or a deadline | Recheck state at claim and promotion, with one terminal reply |
| New ActorPlatform method | Document implementer migration and run the extended public TCK |

## Migration Plan

Existing callers retain their routing. Implementers add the factory and handle AdmissionTimedOut. Roll back opt-in callers by selecting the previous factory and its per-slot policy.
