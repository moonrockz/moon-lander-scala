---
sidebar_position: 13
---

# Compare messaging behavior across languages (J2.5)

Suppose two of three subscribers fail. Does the caller get both failures
in registration order even when the first subscriber waits for the third?
Run the shared cases to check the answer in MoonBit JS and Scala JVM.

## Run the comparison

From a clean Scala checkout with the pinned tools installed, run

```sh
mise run tck:verify
mise run tck:compare
```

The first command verifies the cached MoonSpec report and kit against the
implementation pin and reviewed inventories. The second runs fresh Cucumber
scenarios through the public Scala APIs. Expect **50 matching case IDs**,
including the original 33 and 17 messaging examples. A local MoonBit
installation is optional. To regenerate the reference, follow the
[upstream export procedure](../architecture/testing-and-tcks.md#refresh-the-snapshot).

## Trace a failure

Open `target/tck/reference.json` and `target/tck/scala.json` and find
`@case.j2.concurrent` in each. The reports identify the two implementation
commits, the common kit revision and digest, and the outcome. The exact
expectations live in `modules/acceptance/src/test/resources/features/tck/messaging.feature`.
Each runner checks those expectations against its own observations.

Subscribers one and three each wait for the other to enter. All three must run
once. Only the delivery list is sorted in this case. The aggregate itself must
report positions `1,3`. A reversed aggregate fails even when every subscriber
received the event. The ordered case checks delivery order too.

While editing a binding, run `mise run test:acceptance`. A green local run
alone does not refresh the paired reports. If verification fails, check for
a missing ID, altered feature bytes or a stale revision before updating a
lock. A failed comparison removes old paired reports.

## Read the scope of a pass

Each ID below starts with `@case.j2.`. The final three rows describe one
[shipment](eventing.md) observed at three boundaries. The requirement
counts are headings in the [pinned upstream specifications](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs).
A single example can touch several requirements.

| Capability | Headings | Shared example and observation | Still outside the paired evidence |
| --- | ---: | --- | --- |
| mediator | 14 | `reply` and `reject` check context, transformation and bypass. `nested` and `immediate` check unwind and aggregate recovery | Compile-time construction and target coverage |
| mediator-async | 18 | `publish` and `concurrent` check ordered and overlapping delivery and aggregate positions. `local-limit`, `call-limit`, `cancel-send` and `cancel-publish` distinguish exits | Concurrent interruption and host drivers |
| actors | 38 | `counter` reads seven after adding three to four | Mailbox saturation and request deadlines |
| actor-coordination | 4 | `gather` returns ten then twenty despite a dependency on the second branch | Quorum and cancellation |
| actor-runtime-events | 10 | `events` checks start and completed end at the same address | Subscriber overflow and inheritance |
| actor-scheduling | 7 | `schedule` yields five capped delays of 3, 6, 10, 10 and 10 ms | Actual timer delivery and cancellation |
| actor-workers | 15 | `workers` reads 2, 8 and 2 through round robin | Session expiry, scaling and remote workers |
| eventing-bridges | 7 | `retry` yields 2, 6, 15 and 15 ms | Error classification and telemetry |
| eventing-mediator | 6 | `shipment` accepts a command and stores one order event | Rejection and failed notifications |
| eventing-actors | 6 | `shipment` observes state seven and one stored shipment with correlation and cause | Conflicts and snapshots |
| eventing-hosting | 6 | `shipment` checks the dispatching reactor's first checkpoint and graceful stop | Failure modes and restart |

See [the J2.6 requirement map](mediator-parity.md) for the precise limits of these examples.

## Decide whether to promote a capability

[J2.7](mediator-composition.md) extends the Scala evidence for both mediators.
Before marking a capability `ported`,
map every pinned requirement to its applicable scenarios and targets,
link passing evidence for each, justify any target exclusions and resolve
every unexplained behavioral difference. Recheck after a pin change.
A shared example count is not a percentage of the 131 requirements.

Scala uses typed senders and Kyo effects for immediate and suspended work.
MoonBit has separate sender types. Scala exposes scoped event subscriptions
as read-only queues. Both sides use in-memory stores for this shipment.
The Scala public TCKs also run on Scala.js and Scala Native. Those local
runs do not establish paired execution, GraalVM Native Image compatibility,
Wasm behavior, external store semantics or performance parity.
