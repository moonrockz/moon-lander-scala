# logging-sinks Specification

## Purpose

Deliver accepted events in a configured headless application.

## Requirements

### Requirement: R32 Deliver accepted events

When a session receives events, it SHALL capture time once, preserve order, limit both bytes and count including in-flight work, drop newest on overflow and isolate failed destinations. Close SHALL stop admission and report delivery, loss and failures with bounded waiting. The JVM adapter SHALL support safe console lines and exclusive lazy files with UTC or size rolling and retention restricted to owned files.

#### Scenario: @j1.drain @R32 Deliver accepted events

- **WHEN** one destination fails and another succeeds
- **THEN** the healthy destination continues, the failed destination stops and repeated close reports the outcome

### Requirement: R34 Finalize the selected destinations

When logging is active, the host SHALL always finalize its session after the final event, even on errors. A delivery failure SHALL change success to exit 1 and preserve a pre-existing failure. Explicit per-sink rules SHALL supersede inherited live rules, any healthy destination may enable an event, and admission SHALL charge the sum of selected UTF-8 outputs. Overlarge and full-queue losses SHALL be counted separately. Drain SHALL wait for the accepted prefix. The file adapter SHALL reject ambiguous stems and duplicate normalized file sets and avoid following links during rotation.

#### Scenario: @j1.drain @R34 Failed delivery

- **WHEN** the command succeeds but the final write fails
- **THEN** the process reports a delivery fault and returns 1
