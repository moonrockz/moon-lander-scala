# actors Specification

## Purpose

Run a private state machine behind a typed local mailbox with explicit admission, request and lifetime outcomes.

## Requirements

### Requirement: R76 Scoped typed state

When a caller starts an actor with initial state and an async handler in a Kyo scope, the runtime SHALL return a handle and a send-only typed reference with a shared unique lifetime address and process admitted messages once in FIFO order, passing each continued state to the next handler after completion unless work is discarded on stop, close, cancellation or failure.

#### Scenario: @j22.start @R76 Increment before reading
- **WHEN** a counter suspends during an increment and another caller queues a read
- **THEN** the read observes the increment and a different actor can run independently

### Requirement: R77 Mailbox admission

When a producer tries to send, the reference SHALL distinguish Accepted, Full and Closed, counting only queued messages against a default bound of 128, a checked positive Int capacity or an explicit unbounded policy. When full, waiting send SHALL suspend until admission or closure and cancellation before admission SHALL leave no message.

#### Scenario: @j22.send @R77 Backpressure
- **WHEN** one handler is busy and one message waits in a capacity-one mailbox
- **THEN** another try returns Full and cancelling a blocked producer leaves only the queued message

### Requirement: R78 One-shot replies

When a caller asks with a typed message constructor, the reference SHALL accept only the first reply to that request, report expired for duplicate or abandoned replies and preserve admitted work on caller cancellation or timeout. When a finite wait expires, ask SHALL fail with a typed timeout covering admission and response together, defaulting to 30 seconds with a core TimeLimit override or explicit indefinite wait. Only timeout SHALL give an empty tryAsk.

#### Scenario: @j22.ask @R78 Late answer
- **WHEN** an admitted read reaches its deadline
- **THEN** the late reply expires and another read can still succeed

### Requirement: R79 Shutdown

When closed, a live actor SHALL reject sends, release blocked senders, return one immediate immutable FIFO snapshot even if empty, fail discarded asks and preserve in-flight replies. Drain SHALL seal admission even if its waiter leaves and await cleanup, processing queued work unless stop, failure, cancellation or close intervenes. On explicit cancellation or normal scope exit the runtime SHALL discard queued work and request cooperative interruption.

#### Scenario: @j22.stop @R79 Keep admitted increments
- **WHEN** the operator drains a counter with queued increments
- **THEN** the increments finish, the drain completes and later sends report closed

### Requirement: R80 Termination and observation

When a handler stops, fails or the actor shuts down, the runtime SHALL wake outstanding asks with closed or the original failure cause, run synchronous cleanup once, publish a stable terminal status and allow multiple independent joins. Cancelling a join SHALL leave processing and other waiters intact.

#### Scenario: @j22.stop @R80 Failed counter
- **WHEN** a handler fails with a pending read
- **THEN** the read and both joins observe the same cause and later admission is closed
