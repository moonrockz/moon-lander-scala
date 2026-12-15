# time-limits Specification

## Purpose

Preserve the meaning of time limits in application configuration across the
MoonBit and Scala implementations. This partial specification covers the
`j0.time-limit` examples. The full contract is the upstream time-limits
specification at the revision pinned in `openspec/port.yaml`.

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
