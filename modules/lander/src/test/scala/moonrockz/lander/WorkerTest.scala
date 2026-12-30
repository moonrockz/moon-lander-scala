package moonrockz.lander

import java.nio.file.Files
import com.google.common.jimfs.{Configuration, Jimfs}
import kyo.{Async, Scope, Sync}
import kyo.test.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.Shutdown
import moonrockz.lander.testkit.must
import scala.util.Using
import sun.misc.SignalHandler

class WorkerTest extends Test[Async]:
  "R40 the launcher binds once and preserves a missing override" in
    Using.resource(Jimfs.newFileSystem(Configuration.unix())) { fs =>
      val dir = Files.createDirectory(fs.getPath("/jobs"))
      val app = must(AppName.parse("worker"))
      val five = must(TimeLimit.ofSeconds(5))
      def load(limit: TimeLimit) = TomlConfig
        .discover(dir, app, Check.discovery, Map.empty)
        .flatMap(Worker.bind(_, dir, limit))
        .map(_.timeout.millis)
      assert(load(Shutdown.default).getOrElse(0) == 30000)
      assert(load(five).getOrElse(0) == 5000)
      val file = dir.resolve("worker.toml")
      Files.writeString(file, "server.shutdown_timeout='100ms'")
      assert(load(five).getOrElse(0) == 100)
      Files.writeString(file, "server.shutdown_timeout='0s'")
      assert(load(five).isFailure)
    }

  "R41 exclusive ownership, partial rollback, full restoration and reacquisition" in {
    var current = Map("INT" -> SignalHandler.SIG_DFL, "TERM" -> SignalHandler.SIG_DFL)
    val initial = current
    var denyTerm = true
    val adapter = new WorkerSignals.Adapter((signal, handler) =>
      if signal.getName == "TERM" && denyTerm then throw new IllegalArgumentException("reserved")
      val previous = current(signal.getName)
      current = current.updated(signal.getName, handler)
      previous
    )
    def install = adapter.install(_ => ())
    for
      denied <- Scope.run(install)
      restored <- Sync.defer { denyTerm = false; current == initial }
      pair <- Scope.run {
        for
          first <- install
          second <- Scope.run(install)
          both <- Sync.defer(current.forall((k, v) => v != initial(k)))
        yield (first, second, both)
      }
      again <- Scope.run(install)
    yield assert(!denied && restored && pair == (true, false, true) && again && current == initial)
  }
end WorkerTest
