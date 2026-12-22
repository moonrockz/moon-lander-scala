# authorization Specification

## Purpose

Let applications check access to a resource with the same rules at each entry point — hosted
commands, typed mediator senders, scoped actors, unattended workers, and streams — using validated
policy snapshots, distinct sign-in and API access evidence, and safe audit decisions.

## ADDED Requirements

### Requirement: R130 Distinct sign-in and API access providers

The authorization module SHALL define independent `SignInProvider[-S]` and `AccessProvider[-S]`
contracts returning `Verification[Identity] < S` and `Verification[Access] < S` respectively, where
`Missing`, `Rejected`, `Unavailable`, and `Verified` are distinct outcomes and a sign-in `Identity`
CANNOT satisfy an `Access` requirement.

#### Scenario: J4.1.verify R130 Equivalent verified access

- **WHEN** one `AccessProvider` verifies a JWT and another verifies an active opaque token producing the same authorization facts
- **THEN** the same policy, resource, and time yield the same `Decision`

#### Scenario: J4.1.verify R130 Sign-in identity cannot authorize API access

- **WHEN** a caller completes `SignInProvider` with a valid `Identity` and no `Access` credential is supplied for the API
- **THEN** the API check rejects with `MissingCredential` and the type system prevents passing `Identity` as `Access`

#### Scenario: J4.1.verify R130 Distinct non-verified outcomes fail closed

- **WHEN** `AccessProvider` returns `Missing`, `Rejected`, or `Unavailable`
- **THEN** `Authority.decide` returns `MissingCredential` (`Deny`), `RejectedCredential` (`Deny`), or `ProviderUnavailable` (`Indeterminate`) respectively and runs no protected work

### Requirement: R131 Atomic verified-claim mapping and validity interval

When constructing `Access` via `Profile.fromVerified`, the module SHALL enforce exact issuer and
audience matching, a strict half-open validity interval `[start, expiry)`, strict RFC 6749
`scope-token` parsing, and atomic JSON claim parsing without retaining raw claim values or
credentials in any error or debug representation.

#### Scenario: J4.1.verify R131 Invalid claim shape fails atomically without leakage

- **WHEN** `roles`, `groups`, `entitlements`, or `scope` has a malformed JSON type, empty entry, extra space, or invalid RFC 6749 scope character
- **THEN** `Profile.fromVerified` fails atomically with `MappingError.InvalidClaim` and neither the error nor `toString` retains the raw claim text

#### Scenario: J4.1.verify R131 Wrong profile or non-positive validity interval

- **WHEN** `actor.issuer` or `audience` differs from `Profile`, or `start >= expiry`
- **THEN** `Profile.fromVerified` fails with `MappingError.WrongProfile` or `MappingError.InvalidInterval`

#### Scenario: J4.1.verify R131 Start of validity boundary

- **WHEN** otherwise valid `Access` is evaluated at `start - 1` and again at `start`
- **THEN** the first check returns `NotYetValid` (`Deny`) and the second returns `GrantMatched` (`Allow`)

### Requirement: R132 Caller identity isolation and explicit grant mapping

The module SHALL distinguish principals by `(Issuer, Subject, Kind)` across `Person`, `Service`,
and `Agent`, reject unknown caller kinds without defaulting to `Person`, and evaluate roles,
groups, group-to-role mappings, scopes, and entitlements separately per policy profile.

#### Scenario: J4.1.verify R132 Same subject at two issuers or kinds

- **WHEN** two issuers or two caller kinds (`Person`, `Service`, `Agent`) share the same subject text
- **THEN** a grant for one principal gives no access to the other

#### Scenario: J4.1.verify R132 Scope does not imply entitlement and unmapped groups give no role

- **WHEN** an `Access` token carries a `Scope` matching an entitlement name without a covering grant, or carries a `Group` without an explicit `groupRoles` mapping in the active `Policy`
- **THEN** access is refused with `NoCoveringGrant`

### Requirement: R133 Authority for unattended service and agent work

The module SHALL allow verified `Service` and `Agent` principals to be authorized without an
interactive session using delegated grants that record `actor` and `grantor` separately, without
transferring the grantor's other rights or treating workflow authorship or events as authority.

#### Scenario: J4.1.delegate R133 Delegated agent work stays within its grant

- **WHEN** a `Person` grants an `Agent` `edit` on `Atlas` and also holds `activate` on `Atlas`
- **THEN** the `Agent` is allowed `edit` on `Atlas` with `decision.actor` and `decision.grantor` both recorded, and is refused `activate` on `Atlas` and `edit` on sibling `Beta`

#### Scenario: J4.1.delegate R133 Observation is separate from disclosure

- **WHEN** a `Service` worker holds `observe` on a folder without a `disclose` grant
- **THEN** checking `disclose` fails with `NoCoveringGrant` before any data leaves the application

### Requirement: R134 Directed acyclic entitlement implications

When constructing a `Policy`, the module SHALL validate directed entitlement implications, expand
covering entitlements transitively across arbitrary acyclic graphs including diamonds, forbid
reverse or name-prefix matching, and reject unknown endpoints or cycles with typed `PolicyError`s.

#### Scenario: J4.1.model R134 Diamond implications without reverse or prefix matching

- **WHEN** `manage` implies `edit` and `export`, and both imply `read`
- **THEN** a `manage` grant covers `read`, a `read` grant does not cover `manage`, and an unlinked `reports` grant does not cover `reports.read`

#### Scenario: J4.1.model R134 Reject invalid implication graphs

- **WHEN** an implication references an undeclared entitlement or forms a self-loop or multi-node cycle
- **THEN** `Policy.create` fails with `PolicyError.UnknownEntitlement` or `PolicyError.EntitlementCycle` and produces no policy

### Requirement: R135 Tenant-isolated resource hierarchy and inheritance

When constructing a `Policy`, the module SHALL represent resources by `(Tenant, ResourceKind, ResourceId)`
with at most one parent in the same tenant, apply `Extent.Exact` grants only to the named resource
and `Extent.Subtree` grants to the named resource and its descendants, forbid upward or lateral
inheritance, and reject duplicates, cross-tenant links, missing parents, and cycles atomically.

#### Scenario: J4.1.model R135 Subtree inheritance versus exact and lateral boundaries

- **WHEN** `Atlas` and `Beta` are children of `North` in tenant `North` and `South` is in tenant `South`
- **THEN** an `Exact` grant on `North` does not cover `Atlas`, a `Subtree` grant on `North` covers `Atlas` and not `South`, and a `Subtree` grant on `Atlas` covers neither `North` nor `Beta`

#### Scenario: J4.1.model R135 Reject invalid resource hierarchies

- **WHEN** resource input duplicates a resource, links across tenants, references an absent parent, or forms a cycle
- **THEN** `Policy.create` fails with `DuplicateResource`, `CrossTenant`, `UnknownResource`, or `ResourceCycle`

### Requirement: R136 Deterministic single-witness access decision

When evaluating `Authority.decide`, the module SHALL require a current verified caller, all
requested scopes, and a single covering grant satisfying both the requested entitlement and target
resource (plus any grant `Requirement`), evaluate `[start, expiry)` against the supplied time, and
select the lexicographically smallest matching `GrantId` independently of input order.

#### Scenario: J4.1.decide R136 No combining unrelated grants

- **WHEN** a caller holds `manage` on `North` (`Subtree`) and `read` on `South` (`Exact`)
- **THEN** requesting `manage` on `South` fails with `NoCoveringGrant`

#### Scenario: J4.1.decide R136 Scope and expiry boundaries

- **WHEN** a request requires a delegated scope that is absent, or a covered caller calls at `expiry - 1` and again at `expiry`
- **THEN** the missing-scope call fails with `InsufficientScope`, the `expiry - 1` call returns `Allow`, and the call at `expiry` returns `Expired`

#### Scenario: J4.1.decide R136 Order-independent single grant witness

- **WHEN** multiple grants cover a request and policy inputs are reversed or permuted
- **THEN** `Authority.decide` consistently identifies the same lowest `GrantId` covering both entitlement and resource

### Requirement: R137 Safe decision audit evidence and indeterminate isolation

Every `Decision` SHALL carry a stable `Outcome` (`Allow`, `Deny`, `Indeterminate`), a stable
`Reason`, the requested `Entitlement` and `Resource`, and any available safe references (`actor`,
`grantor`, `grant`, `revision`), SHALL exclude raw credentials, claims, and resource payloads, and
SHALL permit protected work only when `outcome == Outcome.Allow`.

#### Scenario: J4.1.decide R137 Delegated audit references and indeterminate authority

- **WHEN** an agent succeeds via a delegated grant, then the authority becomes `Unavailable` after restart
- **THEN** the first `Decision` exposes `Allow`, `GrantMatched`, `actor`, `grantor`, `grant`, and `revision`, while the second exposes `Indeterminate`, `AuthorityUnavailable`, `actor`, and `None` for `grant`, `grantor`, and `revision`

#### Scenario: J4.1.decide R137 No credential or claim leakage in diagnostics

- **WHEN** a canary secret appears in valid or malformed claim inputs, policy grants, or refused evaluations
- **THEN** no `NameError`, `MappingError`, `Forbidden`, `Access.toString`, `Verification.toString`, `Policy.toString`, or `Decision.toString` contains the canary secret

### Requirement: R138 Reusable enforcement across application boundaries

Applications SHALL be able to enforce the same `Authority.decide` / `Decision.enforce` /
`AuthGuard` rules across hosted commands (`moon-lander-hosting`), typed mediator senders
(`moon-lander-mediator`), scoped actors (`moon-lander-actors`), and per-item streams, stopping
refused or indeterminate requests before their first protected effect while leaving unguarded
applications unchanged.

#### Scenario: J4.1.enforce R138 Zero protected effects across host, mediator, and actor boundaries

- **WHEN** a refused or indeterminate decision enters a guarded host command, mediator sender, or request actor
- **THEN** no protected handler executes and no state change is committed, whereas an unguarded sender continues to execute normally

#### Scenario: J4.1.enforce R138 Resource supplied by a request

- **WHEN** a verified caller admitted for `Atlas` submits a request targeting `Beta` outside its grant
- **THEN** the application refuses the operation before reading or mutating `Beta`

#### Scenario: J4.1.enforce R138 Current policy on queued work and mid-stream revocation or expiry

- **WHEN** a grant is revoked before queued actor work runs, or expires under Kyo virtual time between two stream items
- **THEN** the actor refuses the queued work under the new policy revision and the stream stops before emitting the next item
