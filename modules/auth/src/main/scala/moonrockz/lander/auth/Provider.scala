package moonrockz.lander.auth

import kyo.{<, Result, Structure}

/** A claim category named in a mapping refusal without retaining the malformed value. */
enum Claim derives CanEqual:
  case Roles, Groups, Entitlements, Scopes

/** Atomic failure returned when mapping verified claims into `Access`. Never carries raw values. */
enum MappingError derives CanEqual:
  case WrongProfile
  case InvalidInterval
  case InvalidClaim(claim: Claim)

/** A verified fact that a conditional `Grant` may require in addition to
  * actor/resource/entitlement.
  */
enum Requirement derives CanEqual:
  case HasRole(role: Role)
  case InGroup(group: Group)
  case Holds(entitlement: Entitlement)

/** A sign-in result. Distinct from `Access` so sign-in cannot satisfy an API access requirement. */
final case class Identity(principal: Principal) derives CanEqual

/** Distinct boundary outcomes from authentication or access verification.
  *
  * Only `Verified` carries a value and permits further evaluation; `Missing`, `Rejected`, and
  * `Unavailable` all fail closed.
  */
enum Verification[+T] derives CanEqual:
  case Missing
  case Rejected
  case Unavailable
  case Verified(value: T)

/** Host boundary for completing an OpenID Connect sign-in transaction.
  *
  * Contravariant in the Kyo effect set `S` so pure (`Any`) and `Sync` providers plug directly into
  * `Async` callers.
  */
trait SignInProvider[-S]:
  def complete: Verification[Identity] < S

/** Host boundary for verifying OAuth 2.0 / workload API access evidence for a configured profile.
  *
  * Contravariant in the Kyo effect set `S` so pure (`Any`) and `Sync` providers plug directly into
  * `Async` callers.
  */
trait AccessProvider[-S]:
  def verify(profile: Profile, now: EpochSecond): Verification[Access] < S

/** Immutable, verified API or workload evidence for the half-open validity interval
  * `[start, expiry)`.
  *
  * Constructible only through `Profile.fromVerified` or `Profile.fromVerifiedTyped`. Its `toString`
  * is redacted so raw mapped claims, scopes, and entitlements cannot leak into logs or debug
  * output.
  */
final class Access private[auth] (
    val actor: Principal,
    private[auth] val audience: Audience,
    private[auth] val start: EpochSecond,
    val expiry: EpochSecond,
    private[auth] val facts: Set[Requirement],
    private[auth] val scopes: Set[Scope]
):
  private[auth] def hasFact(fact: Requirement): Boolean = facts.contains(fact)
  private[auth] def hasScope(scope: Scope): Boolean = scopes.contains(scope)

  override def toString: String = "Access(<redacted>)"

object Access:
  // Reference equality prevents probing private claims via an equality oracle while supporting
  // `Verification[Access]` comparisons under `-language:strictEquality`.
  given CanEqual[Access, Access] = CanEqual.derived

/** Configured trust profile pairing the expected issuer and target API audience. */
final case class Profile(issuer: Issuer, audience: Audience) derives CanEqual:

  /** Map verified Kyo JSON/schema claims (`Structure.Value`) into immutable `Access` evidence.
    *
    * Enforces exact profile matching, strict `[start, expiry)` interval, strict RFC 6749
    * space-delimited `scope`, and atomic validation of `roles`, `groups`, and `entitlements` string
    * arrays. Absent (`None`) optional claims contribute no facts; `Some(Structure.Value.Null)` is
    * rejected.
    */
  def fromVerified(
      actor: Principal,
      audience: Audience,
      start: EpochSecond,
      expiry: EpochSecond,
      roles: Option[Structure.Value] = None,
      groups: Option[Structure.Value] = None,
      entitlements: Option[Structure.Value] = None,
      scope: Option[Structure.Value] = None
  ): Result[MappingError, Access] =
    if this.issuer != actor.issuer || this.audience != audience then
      Result.fail(MappingError.WrongProfile)
    else if !(start < expiry) then Result.fail(MappingError.InvalidInterval)
    else
      val factsBuilder = Set.newBuilder[Requirement]
      for
        _ <- collectFacts(
          roles,
          Claim.Roles,
          s => Role.parse(s).map(Requirement.HasRole(_)),
          factsBuilder
        )
        _ <- collectFacts(
          groups,
          Claim.Groups,
          s => Group.parse(s).map(Requirement.InGroup(_)),
          factsBuilder
        )
        _ <- collectFacts(
          entitlements,
          Claim.Entitlements,
          s => Entitlement.parse(s).map(Requirement.Holds(_)),
          factsBuilder
        )
        parsedScopes <- parseScopeClaim(scope)
      yield new Access(
        actor = actor,
        audience = audience,
        start = start,
        expiry = expiry,
        facts = factsBuilder.result(),
        scopes = parsedScopes
      )
      end for
    end if
  end fromVerified

  /** Map already-parsed immutable Scala collections into verified `Access` evidence, enforcing the
    * same profile and validity-interval invariants.
    */
  def fromVerifiedTyped(
      actor: Principal,
      audience: Audience,
      start: EpochSecond,
      expiry: EpochSecond,
      roles: Set[Role] = Set.empty,
      groups: Set[Group] = Set.empty,
      entitlements: Set[Entitlement] = Set.empty,
      scopes: Set[Scope] = Set.empty
  ): Result[MappingError, Access] =
    if this.issuer != actor.issuer || this.audience != audience then
      Result.fail(MappingError.WrongProfile)
    else if !(start < expiry) then Result.fail(MappingError.InvalidInterval)
    else
      val facts =
        roles.map[Requirement](Requirement.HasRole(_)) ++
          groups.map[Requirement](Requirement.InGroup(_)) ++
          entitlements.map[Requirement](Requirement.Holds(_))
      Result.succeed(
        new Access(
          actor = actor,
          audience = audience,
          start = start,
          expiry = expiry,
          facts = facts,
          scopes = scopes
        )
      )

  private def collectFacts(
      input: Option[Structure.Value],
      field: Claim,
      parse: String => Result[NameError, Requirement],
      out: scala.collection.mutable.Builder[Requirement, Set[Requirement]]
  ): Result[MappingError, Unit] =
    input match
      case None => Result.unit
      case Some(Structure.Value.Sequence(items)) =>
        var i = 0
        var failure: Option[MappingError] = None
        while i < items.size && failure.isEmpty do
          items(i) match
            case Structure.Value.Str(name) if name != null =>
              parse(name) match
                case Result.Success(req) => out += req
                case _ => failure = Some(MappingError.InvalidClaim(field))
            case _ =>
              failure = Some(MappingError.InvalidClaim(field))
          i += 1
        failure.fold(Result.unit)(Result.fail)
      case Some(_) =>
        Result.fail(MappingError.InvalidClaim(field))

  private def parseScopeClaim(input: Option[Structure.Value]): Result[MappingError, Set[Scope]] =
    input match
      case None => Result.succeed(Set.empty)
      case Some(Structure.Value.Str(words)) if words != null =>
        // Use limit = -1 so leading, trailing, or consecutive spaces preserve empty segments and fail.
        val tokens = words.split(" ", -1)
        val out = Set.newBuilder[Scope]
        var i = 0
        var failed = false
        while i < tokens.length && !failed do
          Scope.parse(tokens(i)) match
            case Result.Success(s) => out += s
            case _ => failed = true
          i += 1
        if failed then Result.fail(MappingError.InvalidClaim(Claim.Scopes))
        else Result.succeed(out.result())
      case Some(_) =>
        Result.fail(MappingError.InvalidClaim(Claim.Scopes))
end Profile
