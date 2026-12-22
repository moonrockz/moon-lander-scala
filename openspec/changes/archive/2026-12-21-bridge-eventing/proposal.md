# Proposal

## Why

A placed order should schedule a shipment even if the projection restarts. Applications
need to distinguish a failed write from a failed notification and know which order
event caused each shipment.

## What Changes

```mermaid
journey
    title J2.4 Place an order and schedule its shipment
    section Commit
      J2.4.configure Choose safe diagnostics and retries: 4: Developer
      J2.4.place Commit the order and notify subscribers: 5: Buyer
    section Fulfill
      J2.4.route Dispatch with causal identifiers: 5: Service
      J2.4.ship Serialize shipment decisions: 5: Service
      J2.4.project Wake or recover a projection: 4: Operator
      J2.4.drain Stop after the active batch: 5: Operator
```

## Capabilities

### New Capabilities

The pinned sources under `moonrockz/moon-lander/openspec/specs` at
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` (PORTING.md) are

- `eventing-bridges` supplies failure policy, safe logging, observers and clocks.
- `eventing-mediator` commits, publishes and routes commands with lineage.
- `eventing-actors` owns a stream and schedules catch-up.
- `eventing-hosting` ties projection readiness and shutdown to a host run.

### Modified Capabilities

Hosting hooks gain access to the existing lifetime scope. Lifecycle ordering stays intact.

## Tracking

Wave J2.4, factory change `bridge-eventing`, R104–R109.

## Impact

Add sbt eventing and eventingTck and adapt hosting on JVM, Scala.js and Scala
Native. Depend on published eventing-core 0.7.0 and existing actors, mediator and
logging. Use eventing-memory for tests and JVM acceptance only. Keep Kyo dependencies
behind `kyo(...)` and pure policies free of I/O. Add a Docusaurus journey.
Exclude new stores, durable delivery guarantees, actor snapshots, Wasm, Native Image
qualification, shared case changes and new broker integrations.
