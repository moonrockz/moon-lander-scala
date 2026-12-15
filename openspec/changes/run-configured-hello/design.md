# Design

## Context

The Scala build already checks `AppName` and `TimeLimit` across three targets.
The JVM acceptance runner and the MoonSpec runner share five time-limit cases.
The [proposal](proposal.md) adds a command that can run outside sbt. It uses the
source revision in `openspec/port.yaml`.

## Goals / Non-Goals

**Goals.** Let the application author declare a text field once. Keep the merge,
binding and lifetime observable through public APIs, including on failure.

**Non-goals.** This slice handles one command and a finite set of declared paths.
It does not promise full upstream discovery, a general Ion model or process
signals. It adds no new default CI platforms.

## Decisions

### CLI-1. Start with the upstream greeting (Call)

Provide a JVM main and a documented launcher that forwards arguments and the
child exit status, including from a different working directory. Use a forked
JVM in process tests. Running the example inside sbt alone would mix build
output with the greeting and obscure exit status.

Support no arguments, `-h`, `--help`, `--config PATH` and `--config=PATH`.
Reject extra or repeated arguments, blank paths and option tokens in place of
a path. Help stands alone. Resolve the selected path against one working
directory snapshot. A missing optional file is different from a failed read.
Use a maintained JVM TOML parser such as Tomlj, pin the chosen dependency in
`lander` and verify malformed input, duplicate keys and nested tables before
relying on it. Pass no parser excerpts through to stderr.

### CFG-1. Resolve declared fields and retain origin (Call)

Use a checked `KeyPath` of nonempty segments, initially restricted to simple
dotted names. Model the source as `Origin.Defaults(name)`,
`Origin.File(name, path)` or `Origin.Environment(name, variable)`.
An immutable `Located[A](value, origin)` is one winner. For each field,
distinguish absent, text and present with an incompatible type. A scalar
replacing a parent invalidates the previous descendants. Bind only after
resolution. Invalid file syntax still fails when a variable would win.

In the [resolution example](#resolution-example), a project file sets Grace
and a variable sets Ada. Keeping one origin per winner avoids retaining shadowed
values or scanning the source list again on lookup.

#### Resolution example

```mermaid
flowchart LR
    D["Default world"] --> F["hello.toml supplies Grace"]
    F --> E["HELLO_GREETING__NAME supplies Ada"]
    E --> B["Bind greeting.name with variable origin"]
    B --> C["Print Hello, Ada!"]
```

Follow the pinned `pkgs/config/env.mbt` ordering. Sort matching variables
once by descending depth, then ascending normalized path and original name.
This costs O(n log n) comparisons for n matching variables. Decode each value
once. Check the first character for JSON before any whitespace processing.
Keep decoding at the adapter boundary. Pass structured input to the resolver
so it can project object members onto declared paths before dropping unused
branches. Preserve each contributing variable's original name. A shorter
object replaces only the children it supplies. A shorter scalar or array
removes all descendants, including defaults. Retain only the type for a
non-text leaf after projection. Reuse parsed keys and immutable winners
across reads so lookup requires no parsing or sorting.

### API-1. Make binding and command effects explicit (Owner)

Use Scala ADTs and Kyo as selected for the port. Proposed signatures are
illustrative and can evolve during compilation.

```scala
enum Selection:
  case ImplicitFile
  case ExplicitFile(path: String)

final case class Located[A](value: A, origin: Origin)
final case class Bound[A](value: A, origins: Map[KeyPath, Origin])

def text(key: KeyPath): Result[BindingError, Located[String]]
def execute[A, S](app: AppName, args: Vector[String])(
    load: Selection => Bound[A] < (S & Abort[ConfigError])
)(
    command: A => Unit < (S & Abort[CommandError])
): Exit < (S & Emit[HostEvent])
```

The host calls the loader only after successful argument parsing. It uses
the origins for events and gives the command just the typed record. Keep process access at the outer JVM
boundary, with typed reads or an injected snapshot. A public exit ADT carries
success, usage, configuration and command outcomes. Only the launcher maps
these to integer statuses. Bind the greeting as text, deliberately stricter
than the upstream example's `get_text` helper, which can stringify other
types. Compare exact text errors against upstream typed binding instead.

### RUN-1. Separate the observer from stdout (Call)

Publish source selections as paths and origins, followed by Started, Stopping
and Stopped. Handle typed command failure and unexpected command exceptions
inside the started lifetime so the terminal events are visible before reporting
failure. Keep raw exceptions and input contents out of reports. The application
may collect the events or attach a sink. The example supplies an opt-in trace
to stderr via `MOON_LANDER_TRACE=1`, outside the hello configuration prefix.
The ordinary success path prints one greeting line and no trace. Test by
injecting a recording observer, with no global mutable logger.

### TCK-1. Compare public behavior, then test the real process (Call)

Provide cross-built `config-tck` and `hosting-tck` contract suites accepting
a public provider or host factory. Run them with Kyo on each target. Use
generated laws for precedence, origin consistency and independence from
environment iteration order. Bind the journey to Cucumber-Scala in the JVM
acceptance module. Check stdout, stderr, status and event order separately.
Use a test-only main that calls the real launcher with a failing command.
Exercise both typed failure and a thrown exception in child JVMs without
adding failure switches to the example.

Extend the existing portable feature inventory for defaults, a partial file,
environment priority and a missing explicit file. Use the pinned MoonBit
configuration APIs in an isolated workspace with their module dependencies.
The current runner exports only core. Extend the export to include
`pkgs/config` alongside `pkgs/core` at version 0.23.0, using the dependency
versions declared by the pinned modules. Exercise both orders of the parent
object example through the two bindings before claiming environment parity.
Do not infer equivalence from two matching console strings. Verify origin and
failure category through each implementation. Keep Scala-only cases outside
the shared inventory.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| A narrow port looks complete | Mark the three mapped capabilities partial only once their specs and checks land. List the remaining features. |
| Machine state changes a fixture | Inject the directory and variables, use temporary files and run a separate real JVM smoke check. |
| Observability leaks a value | Use sentinel inputs in failure cases and inspect stderr and structured events. |
| A target silently loses coverage | Enable the test-count plugin on test-bearing projects, extend its logger checks and run each suite with testFull. |
