# Proposal

## Why

J2.11 lets a session owner prove when a poll fires and when expiry wins. Today jumping ten seconds can produce one tick of a three-send schedule. A cancelled expiry must also disappear while a consumer is looking for a different message.

```mermaid
journey
    title J2.11 Run a session on one clock
    section Plan
      Choose the delay sequence (j211.plan): 5: Owner
      Set the runtime clock (j211.clock): 4: Owner
    section Deliver
      Admit each due send (j211.send): 5: Runtime
      Replace expiry by key (j211.keys): 5: Session
```

## What Changes

Add ordered virtual deadlines and a selective receive loop with bounded cleanup. Exercise scoped and keyed delivery under pressure, cancellation, replacement and shutdown. Publish the pinned evidence and a guide. Worker policy, network transports, shared cases and reference pins stay out of scope.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `actor-scheduling` follows moonrockz/moon-lander `openspec/specs/actor-scheduling` at PORTING.md revision `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`.

## Tracking

Wave J2, J2.11. See #37.

## Impact

moon-lander-actors and moon-lander-actors-tck on JVM, Scala.js and Scala Native, plus acceptance on JVM and Docusaurus. Pure schedule values stay free of I/O. Existing Kyo dependencies suffice.
