package moonrockz.lander.auth.tck

import kyo.{Scope as _, *}
import moonrockz.lander.auth.*

private object TckFixtures:
  def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  val issuer: Issuer = ok(Issuer.parse("https://issuer.example"))
  val audience: Audience = ok(Audience.parse("reports"))
  val profile: Profile = Profile(issuer, audience)
  val ana: Principal = Principal(issuer, ok(Subject.parse("ana")), Kind.Person)
  val scopeRead: Scope = ok(Scope.parse("reports.read"))
  val start: EpochSecond = EpochSecond.of(100L)
  val expiry: EpochSecond = EpochSecond.of(200L)

class AuthPolicyTckTest extends AuthPolicyContract

class JwtAccessProviderTckTest extends AccessProviderContract:
  override val profile: Profile = TckFixtures.profile
  override val actor: Principal = TckFixtures.ana
  override val validStart: EpochSecond = TckFixtures.start
  override val validExpiry: EpochSecond = TckFixtures.expiry
  override val grantedScope: Scope = TckFixtures.scopeRead

  // Models a spec-compliant JWT verifier that enforces nbf/exp and bound audience during verify.
  override val validProvider: AccessProvider[Async] = (p, now) =>
    Sync.defer {
      if now < validStart || now >= validExpiry then Verification.Rejected
      else
        p.fromVerified(
          actor = actor,
          audience = TckFixtures.audience,
          start = validStart,
          expiry = validExpiry,
          scope = Some(Structure.Value.Str(grantedScope.value))
        ) match
          case Result.Success(access) => Verification.Verified(access)
          case _ => Verification.Rejected
    }

  override val missingProvider: AccessProvider[Async] = (_, _) => Verification.Missing
  override val rejectedProvider: AccessProvider[Async] = (_, _) => Verification.Rejected
  override val unavailableProvider: AccessProvider[Async] = (_, _) => Verification.Unavailable
end JwtAccessProviderTckTest

class OpaqueAccessProviderTckTest extends AccessProviderContract:
  override val profile: Profile = TckFixtures.profile
  override val actor: Principal = TckFixtures.ana
  override val validStart: EpochSecond = TckFixtures.start
  override val validExpiry: EpochSecond = TckFixtures.expiry
  override val grantedScope: Scope = TckFixtures.scopeRead

  override val validProvider: AccessProvider[Async] = (p, _) =>
    Sync.defer {
      p.fromVerifiedTyped(
        actor = actor,
        audience = TckFixtures.audience,
        start = validStart,
        expiry = validExpiry,
        scopes = Set(grantedScope)
      ) match
        case Result.Success(access) => Verification.Verified(access)
        case _ => Verification.Rejected
    }

  override val missingProvider: AccessProvider[Async] = (_, _) => Verification.Missing
  override val rejectedProvider: AccessProvider[Async] = (_, _) => Verification.Rejected
  override val unavailableProvider: AccessProvider[Async] = (_, _) => Verification.Unavailable
end OpaqueAccessProviderTckTest

class SignInProviderTckTest extends SignInProviderContract:
  override val expectedIdentity: Identity = Identity(TckFixtures.ana)
  override val validSignIn: SignInProvider[Async] = new SignInProvider[Async]:
    def complete: Verification[Identity] < Async =
      Sync.defer(Verification.Verified(expectedIdentity))
  override val missingSignIn: SignInProvider[Async] = new SignInProvider[Async]:
    def complete: Verification[Identity] < Async = Verification.Missing
  override val rejectedSignIn: SignInProvider[Async] = new SignInProvider[Async]:
    def complete: Verification[Identity] < Async = Verification.Rejected
  override val unavailableSignIn: SignInProvider[Async] = new SignInProvider[Async]:
    def complete: Verification[Identity] < Async = Verification.Unavailable
