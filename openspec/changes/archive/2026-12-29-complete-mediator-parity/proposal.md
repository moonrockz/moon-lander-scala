# Complete the Scala mediator contract (J2.7)

## Why

A shipment handler already publishes to three subscribers. Adding an audit subscriber
must keep that delivery as one group without changing how existing callers handle
failures. J2.6 qualified selected exits but left grouping to each caller.

```mermaid
journey
    title Add an audit subscriber to a shipment
    section Compose
      j27.bind Resolve the handler at compile time: 5: Developer
      j27.wrap Enclose an existing publication: 5: Developer
    section Deliver
      j27.publish Add audit and inspect both failures: 4: Operator
      j27.exit Observe the deadline and cleanup: 4: Operator
    section Verify
      j27.prove Check the binding on each target: 5: Maintainer
```

## What Changes

Add contextual handler selection, typed adapters for existing senders and topics,
and controlled error construction. Retain the direct function API. Map each
source scenario and package test to a public check or an explicit host boundary.

## Capabilities

### Modified Capabilities

- `mediator` covers binding, immediate middleware, failure derivation and display.
- `mediator-async` covers grouped delivery, suspended composition and exits.

## Impact

Use `openspec/specs/mediator` and `openspec/specs/mediator-async` in moonrockz/moon-lander
at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` and the Suite ML-2 rules at
`d559364`. The mediator and mediatorTck sbt projects run on JVM, Scala.js and Scala
Native. Acceptance runs on JVM. No new dependencies, I/O in domain code, shared
fixture edits, actor changes, runtime discovery or new host targets.
