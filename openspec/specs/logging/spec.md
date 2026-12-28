# logging Specification

## Purpose

Logging gives a library one `Logger` to write structured events to, and gives an
application the pieces to route them: categories, level filters, switches, fan-out and
scoped properties. An event keeps its template, its typed values and its error, so a sink
can format it later. The pinned scenarios of the MoonBit implementation give the same
results in the Scala implementation.

R30 covers the two `j1.record` cases that both implementations run from the shared
conformance kit. The change `port-logging` adds R305 to R326, which port the 22
requirements of the upstream logging specification at the revision pinned in
`openspec/port.yaml`. Each of their scenarios keeps the upstream scenario name after its
tags. A scenario marked "pinned test" or "pinned source" comes from the upstream tests or
source, and one marked "Scala only" states a rule that the Scala port adds. `PORTING.md`
lists the one upstream scenario with no Scala equivalent and the Scala additions.

## Requirements

### Requirement: R30 Preserve event structure

When a caller logs through an explicit or Kyo-provided logger, the logger SHALL check category and level before binding template arguments, preserve JSON types, ordered duplicates and scoped context, and keep missing holes literal. The longest matching dot prefix SHALL win. Changes to live rules SHALL reach existing loggers.

#### Scenario: @j1.record @R30 Preserve event structure

- **WHEN** context Target is linux and the template binds Target to wasm
- **THEN** the message uses wasm and ordered properties retain both values

### Requirement: R305 Bring-your-own logger

The logging module SHALL define one public `Logger` trait with one required operation that receives an event. The level check SHALL enable every level unless the logger overrides it. The check with a category SHALL give the result of the level check unless the logger overrides it. Library code that takes a `Logger` SHALL NOT need to know the backend.

#### Scenario: @j1.log-write @R305 Application logger receives events

- **WHEN** an application type implements only the receive operation and code writes an `Information` event with the template `Disk {Name} is low` and the value `C`
- **THEN** the logger receives one event with that level, that template and the property `Name` equal to the text `C`

#### Scenario: @j1.log-write @R305 Default level check enables all levels

- **WHEN** the application logger does not override the level check and code writes one event at each of the six levels
- **THEN** the logger receives six events in level order

#### Scenario: @j1.log-write @R305 Default category-aware check delegates to enabled

- **WHEN** a logger overrides only the level check to enable `Warning` and higher
- **THEN** the check with the category `morphir.build` is false for `Debug` and true for `Warning`

#### Scenario: @j1.log-write @R305 Library code does not know the backend

- **WHEN** one library function writes `Loaded files` to an application logger and then to the in-memory logger
- **THEN** each logger receives an equal event

### Requirement: R306 Log levels

The logging module SHALL define six levels in this order from the lowest to the highest: `Trace`, `Debug`, `Information`, `Warning`, `Error`, `Critical`. Levels SHALL compare by this order with `<`, `<=`, `>`, `>=` and an `Ordering`.

#### Scenario: @j1.log-write @R306 Level order

- **WHEN** code compares `Debug` with `Warning`, and `Critical` with `Error`
- **THEN** `Debug` is lower than `Warning`, `Critical` is higher than `Error`, and each level is lower than the next one in the list

### Requirement: R307 Level methods

A logger SHALL have one method for each level. Each method SHALL take a message template and positional values and SHALL write one event at its level. Each method SHALL have a form that also takes an error value. The event SHALL hold that error value and the text of the error read at the time of the write.

#### Scenario: @j1.log-write @R307 Warning method writes a warning event

- **WHEN** code calls the warning method with the template `Disk {Name} is low` and the value `C`
- **THEN** the logger receives one `Warning` event with that template and the property `Name` equal to the text `C`

#### Scenario: @j1.log-write @R307 Error method keeps the error value

- **WHEN** code calls the error method with `Load failed`, no values and the error value `LoadFailed("config.toml")`
- **THEN** the event holds that same error value and has no properties

#### Scenario: @j1.log-write @R307 Each level method keeps an error value (pinned source)

- **WHEN** code calls each of the six level methods with an error value
- **THEN** each of the six events holds that error value

#### Scenario: @j1.log-write @R307 Ambient level methods keep an error value (Scala only)

- **WHEN** code calls each of the six level methods of `Log` with an error value and a logger in the Kyo environment
- **THEN** each of the six events holds that error value
- **AND** a write whose error value is `null` gives an event with no error

### Requirement: R308 Level check before event construction

When code calls a level method, the logger SHALL ask whether the level is enabled before it reads the template or the values. If the level is not enabled, the logger SHALL NOT read the template, SHALL NOT read a value, SHALL NOT build an event and SHALL NOT call the receive operation.

#### Scenario: @j1.log-write @R308 Disabled level builds no event

- **WHEN** an application logger enables only `Warning` and higher and code calls the debug method with a template and a value that fail when read
- **THEN** nothing fails and the count of receive calls stays zero

#### Scenario: @j1.log-write @R308 Enabled level builds the event

- **WHEN** the same logger gets a call to the error method
- **THEN** the count of receive calls becomes one

### Requirement: R309 Structured log events

A log event SHALL be an immutable value that holds the level, an optional category, the template text, the template properties in hole order, the context properties in scope order, and an optional error. Each property value SHALL keep its JSON type. A change that a caller makes to a source value after the write SHALL NOT change the event.

#### Scenario: @j1.log-write @R309 Event keeps a number as a number

- **WHEN** code writes `Loaded {Count} files` with the number 3
- **THEN** the property `Count` is the JSON number `3`, and the text `3` gives the JSON string `"3"`

#### Scenario: @j1.log-write @R309 Event keeps a nested value

- **WHEN** code writes `Saved {Order}` with an object that holds `id` 1 and `total` 9.5
- **THEN** the property `Order` is the JSON object `{"id":1,"total":9.5}`

#### Scenario: @j1.log-write @R309 A change to the read properties does not change the event

- **WHEN** a reader makes a shorter copy of the properties that it read from a kept event
- **THEN** the next read gives the original properties and the original message

#### Scenario: @j1.log-write @R309 A change to an argument does not change the event

- **WHEN** code writes `Saved {Items}` with the list `[1, 2]` and then adds 3 to that list
- **THEN** the message of the kept event is `Saved [1,2]`

#### Scenario: @j1.log-write @R309 A change to read context does not change the event

- **WHEN** a reader makes shorter copies of the context and of all properties that it read from a kept event
- **THEN** the next read gives the original context values

#### Scenario: @j1.log-write @R309 Nested value read from an event (pinned test)

- **WHEN** code writes `Saved {Order}` with an object whose `items` are 1 and 2, reads the property `Order` and reads the event again
- **THEN** each read gives the JSON `{"items":[1,2]}`

### Requirement: R310 Message template binding

The logging module SHALL bind the positional values to the named holes of a template in order. A hole is a name of ASCII letters, digits and `_` in braces. A doubled brace SHALL be one literal brace and not a hole. The template properties SHALL be in hole order. A name that occurs again SHALL keep each value as a property and SHALL show its first value in the message.

#### Scenario: @j1.log-write @R310 Two holes bind in order

- **WHEN** code writes `Loaded {Count} files from {Path}` with 3 and `src`
- **THEN** the properties are `Count` equal to 3 and then `Path` equal to `src`

#### Scenario: @j1.log-write @R310 Escaped braces are not holes

- **WHEN** code writes `Use {{Name}} for {Value}` with 7
- **THEN** the event has one property `Value` equal to 7 and the message `Use {Name} for 7`

#### Scenario: @j1.log-write @R310 Repeated name (pinned test)

- **WHEN** code writes `{Name} and {Name}` with `a` and `b`
- **THEN** the properties are `Name` equal to `a` and `Name` equal to `b`, and the message is `a and a`

### Requirement: R311 Template mismatches do not fail

A template that does not match its values SHALL NOT fail and SHALL NOT drop the event. A hole with no value SHALL stay as its literal text and SHALL give no property. A value with no hole SHALL give no property. A malformed hole, such as an unclosed brace or an empty name, SHALL be literal text.

#### Scenario: @j1.log-write @R311 Missing argument

- **WHEN** code writes `From {Path} to {Target}` with only `a`
- **THEN** the event has one property `Path` equal to `a` and the message `From a to {Target}`

#### Scenario: @j1.log-write @R311 Extra argument

- **WHEN** code writes `Done {Count}` with 1 and 2
- **THEN** the event has one property `Count` equal to 1 and the message `Done 1`

#### Scenario: @j1.log-write @R311 Unclosed brace

- **WHEN** code writes `Value {Name` with 5
- **THEN** the event has no properties and the message `Value {Name`

#### Scenario: @j1.log-write @R311 Hole names (pinned source)

- **WHEN** code writes `Value {é} {a-b} {}` with 5, and `Value {n_1} {N2}` with 5 and 6
- **THEN** the first event has no properties and its message is the template, and the second has the message `Value 5 6`

### Requirement: R312 Message rendering

The logging module SHALL render the message of an event by putting each bound value in the place of its hole. A JSON string SHALL render as its text with no quotes. Each other JSON value SHALL render as its compact JSON text.

#### Scenario: @j1.log-write @R312 String and number values

- **WHEN** an event has the template `Loaded {Count} files from {Path}`, `Count` equal to 3 and `Path` equal to `src`
- **THEN** the message is `Loaded 3 files from src`

#### Scenario: @j1.log-write @R312 Object value

- **WHEN** an event has the template `Saved {Order}` and `Order` is the object with `id` equal to 1
- **THEN** the message is `Saved {"id":1}`

#### Scenario: @j1.log-write @R312 Each JSON type (pinned test)

- **WHEN** code writes `{A} {B} {C} {D} {E}` with the text `text`, `true`, null, the list `[1, 2]` and 1.5
- **THEN** the message is `text true null [1,2] 1.5`

### Requirement: R313 Text line rendering

The logging module SHALL render an event as a text line: the level code in brackets, then the category and a colon if the event has a category, then the message. The codes SHALL be `TRC`, `DBG`, `INF`, `WRN`, `ERR` and `CRT`. If the event has an error, a second line SHALL give the error text after `error:`. The line SHALL NOT hold a control character from the event other than the line breaks it adds.

#### Scenario: @j1.log-write @R313 Line with a category

- **WHEN** an `Information` event has the category `morphir.build` and the message `Loaded 3 files from src`
- **THEN** the line is `[INF] morphir.build: Loaded 3 files from src`

#### Scenario: @j1.log-write @R313 Line without a category

- **WHEN** a `Warning` event has no category and the message `Disk C is low`
- **THEN** the line is `[WRN] Disk C is low`

#### Scenario: @j1.log-write @R313 Line with an error

- **WHEN** an `Error` event has the message `Load failed` and an error with the text `NotFound`
- **THEN** the text is `[ERR] Load failed`, a line break, two spaces and `error: NotFound`

#### Scenario: @j1.log-write @R313 Level codes (pinned test)

- **WHEN** code renders one event with the message `x` at each level
- **THEN** the lines are `[TRC] x`, `[DBG] x`, `[INF] x`, `[WRN] x`, `[ERR] x` and `[CRT] x`

#### Scenario: @j1.log-write @R313 Error text from the error type (pinned test)

- **WHEN** an event holds an error whose text is `TokenRejected(token=<redacted>)` and whose token is `s3cr3t`
- **THEN** the second line is `  error: TokenRejected(token=<redacted>)` and the text does not hold `s3cr3t`

#### Scenario: @j1.log-write @R313 Control characters in a line (Scala only)

- **WHEN** an event with the category `app` has a message that holds an escape character, a carriage return and a line feed
- **THEN** the line shows the first two as `\u001b` and `\u000d`, and puts two spaces after the line feed

### Requirement: R314 Null logger

The logging module SHALL give a logger that enables no level and drops each event.

#### Scenario: @j1.log-route @R314 Null logger drops events

- **WHEN** code writes a `Critical` event to the null logger
- **THEN** nothing fails, the logger enables none of the six levels, and no other logger receives the event

### Requirement: R315 In-memory logger

The logging module SHALL give an in-memory logger that keeps each event it receives in the order of receipt and lets a test read the kept events.

#### Scenario: @j1.log-route @R315 Events kept in order

- **WHEN** code writes an `Information` event and then a `Warning` event to the in-memory logger
- **THEN** the logger holds two events with the `Information` event first

### Requirement: R316 Minimum level filter

The logging module SHALL give a wrapper with a minimum level. The wrapper SHALL enable a level only when the level is the minimum or higher and the wrapped logger enables it. The wrapper SHALL give the wrapped logger only the events of an enabled level, also when an event comes through the receive operation.

#### Scenario: @j1.log-route @R316 Lower levels are dropped

- **WHEN** an in-memory logger has the minimum level `Warning` and code writes one event at each level
- **THEN** the in-memory logger holds three events, at `Warning`, `Error` and `Critical`

#### Scenario: @j1.log-route @R316 Wrapped logger can disable more

- **WHEN** an application logger that enables only `Error` and higher has the minimum level `Debug` and code writes a `Warning` event
- **THEN** the application logger receives no event

#### Scenario: @j1.log-route @R316 Direct receive (pinned test)

- **WHEN** code gives a `Debug` event to the receive operation of a logger with the minimum level `Warning`, alone, inside a category wrapper and inside a fan-out
- **THEN** the in-memory logger holds no event

### Requirement: R317 Fan-out logger

The logging module SHALL give a logger that sends each event to a list of loggers in list order. The fan-out SHALL enable a level when one logger in the list enables it, and SHALL give each event only to the loggers that enable its level and category. A later change to the given list SHALL NOT change the fan-out.

#### Scenario: @j1.log-route @R317 Two loggers receive one event

- **WHEN** a fan-out holds two in-memory loggers and code writes one `Information` event
- **THEN** each in-memory logger holds that one event

#### Scenario: @j1.log-route @R317 Each logger keeps its own level

- **WHEN** a fan-out holds an in-memory logger and a second one with the minimum level `Error`, and code writes a `Warning` event
- **THEN** the fan-out enables `Warning`, the first logger holds the event and the second logger holds no event

#### Scenario: @j1.log-route @R317 Later change to the given loggers (pinned test)

- **WHEN** code makes a fan-out from an array of one in-memory logger, replaces the array element and then writes an `Information` event
- **THEN** the in-memory logger holds the event

#### Scenario: @j1.log-route @R317 Category rules for each logger (pinned test)

- **WHEN** a fan-out holds a console logger with the default `Warning` and a second logger with the default `Information` and `Debug` for `morphir.build`, and a `morphir.build` wrapper writes a `Debug` event and an `Error` event
- **THEN** the console logger holds the `Error` event and the second logger holds both events

### Requirement: R318 Category wrapper

The logging module SHALL give a wrapper with a category name. The wrapper SHALL ask the inner logger with its category before the template is read. The wrapper SHALL set its category on an event that has none and SHALL keep a category that a wrapper at the call site set. It SHALL NOT change the other fields of the event. A filter that wraps a category wrapper directly SHALL use that category.

#### Scenario: @j1.log-route @R318 Category is set

- **WHEN** an in-memory logger has the category `morphir.build` and code writes `Loaded {Count} files` with 3 at `Information`
- **THEN** the kept event has the category `morphir.build` and the same level, template and properties

#### Scenario: @j1.log-route @R318 Innermost category wins in nested wrappers

- **WHEN** an in-memory logger is wrapped with the category `morphir` and then again with `morphir.build`, and code writes through the outer wrapper at the call site
- **THEN** the kept event has the category `morphir.build`

#### Scenario: @j1.log-route @R318 Disabled category builds no event

- **WHEN** a counting logger is wrapped with rules that allow `Information` by default and `Error` for `morphir.http`, then with the category `morphir.http`, and code calls the warning method with a template that fails when read
- **THEN** nothing fails, and the counting logger gets no level check and no event

#### Scenario: @j1.log-route @R318 Level check in nested wrappers (pinned source)

- **WHEN** rules allow `Warning` by default and `Debug` for `morphir.build`, and code writes a `Debug` event through `morphir` then `morphir.build`, and another through `morphir.build` then `morphir`
- **THEN** the logger keeps only the first event, with the category `morphir.build`

#### Scenario: @j1.log-route @R318 Inner check before forwarding (pinned source)

- **WHEN** code gives a `Debug` event to the receive operation of a category wrapper around a logger that enables `Warning` and higher
- **THEN** the inner logger receives no event

#### Scenario: @j1.log-route @R318 Filter outside a category wrapper (Scala only)

- **WHEN** rules reject every level by default and allow `Debug` for `app.db`, and the filter is outside a wrapper with the category `app.db`
- **THEN** a `Debug` event passes, and a `Critical` event through a wrapper with the category `app.web` does not

### Requirement: R319 Logging never fails the caller

No write operation and no receive operation of the logging module SHALL have a typed failure. The effect of each SHALL be `Sync` alone, or `Sync` with the logger of the environment.

#### Scenario: @j1.log-write @R319 Write has no error path

- **WHEN** test code gives the write operation, each level method and the receive operation the type `Unit < Sync`
- **THEN** the code compiles and each call returns

### Requirement: R320 Same behavior on all targets

The logging module SHALL have one source tree for JVM, Scala.js and Scala Native, and SHALL do no input or output in its core types. Its tests SHALL run on each target. The text of a number SHALL have one layout on each target and SHALL read back as the same number.

#### Scenario: @j1.log-parity @R320 Suite runs on each target

- **WHEN** the logging tests run on JVM, Scala.js and Scala Native
- **THEN** each target runs the same count of tests, more than zero, and all of them pass, and `PORTING.md` names the runs

#### Scenario: @j1.log-parity @R320 Number text on each target (Scala only)

- **WHEN** code writes the decimal numbers 3.0, 1.5, 0.001, 1.0E21, 1.0E-7 and -2.5E8
- **THEN** the message holds `3.0 1.5 0.001 1.0E21 1.0E-7 -2.5E8` on each target

### Requirement: R321 Immutable message segments for formatters

An event SHALL give its message as ordered segments of literal text and bound values. The joined text of the segments SHALL be the message. A bound segment SHALL keep the JSON type of its property. The segments SHALL be immutable. The rules for mismatches and repeated names SHALL stay as R310 and R311 state them.

#### Scenario: @j1.log-write @R321 Renderers distinguish text and values

- **WHEN** an event has the template `Loaded {Count} files from {Path}` with 3 and `src`
- **THEN** the segments are the text `Loaded `, the value `Count`, the text ` files from ` and the value `Path`, and their joined text is the message

#### Scenario: @j1.log-write @R321 Existing template behavior is preserved

- **WHEN** events have escaped braces, missing values, malformed holes or repeated names
- **THEN** the joined segment text is the expected message for each of the 21 pinned templates

#### Scenario: @j1.log-write @R321 A renderer cannot mutate a kept event

- **WHEN** a reader makes a shorter copy of the segments that it read from an event
- **THEN** the next read gives the original segments and the original message

### Requirement: R322 Level filter without unemit-able event levels

The logging module SHALL define a `LevelFilter` with the cases `AtLeast(level)` and `Off`. `Level` SHALL keep only the six levels that an event can have. `AtLeast(minimum)` SHALL accept a level only when the level is the minimum or higher. `Off` SHALL reject every level.

#### Scenario: @j1.log-route @R322 Off rejects every level including Critical

- **WHEN** code asks `Off` about each of the six levels
- **THEN** each level is rejected

#### Scenario: @j1.log-route @R322 AtLeast matches level order

- **WHEN** code asks `AtLeast(Warning)` about `Information`, `Warning` and `Error`
- **THEN** `Information` is rejected, and `Warning` and `Error` are accepted

#### Scenario: @j1.log-route @R322 Filter text and default (pinned test)

- **WHEN** code renders `AtLeast(Warning)` and `Off` and reads the default filter
- **THEN** the texts are `Warning` and `Off`, and the default is `AtLeast(Information)`

### Requirement: R323 Category prefix rules

The logging module SHALL parse a category prefix into a `CategoryPrefix` or a `FilterError` that holds the input and names the broken rule. `FilterRules` SHALL hold a default filter and prefix rules, and SHALL resolve a category by its longest matching prefix, or by the default when the category is absent or matches none. A prefix SHALL match only the same text or a text that continues after a dot.

#### Scenario: @j1.log-route @R323 Longest dot-segment prefix wins

- **WHEN** rules have the default `Warning`, `morphir` at `Information` and `morphir.build` at `Debug`
- **THEN** `morphir.build.ir` resolves to `Debug`, `morphir.cli` to `Information`, `morphir2` to `Warning`, and no category to `Warning`

#### Scenario: @j1.log-route @R323 Invalid prefix is rejected at parse time

- **WHEN** code parses the empty text, `.morphir`, `morphir.`, `morphir..build`, 257 characters, or a prefix with a space, a line feed or U+007F
- **THEN** each parse fails with the input and the rule `Empty`, `LeadingDot`, `TrailingDot`, `EmptySegment`, `TooLong` or `InvalidCharacter` with the character

#### Scenario: @j1.log-route @R323 Filter combinator enforces rules on enabled_for and log

- **WHEN** a counting logger is wrapped with rules that allow `Information` by default, `Debug` for `morphir.build` and nothing for `noisy`
- **THEN** a `morphir.build.ir` wrapper passes a `Debug` event, a `noisy.worker` wrapper drops a `Critical` event before its template is read, and a write with no category passes `Information` and drops `Debug`

#### Scenario: @j1.log-route @R323 First broken rule (pinned source)

- **WHEN** code parses `a b..c`, `a..b c`, `.a b`, 200 characters outside the Basic Multilingual Plane, and 257 of them
- **THEN** the rules are `InvalidCharacter` for the space, `EmptySegment`, `LeadingDot`, `InvalidCharacter` for the first character, and `TooLong`

#### Scenario: @j1.log-route @R323 Message for each rule (pinned source)

- **WHEN** code reads the message of the error for `.morphir`
- **THEN** it is `Invalid category prefix ".morphir": prefix must not start with '.'`, and each of the six rules has the pinned text with the input and the character quoted and escaped

#### Scenario: @j1.log-route @R323 Equal rules and replacement (pinned test)

- **WHEN** code adds the same two prefix rules in two orders, and then replaces one rule in a copy
- **THEN** the two rule sets are equal, the copy resolves with the new rule and the original resolves with the old rule

### Requirement: R324 Dynamic level and filter switches

The logging module SHALL give a `LevelSwitch` that holds a `LevelFilter` and a `FilterSwitch` that holds `FilterRules`, each with a read and an update that cannot fail. A logger made from a switch SHALL read the switch at each level check and each event, so a change reaches loggers that code made earlier.

#### Scenario: @j1.log-route @R324 LevelSwitch raises and lowers verbosity live

- **WHEN** a logger reads a level switch that starts at `AtLeast(Warning)`, and code writes `Debug`, sets `AtLeast(Debug)`, writes `Debug`, sets `Off` and writes `Critical`
- **THEN** the logger receives only the second `Debug` event

#### Scenario: @j1.log-route @R324 FilterSwitch swaps category rules for existing derived loggers

- **WHEN** a root logger reads a filter switch at `Warning`, code makes a `morphir.build` logger from it one time, and the switch then allows `Trace` for `morphir.build` and nothing for `morphir.http`
- **THEN** later `Trace` calls on that logger are enabled and delivered, and a `Critical` call on a `morphir.http` logger is not

#### Scenario: @j1.log-route @R324 Switch defaults (pinned test)

- **WHEN** code makes a level switch and a filter switch with no start value
- **THEN** the level switch holds `AtLeast(Information)` and the filter switch holds the default rules

### Requirement: R325 Explicit context enrichment

A logger SHALL give wrappers that add one or more context properties to each event they pass on, and a scoped helper that runs a body with such a wrapper. Nested wrappers SHALL keep the order from the outer scope to the inner scope. A value SHALL be encoded when the wrapper is made. A wrapper SHALL pass both level checks on to its inner logger with no change.

#### Scenario: @j1.log-route @R325 Nested enrichment preserves outer-to-inner order

- **WHEN** a logger has the property `Tenant` equal to `acme` and then the properties `RequestId` equal to `req-42` and `Step` equal to 1, and code writes `Loaded {Count} files` with 3
- **THEN** the context is `Tenant`, `RequestId`, `Step` in that order and the template properties hold only `Count`

#### Scenario: @j1.log-route @R325 Mutating caller inputs does not affect the enricher

- **WHEN** code gives the mutable list `[1, 2]` as the property `Ids`, adds 3 to the list and then writes an event
- **THEN** the context of the event holds `[1,2]`

#### Scenario: @j1.log-route @R325 Lexical scoped helper runs with enriched logger

- **WHEN** code runs a body that writes `Handled` and returns 42 with the scoped property `RequestId` equal to `req-9`, and then writes `Outside` on the first logger
- **THEN** the result is 42, the first event has the context `RequestId`, and the second event has no context

#### Scenario: @j1.log-route @R325 Level checks pass through enrichment (pinned test)

- **WHEN** rules allow `Warning` by default and `Debug` for `morphir.build`, and code writes a `Debug` event through an enriched logger with the category `morphir.http` and another with the category `morphir.build`
- **THEN** the backend gets no level check and no event for the first, and one event for the second

#### Scenario: @j1.log-route @R325 Write asks the level check (pinned test)

- **WHEN** a backend enables `Information` through the level check and nothing through the check with a category, and code writes an `Information` event through an enriched logger
- **THEN** the backend receives the event with its context

#### Scenario: @j1.log-route @R325 Context from two wrappers and a scope (pinned test)

- **WHEN** a logger has the property `Tenant`, then the property `RequestId`, a scope adds `Target` equal to `linux`, and the body writes `Building {Target}` with `wasm`
- **THEN** the message is `Building wasm`, the context is `Tenant`, `RequestId`, `Target` in that order, and the one template property is `Target` equal to `wasm`

### Requirement: R326 Template isolation from context

Context properties SHALL stay apart from template properties in the message and in the segments. A context property SHALL NOT replace the value of a hole and SHALL NOT fill a hole that has no value. The list of all properties SHALL give the context properties from the outer scope to the inner scope and then the template properties in hole order.

#### Scenario: @j1.log-write @R326 Context property with same name does not alter rendered message

- **WHEN** a logger with the context property `Target` equal to `linux` writes `Building {Target}` with `wasm`
- **THEN** the message is `Building wasm`, the segment binds `Target` to `wasm`, the context holds `linux`, and all properties hold `linux` and then `wasm`

#### Scenario: @j1.log-write @R326 Context property does not fill an unbound template hole

- **WHEN** the same logger writes `Building {Target}` with no values
- **THEN** the message stays `Building {Target}`, the event has no template properties, and the context holds `linux`
