# Proposal

## Why

`moon-lander-actors` covers anonymous state actors (`R76`–`R80`), typed receive programs and deterministic scripts (`R581`–`R589`), and named actors, explicit actor scopes, and immutable directories (`R590`–`R602`), leaving the `actors` capability `partial` in `openspec/port.yaml`. Four user-facing actor abstractions, structured owner-scope failure propagation, and a parity sweep over remaining pinned `actors` scenarios from `moonrockz/moon-lander/openspec/specs/actors/spec.md` (`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`) remain open:

1. **Automatic request responders (`RequestActor[Req, Res]`):** Callers currently must define a protocol enum or manually construct `ActorRequest(req, reply)` on `ActorRuntime.respond`, and `close` leaks queued `ActorRequest` values.
2. **Serialized service actors (`ServiceRef[S]`):** `ActorRuntime.create` accepts only synchronous `S => S` transformations, cannot return heterogeneous typed results per call, cannot isolate per-call ask errors from the service lifetime, and leaks queued closures on `close`.
3. **Typed message destinations (`Destination[-M]`):** There is no unified send-only destination adapting `ActorRef`, `Reply`, Kyo `Channel`, and custom functions with zero-queue `contramap` and actor-preserving `ask`.
4. **Scoped publish/subscribe (`Topic[M]`):** There is no typed in-process topic delivering ordered snapshots to destinations with admission backpressure, closed-destination pruning, and scope-bound unsubscribe.
5. **Structured actor ownership, cleanup bounds & parity closure:** `ActorScope` does not yet propagate uncaught actor failures or cleanup timeouts/failures to sibling actors and `ScopeRuntime.scope`, lacks child `ActorScope` ownership in `ActorContext` (parent exit cancelling children before parent `join`), `Mailbox` does not yet wake active/queued/blocked/subsequent asks with `ActorError.Failed(cause)` before cleanup starts, `ActorStatus` reports `Ended(Completed)` instead of `Ended(MailboxClosed)` when a receive hits a closed mailbox, and 25 pinned behavioral scenario names plus key fixture rows (`close_test.mbt`, `lifetime_wbtest.mbt`, `actor_test.mbt`, `admission_test.mbt`) need named public evidence.

Completing **Wave J2.14 — Responders, Serialized Services, Typed Destinations, Scoped Topics, and Structured Actor Ownership** closes every remaining pinned `actors` requirement (with two explicit Rule 4 owner decisions recorded below) so `actors` reaches `ported` on JVM, Scala.js, and Scala Native and unblocks **J2.15** named service pools (`actor-workers`).

### User Journey (J2.14)

```mermaid
journey
    title J2.14 — Run responders, serialized services, typed destinations, and scoped topics
    section Request & Service Actors
      Ask a responder without reply plumbing: 5: Developer
      Invoke heterogeneous typed service calls: 5: Developer
    section Destinations & Topics
      Adapt events to a typed destination: 5: Developer
      Fan out through a scoped topic: 5: Developer
    section Structured Ownership & Parity
      Fail a scope and cancel siblings cleanly: 4: Developer
      Report bounded cleanup failures and timeouts: 4: Developer
      Prove remaining pinned actor scenarios: 5: Developer
```

Stable journey step keys traced into specs, TCKs, and Cucumber-Scala scenarios:

- `@j214.respond` — Ask an automatic request responder with typed responses and domain rejections
- `@j214.service` — Invoke serialized heterogeneous `ask`/`tell` operations and manage service lifecycles without leaking closures
- `@j214.destination` — Adapt `ActorRef`, `Reply`, `Channel`, and custom functions through `Destination[-M]` with zero-queue `contramap` and delegated `ask`
- `@j214.topic` — Publish ordered snapshots through `Topic[M]` with admission backpressure, closed-subscriber pruning, and scope-bound unsubscribe
- `@j214.ownership` — Enforce structured `ActorScope` ownership (idle exit, parent-child cancellation before parent join, sibling cancellation on failure, nested scope failure boundaries, and pre-cleanup ask-on-failure reporting)
- `@j214.cleanup` — Enforce cumulative bounded async cleanup (`CleanupTimedOut`, `CleanupFailed`) preserving primary failures, failing the owner scope, and still releasing acquired resources
- `@j214.parity` — Cover remaining pinned scenario names (`Ended(MailboxClosed)`, self-reenqueue FIFO, full self-mailbox, chained fairness, shutdown/cancel/policy rows, and JVM/JS/Native runtime acceptance matrix) so `actors` reaches `ported`

### Owner Rule 4 Parity Decisions (Approved)

To reach `actors: ported` honestly without breaking existing Scala ecosystem consumers, the owner explicitly accepts two idiomatic Scala divergences under `PORTING.md` Rule 4 (recorded in `PORTING.md` and `openspec/port.yaml`):

1. **Ambient vs structured failure isolation:** Ambient `ActorRuntime` / `ReceiveRuntime` (`R80` / `R589`) preserves actor-local failure isolation and primary-over-cleanup precedence for existing callers, while structured `ScopeRuntime.scope` (`R608` / `R609`) enforces upstream sibling-cancellation, owner-scope failure propagation, and `CleanupFailed`/`CleanupTimedOut` wrapping.
2. **Typed errors/ends without redundant `ActorAddress`:** `ActorError` (`Closed`, `Failed(cause)`, `TimedOut(limit)`, `DestinationClosed`) and `ActorEnd` (`Completed`, `MailboxClosed`, `Cancelled`, `Failed(cause)`) omit redundant `ActorAddress` payloads (callers hold `ref.address` / `actor.address`), preserving source compatibility across `moon-lander-actors`, `moon-lander-eventing`, and all existing TCKs.
3. **Target exclusion (`wasm-gc`):** The two MoonBit-only `wasm-gc` scenarios (`Actor runtime on wasm-gc`, `Unsupported runtime target`) have no Scala counterpart; Scala's `Runtime acceptance matrix` runs on JVM, Scala.js, and Scala Native.

## What Changes

- Add `RequestActor[Req, Res]` and `ActorScope.respond` for automatic request/reply actors without reply plumbing or protocol enums.
- Add `ServiceRef[S]` and `ActorScope.create` for serialized heterogeneous `ask`/`tell` invocation over private service state, with lifecycle methods (`address`, `status`, `close`, `drain`, `cancel`, `join`) that never expose queued closures or service state.
- Add `Destination[-M]` and `SendOutcome` (`Admitted`, `Rejected`) with `ActorRef.toDestination`, `Destination.fromReply`, `Destination.fromChannel`, `Destination.from`, zero-queue `contramap`, `send`, `trySend`, delegated `ask`, and `tryAsk`, plus `ActorError.DestinationClosed`.
- Add `Topic[M]`, `TopicSubscription`, `TopicError` (`TopicClosed`, `ScopeClosed`), and `ActorScope.subscribe` for ordered snapshot fan-out, backpressure with partial-delivery cancellation, closed-subscriber pruning, and lock-safe automatic unsubscribe on scope exit or `Topic.close`.
- Upgrade `ScopeRuntime.scope[E, A]` and `ActorScope` to structured ownership: `ScopeState.Closing` with shared settlement, uncaught actor/tell failures and cumulative-budget cleanup failures/timeouts (`CleanupTimedOut`, `CleanupFailed`) cancelling siblings, interrupting the scope body, waiting for all cleanups, and failing `ScopeRuntime.scope` via typed `Abort[E | Throwable]`.
- Add child `ActorScope` ownership (`ActorContext.scope`, `ActorContext.self`) and `ActorScope.startReceiveWith` so parent actor exit cancels and joins child actors before parent `join` returns.
- Split `Mailbox` termination into atomic `Phase.ProcessingEnded(outcome)` (waking active, queued, and blocked-on-full-mailbox asks immediately with `ActorError.Failed(cause)` or `ActorError.Closed` before child teardown and cleanup) followed by `Phase.Ended(finalOutcome)` (adding `ActorEnd.MailboxClosed`).
- Add named public coverage for all remaining pinned behavioral scenarios and fixture rows so `actors` moves from `partial` to `ported` after full `Strict` + source-aware `port check` verification.
- Add cross-compiled unit/property laws, black-box TCK contracts, JVM Cucumber-Scala scenarios, verified Docusaurus journey guide (`website/docs/journeys/actor-services-topics.md`), `CONTEXT.md` vocabulary entries, `PORTING.md` 90-scenario parity mapping, and `openspec/port.yaml` update.

### Out of Scope

- Elastic worker pools, rendezvous placement, coalescing, named service pools, progressive partial replies, retries, and heartbeats (`actor-workers`, deferred to **J2.15**).
- `eventing-scala` bridge updates (`eventing-bridges`, `eventing-mediator`, `eventing-actors`, `eventing-hosting`, deferred to **J2.16+**).
- Remote/distributed actors, automatic actor restarts/supervision policies, and edits to the frozen 50-case shared MoonSpec kit (`conformance/lock.json`).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `actors`: Add `R603`–`R612` covering automatic request responders, serialized service invocation and lifecycle, typed message destinations, scoped publish/subscribe topics, structured actor ownership, cumulative bounded cleanup reporting, pre-cleanup ask-on-failure visibility, `ActorEnd.MailboxClosed`, and explicit named coverage of remaining pinned scenarios against `moonrockz/moon-lander/openspec/specs/actors/spec.md` (`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`).

## Tracking

- Advances Wave J2 (`actors` capability) tracked under GitHub issue `#37` and `openspec/port.yaml` (`moonrockz/moon-lander` pinned at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`).

## Impact

- **Affected sbt modules & targets:**
  - `moon-lander-actors` (JVM, Scala.js, Scala Native) — new pure state models (`TopicState`, `SubLink`, `ScopeState.Closing`, `CleanupOutcome`, `SendOutcome`) and Kyo implementations. Zero host I/O; no new dependencies beyond existing `kyo("kyo-core")` and `moon-lander-core`.
  - `moon-lander-actors-tck` (JVM, Scala.js, Scala Native) — new public black-box TCK contracts, cross-compiled guide fixtures, and consumer compile-negative boundary tests.
  - `modules/acceptance` (JVM) — new Cucumber-Scala Gherkin scenarios and verbatim guide-sync checks.
  - `website/` (Docusaurus) — new J2.14 journey guide, updated J2.13 guide signatures, sidebar entry, and roadmap update.
  - `CONTEXT.md`, `PORTING.md`, `openspec/port.yaml`, `openspec/specs/actors/spec.md`.
- **Source-impacting API changes (with migration notes):**
  - `ScopeRuntime.scope` changes signature from `scope[A, S](body: ActorScope => A < (Async & S)): A < (Async & S)` to `scope[E, A](body: ActorScope => A < (Async & Scope & Abort[E])): A < (Async & Abort[E | Throwable])` (plus `scopeWith[E, A, S]` for isolatable effects `S` such as `Env[R]`). Callers declaring narrow `Abort[...]` return types (such as `DirectoryGuideExamples` and `website/docs/journeys/named-actors.md`) add `| Throwable` or handle `Abort.run[Throwable]`.
  - `ActorContext[M]` adds abstract `def scope: ActorScope` and `def self: ActorRef[M]`; `ActorScope` adds abstract `def startReceiveWith` and `def subscribe` (impacts external `ActorContext` / `ActorScope` implementers).
  - `ActorError` adds `case DestinationClosed`, and `ActorEnd` adds `case MailboxClosed` (impacts exhaustive pattern matches on `ActorError` and `ActorEnd`).
  - `CleanupTimedOut` keeps constructor (`new CleanupTimedOut(limit)` and `CleanupTimedOut(limit)`), `copy`, and one-argument extractor compatibility (`case CleanupTimedOut(limit)`) by becoming a `final class` exposing `val primary: Option[Throwable]` alongside `val limit: TimeLimit`.
  - Existing ambient `ActorRuntime` and `ReceiveRuntime` signatures stay backward compatible.
