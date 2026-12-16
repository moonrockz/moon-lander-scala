# Tasks

## 1. Run one manual dispatch end to end (J01-C1)

- [ ] 1.1 Pin Scala CLI 1.19.0 in mise and Scala 3.9.0 in the standalone JVM scripts. Check both versions through mise and verify script formatting and strict compiler flags with the project configuration.
- [ ] 1.2 Write a failing Kyo fixture for a manual `js` dispatch, then implement the thin path through `select`, `plan` and `evaluate`. Check real output files against Node for Linux and JS running, four slices skipped, no pass markers and a successful gate. Document the local invocation alongside the fixtures.

## 2. Select slices and prove reuse (J01-C2, J01-C3)

- [ ] 2.1 Port the selection fixtures first. Exercise stale versus live labels with a stubbed gh, duplicates, unknown labels, full and blank dispatch, invalid tokens, missing PR object, invalid PR numbers, API failure, push and merge group. Compare output order and exit status against Node.
- [ ] 2.2 Implement Git comparisons against synthetic merges and pushes. Assert the exact skip allowlist, code moved into specs, empty and missing history, wrong parents, missing SHA fields versus absent base or head objects, earlier code under a spec edit, and fork behavior. Compare selection, suffix and exit status with Node. Run from a hook-like environment and verify the caller's index remains unchanged.
- [ ] 2.3 Implement the v2 digest and plan. Compare exact suffixes across both scripts on the same trees, including unusual path bytes, mode changes and edits to the upstream pin. Stub Git at 64 MiB and one byte over for diff and tree output. Require the Node result at the limit and the full selection without reuse on overflow before cutover. Check exact hits, misses, unselected jobs and hits without a suffix.

## 3. Retry after a cancellation (J01-C4)

- [ ] 3.1 Port the gate fixtures and implement aggregate evaluation. Assert the Linux pass survives macOS cancellation, only macOS reruns on a hit, and the second verdict succeeds. Cover failed validations, missing jobs or plans, unexpected skips, unexpected runs and cached slices without evidence.
- [ ] 3.2 Compare the real command handoffs with Node including error annotations, failed commands, and negative verdicts that still emit sibling passes. Verify failure of the final workflow step on false or missing `ok` and preservation of the same-repository marker guard.

## 4. Switch the workflow and verify integration

- [ ] 4.1 Measure cold and warm script startup for both job paths against the five-minute budgets. After matching the baseline, update scope, `ci-ok` and `mise run lint:ci` together and remove both Node scripts. Check all six restore/save pairs, job conditions, needs, tool setup and gate order with static fixtures and actionlint.
- [ ] 4.2 Update the contributor instructions and J0.1 roadmap to distinguish the CI migration from the pending reference migration. Verify documented commands, nonzero Scala CLI fixture counts, and failure on empty discovery.
- [ ] 4.3 Run `mise run format`, `mise run lint:ci` and `mise run check`. Confirm nonempty JVM, JS, Native and acceptance suites, site and factory validation, and no changes to the pinned comparison or shared case inventory.

## Workflow follow-up

- Review the diff and confirm actual hosted job timings, selected coverage and green `ci-ok` on the PR before landing. Archive separately after delivery.
