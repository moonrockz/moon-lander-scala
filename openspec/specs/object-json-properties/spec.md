# object-json-properties Specification

## Purpose

Keep duplicate history in a configured headless application.

## Requirements

### Requirement: R33 Keep duplicate history

When formatting JSON Lines the formatter SHALL default to schemaVersion 1 ordered pairs and optionally produce schemaVersion 2 with last-wins properties and duplicateProperties containing complete histories only for repeated names. Each record SHALL end in LF.

#### Scenario: @j1.drain @R33 Keep duplicate history

- **WHEN** an event repeats a field from its context
- **THEN** v2 contains both values in history and the event value wins
