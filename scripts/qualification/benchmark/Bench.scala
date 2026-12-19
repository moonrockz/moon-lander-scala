package moonrockz.lander.browser

import kyo.{Abort, Scope, Sync, <}
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.logging.{Arg, Limits, Logger, Session}
import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel

/** A package-local observer is confined to the second link. */
object Bench:
  private def now() = js.Dynamic.global.performance.now().asInstanceOf[Double]
  private val app = AppName.parse("acme").getOrElse(sys.error("app"))
  private val key = KeyPath.parse("server.port").getOrElse(sys.error("key"))
  private class Counting(mount: Selected) extends Mount:
    var lists = 0
    var reads = 0
    def root = mount.root
    def entries = mount.entries
    def list(path: VirtualPath, relative: String, run: ReadRun): Read[Answer] =
      lists += 1
      mount.list(path, relative, run)
    def fetch(path: VirtualPath, relative: String, run: ReadRun): Read[Answer] =
      reads += 1
      mount.fetch(path, relative, run)

  @JSExportTopLevel("discover")
  def discover(depth: Int, n: Int, file: js.Dynamic) = BrowserRuntime.run {
    val cwd = VirtualPath.parse("/work" + "/src" * depth).getOrElse(sys.error("cwd"))
    val mount = new Counting(
      Selected.create("/work", Vector("acme.toml" -> file)).getOrElse(sys.error("mount"))
    )
    def load(i: Int): Read[Int] =
      if i == n then i
      else
        BrowserConfig.discover(app, Vector(mount), Some(cwd)).map { settings =>
          val port = settings.section(key).getOrElse(sys.error("missing port"))
          require(
            port.value == Value.Whole(8080) && port.origin.contains(Origin.File("/work/acme.toml")),
            "wrong port origin"
          )
          require(
            mount.lists == (i + 1) * (depth + 1) && mount.reads == i + 1,
            "unexpected requests"
          )
          load(i + 1)
        }
    val start = now()
    Abort.run[LoadFailure](load(0)).map { result =>
      val elapsed = now() - start
      val count = result.getOrElse(sys.error("discovery failed"))
      js.Dynamic.literal(
        ms = elapsed,
        operations = count,
        lists = mount.lists,
        reads = mount.reads,
        origin = "/work/acme.toml"
      )
    }
  }

  @JSExportTopLevel("logging")
  def logging(mode: String, n: Int) = BrowserRuntime.run {
    var evaluations = 0
    def emit(logger: Logger, i: Int): Int < Sync =
      if i == n then i
      else
        val arg = Arg { evaluations += 1; 1 }
        val call = if mode == "filtered" then logger.debug("Loaded {Count} settings", arg)
        else logger.info("Loaded {Count} settings", arg)
        call.map(_ => emit(logger, i + 1))
    if mode == "none" then
      def loop(i: Int, sum: Int): Int < Sync =
        if i == n then sum
        else Sync.defer(sum * 31 + i).map(next => loop(i + 1, next))
      val start = now()
      loop(0, 0).map(sum =>
        js.Dynamic.literal(ms = now() - start, operations = n, checksum = sum, evaluations = 0)
      )
    else if mode == "bounded" then
      require(n > 0 && n <= 64000, "unsafe queue capacity")
      val limits = Limits
        .create(n, n.toLong * 512, 512, Limits.standard.deadline)
        .getOrElse(sys.error("limits"))
      Scope.run {
        for
          session <- Session.open(Vector(BrowserConsole.destination()), limits = limits)
          start = now()
          count <- emit(session.logger, 0)
          admitted = now() - start
          report <- session.drain
          elapsed = now() - start
          closed <- session.close
        yield
          require(report.written == n && closed.successful, "incomplete delivery")
          js.Dynamic.literal(
            ms = elapsed,
            admission = admitted,
            operations = count,
            evaluations = evaluations
          )
      }
    else
      val logger = BrowserConsole.logger()
      val start = now()
      emit(logger, 0).map(count =>
        js.Dynamic.literal(ms = now() - start, operations = count, evaluations = evaluations)
      )
    end if
  }
end Bench
