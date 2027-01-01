package moonrockz.lander.programs

import java.nio.file.Path

/** The programs with a host as processes of Node.js. */
class NodeHostProgramsTest extends HostProgramsContract:
  private val script = Path.of(sys.props("log.programs.script"))
  def program: Launcher = Launcher.Node(script)
  override def poller: Launcher = Launcher.NodeWorker(script)
