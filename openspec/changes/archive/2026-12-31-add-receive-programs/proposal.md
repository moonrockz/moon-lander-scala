# Proposal

## Why

An application can read an actor inbox today, but a protocol author cannot run the
same typed protocol against a fixed transcript and a live mailbox, then join for
its result. A login should accept credentials that arrived before a greeting,
keep unrelated messages in order and time out only while waiting for input.

## What Changes

- Describe a reusable `Receive[M, A]` in Scala. Compose reads and work, recover
  ordinary errors and finish with an `A` that the owner can observe after cleanup.
- Exercise that description against a list or a script with virtual time. Show
  the outcome and leftover messages without starting an actor for the protocol.
- Run the same protocol on a scoped actor with one reader, existing admission
  rules and J2.11 clocks. Keep the existing inbox callback API available.

```mermaid
journey
    title J2.12 Run the same protocol in a test and in an actor
    section Describe
      j212.compose Join a greeting and credentials: 5: Author
      j212.select Keep unrelated messages in order: 5: Author
    section Rehearse
      j212.replay Inspect the result and remaining mail: 5: Tester
      j212.time Drive a deadline with virtual time: 5: Tester
    section Run
      j212.join Send messages and join for a value: 5: Owner
      j212.end Handle closure failure and cancellation: 4: Owner
      j212.loop Run a long conversation: 5: Owner
```

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `actors` gains receive programs, typed completion, FIFO and selective reads,
  composition, stack safety and deterministic test runs. The source is
  `moonrockz/moon-lander/openspec/specs/actors/spec.md` at
  `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` as pinned in `PORTING.md`.
  This slice uses the existing `actor-scheduling` contract.

## Tracking

Wave J2.12 in moonrockz/moon-lander-scala#37. Mission Control stream
`add-receive-programs`, Strict verification.

## Impact

- `moon-lander-actors` and `moon-lander-actors-tck` on JVM, Scala.js and Scala
  Native. The JVM `acceptance` project exercises the journey with Cucumber-Scala.
  Keep domain transitions pure and free of I/O. Use existing Kyo dependencies.
  Any additional Kyo module must go through `kyo(...)`.
- The journey guide, roadmap, vocabulary and port evidence will distinguish
  receive coverage from overall actor parity. The capability remains partial.
- Out of scope are new supervision policies, directories, services, topics,
  eventing changes, shared kit or lock changes, arbitrary I/O simulation and
  packaging qualification. Existing actor failure isolation remains visible.
