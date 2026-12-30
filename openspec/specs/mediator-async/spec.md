# mediator-async Specification

## Purpose
Enclose suspended handlers in the same middleware as immediate handlers and bound their lifetimes.

## Requirements

### Requirement: R73 Suspended and concurrent dispatch

When a handler suspends, dispatch SHALL keep the context and middleware active until completion. Concurrent publish SHALL allow all handlers to overlap, await every result and order failures by registration. Immediate and suspended handlers SHALL compose through the same API on JVM, Scala.js and Scala Native.

#### Scenario: @j2.publish @R73 Complete out of order
- **WHEN** the third subscriber fails before the first and another subscriber waits
- **THEN** the caller waits for the last subscriber and sees positions 1 and 3 in that order

### Requirement: R74 Caller cancellation and cleanup

When the caller interrupts a suspended send or publish, dispatch SHALL interrupt active work, skip pending sequential handlers and preserve cancellation without aggregation. On success, failure, timeout or cancellation, each entered finally hook SHALL run once without replacing the outcome.

#### Scenario: @j2.stop @R74 Stop a publish
- **WHEN** the caller cancels during the second subscriber after an earlier failure
- **THEN** cleanup runs, the third subscriber never starts and no report replaces cancellation

#### Scenario: @j2.stop @R74 Stop overlapping work
- **WHEN** the caller cancels two suspended subscribers
- **THEN** both stop and the enclosing cleanup runs once

### Requirement: R75 Middleware deadline

When a wrapped step remains suspended at its positive TimeLimit, timeout middleware SHALL interrupt it and raise a timeout holding that limit. Earlier replies and errors SHALL pass through unchanged. A handler's own timeout SHALL remain an ordinary failure.

#### Scenario: @j2.stop @R75 Bound a slow send
- **WHEN** a blocked greeting has a 50 ms deadline
- **THEN** it is pending at 49 ms and times out at 50 ms with no reply

#### Scenario: @j2.publish @R75 Local expiry
- **WHEN** the first subscriber reports its own timeout
- **THEN** the second runs and the report includes the original timeout at position 1

### Requirement: R514 Typed async sender registration

When composing a suspended handler, a sender SHALL fix context, request and reply types before execution without lookup.

#### Scenario: @j27.bind @R514 Send a ping through an async sender
- **WHEN** a caller sends `Ping("Hello")` through an async sender whose handler waits and then gives `"Pong: " + text`
- **THEN** the caller gets `"Pong: Hello"` and the handler runs one time

#### Scenario: @j27.bind @R514 A request of the wrong type
- **WHEN** an application sends a request of another type through an async sender
- **THEN** the program does not compile

### Requirement: R515 Async send passes a handler error out unchanged

If a suspended handler aborts, send SHALL pass out its original error unless middleware recovers.

#### Scenario: @j27.exit @R515 Async handler raises
- **WHEN** an async handler raises an application error during a send
- **THEN** send raises the same error and gives no reply

### Requirement: R516 Sequential publish runs every handler and reports every failure

When a sequential publish reaches subscribers without interruption, each subscriber SHALL finish before the next starts and all failures SHALL be reported together in add order.

#### Scenario: @j27.publish @R516 Second of three async handlers raises
- **WHEN** the second of three async handlers raises an error during a sequential publish
- **THEN** each handler starts after the previous one ends, the three handlers run one time each, and publish raises one mediator error that lists the failure at position 2 of 3

#### Scenario: @j27.publish @R516 No async handler raises
- **WHEN** no handler raises an error during a sequential publish
- **THEN** every handler runs one time and publish finishes with no error

### Requirement: R517 Concurrent publish runs every handler at the same time

When a concurrent publish reaches subscribers without interruption, all handlers SHALL be able to overlap and failures SHALL be reported in registration order regardless of completion order.

#### Scenario: @j27.publish @R517 Handlers overlap
- **WHEN** a topic has two handlers that each wait before they end, and a caller publishes concurrently
- **THEN** the second handler starts before the first handler ends, and publish returns after both end

#### Scenario: @j27.publish @R517 Failures in add order
- **WHEN** during a concurrent publish the third handler fails first and the first handler fails later
- **THEN** publish raises one mediator error that lists the failure at position 1 before the failure at position 3

### Requirement: R518 No publish returns before its handlers end

When a publish succeeds, every subscriber SHALL have completed successfully unless middleware explicitly recovered or bypassed the call.

#### Scenario: @j27.publish @R518 Return after the last handler
- **WHEN** a sequential or a concurrent publish returns normally without middleware recovery or bypass
- **THEN** every handler of that publish has ended and no handler of that publish has failed

### Requirement: R519 Caller cancellation stops the call and passes out unchanged

If interrupted, dispatch SHALL stop active work, skip pending sequential handlers and preserve caller cancellation without a reply or aggregate.

#### Scenario: @j27.exit @R519 Cancel a send
- **WHEN** the caller cancels a send while the handler waits
- **THEN** the handler stops, the caller gets no reply and no mediator error, and the call ends as cancelled

#### Scenario: @j27.exit @R519 Cancel a sequential publish
- **WHEN** the caller cancels a sequential publish while the second of three handlers waits
- **THEN** the second handler stops, the third handler does not start, and the publish ends as cancelled with no combined publish error

#### Scenario: @j27.exit @R519 Cancel a concurrent publish
- **WHEN** the caller cancels a concurrent publish while two handlers wait
- **THEN** both handlers stop and the publish ends as cancelled with no combined publish error

### Requirement: R520 A timeout inside a handler is an ordinary failure

If a handler reaches its own deadline, send SHALL preserve its failure and publish SHALL record that slot and continue.

#### Scenario: @j27.exit @R520 One handler times out
- **WHEN** the first of two handlers raises a timeout error from its own time limit during a sequential publish
- **THEN** the second handler runs and publish raises one mediator error that lists the failure at position 1

### Requirement: R521 The timeout middleware ends a slow call

When a wrapped step exceeds its TimeLimit, middleware SHALL interrupt it and return a timeout with the original limit. Earlier replies and errors SHALL pass unchanged.

#### Scenario: @j27.exit @R521 The handler is too slow
- **WHEN** a sender has a 50 ms timeout middleware and its handler waits 1000 ms
- **THEN** the handler stops before it ends, and send raises a mediator timeout error that holds 50 ms

#### Scenario: @j27.exit @R521 The handler ends in time
- **WHEN** a sender has a 1000 ms timeout middleware and its handler waits 10 ms
- **THEN** send gives the handler reply

### Requirement: R522 Async middleware wraps send and publish

When enclosing suspended dispatch, the first attached middleware SHALL be outermost and may transform, short circuit or handle the result.

#### Scenario: @j27.wrap @R522 Two middleware on one async sender
- **WHEN** an application attaches middleware A and then middleware B to an async sender and sends a request
- **THEN** the run order is A, B, handler, B, A

#### Scenario: @j27.wrap @R522 Middleware ends the call
- **WHEN** an async middleware gives a reply without a call to the next step
- **THEN** the handler does not run and the caller gets the middleware reply

### Requirement: R523 The finally hook runs on every outcome

When a step exits by reply, failure, cancellation or timeout, each entered finally hook SHALL run once, end before the caller has the outcome, and preserve that outcome.

#### Scenario: @j27.exit @R523 Finally after a cancellation
- **WHEN** a sender has a finally middleware and the caller cancels the send while the handler waits
- **THEN** the finally hook runs one time and the send ends as cancelled

#### Scenario: @j27.exit @R523 Finally before the caller has the failure
- **WHEN** a send, a publish or a call with a deadline has a finally middleware and fails on a fiber that the caller waits for
- **THEN** the hook ran before the caller has the failure

### Requirement: R524 The context value passes unchanged

When a handler waits, middleware and handlers SHALL still receive the exact context supplied for that call without caching it.

#### Scenario: @j27.bind @R524 Handler reads services from the context
- **WHEN** a caller sends with a context that holds a services record and the async handler reads a field of it after a wait
- **THEN** the handler reads the value from the record that the caller gave

### Requirement: R525 Core senders and topics work as async ones

When adapting an existing sender or topic, the wrapper SHALL preserve existing middleware, replies and errors and run new layers outside the original.

#### Scenario: @j27.wrap @R525 Wrap a core sender
- **WHEN** an application wraps a core sender that has a log middleware and sends through the async value
- **THEN** the core middleware and handler run and the caller gets the core reply

### Requirement: R526 Same async behavior on wasm, js and native

When compiling a consumer, one unconditional public API SHALL support all operations on JVM, Scala.js and Scala Native with nonempty executable tests. MoonBit target names designate the source matrix only.

#### Scenario: @j27.prove @R526 The acceptance suite on each target
- **WHEN** the async contract runs on each Scala target
- **THEN** its public operations, deadlines and results agree and each leg runs tests

#### Scenario: @j27.prove @R526 A four-target package imports public async composition
- **WHEN** the pinned MoonBit harness runs this example and a scratch consumer imports the public sender and before/after/finally middleware
- **THEN** the source expectation is that planning and compilation succeed on wasm, wasm-gc, js and native without a copied mediator or unpublished dependency

#### Scenario: @j27.prove @R526 A four-target package uses each public operation
- **WHEN** the pinned MoonBit harness runs this example and a package without a target condition builds a topic, publishes sequentially and concurrently, and puts the timeout middleware on a sender
- **THEN** the source expectation is that compilation succeeds on wasm, wasm-gc, js and native

### Requirement: R527 Core wrapping uses a typed alternative

When wrapping a topic, both modes SHALL run its sequential publish unchanged until add. First add SHALL retain wrapper middleware and group the entire original publish as slot one before the appended handler. Further adds SHALL preserve the group.

#### Scenario: @j27.wrap @R527 Middleware on a wrapped core topic
- **WHEN** a caller attaches async middleware to a wrapped core topic and publishes sequentially or concurrently
- **THEN** the middleware runs and the original core publish error passes out unchanged

#### Scenario: @j27.wrap @R527 Add after wrapping
- **WHEN** a caller adds an async handler to a wrapped core topic and publishes sequentially or concurrently
- **THEN** both handlers run, and any core publish error is the nested failure at position 1 of the combined error

### Requirement: R528 Event-loop-free embedded async composition

When mapping embedded composition, the binding SHALL distinguish a completed call from pending work. The MoonBit embedded driver and its typed suspension exit are source-only.

#### Scenario: @j27.prove @R528 Embedded send completes
- **WHEN** the pinned MoonBit harness runs this example and an embedded command awaits a public async sender whose handler and middleware do not suspend
- **THEN** the source expectation is that the reply and all middleware complete before the command returns on wasm and wasm-gc

#### Scenario: @j27.prove @R528 Embedded send fails or suspends
- **WHEN** the pinned MoonBit harness runs this example and a handler raises or a middleware suspends under the embedded driver
- **THEN** the source expectation is that the handler error or the driver's typed suspension failure is retained, and suspension is not reported as successful completion

### Requirement: R529 Real asynchronous completion remains enclosed

When a handler suspends, middleware SHALL enclose actual completion. After runs only on reply and finally runs on all exits, including interruption and expiry.

#### Scenario: @j27.exit @R529 JavaScript Promise completes later
- **WHEN** the handler awaits a JavaScript Promise that resolves after dispatch returns control to the runtime
- **THEN** after/finally middleware remains open until resolution and the caller receives the resolved reply

#### Scenario: @j27.exit @R529 Runtime failure, cancellation and timeout
- **WHEN** an async handler fails, is cancelled, or exceeds the existing timeout
- **THEN** its outcome passes through the real middleware with the specified after/finally behavior and no early synchronous dispatch

### Requirement: R530 Timeout and topic operations run on wasm-gc without an event loop

When mapping event-loop-free operations, the binding SHALL preserve nonwaiting handler outcomes and distinguish pending work from success. Embedded WasmGC execution is source-only.

#### Scenario: @j27.prove @R530 Sequential publish on wasm-gc
- **WHEN** the pinned MoonBit harness runs this example and an embedded command on wasm-gc publishes sequentially to a topic of three handlers that do not wait, and the second handler raises an error
- **THEN** the source expectation is that the three handlers run one time each in add order, and publish raises one mediator error that lists the failure at position 2 of 3

#### Scenario: @j27.prove @R530 Concurrent publish on wasm-gc
- **WHEN** the pinned MoonBit harness runs this example and an embedded command on wasm-gc publishes concurrently to a topic of three handlers that do not wait, and the first and the third handler raise an error
- **THEN** the source expectation is that the three handlers run one time each in add order, and publish raises one mediator error that lists the failure at position 1 before the failure at position 3

#### Scenario: @j27.prove @R530 Topic middleware and a wrapped core topic on wasm-gc
- **WHEN** the pinned MoonBit harness runs this example and an embedded command on wasm-gc publishes to a topic that has before, after and finally middleware, and to a wrapped core topic whose handler raises an error
- **THEN** the source expectation is that the middleware runs in attach order around the handlers of each publish, and the core publish error passes out unchanged

#### Scenario: @j27.prove @R530 Timeout middleware on wasm-gc
- **WHEN** the pinned MoonBit harness runs this example and an embedded command on wasm-gc sends through a sender that has a 1 ms timeout middleware, and the handler does not wait
- **THEN** the source expectation is that send gives the handler reply, or passes the handler error out unchanged, and raises no mediator timeout error

#### Scenario: @j27.prove @R530 A handler waits on wasm-gc
- **WHEN** the pinned MoonBit harness runs this example and the first of two handlers waits during a concurrent publish in an embedded command on wasm-gc
- **THEN** the source expectation is that the second handler runs to its end, the run ends with the typed suspension failure, and a later resume of the first handler does not change that result

### Requirement: R531 Timeout and topic operations wait under a driver on wasm-gc

When a scheduler supplies time, the binding SHALL allow overlap, registration-ordered failures and typed expiry under Kyo virtual time. WasmGC host behavior with or without a driver is source-only.

#### Scenario: @j27.prove @R531 Handlers overlap on wasm-gc
- **WHEN** the pinned MoonBit harness runs this example and a topic has two handlers that each wait 10 ms, and a caller publishes concurrently under the virtual-time driver
- **THEN** the source expectation is that the second handler starts before the first handler ends, and publish returns after both end, with the clock at 10 ms

#### Scenario: @j27.prove @R531 Failures in add order on wasm-gc
- **WHEN** the pinned MoonBit harness runs this example and during a concurrent publish under the virtual-time driver the third handler fails at 5 ms and the first handler fails at 10 ms
- **THEN** the source expectation is that publish raises one mediator error that lists the failure at position 1 before the failure at position 3

#### Scenario: @j27.prove @R531 The handler is too slow on wasm-gc
- **WHEN** the pinned MoonBit harness runs this example and a sender has a 50 ms timeout middleware, its handler waits 1,000 ms, and a caller sends under the virtual-time driver
- **THEN** the source expectation is that the handler stops before it ends, send raises a mediator timeout error that holds 50 ms, and the clock shows 50 ms

#### Scenario: @j27.prove @R531 A handler waits with no driver
- **WHEN** the pinned MoonBit harness runs this example and a handler waits for a timer during a concurrent publish in a command of `hosting.run_embedded` on wasm-gc
- **THEN** the source expectation is that the run ends with the typed suspension failure, and the program does not stop
