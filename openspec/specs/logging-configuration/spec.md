# logging-configuration Specification

## Purpose

Bind logging settings in a configured headless application.

## Requirements

### Requirement: R31 Bind logging settings

When a host opts into logging, the binder SHALL apply layered settings before opening outputs, default to Information on stderr, validate console, queue, category and named file settings and identify invalid paths and origins without values.

#### Scenario: @j1.configure @R31 Bind logging settings

- **WHEN** a layer misspells a console key
- **THEN** startup fails before writing files and identifies the key and layer
