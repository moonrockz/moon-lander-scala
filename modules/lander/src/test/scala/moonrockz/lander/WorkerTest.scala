package moonrockz.lander

import java.nio.file.Files
import com.google.common.jimfs.{Configuration, Jimfs}
import kyo.Async
import kyo.test.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.Shutdown
import moonrockz.lander.testkit.must
import scala.util.Using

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
end WorkerTest
