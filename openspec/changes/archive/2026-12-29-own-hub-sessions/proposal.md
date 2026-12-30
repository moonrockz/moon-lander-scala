# Give each hub session one owner

## Why

A connected client is a resource: `onConnected` acquires it and `onDisconnected`
releases it. The hub runtime kept that in two flags and closed a session on whichever
fiber came first. An audit confirmed four defects. A stop could lose an
`onDisconnected`. `onDisconnected` ran while a handler still ran. A stop returned
while another path still ran `onDisconnected`. An interrupt of the closing fiber left
the session half closed for ever, which also happened when a hub method called `stop`.

```mermaid
journey
    title End a hub connection in order
    section Connect
      j31.hub Run onConnected and own what it acquired: 5: Developer
    section Close
      j31.stream End handlers, then run onDisconnected once: 5: Developer
      j31.stream Stop the runtime and wait for each session: 5: Operator
```

## What Changes

One fiber owns each session and runs its whole life in a scope. Other paths only ask
for the close. A pure `SessionPhase` replaces the flags and seven separate
references. `onDisconnected` gets 5 seconds, as in the source.

Out of scope: boolean state in other modules, and the public API, which stays as it is.

## Capabilities

### Modified Capabilities

- `signalr-hubs` states the order of a close, who waits for it, and its time limit (R533).

## Impact

`moon-lander-hubs` (JVM, Scala.js, Scala Native) changes. `moon-lander-signalr-tck`
gets one contract case. The source is `openspec/specs/signalr-hubs` in
moonrockz/moon-lander at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, and
`run_session` in `pkgs/signalr/server/session.mbt`. No new dependencies.
