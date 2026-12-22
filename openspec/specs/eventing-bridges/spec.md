# eventing-bridges Specification

## Purpose

Give application authors safe diagnostics, clocks and deterministic retry decisions.

## Requirements

### Requirement: R104 Safe observation and bounded retry

When processing event store operations, the bridge SHALL classify all five typed store failures, expose only safe identifiers and kinds in logs, clamp negative clock readings to zero and apply validated, saturating retry policies.

#### Scenario: J2.4.configure R104 Confidentiality

- **WHEN** two observers receive a failure containing a secret
- **THEN** they run in order and logger output excludes reasons, custom metadata and payloads

#### Scenario: J2.4.configure R104 Limits

- **WHEN** an attempt reaches a positive stop limit
- **THEN** the decision is Stop, while earlier retries grow up to the cap without overflow

#### Scenario: J2.4.configure R104 Invalid settings

- **WHEN** counts or multipliers are non-positive or the cap is below the initial delay
- **THEN** construction returns a typed error
