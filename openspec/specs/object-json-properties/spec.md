# object-json-properties Specification

## Purpose

Give each log property at its name, with the complete history of each repeated name, through an
opt-in JSON Lines format of schema version 2 and a typed policy on a rolling file destination,
while the ordered array of schema version 1 stays the default. The pinned source is the
`object-json-properties` specification of `moonrockz/moon-lander`.

## Requirements

### Requirement: R33 Keep duplicate history

When formatting JSON Lines the formatter SHALL default to schemaVersion 1 ordered pairs and optionally produce schemaVersion 2 with last-wins properties and duplicateProperties containing complete histories only for repeated names. Each record SHALL end in LF.

#### Scenario: @j1.drain @R33 Keep duplicate history

- **WHEN** an event repeats a field from its context
- **THEN** v2 contains both values in history and the event value wins
