package moonrockz.lander.auth.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.auth.*

/** Reusable black-box TCK for a single `SignInProvider[Async]` implementation (`R130`).
  *
  * Verifies that sign-in produces a verified `Identity`, distinguishes `Missing`, `Rejected`, and
  * `Unavailable` (such as missing host randomness/HTTP/clock capability), and never grants API
  * access without separate `AccessProvider` verification.
  */
abstract class SignInProviderContract extends Test[Async]:
  /** Expected `Identity` returned by `validSignIn`. */
  def expectedIdentity: Identity

  /** Sign-in provider completing a valid transaction (`Verification.Verified(expectedIdentity)`).
    */
  def validSignIn: SignInProvider[Async]

  /** Sign-in provider with no callback/session credential (`Verification.Missing`). */
  def missingSignIn: SignInProvider[Async]

  /** Sign-in provider rejecting invalid state/nonce/signature/expiry (`Verification.Rejected`). */
  def rejectedSignIn: SignInProvider[Async]

  /** Sign-in provider reporting a missing host capability or upstream outage
    * (`Verification.Unavailable`).
    */
  def unavailableSignIn: SignInProvider[Async]

  private def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  "R130 SignInProvider distinguishes Verified, Missing, Rejected, and Unavailable" in {
    for
      vOk <- validSignIn.complete
      vMissing <- missingSignIn.complete
      vRejected <- rejectedSignIn.complete
      vUnavailable <- unavailableSignIn.complete
    yield
      assert(vOk == Verification.Verified(expectedIdentity))
      assert(vMissing == Verification.Missing)
      assert(vRejected == Verification.Rejected)
      assert(vUnavailable == Verification.Unavailable)
  }

  "R130 successful sign-in alone does not authorize an API request" in {
    val audience = ok(Audience.parse("reports"))
    val profile = Profile(expectedIdentity.principal.issuer, audience)
    val read = ok(Entitlement.parse("reports.read"))
    val atlas = Resource(
      ok(Tenant.parse("North")),
      ok(ResourceKind.parse("project")),
      ok(ResourceId.parse("Atlas"))
    )
    val policy = ok(
      Policy.create(
        profile = profile,
        revision = ok(Revision.parse("r1")),
        entitlements = Vector(read),
        resources = Vector(atlas -> None),
        grants = Vector(Grant(ok(GrantId.parse("g1")), expectedIdentity.principal, atlas, read))
      )
    )
    val noAccessToken: AccessProvider[Async] = (_, _) => Verification.Missing

    for
      signedIn <- validSignIn.complete
      apiDecision <- AuthGuard.decide(
        Authority.Current(policy),
        noAccessToken,
        profile,
        Request(read, atlas),
        EpochSecond.of(10L)
      )
    yield
      assert(signedIn == Verification.Verified(expectedIdentity))
      assert(!apiDecision.allowed && apiDecision.reason == Reason.MissingCredential)
  }
end SignInProviderContract
