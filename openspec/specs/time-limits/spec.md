# time-limits Specification

## Purpose

Time limits give the framework one checked type for a positive, bounded amount
of time, such as a request timeout or a shutdown timeout, with constructors for
code and a text form for configuration. The type has the same meaning in the
MoonBit and Scala implementations.

R3 to R5 are the `j0.time-limit` examples that both implementations run from
the shared conformance kit. R300 to R304 port the five requirements of the
upstream time-limits specification at the revision pinned in
`openspec/port.yaml`. Each of their scenarios keeps the upstream scenario name
after its tags. A scenario marked "pinned test" or "pinned source" comes from
the upstream tests or source, and one marked "Scala only" has no upstream
counterpart.

## Requirements

### Requirement: R3 Compound time limits

When parsing a valid compound time limit, the parser SHALL preserve the
whole millisecond count and render it with descending short units, omitting
zero parts and spaces.

#### Scenario: Fractional seconds in a compound limit

- **WHEN** a user enters `1m 30.5s`
- **THEN** the limit is 90500 milliseconds and renders as `1m30s500ms`

### Requirement: R4 Descending units

When a larger unit follows a smaller one, the parser SHALL reject the input
and report the original text and the ordering error.

#### Scenario: Seconds before minutes

- **WHEN** a user enters `30s 1m`
- **THEN** the error identifies out-of-order units and retains `30s 1m`

### Requirement: R5 Unit spelling

The parser SHALL recognize only `ms`, `s`, `m`, `h` and the lowercase singular
or plural forms of millisecond, second, minute and hour. When an unknown
unit appears, the error SHALL preserve both the unit and the original input.

#### Scenario: Full unit name

- **WHEN** a user enters `10 seconds`
- **THEN** the limit is 10000 milliseconds

#### Scenario: Unrecognized spelling

- **WHEN** a user enters `10 Seconds`
- **THEN** the unknown unit is `Seconds` and the input is `10 Seconds`

### Requirement: R300 Time limit range

The system SHALL represent a time limit as a whole number of milliseconds from 1 to 2 147 483 647. When a constructor receives a count outside this range, it SHALL fail with a time-limit error that holds the count with its unit as the input and names the broken rule. A time limit SHALL NOT change after construction.

#### Scenario: @j1.limit-value @R300 Smallest limit

- **WHEN** code makes a time limit of 1 millisecond
- **THEN** it succeeds and its millisecond count is 1

#### Scenario: @j1.limit-value @R300 Zero

- **WHEN** code makes a time limit of 0 milliseconds
- **THEN** it fails with the rule "greater than zero" and the input `0ms`

#### Scenario: @j1.limit-value @R300 Negative

- **WHEN** code makes a time limit of -1 milliseconds
- **THEN** it fails with the rule "greater than zero" and the input `-1ms`

#### Scenario: @j1.limit-value @R300 Largest limit

- **WHEN** code makes a time limit of 2 147 483 647 milliseconds
- **THEN** it succeeds and its millisecond count is 2 147 483 647

#### Scenario: @j1.limit-value @R300 Above the largest limit

- **WHEN** code makes a time limit of 2 147 483 seconds, which is 2 147 483 000 milliseconds, and then 2 147 484 seconds
- **THEN** the first succeeds and the second fails with the rule "not more than the largest limit" and the input `2147484s`

### Requirement: R301 Time limit constructors

The system SHALL make a time limit from a count of milliseconds and from a count of seconds. It SHALL give the count of milliseconds back as an `Int` with no failure, and SHALL convert to a Kyo `Duration` with no loss, so that a caller can pass it to a Kyo timeout. Time limits SHALL be equal and ordered by their millisecond counts.

#### Scenario: @j1.limit-value @R301 From seconds

- **WHEN** code makes a time limit of 30 seconds
- **THEN** its millisecond count is 30 000

#### Scenario: @j1.limit-value @R301 Equal values

- **WHEN** code makes one time limit of 1 500 milliseconds and parses another from `1.5s`
- **THEN** the two limits are equal, and each compares less than a limit of 2 seconds

#### Scenario: @j1.limit-value @R301 Kyo duration (Scala only)

- **WHEN** code converts a time limit of 45 seconds to a Kyo `Duration` and makes a time limit from that duration
- **THEN** the duration is 45 seconds and the second limit is equal to the first
- **AND** a duration of 1 500 000 nanoseconds fails with the rule "not a whole number of milliseconds" and the input `1500000ns`

### Requirement: R302 Time limit text form

The system SHALL parse a time limit from one or more parts. Each part is a decimal number, an optional space and a unit. Parts SHALL go from the largest unit to the smallest, with each unit at most one time, and with an optional space between parts. Each part SHALL be a whole number of milliseconds, and the total SHALL be in the time-limit range.

#### Scenario: @j1.limit-text @R302 Short units

- **WHEN** the system parses `9ms`, `9 ms`, `10s`, `5m` and `2h`
- **THEN** the millisecond counts are 9, 9, 10 000, 300 000 and 7 200 000

#### Scenario: @j1.limit-text @R302 Long units

- **WHEN** the system parses `1 millisecond`, `10 seconds`, `1 second`, `2 minutes` and `1 hour`
- **THEN** the millisecond counts are 1, 10 000, 1 000, 120 000 and 3 600 000

#### Scenario: @j1.limit-text @R302 Compound value

- **WHEN** the system parses `2m30s`, `1h 15m` and `1h 2m 3s 4ms`
- **THEN** the millisecond counts are 150 000, 4 500 000 and 3 723 004

#### Scenario: @j1.limit-text @R302 Decimal number

- **WHEN** the system parses `1.5s` and `0.25 hours`
- **THEN** the millisecond counts are 1 500 and 900 000

### Requirement: R303 Time limit text errors

When a time limit text breaks a rule, the parser SHALL fail with a time-limit error that holds the input text and names the broken rule as an enum case. Each rule in the scenarios SHALL have its own case. The parser SHALL check the shape of every part first, then the order of the units, then the value.

#### Scenario: @j1.limit-text @R303 Number without a unit

- **WHEN** the system parses `5000`
- **THEN** it fails with the rule "missing unit"

#### Scenario: @j1.limit-text @R303 Unknown unit

- **WHEN** the system parses `30d`, `10 secs`, `10 Seconds` and `10µs`
- **THEN** each fails with the rule "unknown unit" and the unit text `d`, `secs`, `Seconds` or `µs`

#### Scenario: @j1.limit-text @R303 Less than one millisecond

- **WHEN** the system parses `1ms` and `0.5ms`
- **THEN** the first succeeds and the second fails with the rule "not a whole number of milliseconds"

#### Scenario: @j1.limit-text @R303 Each part is checked

- **WHEN** the system parses `1.0005s 0.5ms`, whose total is 1 001 milliseconds
- **THEN** it fails with the rule "not a whole number of milliseconds"

#### Scenario: @j1.limit-text @R303 Long digit runs

- **WHEN** the system parses `1.` and 5 000 zeros and `s`, on JVM, Scala.js and Scala Native
- **THEN** each target gives 1 000 milliseconds

#### Scenario: @j1.limit-text @R303 Fraction of a millisecond in seconds

- **WHEN** the system parses `1.001s` and `1.0005s`
- **THEN** the first succeeds with 1 001 milliseconds and the second fails with the rule "not a whole number of milliseconds"

#### Scenario: @j1.limit-text @R303 Zero total

- **WHEN** the system parses `0s`
- **THEN** it fails with the rule "greater than zero"

#### Scenario: @j1.limit-text @R303 Sign

- **WHEN** the system parses `-1s` and `+1s`
- **THEN** each fails with the rule "not a number"

#### Scenario: @j1.limit-text @R303 Above the largest limit

- **WHEN** the system parses `596h` and `597h`
- **THEN** the first succeeds and the second fails with the rule "not more than the largest limit"

#### Scenario: @j1.limit-text @R303 Parts out of order

- **WHEN** the system parses `30s 1m`
- **THEN** it fails with the rule "units out of order"

#### Scenario: @j1.limit-text @R303 Repeated unit

- **WHEN** the system parses `1m 1m`
- **THEN** it fails with the rule "repeated unit"

#### Scenario: @j1.limit-text @R303 Empty or extra space

- **WHEN** the system parses the empty text, ` 10s`, `10s `, `10  s`, `1m  30s`, `10s` with a final newline and `10` and a tab and `s`
- **THEN** each fails with the rule "unexpected space" or, for the empty text, the rule "empty"

#### Scenario: @j1.limit-text @R303 Whitespace that is not a space (pinned test)

- **WHEN** the system parses `10` and a non-breaking space (U+00A0) and `s`, or any text that holds a character with the Unicode `White_Space` property other than U+0020
- **THEN** it fails with the rule "unexpected space"

#### Scenario: @j1.limit-text @R303 Shape before order (pinned test)

- **WHEN** the system parses `30s 1x`, whose units are out of order and whose second unit is not known
- **THEN** it fails with the rule "unknown unit" and the unit text `x`

#### Scenario: @j1.limit-text @R303 Order before value (pinned test)

- **WHEN** the system parses `0.5ms 1s`, whose first part is not a whole number of milliseconds and whose units are out of order
- **THEN** it fails with the rule "units out of order"

#### Scenario: @j1.limit-text @R303 Message names the input and the rule (pinned test)

- **WHEN** the system parses the empty text, `30d` and `0s` and code reads the message of each error
- **THEN** the messages are `Invalid time limit "": the text is empty`, `Invalid time limit "30d": the unit "d" is not known; use ms, s, m or h, or millisecond(s), second(s), minute(s) or hour(s)` and `Invalid time limit "0s": the value must be greater than zero`

#### Scenario: @j1.limit-text @R303 Message for each rule (pinned source)

- **WHEN** code reads the message of an error for each of the ten rules
- **THEN** each message is `Invalid time limit`, the input in double quotes, a colon and the reason that the pinned source gives for the rule
- **AND** the reason for the rule "not more than the largest limit" is `the value must not be more than 2147483647 milliseconds (596h31m23s647ms)`

#### Scenario: @j1.limit-text @R303 Message escapes the input (pinned source)

- **WHEN** the system parses `10` and the character U+001B and `s` and code reads the message
- **THEN** the message is `Invalid time limit "10\u{1b}s": the unit "\u{1b}s" is not known; use ms, s, m or h, or millisecond(s), second(s), minute(s) or hour(s)`, with no character below U+0020 in it

### Requirement: R304 Time limit text round trip

The system SHALL give the text form of a time limit as its compound form with short units and no spaces, from hours to milliseconds, with each zero part left out. When the system parses that text, it SHALL give an equal limit.

#### Scenario: @j1.limit-text @R304 Canonical text

- **WHEN** code shows time limits of 150 000, 1 500 and 3 723 004 milliseconds
- **THEN** the texts are `2m30s`, `1s500ms` and `1h2m3s4ms`

#### Scenario: @j1.limit-parity @R304 Round trip

- **WHEN** the system parses the text form of any valid time limit
- **THEN** it gives a limit equal to the first
