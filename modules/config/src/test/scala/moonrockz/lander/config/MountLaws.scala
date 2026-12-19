package moonrockz.lander.config

import kyo.test.*
import kyo.test.prop.*

class MountLaws extends PropertyTest[Any]:
  "R50 exact names and inferred listings" - forAll(Gen.int) { n =>
    val path = s"dir/$n %2e%2e.toml"
    val index = Manifest.create(Vector(path, "DIR/a"), Vector("empty")).getOrElse(fail("manifest"))
    assert(index.list("").contains(Vector("DIR", "dir", "empty")))
    assert(
      index.list("dir").contains(Vector(path.drop(4))) && index.list("empty").contains(Vector.empty)
    )
    assert(
      Manifest.create(Vector(path, "dir")).isFailure && Manifest
        .create(Vector(path, path))
        .isFailure
    )
  }

class MountTest extends Test[Any]:
  "R50 and R53 reject malformed and overlapping grants" in {
    List("", "/x", "x/", "a//b", "a/.", "..", "C:foo", "a\\b", "a\u0000b", "http://x").foreach(
      name => assert(Manifest.create(Vector(name)).isFailure)
    )
    def path(s: String) = VirtualPath.parse(s).getOrElse(fail("root"))
    val root = path("/work")
    assert(MountRoots.create(Vector(root, path("/work2")), None).isSuccess)
    assert(MountRoots.create(Vector(root, path("/work/a")), None).isFailure)
    assert(MountRoots.create(Vector(root, root), None).isFailure)
    assert(MountRoots.create(Vector(root), Some(path("/outside"))).isFailure)
    assert(MountRoots.create(Vector.empty, None).isFailure)
    assert(Manifest.create(Vector.empty, version = 2).isFailure)
    assert(Budgets.create(1, 0, 1).isFailure)
  }
end MountTest

class SnapshotLaws extends PropertyTest[Any]:
  "R52 each request keeps its operation and value across cache hits" - forAll(Gen.int) { n =>
    val path = VirtualPath.parse(s"/app/$n").getOrElse(fail("path"))
    val req = Request.ReadFile(path)
    val answer = Answer.Document(kyo.Result.succeed(Map("n" -> Value.Whole(n.toLong))))
    val empty = Snapshot.empty(Budgets.create(1, 1, 1).getOrElse(fail("budget")))
    val snapshot = empty.reply(req, answer).getOrElse(fail("reply"))
    assert(snapshot.lookup(req).contains(answer) && snapshot.reply(req, answer).isFailure)
    assert(
      snapshot.lookup(Request.ListDir(path)).isEmpty && snapshot
        .reserve(Request.ListDir(path))
        .isFailure
    )
    assert(empty.lookup(req).isEmpty)
  }
end SnapshotLaws
