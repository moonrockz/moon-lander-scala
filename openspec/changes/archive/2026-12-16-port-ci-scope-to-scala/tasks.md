# Tasks

## 1. Run one manual dispatch end to end (J01-C1)

- [x] 1.1 Pin Scala CLI 1.19.0 in mise and Scala 3.9.0 in the standalone JVM scripts. Check both versions through mise and verify script formatting and strict compiler flags with the project configuration.
- [x] 1.2 Add failing Kyo JSON contract fixtures from the [test plan](design.md#test-plan). Use `kyo-schema-json` 1.0.0-RC7 for script codecs. Check unknown and missing fields, malformed and nested JSON, PR number boundaries and the requested PR after binary64 conversion, cache-hit types and exact output bytes against independent expectations and Node.
- [x] 1.3 Write a failing Kyo fixture for a manual `js` dispatch, then implement the thin path through `select`, `plan` and `evaluate`. Check real output files against Node for Linux and JS running, four slices skipped, no pass markers and a successful gate. Document the local invocation alongside the fixtures.

## 2. Select slices and prove reuse (J01-C2, J01-C3)

- [x] 2.1 Port the selection fixtures first. Exercise stale versus live labels with a stubbed gh, duplicates, unknown labels, full and blank dispatch, invalid tokens, missing PR object, invalid PR numbers, API failure, push and merge group. Compare output order and exit status against Node.
- [x] 2.2 Implement Git comparisons against synthetic merges and pushes. Assert the exact skip allowlist, code moved into specs, empty and missing history, wrong parents, missing SHA fields versus absent base or head objects, earlier code under a spec edit, and fork behavior. Compare selection, suffix and exit status with Node. Run from a hook-like environment and verify the caller's index remains unchanged.
- [x] 2.3 Implement the v2 digest and plan. Compare exact suffixes across both scripts on the same trees, including unusual path bytes, mode changes and edits to the upstream pin. Stub Git at 64 MiB and one byte over for diff and tree output. Require the Node result at the limit and the full selection without reuse on overflow before cutover. Check exact hits, misses, unselected jobs and hits without a suffix.
- [x] 2.4 Add `SelectionLaws` and `ReuseLaws` with `kyo-test-prop`. Generate label and dispatch permutations, selections, hits and suffixes. Verify additive and idempotent selection and exact preservation of selected coverage under reuse, including an empty selection.
- [x] 2.5 Wire the shared adapter sources and Kyo JSON into JVM `acceptance` test scope. Add a Cucumber-Scala scenario for a live label change. Verify that only macOS runs among the slices and Linux reuses its pass with `mise run test:acceptance`.

## 3. Retry after a cancellation (J01-C4)

- [x] 3.1 Port the gate fixtures and implement aggregate evaluation. Assert the Linux pass survives macOS cancellation, only macOS reruns on a hit, and the second verdict succeeds. Cover failed validations, missing jobs or plans, unexpected skips, unexpected runs and cached slices without evidence.
- [x] 3.2 Compare the real command handoffs with Node including error annotations, failed commands, and negative verdicts that still emit sibling passes. Verify failure of the final workflow step on false or missing `ok` and preservation of the same-repository marker guard.
- [x] 3.3 Add `GateLaws` with `kyo-test-prop`. Remove required evidence from generated passing runs and assert the gate fails. Verify successful siblings remain eligible for markers and failed scope yields none.
- [x] 3.4 Add the cancellation and unchanged rerun scenarios to `ci_scope.feature`. Assert both retry verdicts and Linux pass reuse. With all markers present, require validations and no new runs or markers. Verify all three local scenario tags execute exactly once and that omitting one fails the acceptance guard without modifying the portable inventory.

## 4. Switch the workflow and verify integration

- [x] 4.1 Measure cold and warm script startup for both job paths against the five-minute budgets. After the JSON fixtures, laws, three journeys and Node comparisons pass, update scope, `ci-ok` and `mise run lint:ci` together and remove both Node scripts. Check all six restore/save pairs, job conditions, needs, tool setup and gate order with static fixtures and actionlint.
- [x] 4.2 Update the contributor instructions and J0.1 roadmap to distinguish the CI migration from the pending reference migration. Verify documented commands, nonzero counts for script fixtures and each law suite, and failure on empty discovery.
- [x] 4.3 Run `mise run format`, `mise run lint:ci` and `mise run check`. Confirm nonempty JVM, JS, Native and acceptance suites, site and factory validation, and no changes to the pinned comparison or shared case inventory.

## Local verification

On Linux at `db2569a`, `mise run check` passed with 14 Scala CLI tests,
128 sbt tests across JVM, Scala.js and Scala Native, and the Docusaurus build.
The acceptance suite includes three local CI journeys. Removing the retry
tag failed the guard, and an empty Scala CLI test selection exited with
status 1. The 23 portable case IDs and the MoonBit harness are unchanged.

The migration comparison matched the Node adapter from `63d5afd` in 82
process cases. These included merge trees, the 64 MiB Git output limit,
numeric PR inputs, dispatch whitespace and cancellation. The checks compared
exit status, output bytes, error annotations and the requested PR endpoint.

Local runs with empty dependency caches took 92 seconds for select plus
plan and 197 seconds for evaluate. Repeating them took 41 and 30 seconds
respectively. These timings exclude hosted runner and toolchain setup.

## Workflow follow-up

- Review the diff and confirm actual hosted job timings, selected coverage and green `ci-ok` on the PR before landing. Archive separately after delivery.
