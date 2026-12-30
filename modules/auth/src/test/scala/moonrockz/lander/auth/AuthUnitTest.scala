package moonrockz.lander.auth

import kyo.{Access as _, Scope as _, *}
import kyo.test.*
import scala.compiletime.testing.typeCheckErrors
import moonrockz.lander.testkit.must

class AuthUnitTest extends Test[Async]:

  private val issuer = must(Issuer.parse("https://issuer.example"))
  private val otherIssuer = must(Issuer.parse("https://other.example"))
  private val audience = must(Audience.parse("reports"))
  private val profile = Profile(issuer, audience)
  private val revision = must(Revision.parse("r1"))
  private val tenantNorth = must(Tenant.parse("North"))
  private val tenantSouth = must(Tenant.parse("South"))
  private val kindOrg = must(ResourceKind.parse("org"))
  private val kindProject = must(ResourceKind.parse("project"))
  private val north = Resource(tenantNorth, kindOrg, must(ResourceId.parse("North")))
  private val atlas = Resource(tenantNorth, kindProject, must(ResourceId.parse("Atlas")))
  private val beta = Resource(tenantNorth, kindProject, must(ResourceId.parse("Beta")))
  private val south = Resource(tenantSouth, kindProject, must(ResourceId.parse("Atlas")))
  private val read = must(Entitlement.parse("reports.read"))
  private val manage = must(Entitlement.parse("reports.manage"))
  private val scopeRead = must(Scope.parse("reports.read"))
  private val ana = Principal(issuer, must(Subject.parse("ana")), Kind.Person)
  private val bot = Principal(issuer, must(Subject.parse("ana")), Kind.Agent)
  private val svc = Principal(issuer, must(Subject.parse("ana")), Kind.Service)

  private def jArr(values: String*): Structure.Value =
    Structure.Value.Sequence(Chunk.from(values.map(Structure.Value.Str(_))))

  private def jDecode(raw: String): Structure.Value =
    must(Json.decode[Structure.Value](raw))

  private def verified(
      actor: Principal = ana,
      start: Long = 10L,
      expiry: Long = 20L,
      roles: Option[Structure.Value] = Some(jArr("manager", "manager")),
      groups: Option[Structure.Value] = Some(jArr("team")),
      entitlements: Option[Structure.Value] = Some(jArr("mapped")),
      scope: Option[Structure.Value] = Some(Structure.Value.Str("reports.read other"))
  ): Verification[Access] =
    Verification.Verified(
      must(
        profile.fromVerified(
          actor = actor,
          audience = audience,
          start = EpochSecond.of(start),
          expiry = EpochSecond.of(expiry),
          roles = roles,
          groups = groups,
          entitlements = entitlements,
          scope = scope
        )
      )
    )

  "R131 opaque names reject empty and null inputs and round-trip case-sensitively" in {
    assert(must(Issuer.parse("A")).value == "A")
    assert(Issuer.parse("") == Result.fail(NameError.EmptyName(NameField.Issuer)))
    assert(Issuer.parse(null) == Result.fail(NameError.EmptyName(NameField.Issuer)))
    assert(must(Subject.parse("A")).value == "A")
    assert(Subject.parse("") == Result.fail(NameError.EmptyName(NameField.Subject)))
    assert(Subject.parse(null) == Result.fail(NameError.EmptyName(NameField.Subject)))
    assert(must(Audience.parse("A")).value == "A")
    assert(Audience.parse("") == Result.fail(NameError.EmptyName(NameField.Audience)))
    assert(Audience.parse(null) == Result.fail(NameError.EmptyName(NameField.Audience)))
    assert(must(Scope.parse("A")).value == "A")
    assert(Scope.parse("") == Result.fail(NameError.EmptyName(NameField.Scope)))
    assert(Scope.parse(null) == Result.fail(NameError.EmptyName(NameField.Scope)))
    assert(must(Role.parse("A")).value == "A")
    assert(Role.parse("") == Result.fail(NameError.EmptyName(NameField.Role)))
    assert(Role.parse(null) == Result.fail(NameError.EmptyName(NameField.Role)))
    assert(must(Group.parse("A")).value == "A")
    assert(Group.parse("") == Result.fail(NameError.EmptyName(NameField.Group)))
    assert(Group.parse(null) == Result.fail(NameError.EmptyName(NameField.Group)))
    assert(must(Entitlement.parse("A")).value == "A")
    assert(Entitlement.parse("") == Result.fail(NameError.EmptyName(NameField.Entitlement)))
    assert(Entitlement.parse(null) == Result.fail(NameError.EmptyName(NameField.Entitlement)))
    assert(must(Tenant.parse("A")).value == "A")
    assert(Tenant.parse("") == Result.fail(NameError.EmptyName(NameField.Tenant)))
    assert(Tenant.parse(null) == Result.fail(NameError.EmptyName(NameField.Tenant)))
    assert(must(ResourceKind.parse("A")).value == "A")
    assert(ResourceKind.parse("") == Result.fail(NameError.EmptyName(NameField.ResourceKind)))
    assert(ResourceKind.parse(null) == Result.fail(NameError.EmptyName(NameField.ResourceKind)))
    assert(must(ResourceId.parse("A")).value == "A")
    assert(ResourceId.parse("") == Result.fail(NameError.EmptyName(NameField.ResourceId)))
    assert(ResourceId.parse(null) == Result.fail(NameError.EmptyName(NameField.ResourceId)))
    assert(must(GrantId.parse("A")).value == "A")
    assert(GrantId.parse("") == Result.fail(NameError.EmptyName(NameField.GrantId)))
    assert(GrantId.parse(null) == Result.fail(NameError.EmptyName(NameField.GrantId)))
    assert(must(Revision.parse("A")).value == "A")
    assert(Revision.parse("") == Result.fail(NameError.EmptyName(NameField.Revision)))
    assert(Revision.parse(null) == Result.fail(NameError.EmptyName(NameField.Revision)))
  }

  "R131 Scope follows RFC 6749 scope-token alphabet exactly" in {
    Vector("!", "#", "[", "]", "~", "a:b", "reports.read").foreach { good =>
      assert(must(Scope.parse(good)).value == good)
    }
    Vector(" ", "\"", "\\", "\u007f", "é", "read write", "a\tb").foreach { bad =>
      assert(Scope.parse(bad) == Result.fail(NameError.InvalidScope))
    }
  }

  "R132 Kind.parse requires exact lowercase values and never defaults to Person" in {
    assert(Kind.parse("person") == Result.succeed(Kind.Person))
    assert(Kind.parse("service") == Result.succeed(Kind.Service))
    assert(Kind.parse("agent") == Result.succeed(Kind.Agent))
    Vector("", "Person", "SERVICE", "anonymous", null).foreach { bad =>
      assert(Kind.parse(bad) == Result.fail(NameError.InvalidKind))
    }
  }

  "R131 EpochSecond.fromInstant handles sub-second nanos, negative epochs, and Instant bounds" in {
    val pos = Instant.fromJava(java.time.Instant.ofEpochSecond(42L, 999_999_999L))
    val neg = Instant.fromJava(java.time.Instant.ofEpochSecond(-1L, 999_999_999L))
    assert(EpochSecond.fromInstant(pos) == EpochSecond.of(42L))
    assert(EpochSecond.fromInstant(neg) == EpochSecond.of(-1L))
    assert(EpochSecond.fromInstant(Instant.Min).value == Instant.Min.toJava.getEpochSecond)
    assert(EpochSecond.fromInstant(Instant.Max).value == Instant.Max.toJava.getEpochSecond)
  }

  "R131 R137 Profile.fromVerified fails atomically without leaking secrets" in {
    val canary = "super-secret-claim-value-991"
    val badLists: Vector[Structure.Value] = Vector(
      jDecode("1"),
      jDecode(s"""["$canary", 9]"""),
      jDecode("""[""]"""),
      Structure.Value.Sequence(Chunk(Structure.Value.Str(null))),
      jDecode(s""""$canary""""),
      jDecode("null")
    )
    badLists.foreach { bad =>
      val res = profile.fromVerified(
        actor = ana,
        audience = audience,
        start = EpochSecond.of(0L),
        expiry = EpochSecond.of(1L),
        roles = Some(bad)
      )
      assert(res == Result.fail(MappingError.InvalidClaim(Claim.Roles)))
      assert(!res.toString.contains(canary))
    }

    val badScopes: Vector[Structure.Value] = Vector(
      jDecode(""" "" """),
      jDecode(""" "a  b" """),
      jDecode(""" " a" """),
      jDecode(""" "b " """),
      jDecode(""" "a\tb" """),
      Structure.Value.Str(s"$canary \"bad\""),
      Structure.Value.Str(null),
      jDecode("""["a"]"""),
      jDecode("null")
    )
    badScopes.foreach { bad =>
      val res = profile.fromVerified(
        actor = ana,
        audience = audience,
        start = EpochSecond.of(0L),
        expiry = EpochSecond.of(1L),
        scope = Some(bad)
      )
      assert(res == Result.fail(MappingError.InvalidClaim(Claim.Scopes)))
      assert(!res.toString.contains(canary))
    }

    assert(
      profile.fromVerified(
        actor = ana,
        audience = audience,
        start = EpochSecond.of(0L),
        expiry = EpochSecond.of(1L),
        groups = Some(jDecode("[false]"))
      ) == Result.fail(MappingError.InvalidClaim(Claim.Groups))
    )
    assert(
      profile.fromVerified(
        actor = ana,
        audience = audience,
        start = EpochSecond.of(0L),
        expiry = EpochSecond.of(1L),
        entitlements = Some(jDecode("42"))
      ) == Result.fail(MappingError.InvalidClaim(Claim.Entitlements))
    )

    Vector(0L, -1L).foreach { exp =>
      assert(
        profile.fromVerified(
          actor = ana,
          audience = audience,
          start = EpochSecond.of(0L),
          expiry = EpochSecond.of(exp)
        ) == Result.fail(MappingError.InvalidInterval)
      )
      assert(
        profile.fromVerifiedTyped(
          actor = ana,
          audience = audience,
          start = EpochSecond.of(0L),
          expiry = EpochSecond.of(exp)
        ) == Result.fail(MappingError.InvalidInterval)
      )
    }

    Vector(
      Profile(otherIssuer, audience),
      Profile(issuer, must(Audience.parse("REPORTS")))
    ).foreach { wrong =>
      assert(
        wrong.fromVerified(
          actor = ana,
          audience = audience,
          start = EpochSecond.of(0L),
          expiry = EpochSecond.of(1L)
        ) == Result.fail(MappingError.WrongProfile)
      )
      assert(
        wrong.fromVerifiedTyped(
          actor = ana,
          audience = audience,
          start = EpochSecond.of(0L),
          expiry = EpochSecond.of(1L)
        ) == Result.fail(MappingError.WrongProfile)
      )
    }
  }

  "R137 valid Access, Verification, Policy, Decision, and Forbidden never leak canary claims" in {
    val secretRole = "canary-role-secret-42"
    val secretGroup = "canary-group-secret-42"
    val secretEnt = "canary-ent-secret-42"
    val secretScope = "canary-scope-secret-42"
    val access = must(
      profile.fromVerified(
        actor = ana,
        audience = audience,
        start = EpochSecond.of(10L),
        expiry = EpochSecond.of(20L),
        roles = Some(jArr(secretRole)),
        groups = Some(jArr(secretGroup)),
        entitlements = Some(jArr(secretEnt)),
        scope = Some(Structure.Value.Str(secretScope))
      )
    )
    val policy = must(
      Policy.create(
        profile = profile,
        revision = revision,
        entitlements = Vector(read),
        resources = Vector(atlas -> None),
        grants = Vector(
          Grant(
            id = must(GrantId.parse("g1")),
            actor = ana,
            resource = atlas,
            entitlement = read,
            requires = Some(Requirement.HasRole(must(Role.parse(secretRole))))
          )
        ),
        groupRoles = Vector(must(Group.parse(secretGroup)) -> must(Role.parse(secretRole)))
      )
    )
    val verifiedAccess: Verification[Access] = Verification.Verified(access)
    val allowDecision = Authority
      .Current(policy)
      .decide(
        verifiedAccess,
        Request(read, atlas, Set(must(Scope.parse(secretScope)))),
        EpochSecond.of(10L)
      )
    val denyDecision = Authority
      .Current(policy)
      .decide(
        verifiedAccess,
        Request(read, atlas, Set(scopeRead)),
        EpochSecond.of(10L)
      )
    val forbidden = denyDecision.require.failure.get

    assert(allowDecision.allowed)
    assert(!denyDecision.allowed)
    assert(verifiedAccess != Verification.Missing)
    val rendered = Vector(
      access.toString,
      verifiedAccess.toString,
      policy.toString,
      allowDecision.toString,
      denyDecision.toString,
      forbidden.toString
    ).mkString("\n")
    Vector(secretRole, secretGroup, secretEnt, secretScope).foreach { canary =>
      assert(!rendered.contains(canary), s"Leaked canary '$canary' in:\n$rendered")
    }
  }

  "R130 compile-time type safety rejects passing Verification[Identity] to Authority.decide" in {
    val errors = typeCheckErrors(
      """
      import moonrockz.lander.auth.*
      def bad(auth: Authority, id: Verification[Identity], req: Request, now: EpochSecond) =
        auth.decide(id, req, now)
      """
    )
    assert(errors.nonEmpty)
  }

  "R134 R135 Policy.create rejects all 8 error classes and handles two-pass, duplicates, and Holds" in {
    val otherEnt = must(Entitlement.parse("other"))
    val grant = Grant(must(GrantId.parse("g1")), ana, atlas, read)

    def rejects(
        resources: Seq[(Resource, Option[Resource])],
        edges: Seq[(Entitlement, Entitlement)],
        grants: Seq[Grant],
        expected: PolicyError
    )(using AssertScope): Unit =
      val res = Policy.create(
        profile = profile,
        revision = revision,
        entitlements = Vector(read, manage),
        resources = resources,
        implications = edges,
        grants = grants
      )
      assert(res == Result.fail(expected), s"Expected $expected, got $res")
    end rejects

    rejects(Nil, Vector(read -> otherEnt), Nil, PolicyError.UnknownEntitlement)
    rejects(Nil, Vector(otherEnt -> read), Nil, PolicyError.UnknownEntitlement)
    rejects(Nil, Vector(read -> read), Nil, PolicyError.EntitlementCycle)
    rejects(Nil, Vector(manage -> read, read -> manage), Nil, PolicyError.EntitlementCycle)
    rejects(Vector(atlas -> None, atlas -> None), Nil, Nil, PolicyError.DuplicateResource)
    // Duplicate resource takes precedence even when an earlier entry points to an unknown parent.
    rejects(
      Vector(atlas -> Some(north), atlas -> Some(beta)),
      Nil,
      Nil,
      PolicyError.DuplicateResource
    )
    rejects(Vector(atlas -> Some(north)), Nil, Nil, PolicyError.UnknownResource)
    // CrossTenant takes precedence over UnknownResource even when the foreign parent is absent.
    rejects(Vector(atlas -> Some(south)), Nil, Nil, PolicyError.CrossTenant)
    rejects(Vector(atlas -> Some(south), south -> None), Nil, Nil, PolicyError.CrossTenant)
    // Pass 2 validates in input order: first failing entry determines CrossTenant vs UnknownResource.
    rejects(
      Vector(beta -> Some(north), atlas -> Some(south)),
      Nil,
      Nil,
      PolicyError.UnknownResource
    )
    rejects(
      Vector(atlas -> Some(south), beta -> Some(north)),
      Nil,
      Nil,
      PolicyError.CrossTenant
    )
    rejects(Vector(atlas -> Some(atlas)), Nil, Nil, PolicyError.ResourceCycle)
    rejects(Vector(atlas -> Some(north), north -> Some(atlas)), Nil, Nil, PolicyError.ResourceCycle)
    rejects(Nil, Nil, Vector(grant), PolicyError.UnknownResource)
    rejects(Vector(atlas -> None), Nil, Vector(grant, grant), PolicyError.DuplicateGrant)
    rejects(
      Vector(atlas -> None),
      Nil,
      Vector(grant.copy(entitlement = otherEnt)),
      PolicyError.UnknownEntitlement
    )
    rejects(
      Vector(atlas -> None),
      Nil,
      Vector(grant.copy(actor = ana.copy(issuer = otherIssuer))),
      PolicyError.WrongIssuer
    )

    // Duplicate entitlements, duplicate implications, duplicate groupRoles, forward parent ref,
    // and Holds(undeclaredEntitlement) must all succeed cleanly without implication expansion on Holds.
    val undeclaredFact = must(Entitlement.parse("external.claim"))
    val policy = must(
      Policy.create(
        profile = profile,
        revision = revision,
        entitlements = Vector(read, read, manage),
        resources = Vector(atlas -> Some(north), north -> None),
        implications = Vector(manage -> read, manage -> read),
        grants = Vector(
          Grant(
            must(GrantId.parse("g-holds")),
            ana,
            atlas,
            read,
            requires = Some(Requirement.Holds(undeclaredFact))
          ),
          Grant(
            must(GrantId.parse("g-holds-implied")),
            bot,
            atlas,
            read,
            requires = Some(Requirement.Holds(read))
          )
        ),
        groupRoles = Vector(
          must(Group.parse("team")) -> must(Role.parse("reader")),
          must(Group.parse("team")) -> must(Role.parse("reader"))
        )
      )
    )
    val anaWithFact = verified(entitlements = Some(jArr("external.claim")))
    val botWithManageFact = verified(actor = bot, entitlements = Some(jArr("reports.manage")))
    assert(
      Authority
        .Current(policy)
        .decide(anaWithFact, Request(read, atlas), EpochSecond.of(10L))
        .allowed
    )
    // Holds(read) checks exact fact membership — holding "reports.manage" does NOT satisfy Holds(read).
    assert(
      Authority
        .Current(policy)
        .decide(botWithManageFact, Request(read, atlas), EpochSecond.of(10L))
        .reason ==
        Reason.NoCoveringGrant
    )
  }

  "R136 R137 Authority.decide follows exact 13-reason precedence and populates actor/revision" in {
    val policy = must(
      Policy.create(
        profile = profile,
        revision = revision,
        entitlements = Vector(read, manage),
        resources = Vector(north -> None, atlas -> Some(north)),
        implications = Vector(manage -> read),
        grants = Vector(Grant(must(GrantId.parse("g1")), ana, north, manage, Extent.Subtree))
      )
    )
    val current = Authority.Current(policy)
    val req = Request(read, atlas, Set(scopeRead))
    val caller = verified()
    val now = EpochSecond.of(10L)

    val missing = current.decide(Verification.Missing, req, now)
    assert(missing.reason == Reason.MissingCredential && missing.outcome == Outcome.Deny)
    assert(missing.actor.isEmpty && missing.revision.contains(revision))

    val rejected = current.decide(Verification.Rejected, req, now)
    assert(rejected.reason == Reason.RejectedCredential && rejected.outcome == Outcome.Deny)
    assert(rejected.revision.contains(revision))

    val providerDown = current.decide(Verification.Unavailable, req, now)
    assert(
      providerDown.reason == Reason.ProviderUnavailable && providerDown.outcome == Outcome.Indeterminate
    )
    assert(providerDown.revision.contains(revision))

    val noPolicy = Authority.MissingPolicy.decide(caller, req, now)
    assert(noPolicy.reason == Reason.NoPolicy && noPolicy.outcome == Outcome.Deny)
    assert(noPolicy.actor.contains(ana) && noPolicy.revision.isEmpty)

    val authDown = Authority.Unavailable.decide(caller, req, now)
    assert(
      authDown.reason == Reason.AuthorityUnavailable && authDown.outcome == Outcome.Indeterminate
    )
    assert(authDown.actor.contains(ana) && authDown.revision.isEmpty)

    val otherProfile = Profile(issuer, must(Audience.parse("billing")))
    val wrongAud = Verification.Verified(
      must(
        otherProfile.fromVerifiedTyped(
          ana,
          must(Audience.parse("billing")),
          EpochSecond.of(10L),
          EpochSecond.of(20L)
        )
      )
    )
    assert(current.decide(wrongAud, req, now).reason == Reason.ProfileMismatch)

    assert(current.decide(caller, req, EpochSecond.of(9L)).reason == Reason.NotYetValid)
    assert(current.decide(caller, req, EpochSecond.of(10L)).reason == Reason.GrantMatched)
    assert(current.decide(caller, req, EpochSecond.of(19L)).reason == Reason.GrantMatched)
    assert(current.decide(caller, req, EpochSecond.of(20L)).reason == Reason.Expired)

    assert(
      current.decide(caller, Request(must(Entitlement.parse("unknown")), atlas), now).reason ==
        Reason.UnknownOperation
    )
    assert(current.decide(caller, Request(read, south), now).reason == Reason.UnknownTarget)

    // InsufficientScope must precede grant lookup even when actor (svc) has zero grants.
    val svcCaller = verified(actor = svc, scope = Some(Structure.Value.Str("other")))
    assert(current.decide(svcCaller, req, now).reason == Reason.InsufficientScope)
    assert(current.decide(svcCaller, Request(read, atlas), now).reason == Reason.NoCoveringGrant)
  }

  "R134 R135 deep chains (5000 nodes) stay stack-safe across JVM, JS, and Native" in {
    val depth = 5000
    val ents = Vector.tabulate(depth)(i => must(Entitlement.parse(s"e$i")))
    val entEdges = Vector.tabulate(depth - 1)(i => ents(i) -> ents(i + 1))
    val resList =
      Vector.tabulate(depth)(i =>
        Resource(tenantNorth, kindProject, must(ResourceId.parse(s"r$i")))
      )
    val resLinks =
      Vector.tabulate(depth)(i => resList(i) -> (if i == 0 then None else Some(resList(i - 1))))
    val policy = must(
      Policy.create(
        profile = profile,
        revision = revision,
        entitlements = ents,
        resources = resLinks,
        implications = entEdges,
        grants =
          Vector(Grant(must(GrantId.parse("root")), ana, resList.head, ents.head, Extent.Subtree))
      )
    )
    val d = Authority
      .Current(policy)
      .decide(
        verified(),
        Request(ents.last, resList.last),
        EpochSecond.of(10L)
      )
    assert(d.allowed && d.grant.contains(must(GrantId.parse("root"))))
  }

  "R138 AuthGuard is lazy, preserves provider precedence, audits, and re-checks streams under virtual time" in
    Clock.withTimeControl { control =>
      val grant = Grant(must(GrantId.parse("g1")), ana, atlas, read, grantor = Some(ana))
      val allowPolicy = must(
        Policy.create(
          profile = profile,
          revision = revision,
          entitlements = Vector(read),
          resources = Vector(atlas -> None),
          grants = Vector(grant)
        )
      )
      val emptyPolicy = must(
        Policy.create(
          profile = profile,
          revision = must(Revision.parse("r2")),
          entitlements = Vector(read),
          resources = Vector(atlas -> None)
        )
      )
      val caller = verified(start = 10L, expiry = 20L)
      val req = Request(read, atlas)

      val providerUnavailable: AccessProvider[Any] = (_, _) => Verification.Unavailable
      val providerValid: AccessProvider[Any] = (_, _) => caller
      var eagerEvaluated = false

      for
        _ <- control.set(Instant.fromJava(java.time.Instant.ofEpochSecond(15L)))
        // ProviderUnavailable must precede MissingPolicy / AuthorityUnavailable.
        d1 <- AuthGuard.decide(
          Authority.MissingPolicy,
          providerUnavailable,
          profile,
          req,
          EpochSecond.of(15L)
        )
        d2 <- AuthGuard.decideNow(Authority.Unavailable, providerUnavailable, profile, req)
        // Lazy by-name effect must never execute synchronous eager code on Deny or Indeterminate.
        auditLog <- AtomicRef.init(Vector.empty[Reason])
        refused <- Abort.run[Forbidden](
          AuthGuard.protect(
            Authority.Current(emptyPolicy),
            caller,
            req,
            EpochSecond.of(15L),
            onDecision = d => auditLog.updateAndGet(_ :+ d.reason).unit
          ) {
            eagerEvaluated = true
            "should-not-run"
          }
        )
        indeterminateProtect <- Abort.run[Forbidden](
          AuthGuard.protect(
            Authority.Unavailable,
            caller,
            req,
            EpochSecond.of(15L)
          ) {
            eagerEvaluated = true
            "should-not-run"
          }
        )
        indeterminateProtectWith <- Abort.run[Forbidden](
          AuthGuard.protectWith(
            Authority.Current(allowPolicy),
            providerUnavailable,
            profile,
            req
          ) {
            eagerEvaluated = true
            "should-not-run"
          }
        )
        indeterminateStream <- Abort.run[Forbidden](
          AuthGuard.streamStep(
            Authority.Unavailable,
            caller,
            req
          ) {
            eagerEvaluated = true
            1
          }
        )
        // protectWith uses virtual clock + dynamic authority.
        authRef <- AtomicRef.init[Authority](Authority.Current(allowPolicy))
        allowed <- Abort.run[Forbidden](
          AuthGuard.protectWith(
            authRef.get,
            providerValid,
            profile,
            req,
            onDecision = d => auditLog.updateAndGet(_ :+ d.reason).unit
          ) {
            "report-data"
          }
        )
        // streamStep emits item 1 at t=15s, then halts on revocation at t=15s, then on expiry at t=20s.
        emitted <- AtomicRef.init(0)
        step1 <- Abort.run[Forbidden](
          AuthGuard.streamStep(authRef.get, caller, req)(emitted.updateAndGet(_ + 1))
        )
        _ <- authRef.set(Authority.Current(emptyPolicy))
        stepRevoked <- Abort.run[Forbidden](
          AuthGuard.streamStep(authRef.get, caller, req) {
            eagerEvaluated = true
            emitted.updateAndGet(_ + 1)
          }
        )
        _ <- authRef.set(Authority.Current(allowPolicy))
        _ <- control.set(Instant.fromJava(java.time.Instant.ofEpochSecond(20L)))
        stepExpired <- Abort.run[Forbidden](
          AuthGuard.streamStep(authRef.get, caller, req) {
            eagerEvaluated = true
            emitted.updateAndGet(_ + 1)
          }
        )
        seenReasons <- auditLog.get
        emitCount <- emitted.get
      yield
        assert(d1.reason == Reason.ProviderUnavailable && d1.outcome == Outcome.Indeterminate)
        assert(d2.reason == Reason.ProviderUnavailable && d2.outcome == Outcome.Indeterminate)
        assert(!eagerEvaluated)
        assert(refused == Result.fail(Forbidden(Reason.NoCoveringGrant)))
        assert(indeterminateProtect == Result.fail(Forbidden(Reason.AuthorityUnavailable)))
        assert(indeterminateProtectWith == Result.fail(Forbidden(Reason.ProviderUnavailable)))
        assert(indeterminateStream == Result.fail(Forbidden(Reason.AuthorityUnavailable)))
        assert(allowed == Result.succeed("report-data"))
        assert(seenReasons == Vector(Reason.NoCoveringGrant, Reason.GrantMatched))
        assert(step1 == Result.succeed(1))
        assert(stepRevoked == Result.fail(Forbidden(Reason.NoCoveringGrant)))
        assert(stepExpired == Result.fail(Forbidden(Reason.Expired)))
        assert(emitCount == 1)
      end for
    }

  "R136 R138 AuthGuard refreshes Clock.now after async verification and authority loading cross expiry" in
    Clock.withTimeControl { control =>
      val grant = Grant(must(GrantId.parse("g1")), ana, atlas, read)
      val allowPolicy = must(
        Policy.create(
          profile = profile,
          revision = revision,
          entitlements = Vector(read),
          resources = Vector(atlas -> None),
          grants = Vector(grant)
        )
      )
      val caller = verified(start = 10L, expiry = 20L)
      val req = Request(read, atlas)
      val slowVerifyProvider: AccessProvider[Async] = (_, _) =>
        control.set(Instant.fromJava(java.time.Instant.ofEpochSecond(21L))).map(_ => caller)
      val fastVerifyProvider: AccessProvider[Any] = (_, _) => caller
      def slowAuthority: Authority < Async =
        control
          .set(Instant.fromJava(java.time.Instant.ofEpochSecond(20L)))
          .map(_ => Authority.Current(allowPolicy))
      var effectRan = false

      for
        _ <- control.set(Instant.fromJava(java.time.Instant.ofEpochSecond(19L)))
        dDecideNow <- AuthGuard.decideNow(
          Authority.Current(allowPolicy),
          slowVerifyProvider,
          profile,
          req
        )
        _ <- control.set(Instant.fromJava(java.time.Instant.ofEpochSecond(19L)))
        rSlowVerify <- Abort.run[Forbidden](
          AuthGuard.protectWith(
            Authority.Current(allowPolicy),
            slowVerifyProvider,
            profile,
            req
          ) {
            effectRan = true
            "should-not-run"
          }
        )
        _ <- control.set(Instant.fromJava(java.time.Instant.ofEpochSecond(19L)))
        rSlowAuth <- Abort.run[Forbidden](
          AuthGuard.protectWith(
            slowAuthority,
            fastVerifyProvider,
            profile,
            req
          ) {
            effectRan = true
            "should-not-run"
          }
        )
        _ <- control.set(Instant.fromJava(java.time.Instant.ofEpochSecond(19L)))
        rSlowStream <- Abort.run[Forbidden](
          AuthGuard.streamStep(slowAuthority, caller, req) {
            effectRan = true
            "should-not-emit"
          }
        )
      yield
        assert(!dDecideNow.allowed && dDecideNow.reason == Reason.Expired)
        assert(rSlowVerify == Result.fail(Forbidden(Reason.Expired)))
        assert(rSlowAuth == Result.fail(Forbidden(Reason.Expired)))
        assert(rSlowStream == Result.fail(Forbidden(Reason.Expired)))
        assert(!effectRan)
      end for
    }
end AuthUnitTest
