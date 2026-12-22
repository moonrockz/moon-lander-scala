# Proposal

## Why

Applications need to enforce the same authorization rules at every entry point — hosted commands,
typed mediator senders, scoped actors, unattended background workers, and long-lived streams —
without duplicating permission graphs or letting sign-in identities masquerade as delegated API
access.

For example, a report manager granted `reports.manage` on `North` with subtree inheritance can read
reports in project `Atlas` under `North` when policy states `reports.manage` implies
`reports.read`, while an unattended worker granted only `edit` on `Atlas` by a person cannot inherit
the grantor's other rights or operate on sibling project `Beta`.

## What Changes

```mermaid
journey
    title J4.1 Authorize report access across application boundaries
    section Verify
      J4.1.verify Verify distinct sign-in identity and API access evidence: 5: Caller
      J4.1.model Build validated policy graph with implications, resources, and grants: 5: Developer
    section Delegate
      J4.1.delegate Authorize unattended agent or service work with distinct grantor: 5: Service
      J4.1.decide Evaluate single-witness decision and safe audit evidence: 5: Developer
    section Enforce
      J4.1.enforce Reuse one policy decision across host, mediator, actor, and stream boundaries: 5: Operator
```

## Capabilities

### New Capabilities

The pinned upstream source in `moonrockz/moon-lander` (`openspec/specs/authorization/spec.md`) at
commit `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` (recorded in `PORTING.md`):

- `authorization` provides strongly typed, immutable domain identifiers, distinct `SignInProvider`
  and `AccessProvider` boundaries, atomic verified-claim mapping (`Profile.fromVerified`), acyclic
  entitlement-implication and tenant-isolated resource-hierarchy policy snapshots, single-witness
  deterministic `Authority.decide` evaluation with safe audit `Decision` evidence, Kyo enforcement
  guards (`AuthGuard`), and a reusable cross-platform black-box TCK (`moon-lander-auth-tck`).

### Modified Capabilities

None. Existing modules (`core`, `hosting`, `mediator`, `actors`, `eventing`, `logging`, `config`)
retain their exact behavior when authorization is not installed.

## Tracking

Wave `J4-auth` (Journey `J4.1`), factory change `add-authorization`, requirements `R130`–`R138`.

## Impact

- **New sbt cross-projects (`JVM`, `Scala.js`, `Scala Native`, `CrossType.Pure`):**
  - `auth` (`modules/auth`, artifact `moon-lander-auth`): depends only on `core`, `kyo("kyo-core")`,
    and cross-platform `ujson` (`4.3.2`). Pure domain evaluation (`Names`, `Provider`, `Policy`,
    `Authority`, `Decision`) stays completely free of I/O, network, storage, and global clocks;
    Kyo effectful provider traits (`SignInProvider[S]`, `AccessProvider[S]`) and `AuthGuard` live
    at the explicit effect boundary.
  - `authTck` (`modules/auth-tck`, artifact `moon-lander-auth-tck`): depends on `auth` and
    `kyo("kyo-test-api")`, providing reusable black-box contract suites (`AuthPolicyContract`,
    `AccessProviderContract`, and `SignInProviderContract`) exercised on JVM, Scala.js, and Scala
    Native.
- **Updated JVM-only acceptance module (`modules/acceptance`):** depends on `auth.jvm` and adds
  `authorization.feature` (`cucumber-scala`) plus `AuthSteps.scala` verifying end-to-end reuse
  across hosted commands, mediator senders, scoped actors, and per-item streams.
- **Build, parity, and docs:** wire `auth` and `authTck` into `build.sbt` (including
  `TestCountPlugin` and `checkTestCounts`), `.config/mise/config.toml`, `openspec/port.yaml`
  (`status: partial` with documented scope), `PORTING.md`, `website/docs/journeys/authorization.md`,
  `website/docs/journeys/roadmap.md`, and `website/sidebars.ts`.
- **Out of scope:** concrete HTTP/OIDC PKCE clients, JWT cryptographic signature verification /
  JWKS fetching, OAuth 2.0 token introspection transports, SignalR hub admission/stream integration
  (deferred to Wave J3.3 `signalr-authentication` once SignalR server/client land), persistent
  policy stores, and changes to the locked 33-case `conformance/lock.json` kit.
