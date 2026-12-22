# Port qualification delta

## ADDED Requirements

### Requirement: R250 Compare mediator outcomes

When the shared kit exercises typed dispatch, each binding SHALL check the transformed reply, short circuit and aggregate failure positions while allowing concurrent completion order to differ.

#### Scenario: @j2.route @R250 Publish despite two failures

- **WHEN** the first and third subscribers fail
- **THEN** all three receive the event and both failures identify their registration positions in order

### Requirement: R251 Compare scoped actor work

When a maintainer runs the shared actor cases, both bindings SHALL verify state replies, lifecycle identity, ordered coordination, bounded delay sequences and worker selection through public APIs.

#### Scenario: @j2.observe @R251 Observe a stopped actor

- **WHEN** a subscribed scope starts an actor and it stops normally
- **THEN** start and successful end identify that same actor in order

### Requirement: R252 Compare eventing bridges

When the shared eventing cases execute, each binding SHALL check a bounded retry policy and follow a correlated command through persistence, actor state and hosted processing.

#### Scenario: @j2.ship @R252 Fulfill the order

- **WHEN** the order is accepted and hosted work catches up
- **THEN** the shipment quantity, correlation and cause match the order and the worker records progress and stops gracefully

### Requirement: R253 Bound shared qualification claims

When comparing a kit, the audit SHALL require the pinned implementation, an intact kit and exactly one matching successful observation per required ID in each runner. The report SHALL preserve the existing configuration and logging inventory and distinguish paired JVM results from local platform evidence.

#### Scenario: @j2.compare @R253 Reject a partial comparison

- **WHEN** a required ID disappears, a scenario name changes or a binding fails
- **THEN** the run fails without publishing a passing comparison
