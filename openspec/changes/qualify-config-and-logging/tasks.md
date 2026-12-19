# Tasks

## 1. Try Acme from a separate build

- [ ] 1.1 Specify the R63–R64 repair sequence first. Reuse or extend the portable cucumber-scala scenario in `modules/acceptance` and add a Chromium test against a temporary consumer. Demonstrate failure on an absent package and document the expected success log.
- [ ] 1.2 Stage the five JS packages and implement APP-1 with Scala CLI. Add Kyo tests in `src/test/scala` for missing, stale and substituted artifacts. Run `mise run qualify:consumer` and prove that removing a transitive artifact fails even after a successful run.
- [ ] 1.3 Build the standalone page from the guide and exercise APP-2 with direct logging. Verify port, origin and Count, record production bytes and link one configuration and one logging observation in a sample report clearly marked incomplete.

## 2. Make recovery and source claims reproducible

- [ ] 2.1 Extend the consumer to both delivery paths in Chromium, Firefox and WebKit. Check syntax and binding failures, sentinel redaction and successful retry in one session per path. Run the documented setup from a clean directory and record prerequisites, edits and recovery instructions.
- [ ] 2.2 Add `mise run qualify:source -- ../moon-lander` for MAP-1. Generate the reviewed inventory from pinned Git objects. Test wrong pins, missing blobs and duplicate headings. Reconcile all ten per-spec totals and document offline verification.
- [ ] 2.3 Build MAP-2 with Kyo tests and `CoverageLaws` in Scala CLI test sources. Verify permutations, duplicate keys, expired evidence, wrong targets, skipped cases, incomplete registers and invalid exclusions. Add deterministic inventory validation to `mise run validate` and document the report format.
- [ ] 2.4 Map the five configuration capabilities. Exercise R22/R23 through reusable `config-tck` cases on JVM, JS and Native and real browser inputs. Confirm disabled selectors and illegal overlays retain the promised behavior. Record unsupported cases and distinguish document replay from parsing.
- [ ] 2.5 Map the five logging capabilities. Reuse or extend `logging-tck` observations for filtered, direct and queued calls. Run the portable suites and page checks, verify event counts, metadata, ordering and close, and document target-specific exclusions.
- [ ] 2.6 Assemble a fresh report with `mise run qualify:report`. Check all 214 source identities, match every positive claim to successful execution on its stated target and compare the 33 shared cases via `mise run tck:compare`. Confirm a missing reference run leaves local evidence visible and blocks unsupported reference claims.

## 3. Measure what the consumer ships and runs

- [ ] 3.1 Implement COST-1 bundle accounting. Test missing chunks and rejection of test exports, verify raw and compressed bytes independently and document the exact build settings.
- [ ] 3.2 Measure discovery at depths 0, 4 and 16. Assert expected origins and request counts per fresh load. Verify that a wrong origin invalidates the sample and document the workload.
- [ ] 3.3 Calibrate timed intervals per COST-1, verify the observable checksum and enforce capacity bounds. Measure the no-log loop, filtered calls, direct delivery and bounded admission plus drain. Assert lazy evaluation and exact delivery counts. Use virtual time for deterministic Kyo timeout tests and document where the real clock starts and stops.
- [ ] 3.4 Run `mise run qualify:measure` twice on the same host. Require 30 positive samples with exact work counts per workload on both runs using the same multipliers. Check normalization, median and p95 against known vectors. Inject a zero duration and verify rejection with the previous baseline intact. Reject invalid and mismatched runs without replacing a good baseline. Record the host, toolchain, commit and limitations.

## 4. Give adopters a decision and verify integration

- [ ] 4.1 Publish the reproducible steps and measured results in the local Docusaurus guide. Update PORTING.md, the roadmap and manifest notes to the demonstrated level. Rank remaining gaps by impact and identify the next test for each priority. Verify links with `mise run check:docs` and mappings with `mission-control-tools port check --source ../moon-lander`.
- [ ] 4.2 On a clean commit rerun the consumer, source, report and measurement commands. Pass `mise run check`, `mise run release:prepare`, strict OpenSpec validation and `mise run tck:compare`. Record per-target and per-engine counts and confirm no remote publication or changes to the reference pin.

## Workflow follow-up

- Review implementation, synchronize and archive before opening the PR. Verify selected CI slices and resolve findings before merge.
