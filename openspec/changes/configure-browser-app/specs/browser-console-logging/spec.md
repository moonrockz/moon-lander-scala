# Spec Delta

## Purpose

Let a Scala.js application write readable, escaped text and independently inspectable data to DevTools, either immediately or as part of a bounded logging session. This capability targets browser JavaScript. MoonBit's WasmGC import ABI is outside the Scala target matrix.

## ADDED Requirements

### Requirement: R59 Provide an opt-in direct console logger

When an application selects the browser logger, it SHALL emit enabled events synchronously without a session, Node dependency or asynchronous driver. It SHALL honor category rules, prefer a supplied live filter over static rules, default to Information and capture the supplied or browser UTC clock once for each emitted event.

#### Scenario: @j1.console @R59 No driver required

- **WHEN** a synchronous page callback logs an informational message
- **THEN** the console receives it before callback return with the captured time

#### Scenario: @j1.console @R59 Filter changes

- **WHEN** a category switch disables Debug and then enables it for the same category
- **THEN** only the second call evaluates the deferred message, reads the clock and reaches the console

### Requirement: R60 Route escaped text by level

When an enabled event reaches either console path, it SHALL call the matching console method with plain text containing UTC time, level code, optional category, rendered message and optional error. The text SHALL escape control characters, omit ANSI effects and carry no trailing line terminator.

#### Scenario: @j1.console @R60 Six levels

- **WHEN** all levels are enabled and Trace, Debug, Information, Warning, Error and Critical are logged in order
- **THEN** the methods are debug, debug, info, warn, error and error in order
- **AND** the codes are TRC, DBG, INF, WRN, ERR and CRT respectively

#### Scenario: @j1.console @R60 Control text and Unicode

- **WHEN** category, template, property and error include ESC, carriage return, NUL and non-ASCII text
- **THEN** the line retains printable Unicode and displays escaped controls without executable terminal sequences

### Requirement: R61 Preserve inspectable structured metadata

When emitting template properties or explicitly enabled context, the adapter SHALL pass a plain JavaScript object as a second argument, preserving JSON value kinds. It SHALL omit context by default and pass only text if no properties remain. Repeated keys SHALL retain all occurrences in order alongside the last value without overwriting user fields.

#### Scenario: @j1.console @R61 Argument count and types

- **WHEN** the app logs Ready, then a template with a numeric count, string path, boolean, null, array and nested object
- **THEN** the first call has one argument and the second has two, with typed fields directly inspectable on the second argument
- **AND** non-finite numeric inputs supported by the logger become null

#### Scenario: @j1.console @R61 Colliding fields

- **WHEN** enabled outer context, inner context and template bind Count to 1, 2 and 3 and a user field is named duplicateProperties
- **THEN** the metadata exposes 3 under properties.Count and [1, 2, 3] under duplicateProperties.Count
- **AND** the user field remains under properties.duplicateProperties

### Requirement: R62 Honor bounded session delivery

When configured as a destination, browser logging SHALL use the session's captured timestamps, ordered admission, per-record and queue limits, drain barriers and close reporting. Admission SHALL charge the complete UTF-8 payload including any structured metadata.

#### Scenario: @j1.console @R62 Drain and close

- **WHEN** a real page admits two events, drains and closes
- **THEN** the console observes them once in order with the same text and metadata rules as direct logging
- **AND** the report records two confirmed writes and no failures

#### Scenario: @j1.recover @R62 Metadata and delivery failures

- **WHEN** text fits the configured record budget but its full payload exceeds it
- **THEN** the event is counted as oversized without a console call
- **AND** a failing sink on a separately admitted event is reported without losing the healthy sink's delivery

#### Scenario: @j1.page @R62 Test the real console

- **WHEN** the browser gate exercises the page in each engine required by R58
- **THEN** it checks method, text, argument count, value kinds, direct timing and session results against actual calls and DevTools observations
