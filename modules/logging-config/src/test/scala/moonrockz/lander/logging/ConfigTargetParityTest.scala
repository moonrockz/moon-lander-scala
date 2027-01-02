package moonrockz.lander.logging

import kyo.test.*
import scala.compiletime.testing.typeChecks

/** What `moon-lander-logging-config` brings to a program. The compiler answers it: a name that the
  * module does not bring does not compile here.
  */
class ConfigTargetParityTest extends Test[Any]:
  "R640 The module of the log on each target" - {
    "The settings reader does not import the application host (Scala only)" in {
      assert(typeChecks("LoggingConfig.bindRules(None)"))
      assert(typeChecks("moonrockz.lander.config.DecodePath.root"))
      assert(typeChecks("Session.open(Vector.empty)"))
      assert(!typeChecks("moonrockz.lander.hosting.Host"))
      assert(!typeChecks("moonrockz.lander.hosting.ExitCode"))
      assert(!typeChecks("moonrockz.lander.JvmLogging"))
    }
  }
