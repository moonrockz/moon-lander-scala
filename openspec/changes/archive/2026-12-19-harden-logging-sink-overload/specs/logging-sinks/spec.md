## ADDED Requirements

### Requirement: R76 Multi-sink bounded overload and byte-budget isolation

When one destination stalls or fails under queue limits while another stays healthy, the session SHALL stay non-blocking, keep `enabled` true, drop newest overflow to `full`, count oversized separately, stop charging queue bytes for failed destinations, and report exact non-negative per-sink `SinkCounts` on close.

#### Scenario: @j1.overload @R76 Stalled sink fills queue alongside healthy sibling and recovers before deadline

- **WHEN** destination A stalls on the first event while destination B is healthy, additional events exceed the count or byte limit, an oversized event arrives, and destination A then releases before the drain deadline
- **THEN** both destinations receive the exact accepted prefix in identical capture sequence order, newest overflow events are counted in `full`, the oversized event is counted in `oversized`, and `closeSnapshot` returns `LogClose.Acknowledged` with zero unsettled records per destination

#### Scenario: @j1.overload @R76 Second destination stalls under overload until close deadline

- **WHEN** healthy destination A writes the first event, destination B stalls on the first event, additional events fill the queue and overflow, and `closeSnapshot` reaches `limits.deadline`
- **THEN** `closeSnapshot` returns `LogClose.TimedOut` at the virtual deadline with destination A reporting `confirmed = 1` and `unsettled = accepted - 1`, destination B reporting `confirmed = 0` and `unsettled = accepted`, and overflow events counted in `Delivery.full`

#### Scenario: @j1.overload @R76 Failed sink frees byte budget and preserves per-sink conservation

- **WHEN** a destination fails during write or render under tight byte limits (including while an earlier write is in flight or when all selected sinks fail in render) while a sibling destination stays healthy
- **THEN** the failed destination stops consuming queue byte budget for later events, healthy siblings continue delivering within their own byte budget, `confirmed + lost + unsettled == admitted` holds with `unsettled >= 0`, and lost events are recorded in `Delivery.undelivered`

### Requirement: R77 Reentrant logging guard and failure observer isolation

`Session.open` SHALL accept an optional Kyo-effectful failure observer invoked outside the session lock on each new `SinkFailure` without raising. Any same-thread reentrant log attempt from a renderer, error formatter, or failure observer SHALL be rejected without blocking concurrent threads, counted in `Delivery.reentrant`, and excluded from `Delivery.successful` failure flips.

#### Scenario: @j1.reentrant @R77 Observer logs back into the failing session

- **WHEN** a destination fails a write, the failure observer receives the `SinkFailure` and attempts to emit a log event through the same `Session.logger` while an unrelated producer thread logs concurrently
- **THEN** the session records the failure once, counts the observer's recursive attempt in `Delivery.reentrant`, admits unrelated producer events normally, and delivers accepted events to healthy siblings

#### Scenario: @j1.reentrant @R77 Renderer or error formatter logs back into the same session

- **WHEN** a destination renderer or a `Throwable.toString` error formatter passed to `Logger.write` attempts to emit a log event through the same `Session.logger`
- **THEN** the recursive call returns without blocking or deadlocking, increments `Delivery.reentrant`, and preserves monotonic sequence numbers for accepted records

### Requirement: R78 Immediate post-timeout drain and independent parity record

After `Session.close` or `Session.closeSnapshot` finishes with `TimedOut`, any concurrent or later `Session.drain` SHALL return immediately with `timedOut = true` instead of waiting for another deadline. Multi-sink overload behavior SHALL be verified in `logging-tck` with Kyo virtual time, and upstream comparison plus missing shared-kit cases SHALL be recorded independently of `conformance/lock.json`.

#### Scenario: @j1.drain @R78 Concurrent and subsequent drains return immediately on timed-out close

- **WHEN** a stalled destination blocks an in-flight record while a concurrent `Session.drain` awaits it, a second record is queued, `Session.close` times out, and the caller invokes `Session.drain` again
- **THEN** both the concurrent drain and the subsequent drain complete immediately with `timedOut = true` without consuming another virtual deadline

#### Scenario: @j1.overload @R78 Record upstream comparison independently of virtual-time suites

- **WHEN** Scala overload delivery order, drop counts, and close outcomes are compared against the pinned upstream `logging-hosting-async/session` suite
- **THEN** `PORTING.md`, `openspec/port.yaml`, and the documentation site record the verified parity observations and missing shared-kit reference cases separately from the 33-case `conformance/lock.json`
