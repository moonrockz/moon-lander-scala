package moonrockz.lander.auth

import kyo.{<, Abort, Result}

/** One protected operation on a resolved resource, together with all required delegated scopes. */
final case class Request(
    entitlement: Entitlement,
    resource: Resource,
    scopes: Set[Scope] = Set.empty
) derives CanEqual

/** Current policy state supplied by the application before each protected effect. */
enum Authority derives CanEqual:
  case Current(policy: Policy)
  case MissingPolicy
  case Unavailable

  /** Evaluate `caller` and `request` against this authority snapshot at Unix timestamp `now`.
    *
    * Preserves exact evaluation precedence and populates safe audit references (`actor` when caller
    * is verified, `revision` when a current policy is present) even on refusal or indeterminate
    * outcomes.
    */
  def decide(caller: Verification[Access], request: Request, now: EpochSecond): Decision =
    val revision: Option[Revision] = this match
      case Authority.Current(policy) => Some(policy.revision)
      case _ => None
    val actor: Option[Principal] = caller match
      case Verification.Verified(access) => Some(access.actor)
      case _ => None

    def result(reason: Reason, via: Option[Grant] = None): Decision =
      Decision(
        reason = reason,
        entitlement = request.entitlement,
        resource = request.resource,
        actor = actor,
        grantor = via.flatMap(_.grantor),
        grant = via.map(_.id),
        revision = revision
      )

    caller match
      case Verification.Missing => result(Reason.MissingCredential)
      case Verification.Rejected => result(Reason.RejectedCredential)
      case Verification.Unavailable => result(Reason.ProviderUnavailable)
      case Verification.Verified(access) =>
        this match
          case Authority.MissingPolicy => result(Reason.NoPolicy)
          case Authority.Unavailable => result(Reason.AuthorityUnavailable)
          case Authority.Current(policy) =>
            if policy.profile.issuer != access.actor.issuer ||
              policy.profile.audience != access.audience
            then result(Reason.ProfileMismatch)
            else if now < access.start then result(Reason.NotYetValid)
            else if now >= access.expiry then result(Reason.Expired)
            else if !policy.hasEntitlement(request.entitlement) then result(Reason.UnknownOperation)
            else if !policy.hasResource(request.resource) then result(Reason.UnknownTarget)
            else if !request.scopes.forall(access.hasScope) then result(Reason.InsufficientScope)
            else
              val entries = policy.grantsFor(access.actor)
              if entries.isEmpty then result(Reason.NoCoveringGrant)
              else
                val covering = policy.covering(request.entitlement)
                var ancestorsCache: Option[Set[Resource]] = None
                def ancestors: Set[Resource] =
                  ancestorsCache match
                    case Some(set) => set
                    case None =>
                      val computed = policy.ancestorsOf(request.resource)
                      ancestorsCache = Some(computed)
                      computed

                var i = 0
                var matched: Option[Grant] = None
                while i < entries.length && matched.isEmpty do
                  val g = entries(i)
                  val entitlementMatches = covering.contains(g.entitlement)
                  val resourceMatches =
                    entitlementMatches && (
                      g.resource == request.resource ||
                        (g.extent == Extent.Subtree && ancestors.contains(g.resource))
                    )
                  val requirementMatches =
                    resourceMatches && g.requires.forall(policy.satisfies(access, _))
                  if requirementMatches then matched = Some(g)
                  i += 1

                matched match
                  case Some(grant) => result(Reason.GrantMatched, Some(grant))
                  case None => result(Reason.NoCoveringGrant)
              end if
    end match
  end decide
end Authority

/** High-level authorization outcome. Only `Allow` permits protected work. */
enum Outcome derives CanEqual:
  case Allow, Deny, Indeterminate

/** Stable decision reason codes. Never carries raw credentials or claim values. */
enum Reason derives CanEqual:
  case GrantMatched
  case MissingCredential
  case RejectedCredential
  case ProviderUnavailable
  case NoPolicy
  case AuthorityUnavailable
  case ProfileMismatch
  case NotYetValid
  case Expired
  case UnknownOperation
  case UnknownTarget
  case InsufficientScope
  case NoCoveringGrant

/** Safe typed refusal suitable for before-hooks and Kyo `Abort[Forbidden]`. */
final case class Forbidden(reason: Reason) derives CanEqual

/** Safe audit decision containing stable outcome/reason and non-sensitive references only. */
final case class Decision(
    reason: Reason,
    entitlement: Entitlement,
    resource: Resource,
    actor: Option[Principal],
    grantor: Option[Principal],
    grant: Option[GrantId],
    revision: Option[Revision]
) derives CanEqual:

  /** Absence of configured policy is `Deny`; infrastructure/provider failure is `Indeterminate`. */
  def outcome: Outcome =
    reason match
      case Reason.GrantMatched => Outcome.Allow
      case Reason.ProviderUnavailable | Reason.AuthorityUnavailable => Outcome.Indeterminate
      case _ => Outcome.Deny

  /** Only a positive `Allow` may start protected work. */
  def allowed: Boolean = outcome == Outcome.Allow

  /** Pure guard returning `Result.unit` when allowed or `Forbidden(reason)` otherwise. */
  def require: Result[Forbidden, Unit] =
    if allowed then Result.unit else Result.fail(Forbidden(reason))

  /** Kyo effect guard failing with `Abort[Forbidden]` before any protected effect runs. */
  def enforce: Unit < Abort[Forbidden] =
    if allowed then () else Abort.fail(Forbidden(reason))
end Decision
