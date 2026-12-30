package moonrockz.lander.config

import kyo.Result
import kyo.test.prop.*
import scala.collection.immutable.VectorMap
import moonrockz.lander.testkit.must

class ProfileResolutionLaws extends PropertyTest[Any]:
  private def n(i: Int) = must(ProfileName.parse("p" + i))
  private def run(policy: ProfilePolicy, base: Option[Value] = None) =
    Profiles.resolve(policy, SelectionMode.Unspecified, "CHECK_PROFILES", None, "check.toml", base)
  "R20 and R23 Checked names survive selector parsing with whitespace" - forAll(Gen.int) { seed =>
    val suffix = (seed & Int.MaxValue).toString
    val text = "p-" + suffix
    assert(
      ProfileName.list(" " + text + ",\tcommon ").map(_.map(_.value)) == Result.succeed(
        Vector(text, "common")
      )
    )
    assert(EnvironmentName.parse("Prod" + suffix).map(_.value) == Result.succeed("Prod" + suffix))
  }

  "R24 Small DAGs agree with preorder followed by last-occurrence deduplication" - forAll(Gen.int) {
    seed =>
      val names = Vector.tabulate(7)(n)
      val entries = names.zipWithIndex.map { (name, i) =>
        name -> names.drop(i + 1).zipWithIndex.collect {
          case (child, j) if ((seed >>> (i * 4 + j)) & 1) != 0 => child
        }
      }
      val groups = VectorMap.from(entries)
      def expand(name: ProfileName): Vector[ProfileName] = name +: groups(name).flatMap(expand)
      val roots = Vector(n(0), n((seed >>> 28) % 7), n(2))
      val expected = (n(4) +: roots).flatMap(expand).reverse.distinct.reverse
      for registry <- List(groups, VectorMap.from(entries.reverse)) do
        assert(
          run(ProfilePolicy(Vector(n(4)), roots, registry)).map(_.active) == Result.succeed(
            expected
          )
        )
  }

  "R24 Exact group, member, depth and active limits and their successors" in {
    def registry(size: Int) = Vector.tabulate(size)(i => n(i) -> Vector.empty[ProfileName]).toMap
    def chain(size: Int) = Vector.tabulate(size)(i => n(i) -> Vector.fill(64)(n(i + 1))).toMap
    for (policy, path, max) <- List(
        ((size: Int) => ProfilePolicy(groups = registry(size)), "profiles.groups", 64),
        (
          (size: Int) => ProfilePolicy(groups = Map(n(0) -> Vector.fill(size)(n(1)))),
          "profiles.groups.p0",
          64
        ),
        (
          (size: Int) => ProfilePolicy(fallback = Vector(n(0)), groups = chain(size)),
          "profiles.groups.p0.depth",
          32
        ),
        ((size: Int) => ProfilePolicy(fallback = Vector.tabulate(size)(n)), "profiles.active", 128)
      )
    do
      assert(run(policy(max)).isSuccess)
      val source = "policy"
      assert(run(policy(max + 1)) == Result.fail(ConfigError.Limit(source, path, max, max + 1)))
    end for
    assert(
      run(ProfilePolicy(fallback = Vector(n(0)), groups = chain(32))).map(_.active) == Result
        .succeed(Vector.tabulate(33)(n))
    )
  }
  "R24 Blame the first excess name after deduplication" in {
    val include = Value.Elements(Vector.tabulate(130)(i => Value.Text(n(i).value)))
    val controls = Value.Table(Map("include" -> include))
    val policy = ProfilePolicy(fallback = Vector(n(0)))
    assert(
      run(policy, Some(controls)) == Result.fail(
        ConfigError.Limit("check.toml", "profiles.active", 128, 130)
      )
    )
  }

  "R24 Inactive cycles fail, replacement removes a cycle and retains winning reasons" in {
    val policy =
      ProfilePolicy(Vector(n(3)), Vector(n(2)), Map(n(0) -> Vector(n(1)), n(1) -> Vector(n(0))))
    assert(run(policy) == Result.fail(ConfigError.Cycle("policy", Vector(n(0), n(1), n(0)))))
    def list(names: String*) = Value.Elements(names.toVector.map(Value.Text(_)))
    val controls = Value.Table(
      Map(
        "active" -> list("p0", "p3"),
        "include" -> list("p4"),
        "groups" -> Value.Table(Map("p1" -> list("p3", "p5")))
      )
    )
    val r = run(policy, Some(controls)).getOrElse(fail("resolution"))
    assert(r.active == Vector(4, 0, 1, 5, 3).map(n))
    assert(r.reasons(n(5)) == Reason.Member(n(1), "check.toml"))
    assert(r.reasons(n(4)) == Reason.Include("check.toml"))
    assert(r.reasons(n(3)) == Reason.Root(Selector.Active("check.toml")))
  }
end ProfileResolutionLaws
