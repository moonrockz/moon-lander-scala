package moonrockz.lander.auth.tck

import kyo.{Scope as _, *}
import kyo.test.*
import moonrockz.lander.auth.*

/** Black-box policy, implication, hierarchy, delegation, and audit contract (`R130`–`R137`).
  *
  * Extend in any target suite (JVM, Scala.js, Scala Native) to prove full authorization semantics
  * exclusively through public `moon-lander-auth` APIs.
  */
abstract class AuthPolicyContract extends Test[Async]:
  /** Optional hook to wrap or supply an `Authority` around a constructed `Policy`. */
  def authorityOf(policy: Policy): Authority = Authority.Current(policy)

  protected def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  private val issuer = ok(Issuer.parse("https://issuer.example"))
  private val otherIssuer = ok(Issuer.parse("https://issuer-two.example"))
  private val audience = ok(Audience.parse("reports"))
  private val profile = Profile(issuer, audience)
  private val rev1 = ok(Revision.parse("r1"))
  private val northTenant = ok(Tenant.parse("North"))
  private val southTenant = ok(Tenant.parse("South"))
  private val orgKind = ok(ResourceKind.parse("org"))
  private val projectKind = ok(ResourceKind.parse("project"))
  private val folderKind = ok(ResourceKind.parse("folder"))
  private val north = Resource(northTenant, orgKind, ok(ResourceId.parse("North")))
  private val atlas = Resource(northTenant, projectKind, ok(ResourceId.parse("Atlas")))
  private val beta = Resource(northTenant, projectKind, ok(ResourceId.parse("Beta")))
  private val south = Resource(southTenant, projectKind, ok(ResourceId.parse("Atlas")))
  private val read = ok(Entitlement.parse("reports.read"))
  private val edit = ok(Entitlement.parse("reports.edit"))
  private val exportReports = ok(Entitlement.parse("reports.export"))
  private val manage = ok(Entitlement.parse("reports.manage"))
  private val prefix = ok(Entitlement.parse("reports"))
  private val scopeRead = ok(Scope.parse("reports.read"))
  private val ana = Principal(issuer, ok(Subject.parse("ana")), Kind.Person)
  private val anaAgent = Principal(issuer, ok(Subject.parse("ana")), Kind.Agent)
  private val anaService = Principal(issuer, ok(Subject.parse("ana")), Kind.Service)

  "R134 R135 R136 diamond implications, subtree inheritance, and single-witness boundaries" in {
    val policy = ok(
      Policy.create(
        profile = profile,
        revision = rev1,
        entitlements = Vector(manage, edit, exportReports, read, prefix),
        resources = Vector(
          atlas -> Some(north),
          beta -> Some(north),
          north -> None,
          south -> None
        ),
        implications = Vector(
          manage -> edit,
          edit -> read,
          manage -> exportReports,
          exportReports -> read
        ),
        grants = Vector(
          Grant(ok(GrantId.parse("g-north")), ana, north, manage, Extent.Subtree),
          Grant(ok(GrantId.parse("g-south")), ana, south, read, Extent.Exact),
          Grant(ok(GrantId.parse("g-prefix")), ana, beta, prefix, Extent.Exact)
        )
      )
    )
    val auth = authorityOf(policy)
    val caller = Verification.Verified(
      ok(
        profile.fromVerified(
          actor = ana,
          audience = audience,
          start = EpochSecond.of(10L),
          expiry = EpochSecond.of(20L),
          scope = Some(Structure.Value.Str("reports.read"))
        )
      )
    )

    val allowAtlas = auth.decide(caller, Request(read, atlas, Set(scopeRead)), EpochSecond.of(10L))
    assert(allowAtlas.allowed && allowAtlas.grant.contains(ok(GrantId.parse("g-north"))))

    // Cannot combine manage on North with read on South to manage/edit/export on South.
    Vector(manage, edit, exportReports).foreach { op =>
      assert(
        auth
          .decide(caller, Request(op, south), EpochSecond.of(15L))
          .reason == Reason.NoCoveringGrant
      )
    }

    // No name-prefix wildcard (`reports` does not cover `reports.read` when no edge exists).
    val prefixOnly = authorityOf(
      ok(
        Policy.create(
          profile = profile,
          revision = rev1,
          entitlements = Vector(prefix, read),
          resources = Vector(beta -> None),
          grants = Vector(Grant(ok(GrantId.parse("p")), ana, beta, prefix))
        )
      )
    )
    assert(
      prefixOnly
        .decide(caller, Request(read, beta), EpochSecond.of(15L))
        .reason == Reason.NoCoveringGrant
    )

    // No upward or lateral access from a subtree grant on Atlas.
    val atlasOnly = authorityOf(
      ok(
        Policy.create(
          profile = profile,
          revision = rev1,
          entitlements = Vector(read),
          resources =
            Vector(north -> None, atlas -> Some(north), beta -> Some(north), south -> None),
          grants = Vector(Grant(ok(GrantId.parse("a")), ana, atlas, read, Extent.Subtree))
        )
      )
    )
    assert(atlasOnly.decide(caller, Request(read, atlas), EpochSecond.of(15L)).allowed)
    Vector(north, beta, south).foreach { outside =>
      assert(!atlasOnly.decide(caller, Request(read, outside), EpochSecond.of(15L)).allowed)
    }

    // Exact grant on North does not descend to Atlas.
    val exactNorth = authorityOf(
      ok(
        Policy.create(
          profile = profile,
          revision = rev1,
          entitlements = Vector(read),
          resources = Vector(north -> None, atlas -> Some(north)),
          grants = Vector(Grant(ok(GrantId.parse("n")), ana, north, read, Extent.Exact))
        )
      )
    )
    assert(exactNorth.decide(caller, Request(read, north), EpochSecond.of(15L)).allowed)
    assert(!exactNorth.decide(caller, Request(read, atlas), EpochSecond.of(15L)).allowed)
  }

  "R132 R133 principal isolation, group-to-role mapping, and unattended delegation" in {
    val roleReader = ok(Role.parse("reader"))
    val groupTeam = ok(Group.parse("team"))
    val folder = Resource(northTenant, folderKind, ok(ResourceId.parse("inbox")))
    val opEdit = ok(Entitlement.parse("edit"))
    val opActivate = ok(Entitlement.parse("activate"))
    val opObserve = ok(Entitlement.parse("observe"))
    val opDisclose = ok(Entitlement.parse("disclose"))

    val policy = ok(
      Policy.create(
        profile = profile,
        revision = rev1,
        entitlements = Vector(read, opEdit, opActivate, opObserve, opDisclose),
        resources = Vector(atlas -> None, beta -> None, folder -> None),
        grants = Vector(
          Grant(ok(GrantId.parse("person-act")), ana, atlas, opActivate),
          Grant(
            ok(GrantId.parse("person-role")),
            ana,
            atlas,
            read,
            requires = Some(Requirement.HasRole(roleReader))
          ),
          Grant(ok(GrantId.parse("agent-edit")), anaAgent, atlas, opEdit, grantor = Some(ana)),
          Grant(ok(GrantId.parse("svc-watch")), anaService, folder, opObserve, grantor = Some(ana))
        ),
        groupRoles = Vector(groupTeam -> roleReader)
      )
    )
    val auth = authorityOf(policy)

    // Same subject across kinds (Person vs Agent vs Service) and issuers are isolated.
    val anaAccess = Verification.Verified(
      ok(
        profile.fromVerified(
          actor = ana,
          audience = audience,
          start = EpochSecond.of(10L),
          expiry = EpochSecond.of(20L),
          groups = Some(Structure.Value.Sequence(Chunk(Structure.Value.Str("team")))),
          scope = Some(Structure.Value.Str("reports.read"))
        )
      )
    )
    val agentAccess = Verification.Verified(
      ok(profile.fromVerifiedTyped(anaAgent, audience, EpochSecond.of(10L), EpochSecond.of(20L)))
    )
    val serviceAccess = Verification.Verified(
      ok(profile.fromVerifiedTyped(anaService, audience, EpochSecond.of(10L), EpochSecond.of(20L)))
    )
    val otherIssuerAccess = Verification.Verified(
      ok(
        Profile(otherIssuer, audience).fromVerifiedTyped(
          ana.copy(issuer = otherIssuer),
          audience,
          EpochSecond.of(10L),
          EpochSecond.of(20L),
          groups = Set(groupTeam)
        )
      )
    )

    // Group -> role mapping works only when explicitly configured on the active profile.
    assert(auth.decide(anaAccess, Request(read, atlas), EpochSecond.of(15L)).allowed)
    assert(
      auth
        .decide(otherIssuerAccess, Request(read, atlas), EpochSecond.of(15L))
        .reason == Reason.ProfileMismatch
    )
    val unmappedPolicy = authorityOf(
      ok(
        Policy.create(
          profile = profile,
          revision = rev1,
          entitlements = Vector(read),
          resources = Vector(atlas -> None),
          grants = Vector(
            Grant(
              ok(GrantId.parse("person-role-unmapped")),
              ana,
              atlas,
              read,
              requires = Some(Requirement.HasRole(roleReader))
            )
          )
        )
      )
    )
    assert(
      unmappedPolicy.decide(anaAccess, Request(read, atlas), EpochSecond.of(15L)).reason ==
        Reason.NoCoveringGrant
    )

    // Scope sharing the exact name of an entitlement ("reports.read") gives no access without a grant.
    val noGrantPolicy = authorityOf(
      ok(
        Policy.create(
          profile = profile,
          revision = rev1,
          entitlements = Vector(read),
          resources = Vector(atlas -> None)
        )
      )
    )
    assert(
      noGrantPolicy
        .decide(anaAccess, Request(read, atlas, Set(scopeRead)), EpochSecond.of(15L))
        .reason == Reason.NoCoveringGrant
    )

    // Requirement.InGroup matches only verified groups, never a same-named role (and vice versa).
    val teamRole = ok(Role.parse("team"))
    val groupReqPolicy = authorityOf(
      ok(
        Policy.create(
          profile = profile,
          revision = rev1,
          entitlements = Vector(read, opEdit),
          resources = Vector(atlas -> None),
          grants = Vector(
            Grant(
              ok(GrantId.parse("g-in-group")),
              ana,
              atlas,
              read,
              requires = Some(Requirement.InGroup(groupTeam))
            ),
            Grant(
              ok(GrantId.parse("g-has-role")),
              ana,
              atlas,
              opEdit,
              requires = Some(Requirement.HasRole(teamRole))
            )
          )
        )
      )
    )
    val roleOnlyAccess = Verification.Verified(
      ok(
        profile.fromVerifiedTyped(
          ana,
          audience,
          EpochSecond.of(10L),
          EpochSecond.of(20L),
          roles = Set(teamRole)
        )
      )
    )
    assert(groupReqPolicy.decide(anaAccess, Request(read, atlas), EpochSecond.of(15L)).allowed)
    assert(
      groupReqPolicy.decide(anaAccess, Request(opEdit, atlas), EpochSecond.of(15L)).reason ==
        Reason.NoCoveringGrant
    )
    assert(
      groupReqPolicy.decide(roleOnlyAccess, Request(read, atlas), EpochSecond.of(15L)).reason ==
        Reason.NoCoveringGrant
    )
    assert(
      groupReqPolicy.decide(roleOnlyAccess, Request(opEdit, atlas), EpochSecond.of(15L)).allowed
    )

    // Agent uses delegated grant with separate actor and grantor; does not inherit grantor's activate or sibling access.
    val delegated = auth.decide(agentAccess, Request(opEdit, atlas), EpochSecond.of(15L))
    assert(delegated.allowed)
    assert(delegated.actor.contains(anaAgent))
    assert(delegated.grantor.contains(ana))
    assert(delegated.grant.contains(ok(GrantId.parse("agent-edit"))))
    assert(delegated.revision.contains(rev1))
    assert(!auth.decide(agentAccess, Request(opActivate, atlas), EpochSecond.of(15L)).allowed)
    assert(!auth.decide(agentAccess, Request(opEdit, beta), EpochSecond.of(15L)).allowed)

    // Observation on folder does not grant disclosure.
    assert(auth.decide(serviceAccess, Request(opObserve, folder), EpochSecond.of(15L)).allowed)
    assert(
      auth
        .decide(serviceAccess, Request(opDisclose, folder), EpochSecond.of(15L))
        .reason == Reason.NoCoveringGrant
    )
  }

  "R130 equivalent JWT and opaque token providers produce identical decisions" in {
    val policy = ok(
      Policy.create(
        profile = profile,
        revision = rev1,
        entitlements = Vector(read, manage),
        resources = Vector(north -> None, atlas -> Some(north)),
        implications = Vector(manage -> read),
        grants = Vector(Grant(ok(GrantId.parse("g1")), ana, north, manage, Extent.Subtree))
      )
    )
    val auth = authorityOf(policy)
    val req = Request(read, atlas, Set(scopeRead))
    val now = EpochSecond.of(15L)

    val jwtProvider: AccessProvider[Any] = (p, _) =>
      p.fromVerified(
        actor = ana,
        audience = audience,
        start = EpochSecond.of(10L),
        expiry = EpochSecond.of(20L),
        roles = Some(Structure.Value.Sequence(Chunk(Structure.Value.Str("manager")))),
        scope = Some(Structure.Value.Str("reports.read"))
      ) match
        case Result.Success(a) => Verification.Verified(a)
        case _ => Verification.Rejected

    val opaqueProvider: AccessProvider[Any] = (p, _) =>
      p.fromVerifiedTyped(
        actor = ana,
        audience = audience,
        start = EpochSecond.of(10L),
        expiry = EpochSecond.of(20L),
        roles = Set(ok(Role.parse("manager"))),
        scopes = Set(scopeRead)
      ) match
        case Result.Success(a) => Verification.Verified(a)
        case _ => Verification.Rejected

    for
      dJwt <- AuthGuard.decide(auth, jwtProvider, profile, req, now)
      dOpaque <- AuthGuard.decide(auth, opaqueProvider, profile, req, now)
    yield
      assert(dJwt.allowed)
      assert(dJwt == dOpaque)
  }
end AuthPolicyContract
