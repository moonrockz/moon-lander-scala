# Software Factory

This repository uses [Mission Control](https://github.com/moonrockz/mission-control) to manage
its software factory (`scala3-sbt-kyo` profile, OpenSpec `moonrockz-design` schema, and
cross-language port parity tracking).

## Factory Map

| Part | Role | Where |
| --- | --- | --- |
| Profile & Local Rules | Scala 3 / sbt 2 / Kyo / Cucumber-Scala command roles and invariants | [.agents/factory/profile.md](.agents/factory/profile.md), [.agents/factory/local.md](.agents/factory/local.md) |
| Factory Skills | `mission-control`, `test-director`, `code-review`, `adversarial-review`, `delivery-manager`, `domain-language`, `performance-auditor`, `performance-reviewer` | `.agents/skills/` (locked in `.config/factory.lock.json`) |
| OpenSpec | Proposals, user-journey designs, EARS specs, and tasks (`moonrockz-design`) | `openspec/` (locked in `openspec/extensions.lock.json`) |
| Port Parity | Pinned upstream `moonrockz/moon-lander` commit and capability status | [openspec/port.yaml](openspec/port.yaml), [PORTING.md](PORTING.md) |
| Hooks & CI | Pre-commit / pre-push hooks and `ci-ok` merge gate | [lefthook.yml](lefthook.yml), [.github/workflows/ci.yml](.github/workflows/ci.yml) |

## User-Journey Delivery Loop

Every capability or vertical slice progresses through the closed loop:

1. **User Journey & Proposal (`openspec-propose`):** Define the Mermaid `journey` with stable step
   keys, scope, affected sbt modules, targets, and upstream `moon-lander` capabilities.
2. **Design & EARS Spec:** Model Scala 3 ADTs + Kyo effects (Domain Modeling Made Functional),
   write EARS `SHALL` requirements, and design the black-box TCK contract.
3. **Adversarial Review (`adversarial-review`):** Challenge the proposal, spec, and design in a
   fresh context before writing implementation code.
4. **BDD & TCK First (`cucumber-scala`, `kyo-test`, `kyo-test-prop`):** Express the journey as
   Gherkin `.feature` scenarios, algebraic laws, and black-box TCK assertions.
5. **Implement & Verify (`Strict`):** Implement idiomatic Scala 3 + Kyo code, pass `mise run check`
   (JVM, Scala.js, Scala Native, Cucumber-Scala, Docusaurus, OpenSpec, and Mission Control bundle
   checks).
6. **Code Review (`code-review`) & Delivery Gate (`delivery-manager`):** Review the diff, verify
   convergence (`mise run factory:converge`), land via PR with green `ci-ok`, and archive the
   OpenSpec change.
