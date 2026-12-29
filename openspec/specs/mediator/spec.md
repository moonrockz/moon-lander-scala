# mediator Specification

## Purpose
Route commands and notifications in one process while keeping application errors and context intact.

## Requirements

### Requirement: R69 Typed send

When a caller sends a request through conforming middleware, the sender SHALL call its one statically bound handler once with the original context and return its reply or propagate its error unchanged unless middleware intervenes. Construction SHALL require a handler and fix context, request and reply types without a registry.

#### Scenario: @j2.send @R69 Ask for a greeting
- **WHEN** the caller sends Greet("Ada") with an English greeting service
- **THEN** only the chosen handler runs and the caller receives "Hello Ada"

#### Scenario: @j2.send @R69 Unsupported request
- **WHEN** the caller sends a notification to the greeting sender
- **THEN** the call fails to compile

### Requirement: R70 Ordered middleware

When middleware wraps a send or an entire publish, the first attached step SHALL be outermost. Each step SHALL receive the same context and may change the input or reply, short-circuit or handle failure. A custom step SHALL invoke and evaluate its continuation at most once inline without escape or replay. After hooks SHALL run only on success. Logging middleware SHALL record dispatch and outcome without message values or causes.

#### Scenario: @j2.wrap @R70 Trace a request
- **WHEN** A surrounds B and B transforms the greeting
- **THEN** A enters before B and receives the transformed reply after B exits

#### Scenario: @j2.wrap @R70 Serve a cached reply
- **WHEN** middleware answers directly
- **THEN** the handler and inner steps do not run

### Requirement: R71 Nonempty ordered fan-out

When a caller publishes sequentially through conforming middleware to a topic built from at least one handler, the topic SHALL run each handler once to completion in add order with the supplied context and event, continuing after handler failures. The pipeline SHALL receive either unit or a single aggregate at the end. Adding handlers or middleware SHALL preserve earlier values.

#### Scenario: @j2.publish @R71 Recover once
- **WHEN** subscriber two of three fails
- **THEN** subscriber three still runs and outer middleware can handle one report and return success

### Requirement: R72 Derived immutable failures

When failures occur, the report SHALL preserve the handler count, original causes and one-based positions in registration order with immutable, bounds-safe access. Its text SHALL show only counts and positions. Construction SHALL derive reports from outcome slots, yielding no report on empty or all-success input. Rejections SHALL retain the supplied reason.

#### Scenario: @j2.publish @R72 Sensitive errors
- **WHEN** subscribers one and three fail with sensitive details
- **THEN** their causes remain available separately and the report text identifies two of three and positions 1 and 3 without sensitive values

### Requirement: R500 Typed sender registration

When composing a sender, the application SHALL bind exactly one handler with fixed context, request and reply types through a typed function or contextual handler.

#### Scenario: @j27.bind @R500 Build a sender from a handler
- **WHEN** an application builds a sender from a handler that takes a `Ping` request and gives a `String` reply
- **THEN** the sender accepts only `Ping` requests and gives only `String` replies, and a request of another type does not compile

#### Scenario: @j27.bind @R500 No sender without a handler
- **WHEN** an application does not build a sender for a request type
- **THEN** no value exists that can send that request type, and the gap is a compile error, not a runtime error

### Requirement: R501 Send gives the one handler reply

When a request reaches the bound handler, a sender SHALL invoke only its own handler once with that context and request and return its reply.

#### Scenario: @j27.bind @R501 Send a ping
- **WHEN** a caller sends `Ping("Hello")` through a sender whose handler gives `"Pong: " + text`
- **THEN** the caller gets `"Pong: Hello"` and the handler runs one time

#### Scenario: @j27.bind @R501 Two senders stay separate
- **WHEN** an application builds two senders from two handlers for two request types and sends through the first
- **THEN** only the first handler runs

### Requirement: R502 Handler errors pass through send

If a handler aborts, send SHALL propagate the identical error unless middleware recovers.

#### Scenario: @j27.bind @R502 Handler raises
- **WHEN** a handler raises an application error during a send
- **THEN** send raises the same error and gives no reply

### Requirement: R503 Publish calls each handler in order

When a publish reaches the subscribers without interruption, a nonempty topic SHALL invoke each subscriber once in add order with the supplied context and event and return Unit on success.

#### Scenario: @j27.publish @R503 Publish to three handlers
- **WHEN** an application adds two handlers to a topic that starts with one handler and publishes an event
- **THEN** the three handlers run one time each, in add order

#### Scenario: @j27.publish @R503 Publish does not give a reply
- **WHEN** a caller publishes an event
- **THEN** publish gives no reply value from any handler

### Requirement: R504 Middleware wraps send and publish

When wrapping a call, middleware SHALL be able to surround the next step, bypass it or transform input or reply without selecting another handler.

#### Scenario: @j27.wrap @R504 Log middleware around a send
- **WHEN** a caller sends through a sender with a log middleware that records before and after the next step
- **THEN** the record shows the before entry, the handler runs, and the record shows the after entry

#### Scenario: @j27.wrap @R504 Middleware ends the call
- **WHEN** a middleware gives a reply without a call to the next step
- **THEN** the handler does not run and the caller gets the middleware reply

#### Scenario: @j27.wrap @R504 Middleware changes the reply
- **WHEN** a middleware takes the handler reply and gives a changed reply
- **THEN** the caller gets the changed reply

### Requirement: R505 Middleware order is fixed

When multiple layers are attached, dispatch SHALL enter them in attachment order and unwind in reverse.

#### Scenario: @j27.wrap @R505 Two middleware on one sender
- **WHEN** an application attaches middleware A and then middleware B to a sender and sends a request
- **THEN** A runs before B on the way in, the handler runs, and B runs before A on the way out

### Requirement: R506 The context value passes unchanged

When dispatching, the mediator SHALL pass the original context to each step without saving it for subsequent calls.

#### Scenario: @j27.bind @R506 Handler reads the services from the context
- **WHEN** a caller sends with a context that holds a services record and the handler reads a field of that record
- **THEN** the handler reads the value from the record the caller gave

### Requirement: R507 Same behavior on all targets

When verifying the binding, the same public contract SHALL execute nonzero tests on JVM, Scala.js and Scala Native without platform branches in mediator code.

#### Scenario: @j27.prove @R507 The ping example on each target
- **WHEN** the Scala consumer suite runs on JVM, Scala.js and Scala Native
- **THEN** send, publish and middleware return the same results and each leg runs tests

### Requirement: R508 No runtime handler lookup

When dispatching, the mediator SHALL call the bound function directly without name lookup, runtime type search, proxies or scanning.

#### Scenario: @j27.bind @R508 No registry in the public API
- **WHEN** a user reads the public interface of the mediator package
- **THEN** no function registers a handler under a text key and no function sends a request by text key or by untyped value

### Requirement: R509 A publish runs every handler and reports every failure

If handlers fail and the caller does not interrupt delivery, publish SHALL finish the remaining deliveries and report the total and every original error in one-based registration order.

#### Scenario: @j27.publish @R509 Second of three handlers raises
- **WHEN** the second of three handlers raises an error during a publish
- **THEN** the three handlers run one time each, in add order, and publish raises one mediator error that lists one failure at position 2 of 3 handlers and holds the error that the second handler raised

#### Scenario: @j27.publish @R509 Two handlers raise
- **WHEN** the second and the third of three handlers raise an error during a publish
- **THEN** the three handlers run one time each, and publish raises one mediator error that lists the failures at positions 2 and 3, in that order, each with the error that its handler raised

#### Scenario: @j27.publish @R509 No handler raises
- **WHEN** no handler raises an error during a publish
- **THEN** every handler runs one time and publish finishes with no error

### Requirement: R510 The publish failure text holds no event values

When displaying a publish failure, the text SHALL contain only counts and positions and no event or cause text.

#### Scenario: @j27.publish @R510 Event and handler error hold a secret
- **WHEN** a handler raises an error whose text holds a secret value, during a publish of an event that holds another secret value
- **THEN** the text of the combined publish error holds the failure count and the handler position, and holds neither secret value

### Requirement: R511 Topic middleware gets the combined publish error

When subscribers fail, topic middleware SHALL see one aggregate and may recover to success.

#### Scenario: @j27.publish @R511 Middleware catches the combined error
- **WHEN** a topic middleware calls the next step, the second of two handlers raises an error, and the middleware catches the error that the next step raises
- **THEN** the middleware gets one combined publish error that lists the failure at position 2, both handlers have run, and publish finishes with no error

### Requirement: R512 Mediator errors are valid by construction

When constructing matchable errors, the API SHALL hide raw constructors and accept a public reason, validated TimeLimit or report derived from ordered slots. Empty or all-success slots SHALL give no aggregate.

#### Scenario: @j27.publish @R512 Construct a rejection or a timeout
- **WHEN** a caller uses the rejection constructor or gives a valid TimeLimit to the timeout constructor
- **THEN** the error holds the given reason or limit and its message holds no request values

#### Scenario: @j27.publish @R512 Derive a publish error
- **WHEN** an adapter gives one optional error per handler in add order to the derived publish constructor
- **THEN** no failures gives no error, and failed slots give a publish error with a positive handler count and one read-only failure per failed slot, with positions from 1 through the handler count in add order

### Requirement: R513 Publish failure reports cannot change

When inspecting a report, the caller SHALL have immutable failures, count, safe zero-based lookup and independent copies. No external caller may manufacture failure positions.

#### Scenario: @j27.publish @R513 A caller changes arrays
- **WHEN** an adapter changes its input or output array after taking a snapshot
- **THEN** the original count, positions, causes and message stay unchanged

#### Scenario: @j27.publish @R513 An index is outside the report
- **WHEN** a caller asks for a failure at a negative index or at the collection length
- **THEN** optional access gives None

### Requirement: R532 Contextual handler selection

When using contextual binding, the compiler SHALL require one unambiguous Handler for the full signature. Direct function composition SHALL remain available.

#### Scenario: @j27.bind @R532 A contextual binding is missing or ambiguous
- **WHEN** zero or two equally specific handlers are available
- **THEN** compilation fails before dispatch
