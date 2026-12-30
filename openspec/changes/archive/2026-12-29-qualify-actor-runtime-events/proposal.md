# Proposal

## Why

An operator investigating a missing order needs to distinguish saturation, shutdown and discarded work without exposing credentials or blocking the worker. The Scala queue can report a reason today but cannot feed an actor directly or disclose a selected payload.

## What Changes

- Bind a child runtime explicitly, observe initialization and cleanup, and deliver quietly to scoped queues or actor destinations.
- Add omission, typed Ion values, a derived JSON bridge and custom redaction. Keep service closures private.
- **BREAKING** for two-field Undelivered extractors and implementations of the runtime interfaces. Existing construction defaults to no payload.

## Journey — J2.10 Trace missing orders

```mermaid
journey
    title Trace missing orders
    section Observe
      j210.attach Attach a scoped counter: 5: Operator
      j210.follow Follow a worker and its child: 4: Developer
    section Diagnose
      j210.count Count losses by reason: 5: Operator
      j210.inspect Inspect only disclosed fields: 5: Operator
```

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `actor-runtime-events` from `moonrockz/moon-lander`, `openspec/specs/actor-runtime-events` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`.

## Tracking

Wave J2.10, #37, Mission Control change `qualify-actor-runtime-events`.

## Impact

`actors` and `actorsTck` target JVM, Scala.js and Scala Native. Add `kyo("kyo-schema-json")` to actors for derived protocols. The payload model and subscription transitions remain pure. `acceptance` runs JVM journeys. Update the guide and parity ledger. Exclude broker integration, general Ion wire codecs, changes to shared cases and changes to supervision.
