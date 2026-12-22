package moonrockz.lander.auth

import kyo.Result
import kyo.test.*
import kyo.test.prop.*

class AuthLaws extends PropertyTest[Any]:
  private val validScopeChars: Vector[Char] =
    ('!' to '~').filterNot(c => c == '"' || c == '\\').toVector

  private val validScopeGen: Gen[String] =
    for
      head <- Gen.oneOf(validScopeChars*)
      tail <- Gen.list(Gen.oneOf(validScopeChars*))
    yield head.toString + tail.mkString

  private val nonEmptyTextGen: Gen[String] =
    for
      head <- Gen.oneOf('a', 'Z', '0', '_', ':', '-', '.')
      tail <- Gen.list(Gen.oneOf('a', 'b', 'Z', '0', '9', '.', '-', '_', ':', '/'))
    yield head.toString + tail.mkString

  private def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  "R131 opaque names round-trip losslessly" - forAll(nonEmptyTextGen) { raw =>
    assert(ok(Issuer.parse(raw)).value == raw)
    assert(ok(Subject.parse(raw)).value == raw)
    assert(ok(Audience.parse(raw)).value == raw)
    assert(ok(Role.parse(raw)).value == raw)
    assert(ok(Group.parse(raw)).value == raw)
    assert(ok(Entitlement.parse(raw)).value == raw)
    assert(ok(Tenant.parse(raw)).value == raw)
    assert(ok(ResourceKind.parse(raw)).value == raw)
    assert(ok(ResourceId.parse(raw)).value == raw)
    assert(ok(GrantId.parse(raw)).value == raw)
    assert(ok(Revision.parse(raw)).value == raw)
  }

  "R131 Scope accepts all RFC 6749 scope-token strings and rejects forbidden chars" -
    forAll(validScopeGen) { raw =>
      val parsed = ok(Scope.parse(raw))
      assert(parsed.value == raw)
      assert(Scope.parse(raw + " ") == Result.fail(NameError.InvalidScope))
      assert(Scope.parse(raw + "\"") == Result.fail(NameError.InvalidScope))
      assert(Scope.parse(raw + "\\") == Result.fail(NameError.InvalidScope))
    }

  "R134 R135 R136 two independent chains require one deterministic witness regardless of input order" -
    forAll(Gen.int) { initialSeed =>
      var state = initialSeed & 0x7fffffff
      def draw(bound: Int): Int =
        state = ((state.toLong * 1103515245L + 12345L) & 0x7fffffffL).toInt
        (state >>> 8) % bound

      val issuer = ok(Issuer.parse("issuer"))
      val audience = ok(Audience.parse("reports"))
      val profile = Profile(issuer, audience)
      val revision = ok(Revision.parse("r1"))
      val actor = Principal(issuer, ok(Subject.parse("ana")), Kind.Person)
      val north = ok(Tenant.parse("North"))
      val south = ok(Tenant.parse("South"))
      val kind = ok(ResourceKind.parse("project"))
      val access = Verification.Verified(
        ok(profile.fromVerifiedTyped(actor, audience, EpochSecond.of(0L), EpochSecond.of(100L)))
      )

      val n = 3 + draw(10)
      val ops = Vector.tabulate(n)(i => ok(Entitlement.parse(s"op$i")))
      val resources = Vector.tabulate(n)(i => Resource(north, kind, ok(ResourceId.parse(s"r$i"))))
      val edges = Vector.tabulate(n - 1)(i => ops(i) -> ops(i + 1))
      val foreign = Resource(south, kind, ok(ResourceId.parse("r0")))
      val targetLinks =
        Vector.tabulate(n)(i =>
          resources(i) -> (if i == 0 then None else Some(resources(i - 1)))
        ) :+
          (foreign -> None)

      val row = draw(n)
      val col = draw(n)
      val req = Request(ops(row), resources(col))

      val grants = Vector.tabulate(4) { i =>
        val perm = draw(n)
        val res = draw(n)
        val extent = if draw(2) == 1 then Extent.Subtree else Extent.Exact
        Grant(ok(GrantId.parse(s"g$i")), actor, resources(res), ops(perm), extent)
      }

      val expectedWitness = grants
        .find { g =>
          val permIdx = ops.indexOf(g.entitlement)
          val resIdx = resources.indexOf(g.resource)
          permIdx <= row && (resIdx == col || (resIdx < col && g.extent == Extent.Subtree))
        }
        .map(_.id)

      val forward = ok(
        Policy.create(profile, revision, ops, targetLinks, edges, grants)
      )
      val reversed = ok(
        Policy.create(
          profile,
          revision,
          ops.reverse,
          targetLinks.reverse,
          edges.reverse,
          grants.reverse
        )
      )

      val d1 = Authority.Current(forward).decide(access, req, EpochSecond.of(10L))
      val d2 = Authority.Current(reversed).decide(access, req, EpochSecond.of(10L))
      assert(d1.grant == expectedWitness)
      assert(d1.allowed == expectedWitness.isDefined)
      assert(d1 == d2)
      assert(
        !Authority
          .Current(forward)
          .decide(access, Request(ops(row), foreign), EpochSecond.of(10L))
          .allowed
      )
    }

  "R137 every Reason maps to a deterministic fail-closed Outcome" - forAll(
    Gen.oneOf(Reason.values.toSeq*)
  ) { reason =>
    val resource = Resource(
      ok(Tenant.parse("North")),
      ok(ResourceKind.parse("project")),
      ok(ResourceId.parse("Atlas"))
    )
    val decision = Decision(
      reason = reason,
      entitlement = ok(Entitlement.parse("reports.read")),
      resource = resource,
      actor = None,
      grantor = None,
      grant = None,
      revision = None
    )
    reason match
      case Reason.GrantMatched =>
        assert(decision.outcome == Outcome.Allow && decision.allowed && decision.require.isSuccess)
      case Reason.ProviderUnavailable | Reason.AuthorityUnavailable =>
        assert(
          decision.outcome == Outcome.Indeterminate &&
            !decision.allowed &&
            decision.require == Result.fail(Forbidden(reason))
        )
      case _ =>
        assert(
          decision.outcome == Outcome.Deny &&
            !decision.allowed &&
            decision.require == Result.fail(Forbidden(reason))
        )
    end match
  }
end AuthLaws
