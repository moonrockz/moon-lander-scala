# Agent Instructions

This is a Scala 3 (`3.9.0`) and sbt 2 (`2.1.2`) repository for `moonrockz/moon-lander-scala`:
an application framework for Scala 3 powered by [Kyo](https://github.com/getkyo/kyo), ported from
[moonrockz/moon-lander](https://github.com/moonrockz/moon-lander).

[Mission Control](https://github.com/moonrockz/mission-control) supplies the software factory
conventions of this repository. [SOFTWARE_FACTORY.md](SOFTWARE_FACTORY.md) is the map of the
factory and delivery flows. Never claim a module implements a contract that its tests and TCK do
not prove.

**Make invalid states impossible to express**, both when you write code and when you review it. Name
the states of anything with a lifecycle, and put them into one `enum` or typestate. Never spread them
over boolean flags or separate atomic references. Read
[State over time](CODING_STANDARDS.md#state-over-time) before you write or review Scala.

## Read on demand (progressive disclosure)

| When your task involves | Read |
| --- | --- |
| Factory stages, delivery flows, and campaigns | [SOFTWARE_FACTORY.md](SOFTWARE_FACTORY.md) |
| Mission Control commands, Scala 3/Kyo profile, and local overrides | [.agents/skills/mission-control/SKILL.md](.agents/skills/mission-control/SKILL.md), [.agents/factory/profile.md](.agents/factory/profile.md), and [.agents/factory/local.md](.agents/factory/local.md) |
| Writing or refactoring Scala 3, Kyo, ADTs, or tests | [CODING_STANDARDS.md](CODING_STANDARDS.md) |
| Porting a capability from `moonrockz/moon-lander` | [openspec/port.yaml](openspec/port.yaml) and [PORTING.md](PORTING.md) |
| Planning tests or verification modes | [.agents/skills/test-director/SKILL.md](.agents/skills/test-director/SKILL.md) |
| Reviewing a diff, branch, or pull request | [.agents/skills/code-review/SKILL.md](.agents/skills/code-review/SKILL.md) |
| Challenging a proposal, design, or claim | [.agents/skills/adversarial-review/SKILL.md](.agents/skills/adversarial-review/SKILL.md) |
| Delivery checkpoints and convergence | [.agents/skills/delivery-manager/SKILL.md](.agents/skills/delivery-manager/SKILL.md) |
| Performance auditing and tuning | [.agents/skills/performance-auditor/SKILL.md](.agents/skills/performance-auditor/SKILL.md) |
| Domain vocabulary | [CONTEXT.md](CONTEXT.md) |
| OpenSpec changes (`moonrockz-design`) | The `openspec-*` skills in `.agents/skills/` and [openspec/config.yaml](openspec/config.yaml) |

## Toolchain and tasks

- `mise` pins every tool in [.config/mise/config.toml](.config/mise/config.toml). Run `mise trust`
  and `mise install` once.
- For LLVM, MSVC and the Windows SDK, see [Scala Native on Windows](README.md#scala-native-on-windows).
- sbt 2 reads all arguments as one command: join commands with `;` inside one argument
  (`sbt "coreJVM/testFull; acceptance/testFull"`).
- Use `testFull` for verification evidence. Enable `TestCountPlugin` on each test-bearing project
  and include its logger in `checkTestCounts` in `build.sbt`.
- Add every Kyo dependency through `kyo("<module>")` in `build.sbt` so published POMs exclude JMH.
- Run `mise run format` before committing; use Conventional Commits in plain English without AI
  attribution lines.

| Task | Purpose |
| --- | --- |
| `mise run check` | Full `Strict` gate: `sbt shutdown`, `lint`, `validate`, `build`, `test`, `check:docs` |
| `mise run format` | Format Scala and sbt sources |
| `mise run lint` | `scalafmt` checks, Kyo JMH exclusion and zero-test guards, `yamllint`, and CI scope checks |
| `mise run lint:standards` | Refuse new mutable boolean state that has no stated reason |
| `mise run lint:ci` | Check Actions syntax and local CI selection, reuse and gate fixtures |
| `mise run validate` | OpenSpec schema/specs, Mission Control factory bundle, and `port:status` |
| `mise run build` | Compile all main and test sources (JVM, Scala.js, Scala Native) |
| `mise run test` | Run all `kyo-test` and `cucumber-scala` suites across targets |
| `mise run test:acceptance` | Run JVM `cucumber-scala` Gherkin user-journey suites |
| `mise run check:docs` | Type-check and build the Docusaurus site (`website/`) |
| `mise run factory:converge` | Report Git delivery convergence facts against `origin/main` |
| `mise run port:status` | Verify `openspec/port.yaml` offline |

## Code Review Rules

- Report as `P1` any change where fields, `var`s, atomic references or promises that describe one
  lifecycle can contradict each other. Name the contradiction and the steps that lead to it. Follow
  the state modelling gate in [.agents/factory/local.md](.agents/factory/local.md).
- Report as `P1` an acquire whose release another path can skip, run twice or interrupt.
- Report as `P1` a `two-state:` comment whose claim is false.
- Report as `P1` a new or changed `String`, number or `Boolean` in a signature that carries a rule its
  type does not state, such as an encoded frame passed as `String`. Name a wrong call that compiles.
  Follow the plain type gate in [.agents/factory/local.md](.agents/factory/local.md).

## Working documents (`.dev/`)

`.dev/` is a gitignored scratch area. Never commit files under `.dev/`.
