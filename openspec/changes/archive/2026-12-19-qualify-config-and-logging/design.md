# Design

## Context

The [proposal](proposal.md) follows Acme from installation to an adoption
decision. At `4085b2c`, `browserExample` depends directly on the browser project.
Its fast-linked module includes replay cases and several exported probes.
`browser-tests/build.mjs` exposes all exports. The resulting file answers a
functional question but overstates what a minimal consumer needs to ship.
The ten pinned source specs contain 214 requirement headings. The shared
33-case comparison covers a different set of behaviors.

## Goals / Non-Goals

Make the [qualification contract](specs/port-qualification/spec.md) reproducible
from a clean checkout. Keep all measurements outside library hot paths. Treat
an upstream-only gap as a planning input. A regression in promised local behavior
blocks qualification. This change does not expand the public library API or
create another implementation of Moon Lander.

## Decisions

### CI-1. Keep qualification outside the delivery pipeline

**Owner.** J1.9 runs only on explicit request. It adds no CI jobs, slices,
labels, required checks or changes to `ci-ok`. This includes `ci:full`,
manual workflow dispatch and scheduled automation. An advisory CI job
would still consume runner time. Qualification results never block a merge
or release.

**Call.** Expose standalone `mise run qualify:*` entry points. Keep the
driver, inventory, Kyo tests, laws, consumer and Playwright configuration
under `scripts/qualification/`, outside the aggregated sbt projects,
`scripts/ci`, `scripts/tck` and `browser-tests`. Load their dependencies
only on demand. Keep ordinary cucumber-scala and TCK discovery unchanged.
Render documentation from checked-in prose and summaries without executing
tools or requiring generated reports.

Qualification may invoke existing checks or consume their evidence. The
reverse dependency is forbidden, including through task dependencies,
test discovery, setup scripts and hooks. Preserve the existing J1.8 browser
checks and the 33-case TCK comparison. Verify isolation once during
implementation using the manual procedure in task 4.2. Do not add that
procedure to CI.

### APP-1. Install Acme from packages

**Call.** Introduce `mise run qualify:consumer` with a Scala CLI driver. Stage
the JS closure of core, config, diagnostics, logging and browser into a unique
temporary Maven repository using packageBin and makePom outputs with one
run-specific version. Avoid the build's remote publish destination and the
user's local repository. Verify coordinates and file digests against the staging
manifest and resolved classpath. Only third-party dependencies may come from
shared caches. Remove a transitive artifact as a negative control.

Copy a small documented sbt 2 application outside the checkout. It declares
the Scala.js plugin and browser coordinate, ES modules and locked npm inputs
including smol-toml. Use a clean output directory, fullLinkJS and esbuild
minification. Exclude test classes, example exports and checkout paths.
Serve the built output over loopback. A second maintainer can run the same
instructions without a published snapshot. Record required manual edits,
unclear messages and recovery steps. A project dependency would hide missing
POM edges.

### APP-2. Repair a bad setting using public types

**Call.** A clean page loads a hosted Acme file, binds Server and displays a
safe result. First try an invalid TOML token, then a boolean port, then an
integer with and without an explicit environment override. Match typed errors
before rendering. Assert virtual path, available position, 9090 and 8080
origins, absence of sentinel data and the exact Count payload. Use separate
runs for direct and bounded delivery with drain and close. Capture real calls
in Chromium, Firefox and WebKit. Drive errors by changing the served fixture,
keeping test-only exports out of the consumer.

Reuse the existing JVM cucumber-scala journey for the portable repair sequence.
Cover missing observables in the isolated qualification harness. Run the new
page assertions only through its own Playwright configuration. Reuse
configTck and loggingTck public inputs, independent expected outcomes and
the profile-control regression from PR #8. Run typed document replay on
all three Scala targets. Verify actual decoding only where exercised.

### MAP-1. Track claims at the source boundary

**Call.** Add a reviewed inventory under the qualification tooling. Extract
requirement headings and body digests from the ten named spec blobs at the
exact Git commit in openspec/port.yaml. Verify extraction against a supplied
upstream clone with `git show` and no checkout changes. Commit the resulting
inventory and per-spec blob identities for offline checks performed by
`mise run qualify:report`. Keep `mise run validate` independent of this inventory.
Fail the source check on pin, identity or digest drift. Reject missing,
duplicate or additional rows even when totals agree. At this pin the counts
are 53 core, 17 binding, 46 conventions, 21 profiles, 13 browser configuration,
22 logging, 4 logging configuration, 27 sinks, 6 browser console and 5 object
JSON properties. Recalculate on explicit repin only.

Use one row per capability and exact title, with a target breakdown for
JVM, Scala.js under Node, Native and each browser. Require an explicit reason
for inapplicability. Target records reference local requirements and stable
case keys, or describe an unmapped gap and next action. A partially exercised
requirement lists the remainder. Whole-requirement verification requires
reviewed coverage of all obligations, including failure scenarios. Neither
similar names nor a green suite count proves equivalence.

#### Evidence flow

```mermaid
flowchart LR
  Pin[Pinned spec blobs] --> Catalog[Reviewed inventory]
  Catalog --> Check[Validate identities and claims]
  Cases[Scala and page observations] --> Check
  Kit[Pinned reference comparison] --> Check
  Check --> Report[Target evidence and remaining work]
```

**Call.** In the [evidence flow](#evidence-flow), keep a source of evidence
separate from the claim it supports. Match fresh successful case records to
the exact revision, target and case key. Require the existing kit comparison
for shared claims. Record local-only coverage and missing reference runs
separately. Begin with R22/R23 control authority and R59–R62 console behavior.
Use gap entries wherever executable case evidence is unavailable. Never
rewrite the shared kit, promote partial mappings automatically or consume a
prior green report after failure.

### MAP-2. Separate evidence validation from execution

**Call.** Use Scala CLI, Kyo and the repository's JSON approach for a
versioned local report. Translate wire data into checked immutable values.
Proposed signatures omit constructors and wire codecs.

```scala
opaque type Revision = String
opaque type CaseKey = String
final case class RequirementId(capability: Capability, title: Title)
enum Coverage:
  case Verified(passes: NonEmptyPasses)
  case Partial(passes: NonEmptyPasses, remaining: Gap)
  case Unverified(remaining: Gap)
  case Excluded(reason: Reason)
enum Problem:
  case WrongPin, MissingEvidence, DuplicateIdentity, InvalidSample, SetupFailed
def assess(input: Inventory, observations: Observations): Result[Problem, Report]
def qualify(run: Run): Report < (Async & Abort[Problem] & Scope)
```

Parse identities once. Index observations by target and key for a linear join
in the number of records and references. Keep I/O and cleanup in the driver.
Use Kyo tests and generated laws for reorderings, collisions and mismatched
targets. Match the 33-case evidence through the existing scripts/tck verifier.
Use scoped scratch directories, safe diagnostics and atomic report replacement.

### COST-1. Measure comparable work

**Call.** Add an explicit `mise run qualify:measure` command on a clean commit.
Record compressed bytes with a fixed gzip setting and raw emitted JS bytes
including chunks, excluding maps. Measure only the APP-1 production output.
A separate benchmark entry point may import the same packaged code. Its
instrumentation and result collection never enter the application size.

Measure a warmed Chromium page with deterministic local inputs. Use
monotonic real time for measurements and Kyo virtual time for timeout and
ordering tests. Run five warm-up units per workload. Estimate the timer
quantum from the smallest positive observed clock increment. Fail with an
explicit diagnostic if the clock does not advance within a bounded probe.

Calibrate each workload separately. Double the units per timed interval
until three consecutive trials each span at least 20 timer ticks and 5 ms.
For the bounded path apply this to both admission and total completion.
Cap calibration at 4,096 units and fail visibly on exhaustion. Keep the
no-log loop observable by returning and verifying a checksum. Freeze the
chosen multiplier for all 30 recorded samples. Reuse the recorded multiplier
when repeating a baseline and fail if it no longer qualifies. Do not retry
or discard zero samples. Report timing resolution, repetitions, raw durations,
actual operation counts, median and nearest-rank p95 of the per-operation
durations. Require identical workload parameters for comparisons.

- Discover the same root project from depths 0, 4 and 16 with selected File
  objects. Run 50 fresh loads per unit. Hold input bytes constant, check
  origins and record list and file reads separately from elapsed time.
- Use 1,000 attempts per unit with the same template and numeric property.
  Compare a no-log loop, filtered calls, direct calls and bounded calls.
  Intercept console delivery with a counting sink for timing and identify
  that cost boundary in the report. Keep real DevTools forwarding in APP-2.
  Verify zero filtered evaluations and exactly 1,000 deliveries on each
  enabled path per unit. For bounded delivery preflight capacity against
  the full interval and reject unsafe sizes before allocation. Record the
  time to finish admission and the time from start through drain separately.
  Close each session outside the timed interval.

Reject nonfinite or nonpositive durations, missing outputs, wrong counts and
wrong origins. Record OS, CPU, engine build, tool versions, mode, workload
parameters and revision. Compare across revisions only with matching
conditions. Establish the first baseline on a documented host. Defer hard
time thresholds until repeated measurements demonstrate stable variance.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| An empty report looks complete | Require the full inventory and nonempty evidence for selected scenarios. |
| Build caches disguise missing packages | Use unique versions, resolved artifact hashes and a deliberately incomplete repository. |
| Measurement noise obscures regressions | Keep elapsed time advisory and check work counts deterministically. |
| A large audit blocks delivery | Deliver one configuration and one logging observation first, then account for all gaps by family. |

## Migration Plan

**Call.** Introduce the manual commands under CI-1. Document how to run
each one independently and identify the measured revision in the guide.
Roll back by removing the standalone commands, tooling and guide links.
Existing checks, application data and tests remain unchanged.

## Planning review

The independent adversarial review by `qualification_challenge` at `fae74da`
found that the plan **holds with conditions**. The reviewer verified the
214 source identities at the pin, the five-package dependency closure in
the JS POMs and the JVM-only scope of the Scala reference comparison.
The requirements-written delivery checkpoint returned **continue**.

**P1, COST-1.** In Chromium 160.0.8195.19 with Playwright 1.66.0, timing a
1,000-iteration sum with performance.now after five warm-ups produced 26
and 29 zero durations in two sets of 30. One million iterations produced
none. COST-1 now calibrates interval length before recording. The packaged
workload remains unverified. Task 3.4 requires two complete runs with 30
positive samples per workload, verified counts and a rejected synthetic zero
before accepting a baseline.
