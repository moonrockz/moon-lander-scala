# Design

## Context

A Kyo time jump alone can wake several sleepers together. Admission can suspend indefinitely. A session that polls at seconds one, two and three must see all three sends on a ten-second advance if it has room.

## Goals / Non-Goals

Order actor deadlines, expose bounded receive and cleanup, and prove typed timer ownership. Arbitrary unrelated Kyo fibers need no global quiescence detector.

## Decisions

### CLK-1. Call — advance by deadlines

Use Clock.withTimeControl and inherited Local context. A mutex serializes advance(TimeLimit): Unit < Async. The calendar owns pending alarms sorted by due time and registration. Dequeue one, move the Kyo clock, signal its waiter and await settlement before the next. Cancellation removes a pending alarm or releases the in-flight handshake, including interruption before worker entry. A backpressured admission settles the handshake when parked. A successful repeat registers its next alarm before settlement. Tests await registration and can supply a per-deadline barrier for application effects such as a 40-actor relay. Never infer readiness by sleeping. Live timers keep Clock.deadline and Async.sleep without calendar traffic.

### MSG-1. Call — one mailbox owner

Keep the FIFO fast path. An opt-in actor program receives a typed inbox and runs under Async, Scope and Abort[Throwable]. Select scans a snapshot outside the monitor and claims by entry identity under the monitor. Recheck after a selector cancels its own tick, fails or parks. No stale candidate may consume capacity. A timed receive returns message, end or expiry. The supervisor seals the inbox before bounded async cleanup, preserves primary failure, and reports CleanupTimedOut(limit) via ActorEnd.Failed. Cancellation targets the handler and joins cleanup.

### TMR-1. Call — explicit ownership

An immutable delay form (Fixed or Exponential) and optional MessageCount produce fresh iterators. A timer owner records only live tasks and rejects starts after exit. Custom sends use a supervised destination with typed errors. An ordinary final send records admission under the mailbox lock so cancelling a fired timer keeps its message. The mailbox owns each generation as Running(task, queued), Retained(positive count) or Inactive. Completion retains queued ticks only. Taking the last retained tick retires the key. Invalidation atomically drops queued ticks and interrupts live work. No inactive generation can retain a task. Replacement filters O(n) entries, ordinary FIFO admission remains amortized O(1). Timer keys are application types and require no reflection.

### TCK-1. Call — black-box qualification

Use public ActorPlatform operations for deadlines, backpressure, keyed replacement, observation and lifecycle probes in the reusable TCK. Exercise schedule laws and negative compilation on all Scala targets, then drive a session through JVM Gherkin. Record source-only tooling and any unproved rows separately in PORTING.md. No new owner exception is assumed.

## Risks / Trade-offs

A blocked user callback can prevent progress. Use explicit barriers only for effects that can finish at the current instant. Keep cancellation finalizers synchronous where registration touches the calendar. Run Strict and the shared comparison before publishing evidence.

## Review constraints

CLK-1 captures the destination's clock at actor creation for asks, including requests from a second controlled context. Scala has no standalone unscoped actor constructor. The calendar commits its logical instant under the same monitor as selecting a due entry or the final jump. Registration uses that instant even while the underlying Kyo clock catches up. Check concurrent registration and monotonicity. A test barrier is explicit synchronization of application work. Record the distinction from the pinned 16-quiet-round heuristic under rule 4 and leave parity partial without owner acceptance.

### CLK-2. Owner — test the effect of a deadline explicitly

The owner accepted explicit application barriers under PORTING.md rule 4. The portable obligations are serialized advancement, ordered deadlines, admission with backpressure and rearming after admission. A test that needs effects of handler execution before a later alarm uses advanceAndAwait with a completion signal. MoonBit's 16 quiet scheduler rounds do not define readiness on a parallel Kyo runtime. No relaxation applies to registration order or automatic timer rearming.

### TMR-2. Call — delivery boundaries

ActorTestClock owns an immutable timeline of pending alarms. Its head stays registered until the owner acknowledges it, so interruption cannot lose a selected wait. A plan owns one slot, Dormant before activation, Armed with one alarm, or Stopped after completion. TimerScope owns Open(live workers) or Closed with no registrations. Closing detaches the workers before awaiting interruption. A nonblocking custom destination reports an ActorError to its scope. An inbox returns Delivery.Message, Closed or TimedOut. A retained timer table reports TimerStart.Closed after shutdown. Scope-owned sends retain the existing convenience API.

### CLK-3. Call — readiness and interruption

A test can wait for a checked positive pending count. The control owns pending observers until the threshold is observed or the waiter exits. Installation and removal share a Kyo bracket. Each nested control starts its own Kyo clock. The mailbox has at most one consumer, Waiting(gate) or Timed(port, optional alarm). Admission to a timed reader removes the entry and completes the port under the same lock. Completion, interruption and timeout release the reader registration. A forwarding ActorRef passes TimerAdmission to the target. Cancelling a keyed generation withdraws its alarm synchronously, including on Scala.js where a worker callback can be deferred.
