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

**Call.** Use Scala CLI directives for standalone JVM scripts with the
repository versions of ujson and Kyo. Keep test dependencies in test scope.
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
2. After equivalence, switch both jobs and `lint:ci` together. Retain the
   independent fixtures, actionlint and static checks for job names, conditions,
   marker keys and dependencies. Remove the two Node scripts.
3. Run the [verification tasks](tasks.md) locally. On publication, confirm
   actual hosted timings and selected coverage before merge. Revert the
   migration as a unit if the gate regresses. Existing v2 keys remain usable.
