# Design

## Context

MoonSpec currently needs a MoonBit installation in the consumer repository.
The contract owner can produce the same observations once per source and kit.

## Goals / Non-Goals

Keep comparison local, reproducible and independent of a live artifact service.
A passing result covers only the required cases on MoonBit JS and Scala JVM.

## Decisions

### KIT-1. Own the cases upstream (Owner, J01-E1)

Package the exact committed feature files and sorted inventory with the
MoonSpec report. Run the committed bindings against the Git archive of the
implementation pin, independently of the current upstream checkout.
Reject incomplete executions before exporting a report. Publish a CI artifact.

### KIT-2. Pin a reviewed snapshot (Call, J01-E2)

Keep a byte-for-byte cache of those files at the existing Cucumber resource
path. Pin the upstream kit commit, SHA-256 of kit contents and SHA-256 of the
report in a reviewed lock. Compare the implementation SHA to the port manifest.
Check all bytes offline before trusting results. Refresh only from an explicit
artifact, reviewing both the lock and the snapshot in the same diff.

### KIT-3. Observe a fresh run (Call, J01-E3)

Use Kyo JSON records for report data. The Scala CLI command runs the existing
Kyo acceptance suite and reads a fresh output file. Include case ID, scenario
name and outcome for each observed case. Require clean committed inputs for
a commit-level claim. Match the executed IDs exactly, reject duplicates before
set conversion, and reject skipped, undefined or failed cases. Keep the audit
pure with file and process effects at the boundary. Sorting the small inventory
costs O(n log n). Leave missing or stale results unverified.

## Risks / Trade-offs

The reviewed lock anchors integrity. Digests alone do not authenticate an
untrusted publisher. A changed kit needs fresh upstream evidence.

## Migration Plan

Demonstrate the same wrong winner fails in both languages and a missing case
fails the audit. Switch the scoped TCK job after verifying cached evidence.
Exercise the hooks, full check and release preparation without a MoonBit
toolchain. Roll back the workflow and harness together if verification fails.
