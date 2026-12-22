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
