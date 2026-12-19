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
