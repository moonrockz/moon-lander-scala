# Proposal

## Why

A developer who reads the four pinned eventing specifications finds 54 scenarios, and the Scala port names none of
them. The port groups them into 20 scenarios (R104 to R109), so nobody can tell from the record what is proven. Some
behavior is also missing. A decider actor reads a long stream from its first event at each start, because it cannot use
a snapshot. Its protocol cannot run without an actor scope. The log records have other names and levels than the source
has, so one log rule cannot serve both implementations. And a program that only sends commands must take the actors and
the host, because `moon-lander-eventing` is one module.

These four capabilities are the last ones of Wave J2 with the state `partial`.

### User Journey

```mermaid
journey
    title J2.17 — Take only the eventing parts that you use, and trust each of them
    section Build
      Add the mediator part and get no actor or host: 5: Developer
    section Send
      Save events first, then notify, and see where a notification failed: 5: Developer
    section Decide
      Start an order actor from a snapshot: 5: Developer
      Test its protocol with a list of messages: 5: Developer
    section Project
      Wake, back off, recover and stop on a virtual clock: 5: Developer
    section Operate
      Find the same log names and levels in both implementations: 5: Operator
      Stop a host and keep the last checkpoint: 5: Operator
```

Stable step keys: `@j217.modules`, `@j217.observe`, `@j217.notify`, `@j217.decide`, `@j217.project` and `@j217.host`.

## What Changes

- **Three modules in place of one.** All keep the package `moonrockz.lander.eventing`.
  - `moon-lander-eventing`: errors, clocks, policies, log context, telemetry, the pure decision and the reactor fold.
  - `moon-lander-eventing-mediator`: the command sender, the publication after a commit, the rejection middleware and
    the topic handler of a reactor.
  - `moon-lander-eventing-actors`: the decider actor, the projection actor and the hosted services.
  - **BREAKING:** a program adds the module that it uses. `EventBridge` goes to the mediator module and keeps all its
    members. A program that uses `EventBridge.projection`, `react` or `step` with no mediator changes the name to
    `Reactions.projection`, `Reactions.react` or `Decision.step`.
- **Snapshots.** `DeciderActor.spawn` takes a `SnapshotConfig`, an `Upcaster` and a read batch size of eventing-scala.
- **A protocol value.** `DeciderActor.receive` gives the `Receive` program that `spawn` runs, so a test can run it with
  `ReceiveTest.runMessages`.
- **Fan-out to topics and destinations.** `fanOut` accepts `topic.publish` and `destination.send` with no adapter.
- **One log vocabulary.** **BREAKING:** the texts, the levels, the property names and the values of the records are
  those of the source, also for the hosted service. `Telemetry` has the stream type, the number of events and the last
  position. Programs must be compiled again.
- **Safe error text.** `EventLog.describe` gives a message for each `EventStoreError` and omits its free text.
- **Ends that are always reported.** A projection reports `ProjectionStopped` exactly one time, also when its scope
  cancels it or the caller of `stop` is interrupted.
- **Reactor to actor.** `ActorReactions.projection` sends the commands of a reactor to a destination.
- **Backoff.** **BREAKING:** the default is 100 ms, doubled up to 30 s. It was a fixed second.
- **Hosted reactor.** `EventServices.reactor` takes `onStartupFailure`, an upcaster and a stream type.
- **Evidence.** Each of the 53 portable scenarios has a test with its pinned name on JVM, Scala.js and Scala Native.

### Out of Scope

- The pinned scenario `Four-target execution including wasm-gc`. Scala has no such target and no runtime driver. J2.14
  excluded two actor scenarios for the same reason.
- A mediator without effects. The Scala `mediator` capability has one Kyo pipeline for immediate and for suspended work
  (J2.7), and the eventing bridge uses it.
- Event stores with a database, and a pairing of these new scenarios with a MoonBit program (`tck:compare`).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `eventing-bridges`: adds R650 to R657.
- `eventing-mediator`: adds R658 to R663.
- `eventing-actors`: adds R664 to R670.
- `eventing-hosting`: adds R671 to R676.

The source is `openspec/specs/eventing-*` of `moonrockz/moon-lander` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`.

## Tracking

GitHub issue `#37` (Wave J2).

## Impact

| Module | Targets | Dependencies |
| --- | --- | --- |
| `moon-lander-eventing` | JVM, Scala.js, Scala Native | `core`, `logging`, `eventing-core` |
| `moon-lander-eventing-mediator` (new) | JVM, Scala.js, Scala Native | `eventing`, `mediator` |
| `moon-lander-eventing-actors` (new) | JVM, Scala.js, Scala Native | `eventing`, `actors`, `hosting` |
| `moon-lander-eventing-tck` | JVM, Scala.js, Scala Native | the three above, `testkit` |
| `acceptance` | JVM | the two new modules |

No new library. `Decision`, `Reactions`, the policies and the texts of the base module do no I/O.

The module lists of `build.sbt`, `.config/mise/config.toml`, `scripts/release/verify.sh` and `website/modules.ts` get
the two new names. An external store that extends `EventingContract` gets more cases, and can fail the new ones.
