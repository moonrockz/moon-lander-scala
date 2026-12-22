package moonrockz.lander.auth

import kyo.{Instant, Result}

/** Identifies which authorization name failed parsing without carrying untrusted text. */
enum NameField derives CanEqual:
  case Issuer, Subject, Audience, Scope, Role, Group, Entitlement
  case Tenant, ResourceKind, ResourceId, GrantId, Revision

/** Typed error returned when parsing an invalid authorization name or caller kind.
  *
  * Never retains raw untrusted input values so secrets cannot leak into diagnostics.
  */
enum NameError derives CanEqual:
  case EmptyName(field: NameField)
  case InvalidScope
  case InvalidKind

private[auth] object NonEmptyText:
  inline def check(text: String, field: NameField): Result[NameError, String] =
    if text == null || text.isEmpty then Result.fail(NameError.EmptyName(field))
    else Result.succeed(text)

/** The authority that issued an identity. Comparison is exact and case-sensitive. */
opaque type Issuer = String
object Issuer:
  given CanEqual[Issuer, Issuer] = CanEqual.derived
  def parse(text: String): Result[NameError, Issuer] = NonEmptyText.check(text, NameField.Issuer)
  extension (self: Issuer) def value: String = self

/** The subject local to an issuer. Comparison is exact and case-sensitive. */
opaque type Subject = String
object Subject:
  given CanEqual[Subject, Subject] = CanEqual.derived
  def parse(text: String): Result[NameError, Subject] = NonEmptyText.check(text, NameField.Subject)
  extension (self: Subject) def value: String = self

/** The API that accepts verified access evidence. Comparison is exact and case-sensitive. */
opaque type Audience = String
object Audience:
  given CanEqual[Audience, Audience] = CanEqual.derived
  def parse(text: String): Result[NameError, Audience] =
    NonEmptyText.check(text, NameField.Audience)
  extension (self: Audience) def value: String = self

/** Delegated OAuth 2.0 scope token matching the RFC 6749 `scope-token` alphabet (`!`-`~`, excluding
  * `"` and `\`). Comparison is exact and case-sensitive.
  */
opaque type Scope = String
object Scope:
  given CanEqual[Scope, Scope] = CanEqual.derived

  def parse(text: String): Result[NameError, Scope] =
    if text == null || text.isEmpty then Result.fail(NameError.EmptyName(NameField.Scope))
    else if isValidScopeToken(text, 0) then Result.succeed(text)
    else Result.fail(NameError.InvalidScope)

  @scala.annotation.tailrec
  private def isValidScopeToken(text: String, index: Int): Boolean =
    if index >= text.length then true
    else
      val ch = text.charAt(index)
      if ch < '!' || ch > '~' || ch == '"' || ch == '\\' then false
      else isValidScopeToken(text, index + 1)

  extension (self: Scope) def value: String = self
end Scope

/** An application role. Comparison is exact and case-sensitive. */
opaque type Role = String
object Role:
  given CanEqual[Role, Role] = CanEqual.derived
  def parse(text: String): Result[NameError, Role] = NonEmptyText.check(text, NameField.Role)
  extension (self: Role) def value: String = self

/** A group asserted by an issuer. Comparison is exact and case-sensitive. */
opaque type Group = String
object Group:
  given CanEqual[Group, Group] = CanEqual.derived
  def parse(text: String): Result[NameError, Group] = NonEmptyText.check(text, NameField.Group)
  extension (self: Group) def value: String = self

/** An application permission. Comparison is exact and case-sensitive. */
opaque type Entitlement = String
object Entitlement:
  given CanEqual[Entitlement, Entitlement] = CanEqual.derived
  def parse(text: String): Result[NameError, Entitlement] =
    NonEmptyText.check(text, NameField.Entitlement)
  extension (self: Entitlement) def value: String = self

/** The resource isolation boundary. Comparison is exact and case-sensitive. */
opaque type Tenant = String
object Tenant:
  given CanEqual[Tenant, Tenant] = CanEqual.derived
  def parse(text: String): Result[NameError, Tenant] = NonEmptyText.check(text, NameField.Tenant)
  extension (self: Tenant) def value: String = self

/** The kind of resource. Comparison is exact and case-sensitive. */
opaque type ResourceKind = String
object ResourceKind:
  given CanEqual[ResourceKind, ResourceKind] = CanEqual.derived
  def parse(text: String): Result[NameError, ResourceKind] =
    NonEmptyText.check(text, NameField.ResourceKind)
  extension (self: ResourceKind) def value: String = self

/** The local resource identifier. Comparison is exact and case-sensitive. */
opaque type ResourceId = String
object ResourceId:
  given CanEqual[ResourceId, ResourceId] = CanEqual.derived
  def parse(text: String): Result[NameError, ResourceId] =
    NonEmptyText.check(text, NameField.ResourceId)
  extension (self: ResourceId) def value: String = self

/** An opaque grant assignment identifier. Comparison is exact and case-sensitive. */
opaque type GrantId = String
object GrantId:
  given CanEqual[GrantId, GrantId] = CanEqual.derived
  def parse(text: String): Result[NameError, GrantId] = NonEmptyText.check(text, NameField.GrantId)
  extension (self: GrantId) def value: String = self

/** An opaque policy snapshot revision identifier. Comparison is exact and case-sensitive. */
opaque type Revision = String
object Revision:
  given CanEqual[Revision, Revision] = CanEqual.derived
  def parse(text: String): Result[NameError, Revision] =
    NonEmptyText.check(text, NameField.Revision)
  extension (self: Revision) def value: String = self

/** Unix timestamp in whole seconds (zero-allocation wrapper over `Long`). */
opaque type EpochSecond = Long
object EpochSecond:
  given CanEqual[EpochSecond, EpochSecond] = CanEqual.derived
  given Ordering[EpochSecond] = Ordering.Long

  def of(seconds: Long): EpochSecond = seconds

  /** Convert a Kyo `Instant` to whole Unix seconds using exact floor division (overflow-safe across
    * `Instant.Min`..`Instant.Max`).
    */
  def fromInstant(instant: Instant): EpochSecond = instant.toJava.getEpochSecond

  extension (self: EpochSecond)
    def value: Long = self
    def <(other: EpochSecond): Boolean = self < other
    def <=(other: EpochSecond): Boolean = self <= other
    def >(other: EpochSecond): Boolean = self > other
    def >=(other: EpochSecond): Boolean = self >= other
    def +(deltaSeconds: Long): EpochSecond = self + deltaSeconds
    def -(deltaSeconds: Long): EpochSecond = self - deltaSeconds
end EpochSecond

/** Caller classification; part of a `Principal`'s identity. */
enum Kind derives CanEqual:
  case Person, Service, Agent

object Kind:
  /** Parse an exact lowercase caller kind (`person`, `service`, `agent`). Unknown values never
    * default to `Person`.
    */
  def parse(text: String): Result[NameError, Kind] =
    text match
      case "person" => Result.succeed(Kind.Person)
      case "service" => Result.succeed(Kind.Service)
      case "agent" => Result.succeed(Kind.Agent)
      case _ => Result.fail(NameError.InvalidKind)

/** A stable caller identity. Same subject at another issuer or kind is a distinct principal. */
final case class Principal(issuer: Issuer, subject: Subject, kind: Kind) derives CanEqual

/** A target resource scoped to a tenant and kind. */
final case class Resource(tenant: Tenant, kind: ResourceKind, id: ResourceId) derives CanEqual
