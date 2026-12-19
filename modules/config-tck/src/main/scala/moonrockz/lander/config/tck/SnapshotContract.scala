package moonrockz.lander.config.tck

import kyo.test.*
import moonrockz.lander.config.*

abstract class SnapshotContract extends Test[Any]:
  def fresh: Snapshot

  "R52 prevent a second request for known data and suppress missing descendants" in {
    val dir = VirtualPath.parse("/work").getOrElse(fail("dir"))
    val file = VirtualPath.parse("/work/absent/app.toml").getOrElse(fail("file"))
    val listing = Request.ListDir(dir)
    val snapshot = fresh.reply(listing, Answer.Children(Vector("unused"))).getOrElse(fail("reply"))
    assert(snapshot.reserve(listing).isFailure)
    assert(snapshot.lookup(Request.ReadFile(file)).contains(Answer.Missing))
    assert(snapshot.answers.size == 1 && fresh.answers.isEmpty)
    assert(fresh.reply(Request.ReadFile(file), Answer.Children(Vector.empty)).isFailure)
  }
