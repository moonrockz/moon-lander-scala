# Coding Standards

These standards govern all Scala 3 code, Kyo effects, tests, TCKs, and build configuration in
`moonrockz/moon-lander-scala`.

## 1. Functional Scala & Domain Modeling Made Functional

We port `moonrockz/moon-lander` for **functional and contractual equivalence where it matters**,
while taking full advantage of Scala 3 and Kyo:

1. **Algebraic Data Types (ADTs):**
   - Model closed alternatives as Scala 3 `enum` sum types with exhaustive pattern matching.
   - Model product types as immutable `final case class`es.
   - Avoid `null`, sentinel strings/integers, or loosely coupled boolean flags where an `enum` or
     typestate makes illegal states unrepresentable. This holds for live objects too: see
     [State over time](#state-over-time).
2. **Parse, Don't Validate (No Primitive Obsession):**
   - Domain values with invariants (`AppName`, `TimeLimit`, `KeyPath`, `DiagnosticCode`, etc.) use
     Scala 3 `opaque type` (zero-allocation wrappers!) or `final case class` with a private
     constructor and a smart constructor returning `Result[DomainError, T]` (pure core) or
     `T < Abort[DomainError]` (effectful shell).
   - This holds for text and numbers that the program makes itself, and for internal code. When two
     values of one plain type must not be exchanged, such as an encoded frame and the text inside
     it, each needs its own type. Turn it back into a plain value only where it leaves the program.
   - A plain type is right for a value with no rule, such as a log text or bytes that nobody parsed
     yet.
   - Never throw exceptions for expected domain or input errors. Reserve `assert` / `require` for
     internal programming invariants only.
3. **Immutability by Default:**
   - Public APIs accept and return immutable collections (`Chunk`, `Vector`, `List`, `Map`, `Set`).
   - Never expose mutable `Array`, `ArrayBuffer`, or `scala.collection.mutable` references across
     API boundaries.
   - Internal local mutation (e.g., `StringBuilder`, `Array.newBuilder`, or `ChunkBuilder`) is
     permitted inside a pure function strictly when benchmarked/justified for hot-path performance
     and completely encapsulated so the function remains referentially transparent.
4. **Functional Core, Kyo Imperative Shell:**
   - Pure domain modules stay free of `IO`, `Async`, `Clock.live`, filesystem, or global state.
   - Effectful boundaries use explicit Kyo effects (`Abort`, `Env`, `Emit`, `Clock`, `Resource`,
     `Async`, `Channel`, `Meter`, `Scope`).
   - Never hide side effects behind `Unsafe` or `.eval` inside pure core packages.
   - Prefer Kyo standard types (`Maybe`, `Result`, `Chunk`, `Duration`, `Instant`, `Present`,
     `Absent`) and Kyo ecosystem capabilities rather than reimplementing them.
5. **Performance & Ergonomics:**
   - Favor zero-cost abstractions (`opaque type`, `inline`, extension methods, value-oriented
     `Chunk`, structural sharing) so safe domain modeling does not impose avoidable allocation
     overhead on hot paths.
   - Use Scala 3 ergonomics thoughtfully: extension methods, `given`/`using` type classes, context
     functions, default/named parameters, and clean fluent builders where they improve caller
     readability without sacrificing type safety.

### State over time

An invalid state must be impossible to express, also while a program runs. A set of mutable fields
or atomic references that describe one lifecycle is the same mistake as a record of boolean flags.
Two atomic flags are four states, and each fiber can see any of them.

- **Name the states first.** Before you write something that opens, runs, closes or fails, list its
  states and the steps between them. Write them as one `enum` with pure, total steps. Hold the value
  in one atomic reference or behind one lock.
- **Keep data in the state that owns it.** Put the open calls inside `Open(calls)`, not beside it.
  Then a closed value has no place for a new call.
- **Use typestate when one owner holds the value.** When several fibers race, use a runtime `enum`.
- **Treat a pair of actions as a resource.** When one action must follow another, such as connect and
  disconnect, register the release on the result of the acquire with `Scope.acquireRelease`. Give
  the resource one owner. Other paths ask the owner to end it and can wait for the end.
- **A single flag is fine when two states are all there are** and no other field can contradict it.
  Say so in a comment: `// two-state: <reason>`.
- **Name the failure type of `Sync.ensure`** when the guarded work can fail with a typed error:
  `Sync.ensure[A, E, Async](_ => release)(work)`. The short form does not see that failure, so a fiber
  answers its caller first and runs the release after that.
- **Do not return `1`, `0` or `-1`, or a bare `Boolean`, for an outcome with more than two cases.**

`SessionPhase` in `moon-lander-hubs` is an example. It replaced two flags and seven references that
let a hub session lose its `onDisconnected`. `mise run lint:standards` refuses new boolean fields and
atomic flags without a reason. `scripts/standards/known-flags.txt` listed the older ones and is
empty now. Do not add to it.

## 2. Compiler Hygiene

- Enforce strict compiler flags across all modules:
  `-deprecation`, `-feature`, `-unchecked`, `-Wunused:all`, `-Wvalue-discard`, `-Werror`.
- Never add a `-Wconf` suppression without an inline comment stating the exact reason and the
  condition to remove it.
- Format all Scala and sbt files with `mise run format` (`scalafmt 3.11.5`, Scala 3 dialect).

## 3. Testing, BDD & Technology Compatibility Kits (TCKs)

- **Effectful & Unit Tests (`kyo-test`):** Every module uses `kyo-test` (`Test[S]`). Do not add
  MUnit or ScalaTest.
- **Algebraic & Property Laws (`kyo-test-prop`):** Write law suites (`*Laws`) for codecs, parsers,
  smart constructors, monoids/merges, and state transitions. Generators must produce valid domain
  inputs by construction and shrink validity-preservingly.
- **User-Journey BDD (`cucumber-scala`):** Author `.feature` files in `modules/acceptance` tagged
  with `@<journey>.<step>` and `@R<n>` (matching Moonbase's user-journey convention) and bind them
  via `cucumber-scala` to Kyo step definitions.
- **Black-Box TCKs (`*-tck`):** Every pluggable contract (config formats/sources, logging sinks,
  hosts, mediators, actors, SignalR, plugins, OpenRPC, Sigstore) ships a reusable TCK verifying
  positive, negative, boundary, and fault-injection behavior exclusively through public APIs.
- **Zero-Test Guard:** `TestCountPlugin` fails any `testFull` run that executes 0 test leaves.
  Always verify with `testFull` (never relying on cached sbt 2 `test`).

### Test helpers and Object Mothers

Write a test in the words of the case, not in the steps that build its values.

- Take `must`, `mustHave`, `Assertions` and `Waits` from `modules/testkit`. Do not write a private
  copy in a suite.
- Use `must` for a value that the test itself needs, such as a valid name. Use `succeeded` and
  `failed` for a result that the test checks.
- Give each area one Object Mother for each kind of value, next to its types, such as
  `Names.hub("chat")` or `Messages.cancel(id)`. It makes valid values only, and its name says what
  the value means.
- Keep each input that decides the outcome in the test. A Mother hides only what the case does not
  depend on. Write the wire text by hand in a test of the encoding.
- Do not add a Mother that only gives a constructor a second name.

### Timing tests

Prefer Kyo virtual time for deadlines, retries, backoff, expiry and scheduled
work. Control reads and scheduling with the same clock. Synchronize with
explicit signals and check the public result just before and at a boundary.
Reserve real time for benchmarks, external clocks and bounded hang guards.
A guard expiring cannot prove a timing rule. See the
[timing example](website/docs/architecture/testing-and-tcks.md#testing-time-boundaries)
and the [cross-language guidance](https://github.com/moonrockz/moonbase/blob/main/kb/standards/conformance-cases.md#timing-cases).

## 4. Cross-Platform Rules

- Cross-compile pure and Kyo-based libraries to **JVM**, **Scala.js**, and **Scala Native**
  (`crossProject(JVMPlatform, JSPlatform, NativePlatform)` with `CrossType.Pure`).
- Avoid JVM-only APIs (`java.io.File`, `java.nio.file`, reflection, raw threads) in shared sources.
- Document any intentionally single-target project (such as JVM-only `cucumber-scala` acceptance
  runners) directly beside its `project` definition in `build.sbt`.
