package moonrockz.lander.logging

import kyo.test.*
import scala.compiletime.testing.typeChecks

/** The pinned scenario about what `moon-lander-logging` brings to a program. The compiler answers
  * it: a name that the module does not bring does not compile here.
  */
class TargetParityTest extends Test[Any]:
  "R640 The module of the log on each target" - {
    "A library imports only logging" in {
      assert(typeChecks("(log: Logger) => log.info(\"Loaded {Count}\", Arg(3))"))
      assert(typeChecks("Logger.memory"))
      assert(typeChecks("Format.json(???, JsonProperties.NamedObject)"))
      // No name of the other modules of the log.
      assert(!typeChecks("Session.open(Vector.empty)"))
      assert(!typeChecks("moonrockz.lander.logging.ConsoleSettings()"))
      assert(!typeChecks("moonrockz.lander.logging.LoggingConfig"))
      // No configuration, no host and no terminal UI.
      assert(!typeChecks("moonrockz.lander.config.DecodePath.root"))
      assert(!typeChecks("moonrockz.lander.hosting.Host"))
      assert(!typeChecks("moonrockz.lander.tui.Board"))
    }
  }
end TargetParityTest
