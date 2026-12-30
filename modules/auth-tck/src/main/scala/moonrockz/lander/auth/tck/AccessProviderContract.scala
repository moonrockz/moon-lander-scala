package moonrockz.lander.auth.tck

import kyo.{Scope as _, *}
import kyo.test.*
import moonrockz.lander.auth.*

/** Reusable black-box TCK for a single `AccessProvider[Async]` implementation (`R130`, `R131`).
  *
  * Implementors supply concrete provider fixtures (for example JWT verification, OAuth 2.0
  * introspection, or a SignalR bearer authenticator) and this suite verifies their decisions
  * against a canonical `Profile.fromVerified` oracle across all boundary outcomes.
  */
abstract class AccessProviderContract extends Test[Async]:
  /** Expected trust profile configured for the API under test. */
  def profile: Profile

  /** Principal produced by `validProvider` for `profile`. */
  def actor: Principal

  /** Inclusive validity start for `validProvider`. */
  def validStart: EpochSecond

  /** Exclusive validity expiry for `validProvider`. */
  def validExpiry: EpochSecond

  /** Delegated scope included in `validProvider`. */
  def grantedScope: Scope

  /** Provider presenting a valid credential for
    * `(profile, actor, [validStart, validExpiry), grantedScope)`.
    */
  def validProvider: AccessProvider[Async]

  /** Provider with no credential present (`Verification.Missing`). */
  def missingProvider: AccessProvider[Async]

  /** Provider rejecting invalid signature, wrong issuer/audience, or inactive token
    * (`Verification.Rejected`).
    */
  def rejectedProvider: AccessProvider[Async]

  /** Provider whose backing verification authority/capability is unavailable
    * (`Verification.Unavailable`).
    */
  def unavailableProvider: AccessProvider[Async]

  private def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  private val read = ok(Entitlement.parse("reports.read"))
  private val atlas = Resource(
    ok(Tenant.parse("North")),
    ok(ResourceKind.parse("project")),
    ok(ResourceId.parse("Atlas"))
  )
  private val revision = ok(Revision.parse("tck-r1"))

  private def policy: Authority =
    Authority.Current(
      ok(
        Policy.create(
          profile = profile,
          revision = revision,
          entitlements = Vector(read),
          resources = Vector(atlas -> None),
          grants = Vector(Grant(ok(GrantId.parse("tck-g1")), actor, atlas, read))
        )
      )
    )

  "R130 R131 valid AccessProvider matches canonical oracle across [start, expiry)" in {
    val auth = policy
    val req = Request(read, atlas, Set(grantedScope))
    val oracle = Verification.Verified(
      ok(
        profile.fromVerifiedTyped(
          actor = actor,
          audience = profile.audience,
          start = validStart,
          expiry = validExpiry,
          scopes = Set(grantedScope)
        )
      )
    )
    val beforeStart = validStart - 1L
    val atStart = validStart
    val beforeExpiry = validExpiry - 1L
    val atExpiry = validExpiry

    for
      caller <- validProvider.verify(profile, atStart)
      dDirectBefore <- AuthGuard.decide(auth, validProvider, profile, req, beforeStart)
      dDirectStart <- AuthGuard.decide(auth, validProvider, profile, req, atStart)
      dDirectLast <- AuthGuard.decide(auth, validProvider, profile, req, beforeExpiry)
      dDirectExp <- AuthGuard.decide(auth, validProvider, profile, req, atExpiry)
    yield
      // Once verified, the Access carries exact [validStart, validExpiry) bounds for open connections/streams.
      val dBefore = auth.decide(caller, req, beforeStart)
      val dStart = auth.decide(caller, req, atStart)
      val dLast = auth.decide(caller, req, beforeExpiry)
      val dExp = auth.decide(caller, req, atExpiry)
      assert(
        dBefore == auth.decide(oracle, req, beforeStart) && dBefore.reason == Reason.NotYetValid
      )
      assert(dStart == auth.decide(oracle, req, atStart) && dStart.allowed)
      assert(dLast == auth.decide(oracle, req, beforeExpiry) && dLast.allowed)
      assert(dExp == auth.decide(oracle, req, atExpiry) && dExp.reason == Reason.Expired)

      // Direct verification outside [start, expiry) may reject in provider.verify (RejectedCredential)
      // or pass through to Authority.decide (NotYetValid / Expired); both must Deny.
      assert(
        !dDirectBefore.allowed && dDirectBefore.outcome == Outcome.Deny &&
          (dDirectBefore.reason == Reason.NotYetValid || dDirectBefore.reason == Reason.RejectedCredential)
      )
      assert(dDirectStart == dStart && dDirectStart.allowed)
      assert(dDirectLast == dLast && dDirectLast.allowed)
      assert(
        !dDirectExp.allowed && dDirectExp.outcome == Outcome.Deny &&
          (dDirectExp.reason == Reason.Expired || dDirectExp.reason == Reason.RejectedCredential)
      )
    end for
  }

  "R130 missing, rejected, and unavailable AccessProviders remain distinct and fail closed" in {
    val auth = policy
    val req = Request(read, atlas, Set(grantedScope))
    val now = validStart

    for
      dMissing <- AuthGuard.decide(auth, missingProvider, profile, req, now)
      dRejected <- AuthGuard.decide(auth, rejectedProvider, profile, req, now)
      dUnavailable <- AuthGuard.decide(auth, unavailableProvider, profile, req, now)
      runs <- AtomicInt.init(0)
      r1 <- Abort.run[Forbidden](
        missingProvider
          .verify(profile, now)
          .map(c => AuthGuard.protect(auth, c, req, now)(runs.incrementAndGet.unit))
      )
      r2 <- Abort.run[Forbidden](
        rejectedProvider
          .verify(profile, now)
          .map(c => AuthGuard.protect(auth, c, req, now)(runs.incrementAndGet.unit))
      )
      r3 <- Abort.run[Forbidden](
        unavailableProvider
          .verify(profile, now)
          .map(c => AuthGuard.protect(auth, c, req, now)(runs.incrementAndGet.unit))
      )
      effects <- runs.get
    yield
      assert(dMissing.reason == Reason.MissingCredential && dMissing.outcome == Outcome.Deny)
      assert(dRejected.reason == Reason.RejectedCredential && dRejected.outcome == Outcome.Deny)
      assert(
        dUnavailable.reason == Reason.ProviderUnavailable &&
          dUnavailable.outcome == Outcome.Indeterminate
      )
      assert(r1 == Result.fail(Forbidden(Reason.MissingCredential)))
      assert(r2 == Result.fail(Forbidden(Reason.RejectedCredential)))
      assert(r3 == Result.fail(Forbidden(Reason.ProviderUnavailable)))
      assert(effects == 0)
    end for
  }
end AccessProviderContract
