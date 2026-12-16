# Proposal

## Why

J0.1 lets a Scala contributor check a pinned contract without installing MoonBit.
The public rules stay unchanged. Move all 29 examples, including J1.3, together.

## What Changes

- Let Moon-Lander own the portable kit and produce MoonSpec evidence.
- Run the same kit with Cucumber-Scala and audit both results with Scala CLI.

```mermaid
journey
    title J0.1 Compare portable behavior
    section Contract owner
      J01-E1 Run the pinned reference: 5: Maintainer
    section Consumer
      J01-E2 Verify the cached kit: 5: Contributor
      J01-E3 Compare fresh results: 5: Contributor
```

## Capabilities

### New Capabilities

None. This changes verification tooling only.

### Modified Capabilities

None. Shared behavior and the upstream implementation pin stay unchanged.

## Tracking

[Scala automation roadmap](../../../../PORTING.md).

## Impact

Only JVM acceptance tests, scripts, CI and documentation change in Scala.
Keep the published JVM, JS and Native domain modules free of new dependencies.
Mission Control binaries remain allowed. Publishing releases and changing
branch protection are outside this work.
