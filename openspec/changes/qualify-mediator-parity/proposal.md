# Compare mediator exits from one suite (J2.6)

## Why

A maintainer needs to distinguish a subscriber timeout from caller cancellation and see which cleanup ran. Four existing shared dispatch cases leave that decision to separate test suites. Editing fixtures in either implementation also makes ownership unclear.

## What changes

Use moonrockz/moon-lander-suite as the parent for shared intent, vocabulary, portable specifications and case bytes. Keep implementation-specific specs, adapters and reports in their repositories. Exercise six additional paths, retain the 44 existing examples and trace the 32 pinned requirements.

```mermaid
journey
    title Change a delivery rule safely
    section Define
      j26.pin Review the suite revision: 5: Maintainer
    section Dispatch
      j26.wrap Observe middleware and fan-out: 5: Developer
      j26.exit Distinguish timeout and cancellation: 4: Developer
    section Verify
      j26.compare Compare both bindings: 5: Maintainer
```

## Source

Port `openspec/specs/mediator/spec.md` and `openspec/specs/mediator-async/spec.md` from `moonrockz/moon-lander` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. Separate portable delivery from MoonBit driver contracts.

## Impact

The mediator and mediator-tck run on JVM, Scala.js and Scala Native. JVM acceptance and scripts compare against MoonSpec JS. No new dependency, runtime I/O, dynamic lookup, repository nesting, actor changes or claims about Wasm, GraalVM Native Image or performance.
