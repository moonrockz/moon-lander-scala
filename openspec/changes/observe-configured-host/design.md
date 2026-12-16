# Design

## Context

Check already selects a layered snapshot. Host emits value-free events. Keep that API and bind settings from the same snapshot.

## Goals / Non-Goals

Deliver J1.4 and the six J1.5 steps for headless commands. Preserve upstream wire names and defaults for the supported subset. Track remaining upstream cases explicitly.

## Decisions

### OBS-1. Model errors separately

**Owner.** Scala ADTs, Kyo and public behavioral contracts. **Call.** Use opaque Code, enum Severity, immutable Diagnostic and DiagnosticBag, pure renderers and typed Result[DecodeError, Diagnostic]. Map public errors at the application boundary. Keep unsupported location or metadata variants from silently losing data. Default CLI output is unchanged.

### OBS-2. Retain structure until a destination renders

**Call.** Logger receives immutable LogEvent values in Sync. Supply Env[Logger] and lexical enrichment. Kyo Log has no Critical level or named event fields, so bridge explicitly at the edge. Bind ordered fields via LogEncoder[A] only after filtering. Use immutable JSON values and preserve duplicates outside objects. Cache derived context and avoid parsing disabled events.

### OBS-3. Separate admission from delivery

**Call.** One writer per session. Reserve count and actual UTF-8 bytes atomically including the in-flight record. A drain covers a sequence barrier. Close is idempotent. Use Kyo Async and Clock for delivery and deadlines. Make failure and drops visible without recursively logging. Only the JVM adapter owns OS file locks, naming and retention. Validate settings including conflicting file sets before opening anything. Keep default streams and shutdown behavior intact for users who do not opt in.

### OBS-4. Verify from the outside

**Call.** Publish a logging-tck using a supplied destination factory and public observations for routing, saturation, faults and close. Kyo laws cover codes, templates and JSON. Cucumber drives actual JVM commands, including failed startup. Extend the pinned MoonSpec comparison for portable observations with independent Scala steps. Use virtual time for managed deadlines, explicit signals for ordering and isolated directories for file tests.

## Risks / Trade-offs

Never render rejected inputs or route raw configuration through a sink. A blocked destination can outlive a drain deadline. Report timeout and bound caller wait. Dynamic category keys require testing quoted TOML names. Test file collision and retention against unrelated files and symbolic links.

## Migration Plan

Existing commands stay quiet by default. Introduce opt-in application wiring, keep the portable modules usable independently and publish a runnable example.

## Open Questions

None for this journey.

## Adversarial review

Independent obs_contract review of 71eec45 found four P1 risks and one P2 compatibility gap. **Call.** Reserve stderr for JSONL when MOON_LANDER_DIAGNOSTICS=jsonl, including usage and delivery failures. Suppress trace and the human stderr console in this mode. A file sink and explicit stdout remain available. Keep each diagnostic primary as a logical location with segmented path, each v1 property as a name/value object, and emit retained diagnostics only in JSONL. R34 closes the specification gaps on shutdown and ownership.

Implementation must prove each condition before landing. Tasks 1.1–1.2 and 2.2 cover stderr arbitration and independent v1 fixtures. Tasks 2.1 and 3.1 cover live per-output routing before encoding, in-flight UTF-8 totals, drain barrier, timeout and unconditional finalization. Task 3.2 covers collisions, backwards UTC, failed opening, symlinks and decoding rolled files independently of the writer.
