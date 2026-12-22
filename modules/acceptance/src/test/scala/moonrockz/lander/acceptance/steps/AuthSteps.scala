package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Scope as KyoScope, *}
import moonrockz.lander.actors.*
import moonrockz.lander.auth.*
import moonrockz.lander.config.Bound
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.{CommandError, Exit, Host, HostEvent}
import moonrockz.lander.mediator.*

final class AuthSteps extends ScalaDsl with EN:
  private def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected fixture error: $r"))

  private def run[A](body: A < (Async & KyoScope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  private val issuer = ok(Issuer.parse("https://issuer.example"))
  private val audience = ok(Audience.parse("reports"))
  private val profile = Profile(issuer, audience)
  private val rev1 = ok(Revision.parse("r1"))
  private val rev2 = ok(Revision.parse("r2"))
  private val northTenant = ok(Tenant.parse("North"))
  private val southTenant = ok(Tenant.parse("South"))
  private val orgKind = ok(ResourceKind.parse("org"))
  private val projectKind = ok(ResourceKind.parse("project"))
  private val north = Resource(northTenant, orgKind, ok(ResourceId.parse("North")))
  private val atlas = Resource(northTenant, projectKind, ok(ResourceId.parse("Atlas")))
  private val beta = Resource(northTenant, projectKind, ok(ResourceId.parse("Beta")))
  private val south = Resource(southTenant, projectKind, ok(ResourceId.parse("Atlas")))
  private val read = ok(Entitlement.parse("reports.read"))
  private val edit = ok(Entitlement.parse("reports.edit"))
  private val manage = ok(Entitlement.parse("reports.manage"))
  private val activate = ok(Entitlement.parse("reports.activate"))
  private val scopeRead = ok(Scope.parse("reports.read"))
  private val ana = Principal(issuer, ok(Subject.parse("ana")), Kind.Person)
  private val bot = Principal(issuer, ok(Subject.parse("ana")), Kind.Agent)

  final private case class ProviderResult(
      jwtDecision: Decision,
      opaqueDecision: Decision,
      signInOnlyDecision: Decision,
      southManageDecision: Decision,
      missingScopeDecision: Decision
  )

  final private case class DelegationResult(
      editAtlas: Decision,
      activateAtlas: Decision,
      editBeta: Decision
  )

  final private case class BoundaryResult(
      hostDeniedExit: Exit,
      hostAllowedExit: Exit,
      hostEffects: Int,
      mediatorBetaRefused: Result[Forbidden | MediatorError, String],
      mediatorAtlasAllowed: Result[Forbidden | MediatorError, String],
      mediatorEffects: Int,
      actorRevokedDecision: Decision,
      actorUnavailableDecision: Decision,
      actorAllowedDecision: Decision,
      actorEffectsBeforeRestore: Int,
      actorEffectsAfterRestore: Int,
      streamEmittedCount: Int,
      streamStopFailure: Result[Forbidden, Int],
      unguardedEffects: Int
  )

  private var providerResult = Option.empty[ProviderResult]
  private var delegationResult = Option.empty[DelegationResult]
  private var boundaryResult = Option.empty[BoundaryResult]

  When(
    "a verified report manager checks access to Atlas through equivalent JWT and opaque providers"
  ) { () =>
    providerResult = Some(run {
      val policy = ok(
        Policy.create(
          profile = profile,
          revision = rev1,
          entitlements = Vector(manage, edit, read),
          resources = Vector(atlas -> Some(north), north -> None, south -> None),
          implications = Vector(manage -> edit, edit -> read),
          grants = Vector(
            Grant(ok(GrantId.parse("g-north")), ana, north, manage, Extent.Subtree),
            Grant(ok(GrantId.parse("g-south")), ana, south, read, Extent.Exact)
          )
        )
      )
      val auth = Authority.Current(policy)
      val reqAtlas = Request(read, atlas, Set(scopeRead))
      val now = EpochSecond.of(15L)

      val signIn: SignInProvider[Any] = new SignInProvider[Any]:
        def complete: Verification[Identity] < Any = Verification.Verified(Identity(ana))

      val jwtProvider: AccessProvider[Any] = (p, _) =>
        p.fromVerified(
          actor = ana,
          audience = audience,
          start = EpochSecond.of(10L),
          expiry = EpochSecond.of(20L),
          roles = Some(Structure.Value.Sequence(Chunk(Structure.Value.Str("manager")))),
          scope = Some(Structure.Value.Str("reports.read"))
        ) match
          case Result.Success(access) => Verification.Verified(access)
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
          case Result.Success(access) => Verification.Verified(access)
          case _ => Verification.Rejected

      val noScopeProvider: AccessProvider[Any] = (p, _) =>
        p.fromVerifiedTyped(ana, audience, EpochSecond.of(10L), EpochSecond.of(20L)) match
          case Result.Success(access) => Verification.Verified(access)
          case _ => Verification.Rejected

      for
        signedIn <- signIn.complete
        _ = assert(signedIn == Verification.Verified(Identity(ana)))
        jwtD <- AuthGuard.decide(auth, jwtProvider, profile, reqAtlas, now)
        opaqueD <- AuthGuard.decide(auth, opaqueProvider, profile, reqAtlas, now)
        signInOnlyD = auth.decide(Verification.Missing, reqAtlas, now)
        southManageD <- AuthGuard.decide(auth, jwtProvider, profile, Request(manage, south), now)
        missingScopeD <- AuthGuard.decide(auth, noScopeProvider, profile, reqAtlas, now)
      yield ProviderResult(jwtD, opaqueD, signInOnlyD, southManageD, missingScopeD)
    })
  }

  Then(
    "both providers produce the same allowed decision with North as the single grant witness"
  ) { () =>
    val r = providerResult.get
    assert(r.jwtDecision.allowed)
    assert(r.jwtDecision == r.opaqueDecision)
    assert(r.jwtDecision.grant.contains(ok(GrantId.parse("g-north"))))
    assert(r.jwtDecision.revision.contains(rev1))
  }

  And("sign-in alone without an access token is refused with MissingCredential") { () =>
    val d = providerResult.get.signInOnlyDecision
    assert(!d.allowed && d.reason == Reason.MissingCredential && d.outcome == Outcome.Deny)
  }

  And(
    "the manager cannot use unrelated grants to manage reports in South or read without required scopes"
  ) { () =>
    val r = providerResult.get
    assert(r.southManageDecision.reason == Reason.NoCoveringGrant)
    assert(r.missingScopeDecision.reason == Reason.InsufficientScope)
  }

  When(
    "a person grants an unattended agent edit access on Atlas while holding activate access personally"
  ) { () =>
    val policy = ok(
      Policy.create(
        profile = profile,
        revision = rev1,
        entitlements = Vector(edit, activate),
        resources = Vector(atlas -> None, beta -> None),
        grants = Vector(
          Grant(ok(GrantId.parse("delegated-edit")), bot, atlas, edit, grantor = Some(ana)),
          Grant(ok(GrantId.parse("person-activate")), ana, atlas, activate)
        )
      )
    )
    val auth = Authority.Current(policy)
    val botAccess = Verification.Verified(
      ok(profile.fromVerifiedTyped(bot, audience, EpochSecond.of(10L), EpochSecond.of(20L)))
    )
    val now = EpochSecond.of(15L)
    delegationResult = Some(
      DelegationResult(
        editAtlas = auth.decide(botAccess, Request(edit, atlas), now),
        activateAtlas = auth.decide(botAccess, Request(activate, atlas), now),
        editBeta = auth.decide(botAccess, Request(edit, beta), now)
      )
    )
  }

  Then(
    "the agent is allowed to edit Atlas with both actor and grantor recorded in audit evidence"
  ) { () =>
    val d = delegationResult.get.editAtlas
    assert(d.allowed)
    assert(d.actor.contains(bot))
    assert(d.grantor.contains(ana))
    assert(d.grant.contains(ok(GrantId.parse("delegated-edit"))))
    assert(d.revision.contains(rev1))
  }

  And("the agent is refused activate on Atlas and edit on sibling project Beta") { () =>
    val r = delegationResult.get
    assert(r.activateAtlas.reason == Reason.NoCoveringGrant)
    assert(r.editBeta.reason == Reason.NoCoveringGrant)
  }

  When(
    "the same authorization policy guards a hosted command, a mediator sender, a queued worker actor, and a virtual-time stream"
  ) { () =>
    boundaryResult = Some(run {
      Clock.withTimeControl { control =>
        val atlasPolicy = ok(
          Policy.create(
            profile = profile,
            revision = rev1,
            entitlements = Vector(read),
            resources = Vector(atlas -> None, beta -> None),
            grants =
              Vector(Grant(ok(GrantId.parse("g-atlas")), bot, atlas, read, grantor = Some(ana)))
          )
        )
        val revokedPolicy = ok(
          Policy.create(
            profile = profile,
            revision = rev2,
            entitlements = Vector(read),
            resources = Vector(atlas -> None, beta -> None)
          )
        )
        val botCaller = Verification.Verified(
          ok(profile.fromVerifiedTyped(bot, audience, EpochSecond.of(10L), EpochSecond.of(20L)))
        )
        val reqAtlas = Request(read, atlas)
        val reqBeta = Request(read, beta)
        val app = ok(AppName.parse("reports"))

        enum WorkerMessage:
          case Hold
          case Run(request: Request, reply: Reply[Decision])

        for
          _ <- control.set(Instant.fromJava(java.time.Instant.ofEpochSecond(15L)))
          currentAuth <- AtomicRef.init[Authority](Authority.Current(revokedPolicy))

          // 1. Hosted command boundary (moon-lander-hosting)
          hostEffectsRef <- AtomicInt.init(0)
          runHosted = Emit
            .run[HostEvent](
              Host.execute(app, Vector.empty)(_ => Bound((), Map.empty)) { _ =>
                currentAuth.get.map { auth =>
                  val d = auth.decide(botCaller, reqAtlas, EpochSecond.of(15L))
                  if d.allowed then hostEffectsRef.incrementAndGet.unit
                  else Abort.fail(CommandError.Failed)
                }
              }
            )
            .map(_._2)
          hostDenied <- runHosted
          _ <- currentAuth.set(Authority.Current(atlasPolicy))
          hostAllowed <- runHosted
          hostEffects <- hostEffectsRef.get

          // 2. Typed mediator boundary (moon-lander-mediator) with request-supplied target resource
          mediatorEffectsRef <- AtomicInt.init(0)
          unguardedEffectsRef <- AtomicInt.init(0)
          unguardedSender = Mediator.sender[Unit, Request, String, Nothing] { (_, req) =>
            unguardedEffectsRef.incrementAndGet.map(_ => req.resource.id.value)
          }
          guardedSender = Mediator
            .sender[Unit, Request, String, Forbidden] { (_, req) =>
              mediatorEffectsRef.incrementAndGet.map(_ => req.resource.id.value)
            }
            .use((_, req, next) =>
              currentAuth.get.map { auth =>
                AuthGuard.protect(auth, botCaller, req, EpochSecond.of(15L))(next(req))
              }
            )
          mediatorBeta <- Abort.run[Forbidden | MediatorError](guardedSender.send((), reqBeta))
          mediatorAtlas <- Abort.run[Forbidden | MediatorError](guardedSender.send((), reqAtlas))
          _ <- unguardedSender.send((), reqBeta)
          mediatorEffects <- mediatorEffectsRef.get
          unguardedEffects <- unguardedEffectsRef.get

          // 3. Scoped request actor (moon-lander-actors): enqueue work under active grant, revoke
          // before dispatch, verify Unavailable, then restore grant and prove allowed work runs.
          actorEffectsRef <- AtomicInt.init(0)
          held <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          worker <- Actors.start[Unit, WorkerMessage](()) { (_, msg) =>
            msg match
              case WorkerMessage.Hold =>
                held.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
              case WorkerMessage.Run(request, reply) =>
                for
                  auth <- currentAuth.get
                  d = auth.decide(botCaller, request, EpochSecond.of(15L))
                  _ <- Kyo.when(d.allowed)(actorEffectsRef.incrementAndGet.unit)
                  _ <- reply.send(d)
                yield Next.Continue(())
          }
          _ <- worker.ref.send(WorkerMessage.Hold)
          _ <- held.get
          // Enqueue while atlasPolicy is active, then revoke before releasing the worker.
          queuedFiber <- Fiber.init(
            worker.ref.ask[Decision](reply => WorkerMessage.Run(reqAtlas, reply))
          )
          _ <- currentAuth.set(Authority.Current(revokedPolicy))
          _ <- release.completeUnitDiscard
          actorRevoked <- queuedFiber.get
          _ <- currentAuth.set(Authority.Unavailable)
          actorUnavailable <- worker.ref.ask[Decision](reply => WorkerMessage.Run(reqAtlas, reply))
          actorEffectsBeforeRestore <- actorEffectsRef.get
          _ <- currentAuth.set(Authority.Current(atlasPolicy))
          actorAllowed <- worker.ref.ask[Decision](reply => WorkerMessage.Run(reqAtlas, reply))
          _ <- worker.drain
          actorEffectsAfterRestore <- actorEffectsRef.get

          // 4. Per-item stream boundary under Kyo virtual time (mid-stream expiry at t=20s)
          emittedRef <- AtomicInt.init(0)
          _ <- AuthGuard.streamStep(currentAuth.get, botCaller, reqAtlas)(
            emittedRef.incrementAndGet
          )
          _ <- control.set(Instant.fromJava(java.time.Instant.ofEpochSecond(20L)))
          streamStop <- Abort.run[Forbidden](
            AuthGuard.streamStep(currentAuth.get, botCaller, reqAtlas)(emittedRef.incrementAndGet)
          )
          streamEmitted <- emittedRef.get
        yield BoundaryResult(
          hostDeniedExit = hostDenied,
          hostAllowedExit = hostAllowed,
          hostEffects = hostEffects,
          mediatorBetaRefused = mediatorBeta,
          mediatorAtlasAllowed = mediatorAtlas,
          mediatorEffects = mediatorEffects,
          actorRevokedDecision = actorRevoked,
          actorUnavailableDecision = actorUnavailable,
          actorAllowedDecision = actorAllowed,
          actorEffectsBeforeRestore = actorEffectsBeforeRestore,
          actorEffectsAfterRestore = actorEffectsAfterRestore,
          streamEmittedCount = streamEmitted,
          streamStopFailure = streamStop,
          unguardedEffects = unguardedEffects
        )
        end for
      }
    })
  }

  Then("unauthorized target requests and revoked queued work execute zero protected effects") {
    () =>
      val r = boundaryResult.get
      assert(r.hostDeniedExit == Exit.CommandFailed)
      assert(r.hostAllowedExit == Exit.Success && r.hostEffects == 1)
      assert(r.mediatorBetaRefused == Result.fail(Forbidden(Reason.NoCoveringGrant)))
      assert(r.mediatorAtlasAllowed == Result.succeed("Atlas") && r.mediatorEffects == 1)
      assert(
        r.actorRevokedDecision.reason == Reason.NoCoveringGrant &&
          r.actorRevokedDecision.revision.contains(rev2) &&
          r.actorEffectsBeforeRestore == 0 &&
          r.actorAllowedDecision.allowed &&
          r.actorEffectsAfterRestore == 1
      )
  }

  And("an unavailable authority reports Indeterminate with zero protected effects") { () =>
    val r = boundaryResult.get
    assert(
      r.actorUnavailableDecision.outcome == Outcome.Indeterminate &&
        r.actorUnavailableDecision.reason == Reason.AuthorityUnavailable &&
        r.actorUnavailableDecision.revision.isEmpty &&
        r.actorEffectsBeforeRestore == 0
    )
  }

  And(
    "mid-stream token expiry halts the stream before emitting the next item while an unguarded sender still runs"
  ) { () =>
    val r = boundaryResult.get
    assert(r.streamEmittedCount == 1)
    assert(r.streamStopFailure == Result.fail(Forbidden(Reason.Expired)))
    assert(r.unguardedEffects == 1)
  }
end AuthSteps
