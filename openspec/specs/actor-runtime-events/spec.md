# actor-runtime-events Specification

## Purpose

Observe local actor lifetimes and failed deliveries without coupling actor progress to observers.

## Requirements

### Requirement: R94 Explicit lifetime observations

When a caller selects an event channel, its runtime SHALL publish Started before any other event for an actor and Ended with the terminal status after cleanup. The default runtime SHALL emit nothing.

#### Scenario: @j23.observe @R94 Explicit lifetime observations
- **WHEN** two owners share a channel
- **THEN** the subscriber can distinguish the lifetimes by address

### Requirement: R95 Undelivered messages

When non-waiting admission fails or a target is closed, the runtime SHALL report Full or Closed. When stop, cancellation or failure discards queued messages it SHALL report each discard before Ended. It SHALL omit payloads by default and exclude messages returned by close.

#### Scenario: @j23.observe @R95 Undelivered messages
- **WHEN** a full actor is cancelled with a queued message
- **THEN** the subscriber sees Full, Discarded and Ended in order after Started

### Requirement: R96 Isolated subscriptions

When a subscription fills, publication SHALL remain non-waiting and count drops only for that subscriber without feedback events. Unsubscribe and scope exit SHALL detach it. Channel close SHALL end subscriptions and reject new ones.

#### Scenario: @j23.observe @R96 Isolated subscriptions
- **WHEN** one subscriber stalls
- **THEN** a second receives events in order and the first counts its losses

### Requirement: R560 Opt-in runtime event channel

A scope SHALL publish runtime events only when the caller gives it a runtime event channel. A scope without a channel MUST NOT publish events and MUST NOT encode payloads. The channel SHALL be an explicit value; there SHALL be no process-global channel. One channel value MAY serve several scopes.

#### Scenario: @j210.attach @R560 Scope without a channel

- **WHEN** a scope has no runtime event channel and an actor with a JSON payload policy gets a message after it ends
- **THEN** no event is published and the payload encoder is not called

#### Scenario: @j210.attach @R560 One channel for two scopes

- **WHEN** two separate scopes get the same channel and each starts one actor
- **THEN** a subscriber of that channel gets a start event for each actor, with two different addresses

### Requirement: R561 Child scopes use the parent channel

The child scope of an actor SHALL publish to the channel of its parent scope. A separate top-level scope call SHALL use only the channel that its caller gives.

#### Scenario: @j210.follow @R561 Child actor events

- **WHEN** an actor in a scope with a channel starts a child actor
- **THEN** the channel gets the start and end events of the child

#### Scenario: @j210.follow @R561 Separate top-level scope

- **WHEN** an actor body calls a new top-level scope without a channel and starts an actor in it
- **THEN** the channel of the outer scope gets no event for that actor

### Requirement: R562 Lifecycle events

The runtime SHALL publish a start event with the actor address when the actor can receive messages, after initialization. It SHALL publish an end event when processing and cleanup are complete, with the same end value that the actor status reports. An actor whose initialization fails SHALL have neither event.

#### Scenario: @j210.follow @R562 Lifecycle order

- **WHEN** a subscriber watches a channel and an actor starts, processes one message and stops normally
- **THEN** the subscriber gets the start event and then one end event with the completed value

#### Scenario: @j210.follow @R562 Failed actor

- **WHEN** an actor handler raises an error
- **THEN** the end event holds the failed value with that error

#### Scenario: @j210.follow @R562 Failed initialization

- **WHEN** the initializer of an actor raises before the actor can receive
- **THEN** no start event and no end event is published for that actor

### Requirement: R563 Undelivered message events

The runtime SHALL publish an undelivered event with the target address and a reason when a mailbox that is full or closed does not admit a message, and when stop, cancellation or failure discards a queued message. Messages that close returns in its pending snapshot SHALL NOT produce undelivered events.

#### Scenario: @j210.count @R563 Full mailbox

- **WHEN** a non-waiting send or reenqueue to a full mailbox is rejected
- **THEN** the channel gets an undelivered event with the full reason and the target address

#### Scenario: @j210.count @R563 Closed mailbox

- **WHEN** a send or non-waiting send targets an actor that is closing or ended
- **THEN** the channel gets an undelivered event with the closed reason

#### Scenario: @j210.count @R563 Discarded on cancellation

- **WHEN** an actor with two queued messages is cancelled
- **THEN** the channel gets two undelivered events with the discarded reason, in queue order

#### Scenario: @j210.count @R563 Close returns pending messages

- **WHEN** an actor with two queued messages is closed
- **THEN** close returns both messages and the channel gets no undelivered event for them

#### Scenario: @j210.count @R563 Request expiry and closure

- **WHEN** a blocked ask expires before admission and a second live ask encounters a closed mailbox
- **THEN** only the second ask produces a Closed event, even after its reply port is released

### Requirement: R564 Event order for one actor

For one actor, the start event SHALL come before all its other events, and its discarded events SHALL come before its end event. After the end event, only undelivered events with the closed reason SHALL follow.

#### Scenario: @j210.count @R564 Discards before the end

- **WHEN** an actor with queued messages is cancelled
- **THEN** each discarded event comes after the start event and before the end event

#### Scenario: @j210.count @R564 Send after the end

- **WHEN** a caller sends to an actor after its end event
- **THEN** the only later event for that actor is an undelivered event with the closed reason

#### Scenario: @j210.count @R564 Send racing completion after close

- **WHEN** a caller closes an actor and immediately sends 7 without controlling cleanup
- **THEN** Started comes first, and exactly one Closed rejection and one Ended follow in whichever order the two operations occur

#### Scenario: @j210.count @R564 Send while shutdown is held open

- **WHEN** an active handler cannot finish until its owner releases it and a caller sends 7 after close
- **THEN** the Closed rejection precedes Ended

### Requirement: R565 Non-waiting event delivery

The runtime MUST NOT wait for an event subscriber and MUST NOT fail because of one. When a subscriber cannot admit an event, the runtime SHALL drop that event for that subscriber only and SHALL add one to that subscription's dropped count. Other subscribers SHALL still get the event. The runtime MUST NOT publish an event about the delivery of a runtime event. One subscriber SHALL get events in the order that the runtime publishes them.

#### Scenario: @j210.attach @R565 Slow subscriber

- **WHEN** a subscriber with a capacity-one mailbox is full and the runtime publishes two events
- **THEN** the publishing actor does not wait, a second subscriber gets both events, and the dropped count of the first subscription is two

#### Scenario: @j210.attach @R565 No feedback events

- **WHEN** the runtime drops an event because a subscriber actor is full
- **THEN** no undelivered event is published for that drop

#### Scenario: @j210.attach @R565 Ended subscriber

- **WHEN** a subscriber actor ends while its subscription is active
- **THEN** later events skip it, and its end is not a failure of any other actor or scope

### Requirement: R566 Runtime event subscriptions

A subscriber SHALL subscribe a typed destination to a channel through its own scope. The subscription SHALL end on unsubscribe or when that scope exits. Application code MUST NOT be able to publish an event to a runtime channel. Closing the channel SHALL reject later subscriptions, end the current subscriptions and stop all later publication to it.

#### Scenario: @j210.attach @R566 Subscription ends with its scope

- **WHEN** the scope of a subscriber exits and then an actor of another scope ends
- **THEN** the old subscriber destination gets no event

#### Scenario: @j210.attach @R566 Subscribe after close

- **WHEN** a caller subscribes to a closed channel
- **THEN** the subscription fails with a typed closed error

#### Scenario: @j210.attach @R566 No application publish

- **WHEN** application code tries to publish an event to a runtime channel
- **THEN** the code does not compile

### Requirement: R567 Opt-in message payloads

An undelivered event SHALL hold a payload only when the actor's payload policy selects one. The default policy SHALL omit the payload. The policy SHALL give these forms: omit; Ion encoding for a protocol that can encode itself as Ion; JSON encoding as a bridge for a protocol that can encode itself as JSON, which holds that JSON as an Ion value; and a custom encoder to Ion. An encoder MUST NOT be able to raise. Service closures SHALL never have a payload.

#### Scenario: @j210.inspect @R567 Default omits payload

- **WHEN** an actor that has no payload policy gets a message after it ends
- **THEN** the undelivered event holds no payload

#### Scenario: @j210.inspect @R567 Ion payload

- **WHEN** an actor uses the Ion policy and its protocol encodes a decimal and a timestamp
- **THEN** the payload holds an Ion decimal and an Ion timestamp with the same values

#### Scenario: @j210.inspect @R567 JSON bridge payload

- **WHEN** an actor uses the JSON policy and its protocol derives JSON encoding
- **THEN** the payload is the Ion form of the JSON value of the message

#### Scenario: @j210.inspect @R567 Redacted payload

- **WHEN** an actor uses a custom encoder that replaces a secret field with a fixed text
- **THEN** the payload holds the fixed text and not the secret

#### Scenario: @j210.inspect @R567 Wrong payload policy

- **WHEN** a caller selects the Ion policy for a protocol with no Ion encoding
- **THEN** the code does not compile

### Requirement: R568 Payload cost and isolation

The runtime SHALL call a payload encoder only for an undelivered event and only when the channel has at least one active subscription. Each subscriber SHALL get a payload value that is independent of the payload of other subscribers, so a change by one subscriber is not visible to another.

#### Scenario: @j210.inspect @R568 No subscriber

- **WHEN** a channel has no subscription and an actor with a counting custom encoder rejects ten messages
- **THEN** the encoder is called zero times

#### Scenario: @j210.inspect @R568 Independent payloads

- **WHEN** two subscribers get the same undelivered event and the first changes a list in its payload
- **THEN** the payload of the second subscriber is unchanged

### Requirement: R569 Runtime event targets

When qualifying actor runtime events, the Scala port SHALL run the event and payload suites on JVM, Scala.js and Scala Native.

#### Scenario: @j210.inspect @R569 Event acceptance matrix

- **WHEN** the actor acceptance gate runs
- **THEN** event and payload tests run with nonzero counts on all three Scala targets

### Requirement: R570 Fault isolation for Scala functions

When a Scala payload function throws a non-fatal exception the runtime SHALL omit that payload. When a destination mapping throws a non-fatal exception the runtime SHALL detach that destination and continue delivery.

#### Scenario: @j210.inspect @R570 Faulty observation functions
- **WHEN** one mapping and the actor encoder throw
- **THEN** a healthy subscriber still sees the rejection without a payload and the faulty subscription ends

### Requirement: R571 Parent ownership

When a contextual actor stops or is cancelled with a live child in its handler scope, the runtime SHALL await the child's cleanup and end before publishing the parent end.

#### Scenario: @j210.follow @R571 Child teardown
- **WHEN** a parent ends with a live child
- **THEN** child cleanup and its end event precede the parent's end event

### Requirement: R572 Checked Ion symbol IDs

When a caller supplies a symbol table index, the Scala binding SHALL accept nonnegative indices and return the original negative input in a typed error.

#### Scenario: @j210.inspect @R572 Symbol table bounds
- **WHEN** the caller parses -1, 0 and 10
- **THEN** the negative value is rejected and the other two retain their Ion symbol text
