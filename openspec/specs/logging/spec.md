# logging Specification

## Purpose

Preserve event structure in a configured headless application.

## Requirements

### Requirement: R30 Preserve event structure

When a caller logs through an explicit or Kyo-provided logger, the logger SHALL check category and level before binding template arguments, preserve JSON types, ordered duplicates and scoped context, and keep missing holes literal. The longest matching dot prefix SHALL win. Changes to live rules SHALL reach existing loggers.

#### Scenario: @j1.record @R30 Preserve event structure

- **WHEN** context Target is linux and the template binds Target to wasm
- **THEN** the message uses wasm and ordered properties retain both values
