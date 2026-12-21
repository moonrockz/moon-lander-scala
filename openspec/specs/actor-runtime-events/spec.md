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

When non-waiting admission fails or a target is closed, the runtime SHALL report Full or Closed. When stop, cancellation or failure discards queued messages it SHALL report each discard before Ended. It SHALL omit payloads and exclude messages returned by close.

#### Scenario: @j23.observe @R95 Undelivered messages
- **WHEN** a full actor is cancelled with a queued message
- **THEN** the subscriber sees Full, Discarded and Ended in order after Started

### Requirement: R96 Isolated subscriptions

When a subscription fills, publication SHALL remain non-waiting and count drops only for that subscriber without feedback events. Unsubscribe and scope exit SHALL detach it. Channel close SHALL end subscriptions and reject new ones.

#### Scenario: @j23.observe @R96 Isolated subscriptions
- **WHEN** one subscriber stalls
- **THEN** a second receives events in order and the first counts its losses
