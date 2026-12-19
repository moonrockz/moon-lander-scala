# Tasks

## 1. Run the first configured page

- [x] 1.1 Write a failing JVM Cucumber-Scala journey in `modules/acceptance` and a real page assertion for R49, R59 and R61. Check Acme's 8080 and 9090 values, distinct origins and numeric Count without disclosing the settings in logs. Confirm the initial failure names the missing behavior.
- [x] 1.2 Register the optional `browser` project, non-published example and locked browser harness. Check the linked ES module and an independent core consumer for accidental imports. Extend aggregation, `checkTestCounts` and `test:js` for new test-bearing projects and verify positive Kyo leaf counts.
- [x] 1.3 Prove WEB-1 on Chromium, Firefox and WebKit before dependent work. Exercise browser Promise success, failure and cancellation, typed TOML including unsafe-to-round integers, Kyo UTC time, direct logging and session drain. Compare documents and failure kinds with the JVM. Verify a malformed file against independent diagnostics and an injected position at line 7, column 3. Record versions, license and results. Stop on missing engine or failed feasibility and report the blocker.
- [x] 1.4 Complete the smallest hosted manifest, override, binding and console path using the public package. Run both 1.1 scenarios, confirm no process globals and publish a runnable Docusaurus quick start with consumer installation and a tested fixture.

## 2. Qualify the browser gate

- [x] 2.1 Add Scala CLI scope tests and implement CI-1 selection, dispatch, cache separation, live labels and aggregate checks. Cover relevant changes, renamed and deleted inputs, unknown comparisons, requirements-only changes and unrelated PRs with `mise run lint:ci`. Document selection in the CI guide.
- [x] 2.2 Add mise tasks for the two-engine PR run and three-engine full run. Wire selected PRs to `ci-ok` and full runs to manual dispatch, Strict and release preparation. Demonstrate red results for absent engines, a skipped expected case, empty results and a failing WebKit assertion. Record installation and troubleshooting steps.

## 3. Load a bounded snapshot

- [x] 3.1 Add checked paths, roots, manifests, inputs and budgets in the pure configuration layer. Verify R50 and R53 with smart-constructor tests and generated `MountLaws` under `src/test/scala`. Check root overlap, literal percent, empty directories, spelling, collisions and invalid bases before backend calls. Document valid manifests.
- [x] 3.2 Add a reusable `configTck` contract for file and direct-child requests plus `SnapshotLaws` for request identity, known absence, caching, no progress and independent loads. Run R52 cases on JVM, JS and Native. Prove no extra read of an unrelated file.
- [x] 3.3 Finish hosted transport, safe error mapping and cancellation. Use real routes and controlled streams to test R53, R56 and R57 at, below and above each limit, including compressed or lengthless bodies, invalid UTF-8, cleanup failure and late answers. Assert upstream stops, listeners and locks are released and secrets stay absent. Document the limits and abort semantics.

## 4. Discover a project and preserve its sources

- [x] 4.1 Implement ordered portable planning, profile resolution and workspace boundaries. Test R51 and R57 against the pinned primary, hidden, local, user, environment and profile examples, including disabled overlays, denied reads, ambiguity, explicit final values and masked invalid lower layers. Update exhaustive matches and show migration examples.
- [x] 4.2 Add selected-file support. Drive a real HTML input, compare exact listings and origins, and prove browser text decoding, no picker or upload and no unrelated content reads. Run R54 on all required engines and document caller-owned path mapping.
- [x] 4.3 Implement read-only handle traversal. Compare real handles with selected-file results, simulate lost permission and wrong kinds, and assert no creation, permission prompt or fallback. Document how handle coverage differs from native picker availability.
- [x] 4.4 Implement the QA-1 TOML bundle and compare portable replay with JVM and real-page loads. Prove differences in digest, case IDs, typed values, origin labels, report order and expected error locations fail the comparison. Document mixed-format exclusions. Record the R49–R54 and R57 evidence and gaps in PORTING.md beside the source pin.

## 5. Save explicitly and reload

- [x] 5.1 Implement R55 store opening, mounting, confirmed writes and exact-file removal. With isolated namespaces verify reload, alternate roots, two namespaces, absence on repeated removal and no storage changes on load. Document the save and remount example.
- [x] 5.2 Add R55 failure tests for blocked APIs, revoked grants, quota and failed close. Prove case aliases at every segment cannot mutate existing data, successful cleanup removes only a proven fresh file and failed replacement preserves prior contents. Pause a new save before writer acquisition, queue a second save via another root in the same namespace and fail the first. Confirm cleanup completes before the second write and its contents survive. Inject failed removal and uncertain ownership. Verify the original failure and document recovery.

## 6. Inspect direct and queued events

- [x] 6.1 Add reusable `loggingTck` observations and generated `ConsolePayloadLaws` for R59–R61. Verify lazy filtering, clock reads, six methods, escaping, typed nested data, non-finite numbers, context order, duplicate and special keys, and argument count. Extend the example with live filtering and document its defaults.
- [x] 6.2 Integrate the bounded destination. Check R62 full payload charging, ordered drain, queue pressure, isolated failure, confirmed counts and single close using Kyo promises and virtual time. Document the session path.
- [x] 6.3 Run the real DevTools matrix for both paths with all required engines. Compare forwarded calls, observed events, frozen metadata and reports against the pinned JS fixtures. Assert exact strings for R60 escapes, LF, TAB and four-space indentation on both paths. Record console parity and the WasmGC exclusion in PORTING.md.

## 7. Verify the integrated journey before J1.9

- [x] 7.1 Run the documented page from a clean consumer, update the roadmap and port manifest only to the demonstrated level, and confirm both capability mappings with `mission-control-tools port check --source ../moon-lander`.
- [x] 7.2 Pass `mise run check`, strict OpenSpec validation and `mise run release:prepare`. Record positive per-engine and per-target counts. Run `mise run tck:compare` on a clean commit and confirm the unchanged 33 shared cases. Record remaining contract, performance and ergonomics work for J1.9.

## Verification evidence

On clean commit `de5809f`, `mise run check` passed. The sbt test-count guard
reported 170 JVM tests including acceptance, 123 Scala.js tests under Node
and 116 Scala Native tests. Chromium, Firefox and WebKit each passed all 12
page cases. The same 36 cases passed again during `mise run release:prepare`.
Packaging and POM generation succeeded locally. The default git-cliff
configuration skipped the original non-conventional commit `ae07df9`.

The corrections in the implementation review are verified by ProjectPlanTest
on all three Scala targets and the page tests on all three engines. The
independent delivery checkpoint returned **continue**. Strict OpenSpec
validation passed all 17 items. Mission Control accepted both partial mappings.

`mise run tck:compare` matched all 33 Scala JVM cases against the unchanged
MoonSpec JS evidence at `1b9e87d` with kit `8aa7226`. The browser cases are
additional local evidence. The [J1.9 roadmap](../../../../website/docs/journeys/roadmap.md)
tracks remaining contracts, performance measurements and consumer ergonomics.

## Workflow follow-up

- Review the implemented boundaries, synchronize the specs and archive completed changes before opening the PR. Verify selected CI slices and resolve findings before merge.
