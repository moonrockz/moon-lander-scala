# Design

## Context

The [proposal](proposal.md) covers J0.1 step 1. Today a Node process selects
jobs, Actions looks up pass markers, a second process plans the runs, and a
third evaluates the results. Scope and `ci-ok` each have five minutes on
Ubuntu. Contributors also exercise the adapter in Git hooks.

## Goals / Non-Goals

Keep the same process contract, trust boundaries, cache format and retry
behavior. Exercise it without a real PR or GitHub token. The script fixtures
belong to repository automation. They add no portable framework cases or
MoonBit parity claims.

## Decisions

### CI-1. Run both entry points with the repository pins (Owner, J01-C1)

Use Scala CLI for the adapter and its fixtures together. Pin the locally
available CLI 1.19.0 in mise. Select the existing JDK and Scala 3.9.0
explicitly so the CLI default cannot change the compiler. Reuse the setup
action with `java scala-cli` in scope and the aggregate job. Lint already
installs all tools. Avoid sbt startup and any dependency on compiling the
application in these jobs. Keep checkout credentials disabled there.

**Owner.** Use `io.getkyo::kyo-schema-json:1.0.0-RC7` in the standalone
Scala CLI scripts, matching the repository Kyo pin. Derive `Schema` for
the GitHub fields we consume and use `Json.decode` and `Json.encode` at the
process boundary. Keep optional fields distinguishable from malformed input
so CI-2 can decide when to fail or run without reuse.

**Call.** Keep test dependencies in test scope.
Use strict compiler flags, the repository scalafmt configuration and
`--server=false`. Model the interface along these lines.

```scala
enum Slice:
  case Linux, Windows, Macos, Js, Native, Tck
enum Decision:
  case Run, Cached, Skip
final case class Selection(slices: Vector[Slice], suffix: Option[PassKey])
final case class Verdict(passed: Vector[Slice], failures: Vector[String])

def plan(selection: Selection, hits: Set[Slice]): Map[Slice, Decision]
def evaluate(jobs: Jobs): Verdict
def run(command: Command, inputs: Inputs): Unit < (Sync & Abort[CiError])
```

Keep JSON, environment, subprocesses and file writes at the edge. Serialize
in the slice order above, lowercase on the wire. Append single-line outputs
to `GITHUB_OUTPUT` and echo them. Pass arguments directly to Git and gh.
Never interpolate labels or manual inputs into shell commands.

### CI-2. Select from live inputs (Owner, J01-C2)

Suppose PR 7 includes code and the maintainer adds `ci:macos`. On **Re-run
all jobs**, `select` validates the PR metadata and fetches current labels
via `gh api` with the step's read-only token. Ignore stale payload labels,
duplicates and unknown labels. A missing PR object, a PR
number that is not a positive safe integer, or a failed API read fails
selection even for an apparent requirements-only diff. With both revision
objects present, a missing base or head SHA retains the selected slices
without reuse. An absent base object fails selection before the Git error
handler. An absent head object falls inside that handler and retains the
selection without reuse.

Start with Linux. Add requested slices, expanding `full` to all six.
Manual dispatch accepts trimmed comma-separated names, defaults to Linux
on blank input and rejects any unknown token, including a trailing empty
token. Push and merge group default to Linux. Emit `selected` as a JSON
array and `suffix` as text, empty when reuse is unavailable.

### CI-3. Prove the diff before saving work (Call, J01-C3)

For PRs verify both parents of the merge checkout against the event base
and head. Diff the base against HEAD, even after a spec-only follow-up to
a code change. Push uses the event's previous revision. Only a nonempty
diff entirely within `openspec/changes/`, `openspec/specs/` or exactly
`openspec/ears.yaml` clears selection. Use NUL-delimited paths and disable
rename detection so moving code into specs counts as deleting code.
Missing history, invalid or zero revisions, empty diffs and failed Git
operations retain the selection without reuse. Never diff manual runs or
merge groups.

For a verified same-repository code PR, hash the raw NUL-terminated entries
of `git ls-tree -rz --full-tree HEAD` in order, excluding only those same
requirements paths. Include modes, types, object IDs and original path
bytes. A streaming SHA-256 digest needs one entry at a time and avoids
round-tripping path bytes through Unicode. Keep the Node adapter's 64 MiB
output limit per Git command. Count bytes before filtering entries, accept
exactly the limit and discard partial results on overflow or a nonzero exit.
In either failure case run the selection without reuse.
Preserve `ci-<slice>-passed-v2-7-<lowercase digest>`.
Forks, pushes and manual runs cannot reuse or save passes.

### CI-4. Preserve successful siblings on a failed run (Owner, J01-C4)

The [retry sequence](#retry-sequence) shows why failing immediately in
`evaluate` would lose a Linux pass. Read `STEPS` in `plan`, emit a JSON
`plan` covering all six slices, and read `NEEDS` in `evaluate`.

| Plan | Condition | Required job result |
| --- | --- | --- |
| run | Selected with no eligible hit | success |
| cached | Selected with a suffix and exact string `true` hit | skipped |
| skip | Unselected | skipped |

Scope, lint and docs must always succeed. Missing or inconsistent states,
a cached job without a suffix, or any unexpected result fail the gate.
For a negative verdict emit error annotations, `passed` and `ok=false`
without exiting early. Include only newly successful runs with successful
scope and a suffix. Save those markers on eligible PRs before the final
step requires `ok=true`. A missing verdict must also fail.

#### Retry sequence

```mermaid
sequenceDiagram
    participant CI as Actions
    participant Gate as ci-ok
    participant Cache as Pass markers
    CI->>Gate: Linux passed, macOS cancelled
    Gate->>Cache: Save Linux for PR 7 and code hash
    Gate-->>CI: Fail aggregate
    CI->>Cache: Recheck live selection on same code
    Cache-->>CI: Linux hit, macOS miss
    CI->>Gate: Linux skipped, macOS passed, validations passed
    Gate->>Cache: Save macOS
    Gate-->>CI: Pass aggregate
```

## Test plan

### JSON contracts (J01-C1, J01-C2)

Exercise events, live labels, `STEPS` and `NEEDS` with literal GitHub payloads
in `kyo-test`. Include extra fields, missing optional outputs, nulls, dynamic
job keys and the JSON strings nested in `selected` and `plan`. Verify that
only the string `"true"` counts as a cache hit. Check PR numbers 1 and
9,007,199,254,740,991, then reject zero, negatives, non-integral values, quoted
numbers and 9,007,199,254,740,992. Apply the safe-integer test after binary64 conversion as Node does.
Include exponent and rounding cases such as `1e1` and `1.0000000000000001`.
Match Node on malformed outer and nested
JSON, including exit status and any output written before failure.

Compare literal expected output lines with the bytes in `GITHUB_OUTPUT`.
Check names, order, compact JSON, lowercase values, the empty suffix and
line endings. Encode the plan through a fixed six-field record in CI-1
order so map iteration cannot reorder the output. Check the Node adapter
against the same fixtures before retiring it.

### Policy laws (J01-C2 to J01-C4)

Run the `kyo-test-prop` suites directly with Scala CLI during migration,
then include them in `mise run lint:ci` at cutover. Generate valid inputs
by construction and retain a reproducible example for each failure.

- **Selection.** Before Git filtering, adding a supported label can only
  add slices. Duplicating or reordering labels or valid dispatch tokens
  leaves the ordered, duplicate-free selection unchanged. Linux is present.
- **Reuse.** For every selection, including an empty one, the union of
  running and cached slices equals the selection. Only selected slices
  with a suffix and an exact hit may move from running to cached.
- **Gate.** Start with a passing set of job results. Remove a required
  validation, a slice result, a plan entry or the suffix for a cached
  slice. Each mutation must fail the verdict. A failed sibling leaves
  eligible fresh passes intact. Failed scope yields no markers.

### Maintainer journeys (J01-C2 to J01-C4)

Each scenario uses a same-repository code PR with an unchanged code hash
and available markers for prior passes. Run them with `mise run test:acceptance`
in the existing Kyo Cucumber-Scala runner. Put `ci_scope.feature` directly under
`modules/acceptance/src/test/resources/features/`. Give each scenario a
distinct local tag and check that each executes once. Keep them outside
`features/tck/` and omit `@tck` so the portable case inventory stays unchanged.

| Given | When | Then |
| --- | --- | --- |
| Linux passed and macOS has no marker | A maintainer adds `ci:macos` and reruns with the old event payload | The live label selects macOS, Linux reuses its pass and only macOS runs among the slices |
| Linux succeeds and macOS is cancelled | The maintainer retries the same code with the same labels | The first gate fails and retains Linux. The retry reuses Linux, runs macOS and passes when macOS and all validations succeed |
| All selected slices passed | The maintainer reruns unchanged code with every marker available | No code slice runs, no new marker is saved and scope, lint and docs must still succeed |

**Call.** Compile the same Scala adapter sources in `acceptance` test scope
with `kyo("kyo-schema-json") % Test`. Drive the adapter with isolated Git
fixtures, a stub label provider and simulated Actions results. Assert its
outputs without duplicating the policy in step definitions. This keeps the
existing JVM jobs independent of Scala CLI installation. The script tests
separately launch the real commands to check process behavior.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Cold downloads delay the gate | Measure both jobs with cold caches before cutover. Retain the existing timeout and test with cache misses. |
| A hook changes the contributor's index | Clear inherited Git variables in fixture subprocesses, disable system and global Git config, isolate temporary repositories and clean them on failure. |
| A matching bug in both ports hides a regression | Assert independently expected outputs in Kyo tests and compare actual process output files, error annotations and exit behavior against the Node baseline. |

## Migration Plan

1. Keep Node active while exercising the Scala commands in a disposable
   checkout. Stub label reads and use the same synthetic merges and job data
   for both processes. Test real output handoffs and missing data.
2. Require passing JSON fixtures, policy laws, all three maintainer journeys
   and Node comparisons before switching both jobs and `lint:ci` together.
   Remove the two Node scripts. Retain the independent expected outputs,
   laws, journeys, actionlint and static checks for job names, conditions,
   marker keys and dependencies.
3. Run the [verification tasks](tasks.md) locally. On publication, confirm
   actual hosted timings and selected coverage before merge. Revert the
   migration as a unit if the gate regresses. Existing v2 keys remain usable.
