# diagnostics-model Specification

## Purpose

Retain the cause and source of a failure in a configured headless application.

## Requirements

### Requirement: R27 Retain the cause and source of a failure

When configuration fails, the adapter SHALL preserve field paths and origins including related fields, omit rejected inputs, and assign checked hierarchical codes. The immutable model SHALL keep suppression separate from five severities and account for dropped errors under a positive bag limit.

#### Scenario: @j1.diagnose @R27 Retain the cause and source of a failure

- **WHEN** a validation failure concerns both worker bounds
- **THEN** the diagnostic identifies both sources without exposing values
