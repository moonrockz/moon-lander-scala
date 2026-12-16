# Design

## Context

[The proposal](proposal.md) extends the J1.2 settings check. Today
`Host.parse` accepts help and a primary file. `TomlConfig.read` reads one
file. Its parser maps arrays to a kind marker, which discards the names
needed by profile controls. `Config.tree` merges one file with defaults and
prefixed variables. `ConfigNode.overlay` already preserves winning origins.

## Goals / Non-Goals

Run one standard-layout project with a deployment environment and several
features. An operator can change the selection without editing the base,
inspect which file supplied a setting and retry a failed load. Keep the
current hello API, output, off-by-default behavior and single-command
lifetime. No parent search, member selection, local files or new format.

## Decisions

### CLI-1. Opt the settings check into both policies (Call)

Use this example from a clean directory.

```toml
# check.toml
[profiles]
include = ["common"]
default = ["development"]
[profiles.groups]
production = ["common", "metrics"]
[server]
port = 8080
shutdown_timeout = "30s"
```

Set `server.port=8081` in `check.Production.toml` and
`server.shutdown_timeout="90s"` in `check.profile.metrics.toml`. Run
`CHECK_ENVIRONMENT=Production CHECK_PROFILES=development java @check.args --profiles production`
with an absolute argument-file path. Explicit roots replace development.
Expansion yields production, common, metrics. The first two profiles remain
active without files. The check prints its existing success line. With
tracing, port names the environment file and timeout names the metrics file.
Retry with `--no-profiles` to keep port 8081 and recover the base timeout.

Keep `Host.execute` and `Launcher.run` as existing entry points. Introduce
an opt-in path that shares one argument parser and the R6 lifetime runner.
Accept separate and equals forms of value options. Reject duplicate
environment options, malformed names and conflicting CLI selections as
usage before loading. Valid help short-circuits. Policy registration and
argument registration are distinct. An ignored valid option produces a
note on stderr only. A new run reads the variable map once in the JVM
adapter. Never consult process state from the portable resolver.

### CFG-1. Resolve two selectors independently (Call)

Proposed Scala shapes follow. Smart constructors record the source and
broken rule. Keep invalid input out of the public diagnostic, in keeping
with R7 and R15. A failed parse through variables or a file is a
configuration failure. Parsing the CLI produces a usage error instead.

```scala
opaque type EnvironmentName = String
opaque type ProfileName = String
enum SelectionMode:
  case Unspecified, Disabled
  case Selected(names: Vector[ProfileName])

final case class DiscoveryOptions(primary: Selection,
    environment: Option[EnvironmentName], profiles: SelectionMode)
enum ProfileState:
  case Off
  case Resolved(resolution: ProfileResolution)
```

Keep typed disabled, selected-empty and unspecified inputs distinct.
Validate the winning environment before the first file request, including
the primary. Parse a profile variable only for an unspecified selection.
Reuse CLI list parsing after checking for the blank disable sentinel.
Trim space, tab, CR, LF, vertical tab and form feed around each item.
Match selector variable names exactly in the injected run map. Consume
the two dedicated variables before passing ordinary overrides through
`Environment.layers` when the corresponding policy is enabled. Check
normalized nested control paths as well. With profiles off retain ordinary
keys. Disabled processing strips controls even from overlays and suppresses
their semantic validation. TOML syntax errors still fail the load.

Parse each file once. Inspect the reserved subtree in the parsed TOML
before converting ordinary fields to `Value`. Preserve lists, wrong types
and group definition origins in a small portable control ADT. Reject
nonliteral names, unknown keys and forbidden control locations before
ordinary merging. Only a standard primary grants control authority.
Validate all base controls even when another active list wins.

### CFG-2. Expand groups without exponential work (Call)

Build the effective registry with whole-group replacement. Validate every
definition, including unreachable groups. Traverse in stable order, keep
the active DFS path for a closed cycle diagnostic and memoize maximum
depth for shared children. Check limits before expansion. Count the root
group as level one. Report the limit and actual count on excess.

For last-occurrence precedence, traverse roots and children from right to
left, visiting descendants before recording each group. Skip subtrees
already consumed by a later occurrence. Reverse the result once. This is
linear in input references and distinct names with hash-based membership.
Retain selector, roots, ordered names and winning reason edges with origins
in the immutable resolution. Keep an immutable membership index for repeat
queries. Avoid copying a full expansion into every parent.

### IO-1. Read only selected adjacent files (Call)

```mermaid
flowchart LR
  P[Parse once] --> A[Resolve environment]
  A --> B[Read selected primary]
  B --> R[Resolve controls and names]
  R --> E[Environment file]
  E --> F[Ordered profile files]
  F --> V[Ordinary variables]
  V --> C[Bind and validate once]
  C --> H[Run command]
```

Model requests as relative candidate names and layer roles. The JVM adapter
owns directory resolution. Preserve the directory of an explicit primary.
Compare actual directory entry spelling for exact matching on case-insensitive
filesystems. Treat failure to list or read a selected file as an error.
No directory lookup is needed for an ineligible primary or no candidates.
Missing implicit primaries permit binding defaults. A missing explicit
primary fails under R1.

```scala
enum LoadStep:
  case Need(request: FileRequest, state: PendingLoad)
  case Done(snapshot: LayeredSnapshot)

def resolve(options: DiscoveryOptions, input: RunSnapshot): Result[ConfigError, LoadStep]
def resume(pending: PendingLoad, reply: FileReply): Result[ConfigError, LoadStep]
def load(options: DiscoveryOptions): LayeredSnapshot < (Sync & Abort[ConfigError])
```

An unknown candidate in an incomplete snapshot returns Need carrying an
immutable continuation state. Preserve the outstanding request identity,
parsed primary, resolution once available, completed layers and next
candidate position. Resume only with the matching file result. Supply
known absence explicitly to advance. Cache parsed files and the resolved
plan during a run so filling a request never reparses files or recomputes
group expansion. Stop on the first selected file error. Preserve order in
candidate reports, including not-found markers. Assign each file a distinct
merge rank before ordinary variables. Reuse the J1.2 merger and binder,
including binding defaults, table blame and null overlays. Carry the same
resolution beside the checked record into the command. Keep source events
and normal stdout stable. Query membership and candidate reports through
the public API without rereading the directory.

### TCK-1. Compare public results on identical inputs (Call)

Extend `config-tck` with a snapshot provider contract and `hosting-tck`
with an opt-in host contract. See the pinned
`pkgs/config/conventions/profiles_test.mbt` and
`pkgs/config/conventions/environments_test.mbt`. In MoonSpec, build a
complete isolated tree with the TOML, conventions and profiles packages,
a fixed working directory, explicit variables and discovery options.
Disable unrelated discovery locations, and pass only ordinary variables
to the general environment source. Compare active order, winning keys,
file locations, origins and typed failure categories in shared Gherkin.
Keep incomplete requests, command output, OS paths and role-specific
rendering in focused tests. Preserve the 23 existing shared IDs.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| A late layer changes activation | Resolve once and reject reserved controls before filtering. |
| A disabled selection bypasses invalid TOML | Parse syntax first and skip only control interpretation. |
| Filesystems fold case | Require an exact directory entry and exercise a case-mismatch fixture. |
| A diamond graph repeats work | Count traversals and compare bounded small graphs with a simple expansion oracle. |

## Migration Plan

Existing callers retain the one-file path. The check explicitly enables
the new policies. Document the newly reserved keys and options for that
example. To roll back its opt-in, reconnect it to the J1.2 loader and
remove its extra option registrations. No files are rewritten.
