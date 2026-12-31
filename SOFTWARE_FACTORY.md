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

## Publish a 0.x.y release

1. Open a Mission Control ledger stream with
   `mission-control-tools factory open release-0-1-0 --require-check strict --require-check stage`
   (substitute the release number). Prepare a PR with the release version in `version.sbt`,
   a dated changelog entry, and updated installation examples. Keep the published module list
   in `scripts/release/verify.sh` aligned with the projects in `build.sbt`.
2. Run `mise run check` and `mise run release:prepare`. The latter builds local JARs and POMs,
   qualifies all three browser engines and drafts notes in `target/release-notes.md`. Review them
   against the changelog. Run `mise run release:stage -- 0.1.0` with GnuPG installed. This replaces
   the local sbt staging and bundle directories, uses a temporary signing key and checks all
   87 coordinates, including source and documentation JARs. Record the strict and stage results
   for the PR revision with `mission-control-tools factory record-evidence`. Check
   `mission-control-tools factory brief` before merging.
3. After the squash merge, close the ledger stream with the merge SHA and PR URL. Wait for the
   **CI** push run on that main SHA to pass. Dispatch **Release** on main with that full SHA
   and the version without a leading `v`. The default dry run only rehearses signing.
4. For publication, dispatch with `dry_run=false`. After another rehearsal a fresh runner uses
   the Actions secrets `PGP_SECRET` (armored or base64), `PGP_PASSPHRASE`, `SONATYPE_USERNAME`
   and `SONATYPE_PASSWORD`. It signs, verifies and runs `sonaRelease`. A separate job tags the
   same commit and creates the GitHub release using the changelog section.
5. Verify the tag and the published POMs on Maven Central. If upload status is unclear, check
   the Central Portal deployment before retrying. Published versions are immutable. If only
   GitHub finalization failed, rerun that failed job on the original run. It accepts an existing
   tag only at the same SHA. Never repeat the upload to repair release notes.
