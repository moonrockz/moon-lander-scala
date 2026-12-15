package moonrockz.lander.hosting

import kyo.*
import kyo.test.*
import moonrockz.lander.core.AppName
import moonrockz.lander.config.*

class HostTest extends Test[Any]:
  "R6 Sources are reported in stable key order before the command" in {
    val app = AppName.parse("app").getOrElse(fail("app"))
    val a = KeyPath.parse("a").getOrElse(fail("a"))
    val b = KeyPath.parse("b").getOrElse(fail("b"))
    val bound = Bound("ok", Map(b -> Origin.Defaults, a -> Origin.File("app.toml")))
    val program = Host.execute[String, Emit[HostEvent]](app, Vector.empty)(_ => bound) { text =>
      assert(text == "ok")
      Emit.value[HostEvent](HostEvent.Source(app, a, Origin.Defaults))
    }
    val (events, exit) = Emit.run[HostEvent](program).eval
    assert(exit == Exit.Success)
    assert(
      events.toVector == Vector(
        HostEvent.Source(app, a, Origin.File("app.toml")),
        HostEvent.Source(app, b, Origin.Defaults),
        HostEvent.Started(app),
        HostEvent.Source(app, a, Origin.Defaults),
        HostEvent.Stopping(app),
        HostEvent.Stopped(app)
      )
    )
  }
end HostTest
