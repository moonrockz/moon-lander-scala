# Design

## Context

Upstream `moonrockz/moon-lander` (`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`) implements
`pkgs/core/authorization` as a zero-I/O core authorization engine (`names.mbt`, `provider.mbt`,
`policy.mbt`, `decision.mbt`) plus cross-boundary acceptance proofs across hosting, mediator,
actors, workers, and streams (`tests/authorization-acceptance/`).

`moon-lander-scala` already provides cross-platform `core`, `hosting`, `mediator`, `actors`, and
`eventing` on JVM, Scala.js, and Scala Native with Kyo `1.0.0-RC7` (including `kyo-schema-json`).

## Goals / Non-Goals

- **Goals:**
  - Preserve full behavioral and contractual equivalence with upstream `pkgs/core/authorization`
    (all 12 identifier types, RFC 6749 `Scope`, `Kind`, `Principal`, `Resource`, `Profile`,
    `Identity`, `Access`, `Verification`, atomic claim mapping, `Policy` graph validation,
    single-witness deterministic `Authority.decide`, all 13 `Reason` codes, `Outcome`, `Decision`,
    `Forbidden`, and safe non-leaking diagnostics).
  - Keep `moon-lander-auth` decoupled from `hosting`, `mediator`, `actors`, and `signalr` (depending
    only on `core`, `kyo("kyo-core")`, and `kyo("kyo-schema-json")`) so every boundary module — including future
    `signalr-authentication` (J3.3), plugins, and OpenRPC — can depend on it without cycles.
  - Provide idiomatic Scala 3 ADTs (`opaque type`, `enum`, immutable `final case class`), Kyo
    effectful provider traits (`SignInProvider[-S]`, `AccessProvider[-S]`) and enforcement helpers
    (`Decision.enforce`, `AuthGuard`), property laws (`kyo-test-prop`), reusable focused black-box
    TCKs (`moon-lander-auth-tck`), and JVM BDD acceptance tests (`cucumber-scala`).
- **Non-Goals:**
  - Concrete OIDC PKCE HTTP clients, JWT/Ed25519 signature libraries, or OAuth introspection
    transports (hosts supply `SignInProvider` and `AccessProvider` implementations).
  - SignalR server admission/streaming middleware (deferred to J3.3 `signalr-authentication`).
  - Mutable policy registries, background policy polling, or modifications to existing modules.

## Decisions

### AUTH-1. Owner — zero-cost opaque domain identifiers, safe Unix seconds, and confidentiality-first errors

Model all 12 domain identifiers as Scala 3 `opaque type X = String` (zero runtime allocation over
`String`, exact case-sensitive `CanEqual` and `Hash` via `String`, `.value: String` accessor):
`Issuer`, `Subject`, `Audience`, `Scope`, `Role`, `Group`, `Entitlement`, `Tenant`, `ResourceKind`,
`ResourceId`, `GrantId`, and `Revision`.

Model Unix-second timestamps as zero-allocation `opaque type EpochSecond = Long` with `.value: Long`,
comparison operators (`<`, `<=`, `>`, `>=`), `EpochSecond.of(seconds: Long)`, and:
```scala
def fromInstant(instant: kyo.Instant): EpochSecond =
  instant.toJava.getEpochSecond
```
`instant.toJava.getEpochSecond` is verified present across JVM, Scala.js, and Scala Native in Kyo
`1.0.0-RC7`, performs exact floor-division for pre-1970 timestamps with sub-second nanos, and never
overflows on `Instant.Min` or `Instant.Max`.

Smart constructors return `Result[NameError, T]` and guard against `null` (`text == null || text.isEmpty`)
so untrusted inputs never throw `NullPointerException`:
```scala
enum NameField derives CanEqual:
  case Issuer, Subject, Audience, Scope, Role, Group, Entitlement
  case Tenant, ResourceKind, ResourceId, GrantId, Revision

enum NameError derives CanEqual:
  case EmptyName(field: NameField)
  case InvalidScope
  case InvalidKind
```
`NameError` and `MappingError` NEVER capture untrusted raw strings, tokens, or claim values,
preventing secret leakage in logs, errors, or `toString`.

- `Scope.parse(text)`: `null` or empty string returns `EmptyName(NameField.Scope)`; any character
  outside RFC 6749 `scope-token` (`'!'`..`'~'` excluding `'"'` and `'\\'`) returns `InvalidScope`.
- `Kind` is `enum Kind derives CanEqual { case Person, Service, Agent }`; `Kind.parse` accepts
  exact lowercase `"person"`, `"service"`, `"agent"` and fails with `InvalidKind` for all other
  inputs including `null` (never defaulting unknown values to `Person`).

### AUTH-2. Call — compile-time separation of sign-in `Identity` and delegated `Access`

Keep `Identity(principal: Principal)` and `Access` as completely distinct types with no subtyping
or implicit conversion between them. `Authority.decide` accepts only `Verification[Access]`, making
passing a sign-in `Identity` where API access is required a compile-time error in Scala 3 (verified
mechanically via `scala.compiletime.testing.typeCheckErrors`).

Because Kyo's `<[+A, -S]` is contravariant in its effect set `S`, both provider traits MUST be
contravariant in `S` (`[-S]`), allowing pure (`Any`) and `Sync` providers to plug directly into
`Async` callers and TCKs without wrappers:
```scala
enum Verification[+T] derives CanEqual:
  case Missing, Rejected, Unavailable
  case Verified(value: T)

trait SignInProvider[-S]:
  def complete: Verification[Identity] < S

trait AccessProvider[-S]:
  def verify(profile: Profile, now: EpochSecond): Verification[Access] < S
```

`Access` is a `final class` with a `private[auth]` constructor exposing ONLY `val actor: Principal`
and `val expiry: EpochSecond` (`start`, `audience`, `facts`, and `scopes` remain `private[auth]`),
with `given CanEqual[Access, Access] = CanEqual.derived` (preserving reference equality so claims
cannot be probed via an equality oracle while supporting `Verification[Access]` equality under
`strictEquality`) and `override def toString: String = "Access(<redacted>)"`.

### AUTH-3. Call — atomic verified-claim mapping matching upstream RFC 6749 strictness

`Profile.fromVerified` accepts optional Kyo JSON/schema claims (`Option[Structure.Value]`):
```scala
def fromVerified(
    actor: Principal,
    audience: Audience,
    start: EpochSecond,
    expiry: EpochSecond,
    roles: Option[Structure.Value] = None,
    groups: Option[Structure.Value] = None,
    entitlements: Option[Structure.Value] = None,
    scope: Option[Structure.Value] = None
): Result[MappingError, Access]
```
Enforces:
1. Exact profile match: `profile.issuer == actor.issuer && profile.audience == audience`, else
   `MappingError.WrongProfile`.
2. Strict half-open validity interval `[start, expiry)`: `start < expiry`, else
   `MappingError.InvalidInterval`.
3. Optional list claims (`roles`, `groups`, `entitlements`): `None` contributes no facts; `Some(v)`
   MUST be `Structure.Value.Sequence` containing only non-null `Structure.Value.Str` elements that
   parse cleanly into non-empty domain values (duplicates are deduplicated).
   `Some(Structure.Value.Null)`, scalars, mixed sequences, or empty strings fail the entire mapping
   atomically with `MappingError.InvalidClaim(Claim.*)`.
4. Optional `scope`: `None` contributes no scopes; `Some(v)` MUST be a non-null
   `Structure.Value.Str(words)` where `words.split(" ", -1)` (preserving leading, trailing, and
   consecutive spaces) yields non-empty tokens that all pass `Scope.parse` (duplicates
   deduplicated), else `MappingError.InvalidClaim(Claim.Scopes)`.

For non-JSON adapters that already hold typed collections, `Profile.fromVerifiedTyped` enforces the
same `WrongProfile` and `InvalidInterval` checks over immutable `Set`s:
```scala
def fromVerifiedTyped(
    actor: Principal,
    audience: Audience,
    start: EpochSecond,
    expiry: EpochSecond,
    roles: Set[Role] = Set.empty,
    groups: Set[Group] = Set.empty,
    entitlements: Set[Entitlement] = Set.empty,
    scopes: Set[Scope] = Set.empty
): Result[MappingError, Access]
```

### AUTH-4. Call — encapsulated acyclic `Policy` graph validation and hot-path evaluation

`Policy` is a `final class` with a `private[auth]` constructor exposing only `val profile: Profile`,
`val revision: Revision`, and `override def toString: String = s"Policy(${revision.value})"` (no
`.copy`, no grant/principal/role graph leakage in `toString`).

`Policy.create(...)` validates snapshots atomically returning `Result[PolicyError, Policy]`:
1. Entitlement implication graph `(a, b)` (`a` implies `b`): deduplicate `entitlements`, verify both
   endpoints of each implication exist in declared `entitlements` (`UnknownEntitlement`), deduplicate
   edges per target when building reverse adjacency `stronger: Map[Entitlement, Vector[Entitlement]]`
   so Kahn in-degrees always match unique adjacency edges, and verify acyclicity with iterative
   Kahn's topological sort (`EntitlementCycle`).
2. Two-pass resource hierarchy `(child, parent)`:
   - Pass 1: load every `(child, parent)` into `parents`, failing immediately on any repeated
     `child` with `DuplicateResource` (even if the parent matches), so valid forward parent
     references `[(atlas, Some(north)), (north, None)]` succeed and duplicate precedence is exact.
   - Pass 2: for each `(child, Some(parent))`, check `child.tenant == parent.tenant` (`CrossTenant`)
     BEFORE `parents.contains(parent)` (`UnknownResource`), then verify acyclicity with iterative
     Kahn's sort (`ResourceCycle`).
3. Grants: verify `grant.actor.issuer == profile.issuer` (`WrongIssuer`), `grant.resource` in
   resources (`UnknownResource`), `grant.entitlement` in entitlements (`UnknownEntitlement`), and
   unique `grant.id` (`DuplicateGrant`). Do NOT require `e` inside `Grant.requires = Some(Holds(e))`
   to be declared in `policy.entitlements`, and evaluate `Holds(e)` strictly against `access.facts`
   without expanding policy implications (matching upstream `policy.mbt`). Sort each actor's grants
   by `grant.id.value.compareTo` (UTF-16 lexicographic order) so witness selection is deterministic
   and independent of input ordering.
4. `groupRoles: Seq[(Group, Role)]`: deduplicate into `groupsByRole: Map[Role, Set[Group]]` scoped
   exclusively to this policy snapshot.

**Performance & stack safety:**
- Kahn's topological sort, transitive entitlement covering BFS, and ancestor walks are strictly
  iterative (verified with 5,000+ node chains across JVM, Scala.js, and Scala Native).
- In `Authority.decide`, fast checks (`Verification`, `Authority`, `Profile`, `[start, expiry)`,
  entitlement existence, resource existence, scopes, actor grant lookup) short-circuit with zero
  collection allocations before computing `covering` or `ancestors`.
- `ancestors` is computed lazily only if the actor holds at least one `Extent.Subtree` grant whose
  resource differs from `request.resource`.

### AUTH-5. Call — exact decision precedence, safe evidence, and Kyo `AuthGuard`

`Authority.decide(caller: Verification[Access], request: Request, now: EpochSecond): Decision`
preserves upstream's exact precedence and audit-reference attachment:
- Populate `revision` whenever `Authority` is `Current(policy)` and `actor` whenever `caller` is
  `Verified(access)`, even on refusal or indeterminate outcomes.
- Evaluation order: `MissingCredential` -> `RejectedCredential` -> `ProviderUnavailable` ->
  `NoPolicy` -> `AuthorityUnavailable` -> `ProfileMismatch` -> `NotYetValid` (`now < start`) ->
  `Expired` (`now >= expiry`) -> `UnknownOperation` -> `UnknownTarget` -> `InsufficientScope`
  (precedes grant lookup even when the actor has zero grants) -> `NoCoveringGrant` / `GrantMatched`.
- Single-witness rule: one `Grant` must cover BOTH `request.entitlement` (via `covering`) AND
  `request.resource` (exact match or `Extent.Subtree` matching an ancestor) AND satisfy its
  optional `Requirement` (`HasRole` directly or via `groupRoles`, `InGroup`, `Holds`).
- `Decision.outcome`: `GrantMatched => Outcome.Allow`; `ProviderUnavailable | AuthorityUnavailable => Outcome.Indeterminate`;
  all other reasons => `Outcome.Deny`.
- `Decision.require: Result[Forbidden, Unit]` (pure) and `Decision.enforce: Unit < Abort[Forbidden]`
  (Kyo effectful).

`AuthGuard` provides explicit Kyo enforcement boundaries with lazy by-name effects (never evaluated
before `Decision.enforce`), optional audit callbacks (`onDecision`), and exact `Authority.decide`
precedence (always invoking `provider.verify` before consulting `authority` so credential failures
precede `NoPolicy`/`AuthorityUnavailable`):
```scala
object AuthGuard:
  def decide[S](
      authority: Authority,
      provider: AccessProvider[S],
      profile: Profile,
      request: Request,
      now: EpochSecond
  ): Decision < S

  def decideNow[S](
      authority: Authority,
      provider: AccessProvider[S],
      profile: Profile,
      request: Request
  ): Decision < (S & Sync)

  def protect[A, S](
      authority: Authority,
      caller: Verification[Access],
      request: Request,
      now: EpochSecond,
      onDecision: Decision => Unit < S = (_: Decision) => ()
  )(effect: => A < S): A < (S & Abort[Forbidden])

  def protectWith[A, S](
      currentAuthority: => Authority < S,
      provider: AccessProvider[S],
      profile: Profile,
      request: Request,
      onDecision: Decision => Unit < S = (_: Decision) => ()
  )(effect: => A < S): A < (S & Sync & Abort[Forbidden])

  def streamStep[A, S](
      currentAuthority: => Authority < S,
      caller: Verification[Access],
      request: Request,
      onDecision: Decision => Unit < S = (_: Decision) => ()
  )(emitItem: => A < S): A < (S & Sync & Abort[Forbidden])
```

### AUTH-6. Call — focused reusable cross-platform black-box TCKs and conformance evidence

Ship `moon-lander-auth-tck` (`modules/auth-tck`) cross-compiled on JVM, Scala.js, and Scala Native
with three focused, independently reusable `Test[Async]` contracts (so single-purpose providers
such as a JWT verifier, OAuth introspection client, or J3.3 SignalR authenticator extend only the
contract they implement):
- `AuthPolicyContract extends Test[Async]`: black-box contract verifying `R131`–`R137` (implication
  diamonds, resource inheritance & tenant isolation, single-witness grant selection, `[start, expiry)`
  boundaries, delegated unattended actor/grantor isolation, group-to-role scoping, atomic claim
  mapping, two-provider JWT-vs-opaque equivalence, and zero-leakage diagnostics).
- `AccessProviderContract extends Test[Async]`: abstract black-box contract for ONE
  `AccessProvider[Async]` under test (configured `Profile`, valid credential fixture, missing,
  rejected/wrong-profile/inactive, and unavailable fixtures) compared against a canonical
  `Profile.fromVerified` reference oracle.
- `SignInProviderContract extends Test[Async]`: abstract black-box contract for ONE
  `SignInProvider[Async]` under test (`Verified(Identity)`, `Missing`, `Rejected`, `Unavailable`,
  and verification that sign-in alone cannot authorize API access).
- `AuthLaws` (`kyo-test-prop` in `modules/auth`): property laws for opaque name round-trips,
  RFC 6749 `Scope` alphabet boundaries, order-independent deterministic single-witness selection
  over random DAG/tree policy pairs, and fail-closed `Outcome`/`Reason` invariants.
- `authorization.feature` (`cucumber-scala` in `modules/acceptance`): JVM vertical user-journey
  BDD specs proving reuse of one `Authority` across `hosting` embedded commands, `mediator`
  senders, `actors` request actors, request-supplied resource checks, and per-item streams with
  mid-stream revocation/expiry under Kyo virtual time.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Downstream callers mistakenly pass epoch milliseconds instead of seconds | Use zero-allocation `opaque type EpochSecond = Long` with explicit `EpochSecond.of` and overflow-safe `EpochSecond.fromInstant(Instant)` via `toJava.getEpochSecond` |
| `String.split(" ")` in JVM/Scala drops trailing empty strings (`"b "` would silently pass) | Always use `words.split(" ", -1)` and add explicit regression tests for `""`, `"a  b"`, `" a"`, `"b "`, `"a\tb"` |
| Concrete OIDC/PKCE/JWT HTTP verification is not in `moon-lander-auth` | Keep `authorization` at `status: partial` in `openspec/port.yaml`, document the exact boundary in `PORTING.md`, and ship focused `AccessProviderContract` and `SignInProviderContract` in `moon-lander-auth-tck` ready for concrete providers and J3.3 |
| Unintentional secret leakage through `toString` or eager side effects before authorization | Use redacted `final class` `Access`/`Policy` `toString`, test valid and invalid canary values, and evaluate `AuthGuard` protected effects lazily via by-name parameters after `Decision.enforce` |
