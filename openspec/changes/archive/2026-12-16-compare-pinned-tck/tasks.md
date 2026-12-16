# Tasks

## 1. Produce a portable snapshot

- [x] 1.1 Run the upstream bindings at the consumer pin, export the complete kit and verify all 29 outcomes including the six profile cases.
- [x] 1.2 Automate artifact production and document how to reproduce and review the snapshot.

## 2. Audit the two implementations

- [x] 2.1 Pin the cached files and verify revisions, digests, targets and exact case coverage with Kyo tests for invalid and stale evidence.
- [x] 2.2 Run fresh Cucumber-Scala observations and verify a matching report through Scala CLI without MoonBit.
- [x] 2.3 Challenge both bindings with a wrong winner and confirm missing cases prevent a pass.

## 3. Cut over

- [x] 3.1 Retire the local MoonBit runner, update CI and contributor guidance, and verify the scoped job and workflow checks.
- [x] 3.2 Verify hook execution, full checks, comparison and local release preparation in a clean Scala checkout without a MoonBit installation on PATH.

## Verification

- Moon-Lander kit `64c0a7a47dbf633ebf85009686bdc7a863bc2049` produced
  byte-identical reports on two runs against implementation
  `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. All four feature files
  and the inventory match the committed upstream bytes.
- `mise run tck:compare` on Scala `7844df8` matched all 29 case IDs,
  scenario names and passed outcomes on JVM and MoonBit JS. The claim
  covers only the shared cases on these targets.
- In disposable checkouts, changing the expected name from Ada to WRONG
  left the ID and scenario unchanged. Both bindings failed
  `@case.config.environment`. Removing that ID from the inventory
  failed both verification and acceptance. Contradictory JSON members
  and stale observations from another invocation also failed the audit.
- With MoonBit commands absent from PATH, `mise run check` passed
  172 tests across 54 sbt suites, 14 CI tests, 8 audit tests, repository
  validation and the docs build. The clean checkout also exercised
  pre-commit, pre-push, comparison and `mise run release:prepare`.
  Local release preparation generated packages, POMs and draft notes.
- Both workflow files passed actionlint. Hosted uploads require publication.
  Re-export and refresh the lock if the upstream kit revision changes.
