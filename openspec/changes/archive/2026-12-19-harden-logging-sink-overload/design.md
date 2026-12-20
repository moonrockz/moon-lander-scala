# Design: Harden Logging Sink Delivery Under Overload

## Context

In `moonrockz/moon-lander-scala`, `moonrockz.lander.logging.Session` coordinates one bounded FIFO queue and one sequential Kyo writer fiber across all configured `Destination` instances. This matches the pinned upstream `moonrockz/moon-lander` (`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`) `pkgs/logging-hosting-async/session/session.mbt` architecture so whole events arrive at every destination in capture order without interleaving.

See [proposal.md](proposal.md) for the user journey (`J1.10`) and motivation, and [specs/logging-sinks/spec.md](specs/logging-sinks/spec.md) for the EARS requirements (`R76`, `R77`, `R78`).

## Key Design Decisions

### D1 (Call): Preserve single shared bounded FIFO queue, exact `SinkCounts`, and `Delivery.successful`
- **Decision:** Retain the single shared bounded queue (`Limits(events, bytes, record, deadline)`) with one sequential writer fiber, and keep `Delivery.successful` equal to `failures.isEmpty && !timedOut && full == 0 && oversized == 0`.
- **Why:** Upstream `logging-sinks` requires cross-destination sequence order, combined multi-destination UTF-8 byte accounting (`bytes = sum(selected healthy rendered lines)`), and shared event-count bounds including in-flight work. Keeping `Delivery.successful` unchanged avoids turning a cleanly rejected reentrant call into host exit code 1 (`ConfiguredHost`, `Hello`) when no failure, timeout, or queue/size loss occurred.
- **Scala divergences (documented):**
  1. Upstream `SessionReport` merges timed-out abandoned records into `DestinationReport.undelivered`, whereas Scala's `LogClose` ADT (`Acknowledged` / `TimedOut`) separates `SinkCounts(confirmed, lost, unsettled)` so R47 callers distinguish confirmed failures (`lost`) from deadline-interrupted work (`unsettled`). Both satisfy `confirmed + lost + unsettled == admitted`.
  2. Upstream `SessionReport::delivery_failed()` excludes admission drops (`queue_full`, `oversized`, `reentrant`) and retention failures; Scala's `Delivery.successful` treats `failures`, `timedOut`, `full`, and `oversized` as unsuccessful (preserving existing host exit behavior) while excluding `reentrant`.
  3. Upstream `close()` adds up to 1,000 ms post-cancel grace (`500ms + 500ms`) after `drain_limit`; Scala freezes `LogClose.TimedOut` at exact `limits.deadline` (preserving R47's exact `4999ms + 1ms` virtual-clock boundary).

### D2 (Call): Fiber-scoped `kyo.Local` + single-frame `activeThreads` reentrancy guard and Kyo-effectful failure observer
- **Decision:** Add `reentrant: Long = 0` and `totalDropped: Long` to `Delivery`, plus `observer: SinkFailure => Unit < Sync = _ => ()` on `Session.open`. Protect against reentrancy with two complementary, leak-free guards:
  1. `Session.activeSessions: Local[Set[Session]]` (Kyo fiber-local state) around `notifyObserver`, so Kyo-effectful reentrant calls from `observer` are detected even if the fiber migrates across OS worker threads, without affecting unrelated fibers or threads.
  2. A synchronized per-session `activeThreads: HashSet[Thread]` held strictly within a single synchronous `try/finally` stack frame (never split across Kyo `.map` steps) around `Destination.render` inside `admit` and around `LogEvent.bind(..., error.map(_.toString))` inside `Logger.bindGuarded`.
- **Why:**
  - Splitting a thread-set guard across separate Kyo `Sync` steps (`enter`/`exit`) would leak threads whenever Kyo cooperatively preempts a fiber onto a different worker thread. Using `kyo.Local` across Kyo `Sync` boundaries (`observer`) and confining `activeThreads` strictly to single synchronous `try/finally` frames (`render` and `LogEvent.bind`) eliminates both thread-leak and cross-thread false-positive hazards.
  - Checking reentrancy **first** (before `!open` and before `enabledFor` in `Logger.write`) ensures reentrant calls during `Operation.Close` or total-sink-failure observers count as `reentrant` rather than `rejected` or silent no-ops, matching upstream `session.mbt`.
  - Returning `Unit < Sync` from `observer` lets Kyo callers and tests update `AtomicRef` or call `session.logger` idiomatically without `Sync.Unsafe` or `AllowUnsafe`.
  - Adding package-private `isReentrant` and `bindGuarded` hooks on `Logger` (propagated through `category`, `withProperties`, and `filtered` decorators; overridden on `Session.logger`) catches recursive `Throwable.toString` or `Arg.later` calls during `Logger.write` (matching upstream `case_log_call_from_error_show_is_reentrant`).
  - For `Operation.Render` failures, `admit` removes `current` from `activeThreads` in `finally` before exiting `synchronized`, and `receive` then invokes `notifyObserver` for each new failure outside the lock — so `observer` always fires for `Operation.Render` AND remains protected from reentrancy.
- **Cross-target note:** Both `kyo.Local` and single-frame `Thread.currentThread()` work across JVM, Scala.js, and Scala Native; we verify reentrancy on all three targets in `logging-tck` plus multi-thread concurrency on JVM.

### D3 (Call): Track `inFlight` and `frozen` so `drain` settles immediately on timed-out `close`
- **Decision:** Track `private var inFlight = Option.empty[Work]` (set inside `synchronized` when `loop` dequeues `w`, cleared inside `synchronized` when `deliver` completes `w`) and `private var frozen = false`. In `freeze(acknowledged)` inside `synchronized`:
  1. Set `frozen = true` and, when `!acknowledged`, set `report = report.copy(timedOut = true)`.
  2. Snapshot `counts` before clearing queue state.
  3. When `!acknowledged`, capture `abandoned = (inFlight.map(_.done).toVector ++ pending.map(_.done) ++ last.toVector).distinct` and clear `inFlight = None`, `pending = Queue.empty`, `last = None`.
  4. Outside `synchronized`, complete every `Ack` in `abandoned` via `completeUnitDiscard`.
  In `Session.drain`, atomically read `synchronized(if frozen then None else last)`.
- **Why:** Previously, a `drain` captured on an in-flight `w1` (when `w2` was later queued as `last`) or a `drain` called after `closeSnapshot` timed out would hang for another full `limits.deadline`. Writing `report.timedOut = true` and `frozen = true` inside `synchronized` *before* completing `abandoned` guarantees every concurrent and subsequent `drain` returns immediately with `timedOut = true`, with zero extra virtual timers (preserving R47's `4999ms + 1ms` boundary).

### D4 (Call): Mutually exclusive `attempt` result in `deliver` and exact `render` failure accounting
- **Decision:**
  1. Change `attempt(i, op)(body)` to return `Boolean < Async` (`true` on `Result.Success`, `false` on failure, returning whether a *new* `SinkFailure` was recorded so `observer` runs outside the lock). In `deliver`, branch on `wrote` (not re-reading `failed(i)`): if `wrote` is `true`, run `outputs(i).maintain()`; if `false`, call `lost(i)`.
  2. In `admit`, collect `newlyRenderFailed: Vector[Int]` and `newFailures: Vector[SinkFailure]` without touching `admitted` or `lost` inside `render`'s `catch` block, then branch cleanly:
     - `lines.nonEmpty`: check `bytes > limits.record` (`oversized += 1`), then `count >= limits.events || bytes > limits.bytes - usedBytes` (`full += 1`), else accept once (`selected.foreach(i => admitted(i) += 1)`, `selected.filter(failed).foreach(lost)`, `report.accepted = record.sequence`, enqueue `Work`).
     - `lines.isEmpty && newlyRenderFailed.nonEmpty`: if `count >= limits.events`, increment `full += 1`; else settle immediately (`report.accepted = record.sequence`, `selected.foreach(i => admitted(i) += 1)`, `selected.filter(failed).foreach(lost)`).
     - `lines.isEmpty && newlyRenderFailed.isEmpty`: no sink was eligible (filtered out or all already failed); return `(None, Vector.empty)`.
- **Why:** Prevents negative `SinkCounts.unsettled` when an in-flight write succeeds after a concurrent render failure on the same sink, prevents double-counting partial render failures on accept/oversized/full, and ensures all-render-failed events preserve `confirmed + lost + unsettled == admitted <= accepted`.

### D5 (Call): Black-box TCK and property-law architecture
- **Decision:** Extend `DeliveryContract` in `modules/logging-tck` with virtual-time black-box tests using only public APIs, and add `DeliveryOverloadLaws` (`kyo-test-prop`) generating valid limits, burst sizes, payload sizes, and fault schedules to prove:
  1. **Per-sink conservation:** `confirmed + lost + unsettled == admitted` with `unsettled >= 0` and `admitted <= accepted` for every destination at close.
  2. **Session conservation:** For unfiltered open-session `receive` (or `info` while at least one non-failed destination accepts it, including all-selected-render-fail) plus post-close direct `receive` calls, `accepted + full + oversized + rejected + reentrant == totalAttempted`.
  3. **Order & bounds:** Delivered sequence numbers per destination are strictly increasing and never exceed `limits.events` or `limits.bytes` in flight + queued.

## Domain Model & Signatures

```scala
final case class Delivery(
    accepted: Long = 0,
    written: Long = 0,
    full: Long = 0,
    oversized: Long = 0,
    failures: Vector[SinkFailure] = Vector.empty,
    rejected: Long = 0,
    undelivered: Map[SinkName, Long] = Map.empty,
    timedOut: Boolean = false,
    reentrant: Long = 0
):
  def totalDropped: Long = full + oversized + rejected + reentrant
  def successful: Boolean = failures.isEmpty && !timedOut && full == 0 && oversized == 0

object Session:
  def open(
      outputs: Vector[Destination],
      rules: FilterRules = FilterRules(),
      limits: Limits = Limits.standard,
      observer: SinkFailure => Unit < Sync = _ => ()
  ): Session < (Scope & Sync)
```

## Performance & Ergonomics

- `observer` uses `SinkFailure => Unit < Sync` with a zero-overhead default `_ => ()`, avoiding `AllowUnsafe` in Kyo applications and tests.
- `activeThreads` is a tiny mutable `HashSet[Thread]` touched only inside the existing short critical section; zero allocations on steady-state non-failing paths.
- All timing tests use Kyo `Clock.withTimeControl` (no wall-clock sleeps).

## Risks / Trade-offs

- **Cross-target `Thread.currentThread()`** → Verify compilation and reentrancy execution on JVM, Scala.js (`1.22.0`), and Scala Native (`0.5.12`) via `loggingTck{JVM,JS,Native}/testFull`.
- **R47 virtual-time deadline sensitivity** → Abandoning `Ack` promises synchronously inside `freeze(false)` adds zero timers and preserves `4999ms + 1ms` exactness.
- **Upstream shared-kit lock** → Keep new Cucumber-Scala scenarios in `modules/acceptance/src/test/resources/features/logging_overload.feature` (outside `tck/` and without `@tck`), leaving the locked 33-case `conformance/lock.json` untouched.
