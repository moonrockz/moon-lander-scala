# Tasks

## 1. Produce a portable snapshot

- [ ] 1.1 Run the upstream bindings at the consumer pin, export the complete kit and verify all 29 outcomes including the six profile cases.
- [ ] 1.2 Automate artifact production and document how to reproduce and review the snapshot.

## 2. Audit the two implementations

- [ ] 2.1 Pin the cached files and verify revisions, digests, targets and exact case coverage with Kyo tests for invalid and stale evidence.
- [ ] 2.2 Run fresh Cucumber-Scala observations and verify a matching report through Scala CLI without MoonBit.
- [ ] 2.3 Challenge both bindings with a wrong winner and confirm missing cases prevent a pass.

## 3. Cut over

- [ ] 3.1 Retire the local MoonBit runner, update CI and contributor guidance, and verify the scoped job and workflow checks.
- [ ] 3.2 Verify hook execution, full checks, comparison and local release preparation in a clean Scala checkout without a MoonBit installation on PATH.
