---
sidebar_position: 14
---

# Authorize report access across boundaries (J4.1)

A report manager granted `reports.manage` on organization `North` with `Extent.Subtree` can read
reports in project `Atlas` under `North` when policy states `reports.manage` implies
`reports.read`. The same validated `Policy` snapshot and `Authority.decide` call guard hosted
commands, typed mediator senders, scoped request actors, unattended delegated agents, and
per-item streams across JVM, Scala.js, and Scala Native.

Run `mise run test:acceptance` to execute the end-to-end journey in `authorization.feature`
(wired in `AuthSteps.scala`).

## Keep sign-in distinct from API access

`SignInProvider[-S]` returns `Verification[Identity] < S`, while `AccessProvider[-S]` returns
`Verification[Access] < S`. Because `Identity` and `Access` are distinct types with no conversion,
the Scala compiler rejects passing a sign-in identity where `Authority.decide` expects verified
API access.

```scala
import kyo.{Access as _, Scope as _, *}
import moonrockz.lander.auth.*

val issuer = Issuer.parse("https://issuer.example").getOrThrow
val audience = Audience.parse("reports").getOrThrow
val profile = Profile(issuer, audience)
val ana = Principal(issuer, Subject.parse("ana").getOrThrow, Kind.Person)

val verified: Result[MappingError, Access] =
  profile.fromVerified(
    actor = ana,
    audience = audience,
    start = EpochSecond.of(10L),
    expiry = EpochSecond.of(20L),
    roles = Some(Structure.Value.Sequence(Chunk(Structure.Value.Str("manager")))),
    scope = Some(Structure.Value.Str("reports.read"))
  )
```

`Profile.fromVerified` enforces exact `(issuer, audience)` matching, a half-open `[start, expiry)`
validity window, strict RFC 6749 `scope-token` syntax, and atomic JSON claim validation. Neither
`MappingError` nor `Access.toString` retains raw credentials or claim strings.

## Build a validated policy snapshot

Declare entitlements, directed implications, same-tenant resource parents, grants, and optional
`groupRoles` mappings once in `Policy.create`. Invalid graphs (unknown endpoints, cycles,
duplicate resources, cross-tenant parent links, duplicate grant IDs, or wrong-issuer grants) fail
atomically with `PolicyError`.

```scala
val north = Resource(
  Tenant.parse("North").getOrThrow,
  ResourceKind.parse("org").getOrThrow,
  ResourceId.parse("North").getOrThrow
)
val atlas = Resource(
  Tenant.parse("North").getOrThrow,
  ResourceKind.parse("project").getOrThrow,
  ResourceId.parse("Atlas").getOrThrow
)
val read = Entitlement.parse("reports.read").getOrThrow
val manage = Entitlement.parse("reports.manage").getOrThrow

val policy: Result[PolicyError, Policy] =
  Policy.create(
    profile = profile,
    revision = Revision.parse("r1").getOrThrow,
    entitlements = Vector(manage, read),
    resources = Vector(atlas -> Some(north), north -> None),
    implications = Vector(manage -> read),
    grants = Vector(
      Grant(
        id = GrantId.parse("g-north").getOrThrow,
        actor = ana,
        resource = north,
        entitlement = manage,
        extent = Extent.Subtree
      )
    )
  )
```

For unattended `Kind.Agent` or `Kind.Service` work, set `grantor = Some(ana)` on the delegated
grant. Audit decisions record `actor` and `grantor` separately without ever transferring the
grantor's other rights to the worker.

## Enforce the same rule at every boundary

`Authority.decide` evaluates one `Request` at a supplied `EpochSecond` and returns a safe
`Decision` (`Outcome.Allow`, `Outcome.Deny`, or `Outcome.Indeterminate`). Only `Outcome.Allow`
passes `Decision.require` (pure) or `Decision.enforce` (`Abort[Forbidden]`).

Use `AuthGuard` in Kyo pipelines so protected effects run lazily only after enforcement succeeds:

```scala
val request = Request(read, atlas, Set(Scope.parse("reports.read").getOrThrow))

def runGuarded(
    currentAuthority: => Authority < Sync,
    provider: AccessProvider[Sync]
): String < (Sync & Abort[Forbidden]) =
  AuthGuard.protectWith(currentAuthority, provider, profile, request) {
    "report payload"
  }
```

For long-lived streams, call `AuthGuard.streamStep(currentAuthority, caller, request)(emitItem)`
before each item so mid-stream policy revocations or token expirations stop the stream before the
next item is emitted.

## Verify a custom provider with the TCK

Extend the focused cross-platform contracts in `moon-lander-auth-tck`:

- `moonrockz.lander.auth.tck.AccessProviderContract` for a JWT, opaque-token, or bearer
  `AccessProvider[Async]`.
- `moonrockz.lander.auth.tck.SignInProviderContract` for an OpenID Connect `SignInProvider[Async]`.
- `moonrockz.lander.auth.tck.AuthPolicyContract` for full policy, implication, hierarchy, and
  delegation semantics.
