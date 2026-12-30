# Design

## Context

Seventeen places called `closeSession`. The first one set a flag and then did all of
the clean-up on its own fiber, which another fiber could interrupt.

## Decisions

### Owner: Use an algebraic state in place of flags

The maintainer asked for an algebraic state or typestate in place of flags.
`SessionPhase` is `Open(calls, replies) | Closing`. Only an open session has a place
for calls and awaited replies, so nothing can be added after the close took them.
Every step is pure and total, and laws check the steps against plain sets.

### Call: Two cases are enough

The first plan had five cases. Kyo's scope already records whether `onConnected`
succeeded, `ProtocolState` already knows the handshake, and the `closedPromise`
already holds the final cause. A case that nobody reads could only disagree with them.

### Call: One owner fiber, and requests that never wait

`requestClose` completes a promise, so the first cause wins and a handler can ask for
the close of its own session. The owner fiber waits for that promise in a scope.
The scope releases in reverse order: begin the close, end the timer, end the calls,
end the reader. The reader's own scope holds the membership and the pair of
`onConnected` and `onDisconnected`.

`onDisconnected` is registered on the result of `onConnected` itself. A step between
the two would open a window where an interrupt loses a success.

That was not enough. Kyo can interrupt a fiber at any step, also after the last effect
of `onConnected` and before its result is there. The source cancels a handler only
where it suspends, so it has no such window. So a close does not interrupt the reader.
It closes the input of the reader, which then ends by itself, and gives a connect
handler that runs a grace time. A handler that is cancelled after that has not succeeded,
so it gets no `onDisconnected`.

### Call: Cut the session off from its caller

A Kyo scope also closes each scope that was opened below it, even one on an unscoped
fiber. The fiber that serves a WebSocket calls `connect`, so its end closed the scope
of the session. An empty scope around the start of the owner fiber prevents that.

### Call: Lanes in place of a semaphore

A lane runs calls one after another, and the first call of a lane starts the next lane
up to `parallelCalls`. A lane waits for the lane it started, so the end of the first
lane is the end of all calls, with no set of worker fibers. Accepted calls wait in one
queue of 1,024, the limit of the source.

Before, parallel calls could wait without a bound, and a sequential session let 256
wait. Up to the limit the reader goes on, so the answers, upload items and cancels of
the client reach the calls that run. Past it the reader stops, as in the source, and
no call is lost. The other choices are to refuse a call, which a call without an ID
cannot report, or to keep calls without a bound.

### Call: Close all sessions at once

A stop asks every session to close and then waits for all. So the times of the handlers
hold for the stop and not for each session in turn.

### Call: The program sets the time of each handler

`HubOptions.onConnectedGrace` and `HubOptions.onDisconnectedTimeout` are both 5 seconds
by default. That is the fixed `disconnect_milliseconds` of the source. SignalR does not
ask for these times: the hub protocol gives no times, and ASP.NET Core waits for both handlers
with no limit. There are two options and not one, because they answer different
questions. The first is how long a close waits for work that began before it, and the
second is how long the clean-up may take.

There is no value for "no limit". A handler that never ends would then hold a stop
for ever.

## Risks

A close now waits for the handlers. A handler that never yields to an interrupt holds
its session open, as in the source. An `onConnected` or an `onDisconnected` that calls
`stop` waits for itself until its time passes. A close during a slow connect handler
can take the sum of the two times, which is 10 seconds by default.

When more than 1,024 calls wait and each call that runs needs the client, the reader
cannot take the answer. The connection then ends at its client timeout. The source has
the same limit.
