# Tasks

## 1. Vertical Tracer Bullet & Domain Core (`moon-lander-auth`)

- [x] 1.1 Wire `auth` (`modules/auth`) and `authTck` (`modules/auth-tck`) cross-projects (JVM, Scala.js, Scala Native) in `build.sbt` — including `root.aggregate`, `acceptance.dependsOn(auth.jvm)`, `TestCountPlugin`, `checkTestCounts`, `kyo("kyo-core")`, `kyo("kyo-test-api")`, `kyoTestJsSettings` — and add both modules to `.config/mise/config.toml` (`test:jvm`, `test:js`, `test:native`).
- [x] 1.2 Implement zero-cost opaque domain identifiers (`Names.scala`: 12 opaque types with null-safe `parse`, `EpochSecond` with overflow-safe `fromInstant`, `NameField`, `NameError`, `Kind`, `Principal`, `Resource`) and distinct contravariant provider contracts (`Provider.scala`: `Profile`, `Identity`, `Verification`, `Claim`, `MappingError`, `Requirement`, encapsulated `Access` with redacted `toString`, `SignInProvider[-S]`, `AccessProvider[-S]`, `fromVerified`, `fromVerifiedTyped`).
- [x] 1.3 Implement encapsulated acyclic `Policy` graph validation (`Policy.scala`: `Extent`, `Grant`, `PolicyError`, two-pass resource validation, duplicate-safe iterative Kahn cycle detection, exact `Holds` evaluation, deterministic `GrantId` ordering) and single-witness evaluation (`Decision.scala`: `Request`, `Authority`, `Outcome`, `Reason`, `Forbidden`, `Decision`, `Authority.decide`).
- [x] 1.4 Implement lazy, audit-capable Kyo enforcement boundary helpers (`AuthGuard.scala`: `decide`, `decideNow`, `protect`, `protectWith`, `streamStep`).

## 2. Unit Tests, Property Laws & Reusable Cross-Platform TCKs

- [x] 2.1 Add `kyo-test` unit tests in `modules/auth/src/test` covering all 12 names (including `null` inputs), `EpochSecond.fromInstant` (negative pre-1970 nanos, `Instant.Min`/`Max`), RFC 6749 `Scope` edge cases, atomic `Profile.fromVerified`/`fromVerifiedTyped` validation, all 8 `PolicyError` cases (including two-pass resources, duplicate edges/entitlements/roles, undeclared `Holds`), all 13 `Reason` precedence paths (including `InsufficientScope` before grant lookup), valid-and-invalid canary secret `toString` checks, compile-time `Identity` vs `Access` separation (`typeCheckErrors`), deep-chain stack safety (5,000+ nodes), and lazy/virtual-clock `AuthGuard` boundaries.
- [x] 2.2 Add `kyo-test-prop` law suite (`AuthLaws.scala`) covering opaque identifier round-trips, RFC 6749 scope alphabet boundaries, order-independent deterministic single-witness selection across random DAG/tree policy pairs, and `Outcome`/`Reason` fail-closed laws.
- [x] 2.3 Implement focused reusable black-box TCK contracts in `modules/auth-tck` (`AuthPolicyContract`, `AccessProviderContract`, `SignInProviderContract`, all extending `Test[Async]`) and execute them across JVM, Scala.js, and Scala Native via `AuthTckTest.scala` (exercising both a JWT and an opaque-token test adapter).

## 3. User-Journey Acceptance BDD, Docs & Port Parity

- [x] 3.1 Add `authorization.feature` and `AuthSteps.scala` in `modules/acceptance` (and register J4.1 / `R130`–`R138` assertions in `CucumberAcceptanceTest.scala`), proving end-to-end J4.1 enforcement across `hosting`, `mediator`, `actors`, request-supplied target checks, and Kyo virtual-time streams.
- [x] 3.2 Update `openspec/port.yaml` (`authorization` -> `partial` with `moon-lander-auth` and `moon-lander-auth-tck`), `PORTING.md` (J4.1 evidence and divergences), `website/docs/journeys/authorization.md`, `website/docs/journeys/roadmap.md`, and `website/sidebars.ts`.

## 4. Verification, Review & Delivery

- [x] 4.1 Run independent code review, fix findings, run full `Strict` verification (`mise run check`, `mission-control-tools port check --source ../moon-lander`), sync/archive `add-authorization`, and open a PR to `main`.
