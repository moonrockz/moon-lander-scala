package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import kyo.test.prop.*

class ReceiveStateLaws extends PropertyTest[Any]:
  "R589 Cancellation discards a value and cleanup preserves an earlier failure" - forAll(Gen.int) {
    n =>
      val end = ReceiveEnd.Finished(n)
      val primary = ReceiveEnd.Failed(new Exception("primary"))
      val error = new Exception("cleanup")
      val cleanup = Result.fail(error)
      assert(end.cancelled == ReceiveEnd.Cancelled)
      assert(end.afterCleanup(Result.succeed(())) == end)
      assert(end.afterCleanup(cleanup) == ReceiveEnd.Failed(error))
      assert(primary.cancelled.afterCleanup(cleanup) == primary)
  }
