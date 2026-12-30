# actor-scheduling Specification

## Purpose

Deliver delayed and repeated messages on the Kyo clock within scope and actor lifetimes.

## Requirements

### Requirement: R97 Delay sequences

When enumerated, a schedule SHALL give fixed or capped doubling delays with overflow protection and optional positive send counts that can only shrink.

#### Scenario: @j23.schedule @R97 Delay sequences
- **WHEN** a one-second delay doubles to a five-second maximum for five sends
- **THEN** the delays are one, two, four, five and five seconds

### Requirement: R98 Scoped delivery

When scheduled, a one-shot or repeated timer SHALL wait on the Kyo clock, respect backpressure, start the next delay after admission and stop on target closure, cancellation, exhaustion or scope exit. Cancelling SHALL preserve messages already admitted.

#### Scenario: @j23.schedule @R98 Scoped delivery
- **WHEN** a mailbox is full when a timer fires
- **THEN** it waits for space and starts the next interval only after admission

### Requirement: R99 Keyed replacement

When an actor cancels or replaces a typed timer key, its mailbox SHALL invalidate blocked sends and remove stale queued sends including fired one-shots for that key without disturbing unrelated messages. Actor termination SHALL stop its timers.

#### Scenario: @j23.schedule @R99 Keyed replacement
- **WHEN** an old tick is queued behind a busy handler when its key is replaced
- **THEN** only the replacement reaches the handler

### Requirement: R573 One runtime clock

When actors run, receive, ask, cleanup and timer deadlines SHALL use the same inherited Kyo clock, live by default and controllable for tests, including children. An ask SHALL follow its destination clock even from a different context. Unscoped destinations use live time.

#### Scenario: @j211.clock @R573 Receive time limit on the test clock

- **WHEN** a receive with a five-second time limit waits on a test clock and the test advances the clock by five seconds
- **THEN** the receive continues with its timeout receive, and no real time passes

#### Scenario: @j211.clock @R573 Ask deadline on the test clock

- **WHEN** an ask with a ten-second deadline waits in a scope that uses a test clock and the test advances the clock by ten seconds
- **THEN** the ask reports a typed timeout

### Requirement: R574 Deterministic test clock

When a test advances time from zero, the clock SHALL expire registered waits in deadline and then registration order including rearmed delays within the advance. Without advancement it SHALL stay still. Concurrent advances SHALL serialize. Tests can await application work at each deadline.

#### Scenario: @j211.clock @R574 Ordered firing

- **WHEN** timers are due at three seconds and one second and the test advances the clock by five seconds
- **THEN** the one-second timer fires before the three-second timer

#### Scenario: @j211.clock @R574 No advance

- **WHEN** a timer is due at one second, every task waits, and the test does not advance the clock
- **THEN** the timer does not fire, however long the test runs

### Requirement: R575 Scheduled send

When a scope schedules one send, it SHALL own the timer, cancel pending sends on exit and preserve admitted messages on cancellation. A stopped owner SHALL reject further scheduling.

#### Scenario: @j211.send @R575 Send after a delay

- **WHEN** a scope schedules Expire to a session actor after thirty seconds and the test clock advances by thirty seconds
- **THEN** the session actor receives Expire once

#### Scenario: @j211.send @R575 Cancel before the send

- **WHEN** a scheduled send is cancelled before its delay ends
- **THEN** cancel reports that it stopped the timer, and the message never reaches the mailbox

#### Scenario: @j211.send @R575 Cancel after the send

- **WHEN** a scheduled send is cancelled after the message was admitted
- **THEN** cancel reports that the timer had already fired, and the admitted message stays queued

#### Scenario: @j211.send @R575 Scope exit

- **WHEN** a scope exits with a scheduled send that has not fired
- **THEN** the timer is cancelled and the message is never sent

### Requirement: R576 Timer sends follow admission rules

When a timer delivers, it SHALL wait for bounded space, stop normally on closure and propagate custom destination errors to its supervising scope.

#### Scenario: @j211.send @R576 Full mailbox

- **WHEN** a timer fires while its target's capacity-one mailbox is full
- **THEN** the message is admitted when space becomes free, and no message is lost

#### Scenario: @j211.send @R576 Closed target

- **WHEN** a repeated send's target actor ends
- **THEN** the repeated send stops and the owner scope does not fail

### Requirement: R577 Schedule values

When enumerated, immutable fixed and capped exponential schedules SHALL replay with optional checked positive counts, overflow-safe doubling and equality by schedule form and parameters.

#### Scenario: @j211.plan @R577 Exponential schedule

- **WHEN** a test lists the delays of an exponential schedule from one second with a maximum of five seconds, limited to five sends
- **THEN** it gets one, two, four, five and five seconds

#### Scenario: @j211.plan @R577 No count limit

- **WHEN** a test takes the first 1,000 delays of a fixed one-second schedule with no count limit
- **THEN** it gets 1,000 delays of one second, and the schedule has more

#### Scenario: @j211.plan @R577 Schedule on all targets

- **WHEN** the portable schedule tests run on JVM, Scala.js and Scala Native
- **THEN** they run and pass on each target

### Requirement: R578 Repeated send with fixed delay

When a repeated send runs, each delay SHALL begin at admission of the previous send and delivery SHALL stop on exhaustion, cancellation, closure or scope exit.

#### Scenario: @j211.send @R578 Count limit

- **WHEN** a repeated send uses a fixed one-second delay limited to three sends and the test clock advances by ten seconds
- **THEN** the target receives exactly three messages

#### Scenario: @j211.send @R578 Backpressure delays the next send

- **WHEN** a repeated send waits two seconds for space in a full mailbox
- **THEN** the next delay starts after that admission, not from the original due time

### Requirement: R579 Actor-owned keyed timers

When an actor replaces or cancels a typed key, its table SHALL invalidate pending, blocked and queued ticks, including during selective receive, preserving unrelated order and freeing capacity. Actor end SHALL stop the table.

#### Scenario: @j211.keys @R579 Replace by key

- **WHEN** an actor starts a five-second timer with key Poll and then starts a two-second timer with key Poll, and the test clock advances by ten seconds
- **THEN** only the two-second timer fires

#### Scenario: @j211.keys @R579 Stale message after replacement

- **WHEN** a repeated timer with key Poll has queued Tick, and the actor starts a new Poll timer before it receives that Tick
- **THEN** the actor never receives the old Tick and receives the Tick messages of the new timer

#### Scenario: @j211.keys @R579 Stale message after cancel

- **WHEN** an actor cancels its Expire timer after the timer queued Shutdown but before the actor received it
- **THEN** the actor never receives that Shutdown, and other queued messages keep their order

#### Scenario: @j211.keys @R579 Scheduled sends keep admitted messages

- **WHEN** a scope cancels a send_after timer after its message was admitted
- **THEN** the message stays queued and the actor receives it, because only actor-owned keyed timers remove stale messages

#### Scenario: @j211.keys @R579 Actor end stops timers

- **WHEN** an actor with a pending timer ends
- **THEN** the timer never fires and the scope reports no error

#### Scenario: @j211.keys @R579 Typed keys

- **WHEN** a consumer starts a timer with a key whose type differs from the timer table's key type
- **THEN** the compiler rejects the consumer

### Requirement: R580 Scala scheduling boundaries

When a reader is interrupted, the runtime SHALL release its waiting slot. A waiting timed reader SHALL claim an admitted message atomically. A cleanup timeout SHALL survive cancellation but preserve an earlier program failure. Nested controls SHALL isolate Kyo time. Timer counts SHALL be nonnegative. Tests SHALL be able to await a positive threshold of pending alarms without advancing time. Forwarding references SHALL preserve blocking and admission signals.

#### Scenario: @j211.clock @R580 Cancel a timed reader

- **WHEN** a waiting read is interrupted and the next read receives 7
- **THEN** it returns 7 and no deadline remains

#### Scenario: @j211.send @R580 Forward a blocked tick

- **WHEN** a reference forwards a tick to a full mailbox
- **THEN** time can advance while admission waits and cancellation removes the sender
