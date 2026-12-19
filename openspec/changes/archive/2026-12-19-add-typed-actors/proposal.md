# Run a scoped typed counter

## Why

Applications need a local owner for private state. An increment can suspend while another
caller asks for the total. Callers need clear admission, reply and shutdown outcomes.

## What Changes

```mermaid
journey
    title J2.2 Run a typed counter
    section Run
      j22.start Start a counter and increment it: 5: Developer
      j22.send Bound the backlog: 4: Developer
      j22.ask Read the total before a deadline: 5: Developer
    section Release
      j22.stop Drain or close the counter: 4: Operator
```

Ship anonymous state actors and a black-box TCK. Defer names and directories, receive
programs, services, topics, general destinations, supervision trees, async startup and
cleanup policies, coordination, scheduling, workers, runtime events and eventing bridges.

## Capabilities

### New Capabilities

- `actors` covers typed local state, mailbox admission, requests and lifecycle.

### Modified Capabilities

None.

## Tracking

J2.2 ports a subset of moonrockz/moon-lander `openspec/specs/actors` and
`tests/actors-acceptance` at the PORTING.md pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`.

## Impact

Add actors (core and kyo("kyo-core")) and actorsTck (actors and kyo("kyo-test-api"))
on JVM, Scala.js and Scala Native with shared test settings. Pure policy values stay free of
I/O. Extend acceptance on JVM and document the journey and its limits.
