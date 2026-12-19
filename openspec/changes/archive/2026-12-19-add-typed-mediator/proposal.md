# Route commands and events through a typed mediator

## Why

A configured application needs to dispatch a command and notify several consumers of the result.
Today each caller must decide how to route the command, observe failures and stop waiting.

## What Changes

```mermaid
journey
    title J2.1 Route a greeting
    section Compose
      j2.send Ask for a greeting: 5: Developer
      j2.wrap Apply policy and log completion: 4: Developer
    section Deliver
      j2.publish Notify subscribers and inspect failures: 4: Developer
      j2.stop Bound the wait and release resources: 5: Operator
```

- Supply immutable typed senders, nonempty topics, ordered middleware and Kyo cancellation.
- Exercise the journey in Cucumber and ship a reusable public contract suite.
- Leave actors, eventing bridges, transport, durable delivery and MoonBit embedded drivers out of scope.

## Capabilities

### New Capabilities

- `mediator` covers typed send, ordered publish, middleware and safe failure reports.
- `mediator-async` covers suspension, overlapping handlers, deadlines and cleanup.

### Modified Capabilities

None.

## Tracking

J2.1 ports `openspec/specs/mediator` and `openspec/specs/mediator-async` from
moonrockz/moon-lander at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` per PORTING.md.

## Impact

Add mediator and mediatorTck on JVM, Scala.js and Scala Native. Reuse core TimeLimit and
logging Logger. Add kyo("kyo-core") and kyo("kyo-test-api") respectively and the shared
test settings. Domain data stays free of I/O. Extend JVM acceptance and the Docusaurus roadmap.
