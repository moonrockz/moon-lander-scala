# Local factory rules: moon-lander-scala

Repository-specific overrides and suite catalog on top of `.agents/factory/profile.md` (`scala3-sbt-kyo`). Where this file differs from `profile.md`, this file wins.

## Command role overrides

| Role | Command | Notes |
| --- | --- | --- |
| `format` | `mise run format` | Formats all Scala sources, tests, and sbt build files (`scalafmtAll; scalafmtSbt`). |
| `format-check` | `mise run lint:scala` | Runs `scalafmtCheckAll`, `scalafmtSbtCheck`, `checkKyoDependencies` and `checkTestCounts`. |
| `lint` | `mise run lint` | Runs `lint:scala`, `lint:yaml`, `lint:ci`, `lint:tck` and `lint:standards`. |
| `validate` | `mise run validate` | Runs `openspec:check`, `openspec:validate`, `factory:check`, and `port:status`. |
| `unit-tests` | `mise run test` | Runs `test:jvm`, `test:js`, and `test:native` across all aggregated cross-projects and JVM acceptance suites with `TestCountPlugin` zero-test guard. |
| `acceptance-tests` | `mise run test:acceptance` | Runs `cucumber-scala` Gherkin user-journey suites on the JVM (bridging Kyo computations). |
| `build` | `mise run build` | Compiles all main and test sources across JVM, Scala.js, and Scala Native. |
| `full-check` | `mise run check` | Stops sbt server (`sbt shutdown`), then runs `lint`, `validate`, `build`, `test`, and `check:docs`. |

## Area-specific verification suites

- **BDD user journeys (`modules/acceptance`):** `mise run test:acceptance` executes `.feature` files via `cucumber-scala` on the JVM and verifies every scenario step against Kyo computations.
- **Documentation site (`website/`):** `mise run check:docs` type-checks and builds the Docusaurus site with broken-link enforcement.
- **Port parity (`openspec/port.yaml`):** `mise run port:status` checks offline parity; `mise exec -- mission-control-tools port check --source <moon-lander-clone>` verifies upstream coverage and drift.

## Repository-specific invariants

- **Kyo JMH exclusion:** Add every `io.getkyo` dependency via `kyo("<module>")` in `build.sbt` so published POMs exclude `org.openjdk.jmh`. `checkKyoDependencies` enforces this in `mise run lint`.
- **Zero-test guard:** Enable `TestCountPlugin` on every test-bearing project. The aggregate root is exempt. `checkTestCounts` verifies the `testFull` loggers reject empty discovery and empty suites while allowing cached results.
- **Cucumber-Scala target boundary:** `cucumber-scala` is JVM-only. Keep `.feature` step suites in JVM-only acceptance/TCK runner projects while keeping pure domain, Kyo logic, and `kyo-test` / `kyo-test-prop` law suites cross-compiled across JVM, Scala.js, and Scala Native.
- **Idiomatic Scala 3 + DMMF:** Keep domain cores pure, immutable, and free of primitive obsession (opaque types, sealed enums, smart constructors, typed errors). Never force MoonBit-isms onto Scala APIs where Scala 3 and Kyo provide cleaner, faster, safer idioms.

## State modelling gate

An invalid state must be impossible to express. The rule is
[State over time](../../CODING_STANDARDS.md#state-over-time). It applies at three points:

- **Design:** for each part with a lifecycle, the design lists its states, the steps between them, the
  data of each state and the owner. It names the combinations that must not occur, and shows why the
  types cannot express them. An adversarial review tries to find one that they can.
- **Writing:** write the state `enum` and its laws before the effects that use it.
- **Review:** for each changed type that holds mutable state, list every field, `var`, atomic
  reference and promise that describes the same lifecycle. Do this for live objects and not only for
  records. If two of them can contradict each other, report a `P1` finding, and name the contradiction
  and the steps that lead to it. Also report an acquire whose release another path can skip, run twice
  or interrupt. A `two-state:` comment is a claim to check, not an answer.

`mise run lint:standards` finds only boolean fields and atomic flags. A pass says nothing about other
fields that contradict each other, so it never replaces the review.

## Plain type gate

A `String`, a number or a `Boolean` must not carry a rule that its type does not state. The rule is
"Parse, Don't Validate" in [CODING_STANDARDS.md](../../CODING_STANDARDS.md).

- **Writing:** for each new or changed parameter, field, result and queue element of a plain type, ask
  what a wrong value would be. If there is one, give the value its own type, and let only the code
  that makes the rule true create it.
- **Review:** list the plain types in changed signatures, private ones too. Report a `P1` finding when a
  value has a rule that the type does not state, or when two arguments or two kinds of value can be
  exchanged and still compile. Name a wrong call that compiles. "The source does it too" and "the code
  only passes it on" are no reasons to leave it. A type that was there before the change is a
  follow-up: name it in the report.

No tool checks this.

## CI scope

See [CI slices](../../README.md#ci-slices) for labels, dispatch inputs and pass reuse.
The aggregate `ci-ok` is the intended merge check. A default PR run only establishes
the selected coverage. Report which targets ran or reused a pass. Keep the full
local check for delivery. Run `mise run lint:ci` when editing the workflow or scope
policy, and include `ci:tck` for changes to shared conformance cases.

Apply only the labels that the change needs, because macOS and Windows machines are few. Apply
`ci:signalr-macos` and `ci:signalr-windows` for a change of the signal runs of the SignalR suite, of
the process signals in `modules/hosting`, of `signalr-peers/dotnet/ConsoleEvents`, or of
`mise-tasks/check/signalr`. The nightly run of `main` covers both systems for every other change.
